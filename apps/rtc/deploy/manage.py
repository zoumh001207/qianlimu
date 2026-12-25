#!/usr/bin/env python3
"""千里目独立信令和中继。只管理指定目录、容器及端口，不接管系统代理。"""
import argparse
import fcntl
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import re
import secrets
import socket
import ssl
import stat
import subprocess
import sys
import time

BASE = Path("/opt/qianlimu/rtc")
PROJECT = "qianlimu-rtc"
CERT = Path("private/certs/api.crossdesk.cn_bundle.crt")
KEY = Path("private/certs/api.crossdesk.cn.key")
SIGNAL = 19099
TURN = 13478
LOOP = "127.0.0.1"
ENV = {"PATH": "/usr/sbin:/usr/bin:/sbin:/bin", "HOME": str(BASE), "LC_ALL": "C",
       "DOCKER_HOST": "unix:///var/run/docker.sock"}


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def run(*args, capture=True, timeout=60):
    return subprocess.run(args, stdout=subprocess.PIPE if capture else None, check=True,
                          env=ENV, timeout=timeout, text=True).stdout


def check_root():
    require(os.geteuid() == 0 and Path.cwd() == BASE and Path(__file__).resolve().parent == BASE,
            "必须在千里目专用部署目录内运行")
    for p in (BASE.parent, BASE, Path(".owner"), Path("compose.yaml"),
              Path("turnserver.conf.in"), Path("manage.py")):
        st = p.lstat()
        require(not p.is_symlink() and st.st_uid == 0 and not (st.st_mode & 0o022),
                "部署路径或权限异常")
    require(not (BASE.stat().st_mode & 0o077) and Path(".owner").read_text().strip() == PROJECT + "-v1",
            "部署目录必须为本项目私有")
    owned_containers()


def check_storage():
    for folder, uid, gid, permissions in (("private", 0, 0, 0o700), ("private/certs", 0, 65532, 0o750),
                                          ("state", 0, 0, 0o700), ("state/devices", 65532, 65532, 0o700),
                                          ("state/logs", 65532, 65532, 0o700)):
        p = Path(folder)
        if p.exists() or p.is_symlink():
            st = p.lstat()
            require(stat.S_ISDIR(st.st_mode) and (st.st_uid, st.st_gid, stat.S_IMODE(st.st_mode))
                    == (uid, gid, permissions), "运行目录所有者或权限异常")
    for p in (KEY, CERT, Path("private/signal.env"), Path("private/nonce"),
              Path("private/turnserver.conf"), Path("bind.env")):
        if p.exists() or p.is_symlink():
            s = p.lstat()
            readable = p in {KEY, CERT, Path("private/turnserver.conf")}
            access = (65532, 0o640) if readable else (0, 0o600)
            require(stat.S_ISREG(s.st_mode) and s.st_uid == 0 and s.st_nlink == 1
                    and (s.st_gid, stat.S_IMODE(s.st_mode)) == access, "存在不安全的配置文件")


def owned_containers():
    # 即便名称相同，也禁止操作其他目录启动的容器。
    ids = run("docker", "ps", "-aq", "--no-trunc", "--filter", f"label=com.docker.compose.project={PROJECT}").split()
    for cid in ids:
        require(re.fullmatch(r"[a-f0-9]{64}", cid), "容器标识异常")
        info = json.loads(run("docker", "inspect", "--format", "{{json .Config.Labels}}", cid))
        require(info.get("com.docker.compose.project.working_dir") == str(BASE) and
                info.get("com.docker.compose.service") in {"signal", "relay"},
                "该名称已被其他项目占用")
    return ids


def stop_owned():
    # 不依赖损坏的环境文件进行紧急停机。仅使用复核过的本项目容器 ID。
    ids = owned_containers()
    if ids:
        run("docker", "stop", "--time", "25", *ids, timeout=75)


