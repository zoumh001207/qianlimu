#!/usr/bin/env python3
"""长时间验证自有 TURN 上的两个临时分配。只发送本次测试的随机字节，不直接连接任何用户设备。"""
import argparse
import asyncio
import base64
import contextlib
from datetime import datetime, timezone
import hashlib
import hmac
import logging
import os
from pathlib import Path
import re
import secrets
import ssl
import sys
import time

PORT = 13478


class Sink(asyncio.DatagramProtocol):
    def __init__(self):
        self.queue = asyncio.Queue(12)
        self.closed = asyncio.Event()

    def datagram_received(self, data, sender):
        if not self.queue.full():
            self.queue.put_nowait((data, sender))

    def connection_lost(self, exc):
        self.closed.set()


def require(value):
    if not value:
        raise RuntimeError("中继自检未通过")


async def local_credentials():
    # 服务端只对自身配置的公开地址做诊断。使用受保护的部署目录和已核对的服务端密钥。
    base = Path("/opt/qianlimu/rtc")
    require(os.geteuid() == 0 and Path.cwd() == base)
    sys.path.insert(0, str(base))
    import manage
    manage.check_root()
    manage.check_storage()
    addr, bind = manage.current()
    require(addr == bind and manage.check_ip(addr) == addr)
    raw = re.fullmatch(r"COTURN_AUTH_SECRET=([0-9a-f]{64})\n", Path("private/signal.env").read_text())
    require(raw)

    def generate():
        name = str(int(time.time()) + 900) + ":qlm-check-" + secrets.token_hex(8)
        value = base64.b64encode(hmac.new(raw[1].encode(), name.encode(), hashlib.sha1).digest()).decode()
        return {"username": name, "password": value}

    return addr, [generate(), generate()]


async def public_credentials(args, stack, sockets):
    # 客户端只在预核对的 WSS 会话中新注册匿名测试身份，不接受真实用户的设备号或口令。
    from check_public import register
    from websockets.asyncio.client import connect
    from rtc_profile import load_leaf, PORT as SIGNAL
    host, der, _ = load_leaf(args.cert, args.sha256)
    policy = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    policy.minimum_version = ssl.TLSVersion.TLSv1_2
    policy.load_verify_locations(cadata=der)
    credentials = []
    for _ in range(2):
        connection = await stack.enter_async_context(connect(
            f"wss://{host}:{SIGNAL}/", ssl=policy, proxy=None, open_timeout=10, close_timeout=2,
            max_size=256 * 1024, ping_interval=15, ping_timeout=12))
        require(connection.transport.get_extra_info("ssl_object").getpeercert(True) == der)
        sockets.append(connection)
        _, cred = await register(connection, host)
        credentials.append(cred)
    require(credentials[0]["username"] != credentials[1]["username"])
    return host, credentials


async def exchange(channels, endpoints):
    payloads = [secrets.token_bytes(224), secrets.token_bytes(224)]
    matched = [False, False]
    for attempt in range(4):
        for i, (transport, _) in enumerate(channels):
            transport.sendto(payloads[i], endpoints[1-i])
        await asyncio.sleep(0.3 + attempt * 0.25)
        for i, (_, listener) in enumerate(channels):
            while not listener.queue.empty():
                payload, sender = listener.queue.get_nowait()
                if payload == payloads[1-i] and endpoints[1-i] == sender:
                    matched[i] = True
        if all(matched):
            break
    return matched


def verdict(elapsed, seconds, matched, gap, ended, wss, problems):
    # 分开记录数据通路和信令状态，避免中继仍可用时遗漏已经断开的信令或异步错误。
    passed = elapsed >= seconds and all(matched) and gap <= 15 and not ended
    return bool(passed), bool(passed and not wss and not problems)


async def run(args):
    from aioice.turn import create_turn_endpoint
    problems = {}
    loop = asyncio.get_running_loop()

    def errors(_, context):
        # 避免异步库打印包含用户名、地址或凭据的报错内容。
        error = context.get("exception")
        response = getattr(error, "response", None)
        code = getattr(response, "attributes", {}).get("ERROR-CODE", (0,))[0]
        key = code if type(code) is int and 300 <= code <= 699 else 0
        problems[key] = problems.get(key, 0) + 1

    loop.set_exception_handler(errors)
    async with contextlib.AsyncExitStack() as stack:
        sockets = []
        if args.on_server:
            host, creds = await local_credentials()
        else:
            host, creds = await public_credentials(args, stack, sockets)
        channels = []
        try:
            for i, proto in enumerate(("udp", "tcp")):
                item = await asyncio.wait_for(create_turn_endpoint(
                    Sink, (host, PORT), username=creds[i]["username"], password=creds[i]["password"],
                    transport=proto, lifetime=120, channel_refresh_time=180), 16)
                channels.append(item)
            endpoints = [ch.get_extra_info("sockname") for ch, _ in channels]
            require(len(set(endpoints)) == 2 and all(
                ip == host and 28100 <= port <= 28163 for ip, port in endpoints))
            start = loop.time()
            last = start
            maximum = 0
            passed = 0
            failures = 0
            for i in range(args.seconds // 5 + 1):
                await asyncio.sleep(max(0, start + i * 5 - loop.time()))
                ok = await exchange(channels, endpoints)
                now = loop.time()
                maximum = max(maximum, now - last)
                if all(ok):
                    passed += 1
                    last = now
                else:
                    failures += 1
                ended = sum(proto.closed.is_set() for _, proto in channels)
                wss = sum(s.close_code is not None for s in sockets)
                if i % 6 == 0 or not all(ok) or ended or wss:
                    print(datetime.now(timezone.utc).strftime("%H:%M:%SZ"),
                          f"seconds={int(now-start)} replies={int(ok[0])}{int(ok[1])} closed={ended} wss_closed={wss}",
                          "errors=" + str(problems), flush=True)
                if ended or now - last > 26:
                    break
            relay_ok, complete = verdict(loop.time() - start, args.seconds, ok, maximum, ended, wss, problems)
            signal = "skipped" if args.on_server else ("closed" if wss else "open")
            print("PASS" if complete else "FAIL", f"pairs={passed} missed={failures} gap={maximum:.1f}s",
                  f"relay={int(relay_ok)} wss={signal} errors={sum(problems.values())}", flush=True)
            return 0 if complete else 1
        finally:
            for transport, _ in channels:
                transport.close()
            with contextlib.suppress(TimeoutError):
                await asyncio.wait_for(asyncio.gather(*(p.closed.wait() for _, p in channels)), 6)


if __name__ == "__main__":
    logging.disable(logging.CRITICAL)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cert", type=Path)
    parser.add_argument("--sha256")
    parser.add_argument("--on-server", action="store_true")
    parser.add_argument("--seconds", type=int, default=1020)
    args = parser.parse_args()
    if (not 10 <= args.seconds <= 1200 or args.seconds % 5 or
            (args.on_server and (args.cert or args.sha256)) or
            (not args.on_server and not (args.cert and args.sha256))):
        parser.error("只允许 10 到 1200 秒的整五秒验证，请明确使用预核对的证书或专用服务器模式")
    try:
        sys.exit(asyncio.run(asyncio.wait_for(run(args), args.seconds + 90)))
    except Exception as exc:
        print("长连接自检失败", type(exc).__name__, file=sys.stderr)
        sys.exit(1)
