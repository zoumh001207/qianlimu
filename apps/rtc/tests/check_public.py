#!/usr/bin/env python3
"""公网内测。只连接预先核对的千里目服务，只交换本次生成的随机测试数据。"""
import argparse
import asyncio
import contextlib
import hashlib
import json
import logging
from pathlib import Path
import re
import secrets
import ssl
import sys
import time

from aioice.stun import TransactionFailed
from aioice.turn import create_turn_endpoint
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from websockets.asyncio.client import connect

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from rtc_profile import PORT, TURN_PORT, CheckError, check, load_leaf


class Receiver(asyncio.DatagramProtocol):
    def __init__(self):
        self.data = asyncio.Queue(maxsize=24)
        self.closed = asyncio.Event()

    def datagram_received(self, data, addr):
        if not self.data.full():
            self.data.put_nowait((bytes(data), addr))

    def connection_lost(self, exc):
        self.closed.set()


async def receive(ws, kind):
    async with asyncio.timeout(10):
        for _ in range(12):
            msg = json.loads(await ws.recv())
            if msg.get("type") == kind:
                return msg
    raise CheckError("未收到预期信令")


async def register(ws, host):
    # 与桌面端 DeviceLogin 使用同一份签名内容。设备私钥仅在此次运行中存在。
    private = Ed25519PrivateKey.generate()
    public = private.public_key().public_bytes_raw().hex()
    proof = {"version": 1, "public_key": public}
    request = {"type": "login", "user_id": "", "device_key": proof}
    await ws.send(json.dumps(request))
    challenge = await receive(ws, "login_challenge")
    nonce = challenge["nonce"]
    check(challenge["user_id"] == "" and challenge["device_key_version"] == 1
          and not challenge["password_required"] and re.fullmatch("[0-9a-f]{64}", nonce), "设备挑战无效")
    transcript = json.dumps(["crossdesk.device-login.v1", "", public, nonce], separators=(",", ":"))
    proof.update(nonce=nonce, signature=private.sign(transcript.encode()).hex())
    await ws.send(json.dumps(request))
    answer = await receive(ws, "login")
    check(answer.get("status") == "success" and answer.get("device_key_version") == 1, "设备注册失败")
    identity, sep, password = answer["user_id"].partition("@")
    check(identity and sep and password, "未获得本次临时设备身份")
    turn = answer["turn"]
    check(turn["host"] == host and turn["port"] == TURN_PORT and turn["username"] and turn["password"]
          and 0 < int(turn["expires_at"]) - time.time() <= 930, "临时中继凭据无效")
    return identity, turn


async def test_relay(kind, host, peers):
    channels = []
    try:
        for _, credentials in peers:
            channels.append(await asyncio.wait_for(create_turn_endpoint(
                Receiver, (host, TURN_PORT), username=credentials["username"],
                password=credentials["password"], transport=kind, lifetime=90), 16))
        endpoints = [ch.get_extra_info("sockname") for ch, _ in channels]
        check(len(set(endpoints)) == 2 and all(
            ip == host and 28100 <= port <= 28163 for ip, port in endpoints), "中继地址越界")
        # 两端互相建立许可。只把随机载荷发送给本次测试获得的另一个分配。
        tested = 0
        for n in range(4):
            payloads = [secrets.token_bytes(1120) for _ in channels]
            passed = set()
            for attempt in range(6):
                for idx, (transport, _) in enumerate(channels):
                    transport.sendto(payloads[idx], endpoints[1-idx])
                await asyncio.sleep(0.35 + attempt * 0.1)
                for idx, (_, proto) in enumerate(channels):
                    while not proto.data.empty():
                        payload, address = proto.data.get_nowait()
                        if payload == payloads[1-idx] and address == endpoints[1-idx]:
                            passed.add(idx)
                if len(passed) == 2:
                    break
            check(len(passed) == 2, f"TURN/{kind} 双向随机传输失败")
            tested += sum(len(p) for p in payloads)
        print(f"TURN/{kind.upper()} 双向校验通过，共 {tested} 字节", flush=True)
    finally:
        for ch, _ in channels:
            ch.close()
        if channels:
            await asyncio.wait_for(asyncio.gather(*(r.closed.wait() for _, r in channels)), 8)


async def verify(args):
    host, der, _ = load_leaf(args.cert, args.sha256)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.load_verify_locations(cadata=der)
    async with contextlib.AsyncExitStack() as scope:
        devices = []
        for i in range(2):
            ws = await scope.enter_async_context(connect(
                f"wss://{host}:{PORT}/", ssl=ctx, proxy=None, open_timeout=10, close_timeout=3,
                max_size=256 * 1024))
            check(ws.transport.get_extra_info("ssl_object").getpeercert(True) == der, "服务器证书不匹配")
            devices.append(await register(ws, host))
        check(devices[0][0] != devices[1][0], "两个测试端使用了相同身份")
        check(devices[0][1]["username"] != devices[1][1]["username"], "临时凭据没有隔离")
        print("WSS 证书、两端设备签名、独立 ID、短期中继凭据通过", flush=True)
        for kind in ("udp", "tcp"):
            await test_relay(kind, host, devices)
    print("两端已释放分配并关闭信令连接", flush=True)


if __name__ == "__main__":
    logging.disable(logging.CRITICAL)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cert", required=True, type=Path)
    parser.add_argument("--sha256", required=True)
    try:
        asyncio.run(verify(parser.parse_args()))
    except TransactionFailed as exc:
        # 错误描述来自远端，只记录已解析的标准数字码与操作类型。
        code, reason = exc.response.attributes.get("ERROR-CODE", (0, ""))
        category = "其他"
        if code == 486:
            category = "带宽预留已满" if "bandwidth" in str(reason).lower() else "分配配额已满"
        print("中继事务失败", exc.response.message_method.name,
              code if type(code) is int and 300 <= code <= 699 else 0, category, file=sys.stderr)
        sys.exit(1)
    except Exception as exc:
        # 避免把身份、验证码和中继凭据带入错误日志。
        print("公网验证未通过", type(exc).__name__,
              str(exc) if isinstance(exc, CheckError) else "", file=sys.stderr)
        sys.exit(1)