def check_ip(addr):
    ip = ipaddress.IPv4Address(addr)
    require(ip.is_global and not ip.is_multicast and not ip.is_reserved, "需要直接绑定到本机的公网 IPv4")
    data = json.loads(run("ip", "-j", "-4", "address", "show"))
    require(any(a.get("local") == str(ip) and a.get("scope") == "global"
                for dev in data for a in dev.get("addr_info", [])), "目标 IPv4 未配置在本机")
    return str(ip)


def write_file(target, data, group=False):
    # 只写入 root 管理的目录，替换时保留最小可读范围。
    target = Path(target)
    temp = target.with_name("." + target.name + "." + secrets.token_hex(8))
    try:
        with temp.open("x", encoding="utf8") as stream:
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
            if group:
                os.fchown(stream.fileno(), 0, 65532)
                os.fchmod(stream.fileno(), 0o640)
        os.replace(temp, target)
    finally:
        temp.unlink(missing_ok=True)


def create(addr):
    for entry in ("private", "state", "bind.env"):
        require(not Path(entry).exists(), "已有运行文件，拒绝重置密钥或设备库")
    for folder in ("private", "private/certs", "state", "state/devices", "state/logs"):
        Path(folder).mkdir(mode=0o700)
    for dirname in ("state/devices", "state/logs"):
        os.chown(dirname, 65532, 65532)
    os.chown("private/certs", 0, 65532)
    os.chmod("private/certs", 0o750)
    write_file("private/signal.env", "COTURN_AUTH_SECRET=" + secrets.token_hex(32) + "\n")
    write_file("private/nonce", secrets.token_hex(32) + "\n")
    # 只签发当前 IP 的服务器叶证书。没有 CA 签发能力，客户端不导入系统证书库。
    run("openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:P-256",
        "-nodes", "-keyout", str(KEY), "-out", str(CERT), "-days", "180", "-sha256",
        "-subj", "/CN=QianLiMu Beta", "-addext", "basicConstraints=critical,CA:FALSE",
        "-addext", "keyUsage=critical,digitalSignature", "-addext", "extendedKeyUsage=serverAuth",
        "-addext", "subjectAltName=IP:" + addr)
    for path in (KEY, CERT):
        os.chown(path, 0, 65532)
        path.chmod(0o640)
    configure(addr, LOOP)


def current():
    m = re.fullmatch(r"QLM_SERVER=([0-9.]+)\nQLM_BIND=([0-9.]+)\n", Path("bind.env").read_text())
    require(m and m[2] in {LOOP, m[1]}, "绑定配置异常")
    ip = ipaddress.IPv4Address(m[1])
    require(ip.is_global and not ip.is_multicast and not ip.is_reserved, "绑定配置中的服务器地址异常")
    return m[1], m[2]


def relay_config(bind):
    m = re.fullmatch(r"COTURN_AUTH_SECRET=([0-9a-f]{64})\n", Path("private/signal.env").read_text())
    nonce = Path("private/nonce").read_text().strip()
    require(m and re.fullmatch("[0-9a-f]{64}", nonce), "中继密钥格式异常")
    template = Path("turnserver.conf.in").read_text()
    relay_limits(template)
    return template.format(bind=bind, secret=m[1], nonce=nonce)


def relay_limits(text):
    # 检查分配时的带宽预留，防止名义配额大于实际可分配数量。
    def number(name):
        values = re.findall(rf"(?m)^{name}=([0-9]+)$", text)
        require(len(values) == 1 and int(values[0]) > 0, "中继限额配置缺失或重复")
        return int(values[0])
    user, total = number("user-quota"), number("total-quota")
    size, bandwidth = number("max-bps"), number("bps-capacity")
    require(user <= total <= 64 and total * size <= bandwidth,
            "中继带宽预留不足以满足配置的分配上限")
    return user, total, size, bandwidth


def configure(addr, bind):
    require(bind in (addr, LOOP), "不允许其他监听地址")
    write_file("private/turnserver.conf", relay_config(bind), True)
    write_file("bind.env", f"QLM_SERVER={addr}\nQLM_BIND={bind}\n")


