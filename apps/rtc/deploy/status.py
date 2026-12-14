#!/usr/bin/env python3
"""千里目公网内测的单次只读检查。只显示本实例的健康信息和汇总计数。"""
import argparse
from datetime import datetime, timezone
import fcntl
import hmac
import http.client
import json
import os
from pathlib import Path
import re
import socket
import ssl
import sys

import manage as ops

# 指定需要的字段，不获取容器环境、命令、网络详情、日志或健康检查输出。
FORMAT = ('{{index .Config.Labels "com.docker.compose.service"}} {{.State.Status}} '
          '{{.State.Pid}} {{.RestartCount}} {{.State.OOMKilled}} '
          '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}')
FIELDS = ("active_connection_count", "recovering_connection_count", "online_device_count")
LOW, HIGH = 28100, 28163


def inspect_services():
    result = {}
    for cid in ops.owned_containers():
        fields = ops.run("docker", "inspect", "--format", FORMAT, cid).split()
        ops.require(len(fields) == 6, "容器状态格式无效")
        name, status, pid, restarts, oom, health = fields
        ops.require(name in ("relay", "signal") and name not in result and status == "running"
                    and pid.isdecimal() and int(pid) > 1 and restarts.isdecimal()
                    and oom in ("true", "false") and health == ("healthy" if name == "signal" else "none"),
                    "容器未就绪或服务重复")
        result[name] = (cid, int(pid), int(restarts), oom == "true")
    ops.require(set(result) == {"relay", "signal"}, "项目容器不完整")
    return result


def relay_sockets(pid):
    # 只读当前中继进程的套接字编号，不记录文件名或链接内容。
    ids = set()
    for item in (Path("/proc") / str(pid) / "fd").iterdir():
        try:
            match = re.fullmatch(r"socket:\[(\d+)\]", os.readlink(item))
            if match:
                ids.add(match[1])
        except FileNotFoundError:
            # 取样过程中刚好结束的套接字等下一次采样再核对。
            continue
    return ids


def count_ports(rows, owned, bind):
    ports = set()
    listening = False
    for row in rows.splitlines():
        fields = row.split()
        match = re.search(r"\bino:(\d+)\b", row)
        ops.require(len(fields) >= 6 and match, "套接字信息不完整")
        if match[1] not in owned:
            continue
        addr, sep, port = fields[3].rpartition(":")
        ops.require(sep and addr == bind and port.isdecimal(), "监听地址不符")
        port = int(port)
        if port == ops.TURN:
            listening = True
        else:
            ops.require(LOW <= port <= HIGH, "中继端口超出范围")
            ports.add(port)
    ops.require(listening, "无法核实中继监听归属")
    return len(ports)


def allocated(bind, pid):
    query = f"src {bind} and ( sport = :{ops.TURN} or ( sport >= :{LOW} and sport <= :{HIGH} ) )"
    rows = ops.run("ss", "-Huan4e", query, timeout=5)
    return count_ports(rows, relay_sockets(pid), bind)


def counts(raw):
    data = json.loads(raw)
    ops.require(isinstance(data, dict) and all(
        type(data.get(key)) is int and 0 <= data[key] <= 2**31 - 1 for key in FIELDS),
        "信令计数缺失或类型异常")
    return {key: data[key] for key in FIELDS}


def signal_counts(addr, bind):
    # 私有预演连接回环地址，但 TLS 仍须严格按服务器 IP 和整张叶证书核对。
    expected = ssl.PEM_cert_to_DER_cert(ops.CERT.read_text())
    policy = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    policy.minimum_version = ssl.TLSVersion.TLSv1_2
    policy.load_verify_locations(cadata=expected)
    with socket.create_connection((bind, ops.SIGNAL), timeout=5) as stream:
        with policy.wrap_socket(stream, server_hostname=addr) as conn:
            ops.require(hmac.compare_digest(conn.getpeercert(True), expected), "信令证书不匹配")
            until = ssl.cert_time_to_seconds(conn.getpeercert()["notAfter"])
            conn.sendall(f"GET /api/stats HTTP/1.1\r\nHost: {addr}:{ops.SIGNAL}\r\nConnection: close\r\n\r\n".encode())
            with http.client.HTTPResponse(conn) as response:
                response.begin()
                ops.require(response.status == 200, "信令统计暂不可用")
                raw = response.read(4097)
                ops.require(0 < len(raw) <= 4096, "信令统计格式异常")
    return counts(raw), datetime.fromtimestamp(until, timezone.utc)


