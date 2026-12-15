#!/usr/bin/env python3
"""对自己预先核对过的内测实例做有限时长的可达性记录。不登记用户，不采集设备号。"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import http.client
import json
from pathlib import Path
import secrets
import socket
import ssl
import sys
import time

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from rtc_profile import PORT, TURN_PORT, check, load_leaf


CHANNELS = ("HTTPS", "UDP", "TCP")


def check_signal_response(raw):
    # 只核对统计接口的结构。误转发到普通网页或服务错误页时，即使 HTTP 状态为 200 也视为失败。
    check(0 < len(raw) <= 4096, "信令状态响应长度异常")
    fields = ("active_connection_count", "recovering_connection_count", "online_device_count")
    try:
        data = json.loads(raw.decode("utf-8"))
    except (ValueError, RecursionError):
        raise ValueError("信令状态响应格式异常") from None
    check(isinstance(data, dict) and all(type(data.get(k)) is int and 0 <= data[k] < 2**31 for k in fields),
          "信令状态缺少有效计数")


def tls(host, context, certificate):
    connection = http.client.HTTPSConnection(host, PORT, context=context, timeout=4)
    try:
        connection.connect()
        check(connection.sock.getpeercert(binary_form=True) == certificate, "证书异常")
        connection.request("GET", "/api/stats", headers={"Connection": "close"})
        response = connection.getresponse()
        check(response.status == 200, "健康状态异常")
        check_signal_response(response.read(4097))
    finally:
        connection.close()


def body_size(head, request):
    check(len(head) == 20 and head[:2] == b"\x01\x01" and head[4:] == request[4:],
          "回执无效")
    size = int.from_bytes(head[2:4], "big")
    check(0 < size <= 1180 and size % 4 == 0, "回执长度无效")
    return size


def mapped_address(response, request):
    # 依照 RFC 8489 第 14.2 节读取 IPv4。只在进程内比较固定掩码下的地址，不解析或记录源端口。
    check(len(response) == 20 + body_size(response[:20], request), "回执长度不匹配")
    offset = 20
    value = None
    while offset < len(response):
        check(offset + 4 <= len(response), "属性头已截断")
        kind = response[offset:offset + 2]
        length = int.from_bytes(response[offset + 2:offset + 4], "big")
        offset += 4
        check(offset + length <= len(response), "地址属性已截断")
        if kind == b"\x00\x20":
            check(value is None and length == 8 and response[offset + 1] == 1, "IPv4 映射无效")
            value = response[offset + 4:offset + 8]
        offset += (length + 3) & ~3
    check(value is not None, "没有返回 IPv4 映射")
    return value


def compare_route(previous, current):
    if current is None:
        return previous, "unknown"
    if previous is None:
        return current, "initial"
    return current, "same" if current == previous else "changed"


def stun(host, transport):
    message = bytes.fromhex("000100002112a442") + secrets.token_bytes(12)
    with socket.socket(socket.AF_INET, transport) as client:
        client.settimeout(4)
        client.connect((host, TURN_PORT))
        client.sendall(message)
        if transport == socket.SOCK_STREAM:
            with client.makefile("rb") as stream:
                head = stream.read(20)
                response = head + stream.read(body_size(head, message))
        else:
            response = client.recv(1201)
        return mapped_address(response, message)


def elapsed(task):
    fn, *args = task
    started = time.monotonic()
    try:
        mapping = fn(*args)
        return round((time.monotonic() - started) * 1000), mapping
    except (OSError, ValueError, http.client.HTTPException) as error:
        return type(error).__name__, None


def channel_summary(values):
    # 按最近秩计算延迟分位数。超时不能计入成功耗时，也不能在所有样本均失败时显示为 0 毫秒。
    times = sorted(v for v in values if type(v) is int)
    streak = longest = 0
    for value in values:
        streak = 0 if type(value) is int else streak + 1
        longest = max(longest, streak)

    def percentile(q):
        return times[(len(times) * q + 99) // 100 - 1] if times else None

    return {"ok": len(times), "failed": len(values) - len(times), "max_consecutive_failures": longest,
            "p50_ms": percentile(50), "p95_ms": percentile(95), "max_ms": times[-1] if times else None}


def monitor(cert, pin, count, *, json_only=False):
    host, der, _ = load_leaf(cert, pin)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_verify_locations(cadata=der)
    start = time.monotonic()
    errors = 0
    values = {channel: [] for channel in CHANNELS}
    changes = {"UDP": 0, "TCP": 0}
    last_udp = last_tcp = None
    with ThreadPoolExecutor(max_workers=3) as pool:
        for i in range(count):
            delay = start + i * 12 - time.monotonic()
            if delay > 0:
                time.sleep(delay)
            now = datetime.now(timezone.utc).strftime("%H:%M:%SZ")
            results = list(pool.map(elapsed, [(tls, host, context, der),
                                              (stun, host, socket.SOCK_DGRAM), (stun, host, socket.SOCK_STREAM)]))
            if any(type(value) is not int for value, _ in results):
                errors += 1
            last_udp, udp = compare_route(last_udp, results[1][1])
            last_tcp, tcp = compare_route(last_tcp, results[2][1])
            changes["UDP"] += int(udp == "changed")
            changes["TCP"] += int(tcp == "changed")
            for channel, (value, _) in zip(CHANNELS, results, strict=True):
                values[channel].append(value)
            if not json_only:
                print(now, f"HTTPS_ms={results[0][0]} UDP_ms={results[1][0]} TCP_ms={results[2][0]}",
                      f"UDP_route={udp} TCP_route={tcp}", flush=True)
    channels = {name: channel_summary(items) for name, items in values.items()}
    if json_only:
        # 仅输出固定字段的汇总。不输出服务器地址、映射、信令响应、异常详情或每个样本的时间。
        print(json.dumps({"status": "incomplete" if errors else "ok", "samples": count,
                          "failures": errors, "channels": channels, "route_changes": changes},
                         separators=(",", ":")), flush=True)
    else:
        for name, stats in channels.items():
            line = " ".join(f"{key}={value if value is not None else '-'}" for key, value in stats.items())
            print(name, line, flush=True)
        print(f"samples={count} failures={errors}", flush=True)
    return 1 if errors else 0


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cert", type=Path, required=True)
    parser.add_argument("--sha256", required=True)
    parser.add_argument("--samples", type=int, choices=range(1, 111), default=1, metavar="1..110")
    parser.add_argument("--json", action="store_true", help="仅输出分协议的匿名汇总，便于核对不同测试环境")
    args = parser.parse_args(argv)
    try:
        return monitor(args.cert, args.sha256, args.samples, json_only=args.json)
    except Exception:
        # 不将本机目录、证书路径或用户输入的原文写入可分享的检查结果。
        print('{"status":"unknown"}' if args.json else "检测未完成，请核对内测证书、摘要、系统时间和依赖。")
        return 2


if __name__ == "__main__":
    sys.exit(main())