def compose(*args, capture=False):
    return run("docker", "compose", "--project-directory", str(BASE), "--env-file", "bind.env",
               "-p", PROJECT, "-f", "compose.yaml", *args, capture=capture, timeout=155)


def verify_files(addr, bind):
    require(Path("private/turnserver.conf").read_text() == relay_config(bind), "中继配置与模板不一致")
    require(run("openssl", "x509", "-in", str(CERT), "-pubkey", "-noout") ==
            run("openssl", "pkey", "-in", str(KEY), "-pubout"), "服务证书和密钥不匹配")
    # 证书为正规 CA 签发的域名证书：用系统信任根校验，bundle 只提供中间证书。
    run("openssl", "verify", "-verify_hostname", "rtc.zoumh.com", "-purpose", "sslserver",
        "-untrusted", str(CERT), str(CERT))
    run("openssl", "x509", "-checkend", "86400", "-in", str(CERT), "-noout")
    compose("config", "--quiet")
    print("server-cert-bundle-sha256", hashlib.sha256(CERT.read_bytes()).hexdigest())
    print("mode", "private" if bind == LOOP else "public")


def available(bind):
    # 只验证计划使用的本机监听地址，没有向任意外部设备发起探测。
    for kind, ports in ((socket.SOCK_STREAM, [SIGNAL, TURN]), (socket.SOCK_DGRAM, [TURN, *range(28100, 28164)])):
        for port in ports:
            with socket.socket(socket.AF_INET, kind) as sock:
                try:
                    sock.bind((bind, port))
                except OSError as e:
                    raise RuntimeError(f"端口已被占用，未切换部署：{port}") from e


def probe(addr, bind):
    # 按系统信任链和预设域名校验信令证书。对管理接口只验隔离状态。
    ctx = ssl.create_default_context()
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    for url, expected in (("/api/stats", 200), ("/api/admin/stats", 404), ("/admin", 404)):
        with socket.create_connection((bind, SIGNAL), timeout=6) as stream:
            with ctx.wrap_socket(stream, server_hostname="rtc.zoumh.com") as con:
                con.sendall(f"GET {url} HTTP/1.1\r\nHost: rtc.zoumh.com:{SIGNAL}\r\nConnection: close\r\n\r\n".encode())
                data = con.makefile("rb").readline(256).split()
                require(len(data) >= 2 and data[1] == str(expected).encode(), f"接口响应异常 {url}")
    # 检查 STUN 绑定事务号，不能将 TCP 端口可达误认为中继运行正常。
    msg = bytes.fromhex("000100002112a442") + secrets.token_bytes(12)
    for proto in (socket.SOCK_DGRAM, socket.SOCK_STREAM):
        with socket.socket(socket.AF_INET, proto) as sock:
            sock.settimeout(4)
            sock.connect((bind, TURN))
            sock.sendall(msg)
            data = sock.recv(1024) if proto == socket.SOCK_DGRAM else sock.makefile("rb").read(20)
            require(data[:2] == b"\x01\x01" and data[4:20] == msg[4:], "STUN 绑定失败")
    print("TLS/域名、信令状态、管理隔离、STUN UDP/TCP 通过")


def start(addr, bind):
    compose("up", "-d", "--no-build", "--pull", "never", "--force-recreate",
            "--wait", "--wait-timeout", "65")
    for i in range(5):
        try:
            probe(addr, bind)
            return
        except (OSError, RuntimeError):
            if i == 4:
                raise
            time.sleep(2)