def summary(bind, services, busy, total, stats, expiry, now):
    days = (expiry - now).days
    warnings = []
    if busy * 5 >= total * 4:
        warnings.append("relay_capacity")
    if days < 30:
        warnings.append("renew_certificate")
    if any(restarts or oom for _, _, restarts, oom in services.values()):
        warnings.append("container_restart")
    return {
        "status": "warning" if warnings else "ok",
        "sampled_utc": now.isoformat(timespec="seconds"),
        "binding": "private" if bind == ops.LOOP else "public",
        "expires_utc": expiry.isoformat(timespec="seconds"),
        "days_left": days,
        "relay_ports_bound": busy,
        "allocation_limit": total,
        "restarts": {key: row[2] for key, row in services.items()},
        "oom_killed": {key: row[3] for key, row in services.items()},
        "signal": stats,
        "warnings": warnings,
    }


def collect():
    ops.check_root()
    with open(".owner", "r") as lock:
        fcntl.flock(lock, fcntl.LOCK_SH | fcntl.LOCK_NB)
        ops.check_storage()
        addr, bind = ops.current()
        ops.check_ip(addr)
        services = inspect_services()
        text = Path("private/turnserver.conf").read_text()
        ops.require(text == ops.relay_config(bind), "中继配置与上线模板不一致")
        _, total, _, _ = ops.relay_limits(text)
        busy = allocated(bind, services["relay"][1])
        stats, expiry = signal_counts(addr, bind)
        # 拒绝把采样期间切换的两个实例拼成一份健康报告。
        ops.require(inspect_services() == services, "服务状态正在变化")
        return summary(bind, services, busy, total, stats, expiry, datetime.now(timezone.utc))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--json", action="store_true", help="输出固定字段，适合由自有监控读取")
    args = parser.parse_args()
    try:
        info = collect()
    except Exception:
        # 不转发操作系统、Docker、证书或服务响应中的原始异常。
        print('{"status":"unknown"}' if args.json else "未能核实服务状态，请在项目目录执行管理检查。")
        return 1
    if args.json:
        print(json.dumps(info, ensure_ascii=False, separators=(",", ":")))
    else:
        counters = info["signal"]
        mode = "公网" if info["binding"] == "public" else "回环"
        print(f"千里目 · {mode} · 采样时间 {info['sampled_utc']}")
        print(f"在线设备 {counters['online_device_count']}，活动连接 {counters['active_connection_count']}，"
              f"恢复中 {counters['recovering_connection_count']}")
        print(f"中继占用端口 {info['relay_ports_bound']}，总分配上限 {info['allocation_limit']}，"
              "一个连接可能占用多个分配")
        print(f"证书到期 {info['expires_utc']}，剩余 {info['days_left']} 整天")
        print(f"当前容器累计重启次数，信令 {info['restarts']['signal']}，中继 {info['restarts']['relay']}")
        for code in info["warnings"]:
            print({"relay_capacity": "中继端口占用已达分配上限的八成，请核对容量和账单。",
                   "renew_certificate": "证书不足 30 整天，请提前安排客户端与服务器一起更换。",
                   "container_restart": "出现容器重启或内存终止记录，请核对服务健康状态。"}[code])
    return 2 if info["warnings"] else 0


if __name__ == "__main__":
    sys.exit(main())