def switch(addr, old, new):
    if old == new:
        probe(addr, old)
        return
    require((old, new) in {(LOOP, addr), (addr, LOOP)}, "非法的监听模式切换")
    if new == LOOP:
        # 撤回公网时先停止本项目。即使回环端口冲突或证书失效，也不能留在公网。
        stop_owned()
        configure(addr, LOOP)
        verify_files(addr, LOOP)
        available(LOOP)
        try:
            start(addr, LOOP)
        except Exception:
            stop_owned()
            raise
        return
    available(addr)
    probe(addr, LOOP)
    try:
        configure(addr, addr)
        verify_files(addr, addr)
        start(addr, addr)
    except Exception:
        # 公网切换失败一律撤回，仅保留回环。如果回环本身不可用则停止本项目服务。
        try:
            stop_owned()
            configure(addr, LOOP)
            verify_files(addr, LOOP)
            start(addr, LOOP)
        except Exception:
            stop_owned()
        raise


def resume(addr, bind, confirmed):
    # 不允许在运行中借恢复命令重建服务，也不允许无确认恢复上次的公开模式。
    require(bind == LOOP or confirmed == addr, "恢复公网前请再次指定服务器 IPv4")
    for cid in owned_containers():
        require(run("docker", "inspect", "--format", "{{.State.Running}}", cid).strip() == "false",
                "仍有容器在运行，请先用 check 查看状态")
    available(bind)
    try:
        start(addr, bind)
    except Exception:
        stop_owned()
        raise


def refresh_relay(addr, bind):
    # 仅重建中继，不影响信令连接或其他项目。更新失败时恢复旧配置。
    ids = owned_containers()
    require(len(ids) == 2 and all(run("docker", "inspect", "--format", "{{.State.Running}}", cid).strip()
                                   == "true" for cid in ids), "只能刷新运行中的中继")
    conf = Path("private/turnserver.conf")
    previous = conf.read_text()
    def restart_relay():
        compose("up", "--no-deps", "--no-build", "--pull", "never", "--force-recreate", "-d", "relay")
        for attempt in range(5):
            time.sleep(1)
            try:
                probe(addr, bind)
                return
            except (OSError, RuntimeError):
                if attempt == 4:
                    raise
    try:
        write_file(conf, relay_config(bind), True)
        verify_files(addr, bind)
        restart_relay()
    except Exception:
        write_file(conf, previous, True)
        restart_relay()
        raise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["init", "stage", "public", "private", "check", "stop", "resume", "refresh-relay"])
    parser.add_argument("--ip")
    args = parser.parse_args()
    os.umask(0o077)
    check_root()
    with open(".owner", "r") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if args.command == "stop":
            stop_owned()
            return
        check_storage()
        if args.command == "init":
            require(args.ip, "请指定服务器 IPv4")
            create(check_ip(args.ip))
        addr, bind = current()
        if args.command == "private" and bind != LOOP:
            switch(addr, bind, LOOP)
            return
        check_ip(addr)
        if args.command == "refresh-relay":
            require(addr == args.ip, "请明确指定中继所在的 IP")
            refresh_relay(addr, bind)
            return
        if args.command == "stage" and bind == LOOP:
            configure(addr, LOOP)
        verify_files(addr, bind)
        if args.command == "stage":
            require(bind == LOOP, "已发布时不允许直接重新预演")
            start(addr, LOOP)
        elif args.command == "resume":
            resume(addr, bind, args.ip)
        elif args.command == "public":
            require(args.ip == addr, "请明确再次指定要公开的 IPv4 地址")
            switch(addr, bind, addr)
        elif args.command in {"check", "private"}:
            probe(addr, bind)
            compose("ps", "--format", "{{.Service}} {{.Status}}")
            user, total, size, capacity = relay_limits(Path("turnserver.conf.in").read_text())
            print(f"中继配额：单身份 {user}，总分配 {total}，单分配 {size} B/s，总预留 {capacity} B/s")
            print("已核验监听与 STUN。双向中继分配需从客户端运行 check_public.py。")


if __name__ == "__main__":
    try:
        main()
    except (OSError, RuntimeError, subprocess.SubprocessError, ValueError) as error:
        print("千里目部署操作失败", str(error)[:240], file=sys.stderr)
        sys.exit(1)
