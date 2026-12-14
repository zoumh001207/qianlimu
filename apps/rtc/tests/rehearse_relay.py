#!/usr/bin/env python3
"""仅在本项目服务器的回环接口预演 TURN 配额。密钥只用于本次进程，绝不读取在线中继私钥。"""
import asyncio
import base64
import hashlib
import hmac
import logging
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile
import time

from aioice.stun import TransactionFailed
from aioice.turn import create_turn_endpoint

ROOT = Path("/opt/qianlimu/rtc")
LOOP = "127.0.0.1"
PORT = 13478
OWN = "cn.qianlimu.purpose=relay-rehearsal"
ENV = {"PATH": "/usr/sbin:/usr/bin:/sbin:/bin", "HOME": str(ROOT), "LC_ALL": "C",
       "DOCKER_HOST": "unix:///var/run/docker.sock"}


class Receiver(asyncio.DatagramProtocol):
    def __init__(self):
        self.closed = asyncio.Event()

    def connection_lost(self, error):
        self.closed.set()


def require(condition):
    if not condition:
        raise RuntimeError("回环预演条件或结果异常")


def docker(*args):
    return subprocess.run(("docker", *args), capture_output=True, text=True, timeout=30, env=ENV,
                          check=True).stdout.strip()


async def batch(secret, desired, repeated=False):
    channels = []
    count = None
    cohort = secrets.token_hex(8)
    try:
        for n in range(desired + 1):
            user = str(int(time.time()) + 120) + ":" + (cohort if repeated else secrets.token_hex(8))
            credential = base64.b64encode(hmac.new(secret.encode(), user.encode(), hashlib.sha1).digest()).decode()
            try:
                item = await asyncio.wait_for(create_turn_endpoint(
                    Receiver, (LOOP, PORT), username=user, password=credential,
                    transport="udp" if n % 2 == 0 else "tcp", lifetime=60), 7)
                channels.append(item)
                ip, port = item[0].get_extra_info("sockname")
                require(ip == LOOP and 28100 <= port <= 28163)
            except TransactionFailed as exc:
                code = exc.response.attributes.get("ERROR-CODE", (0, ""))[0]
                print("一种身份" if repeated else "独立身份", "已分配", len(channels), "下一次返回", code, flush=True)
                require(code == 486)
                count = len(channels)
                break
    finally:
        for transport, _ in channels:
            transport.close()
        if channels:
            await asyncio.wait_for(asyncio.gather(*(proto.closed.wait() for _, proto in channels)), 7)
        await asyncio.sleep(1)
    require(count == desired)


async def rehearse(image, template, bps, expected, per_user):
    secret = secrets.token_hex(32)
    config = template.format(bind=LOOP, secret=secret, nonce=secrets.token_hex(32))
    config = re.sub(r"^max-bps=\d+$", f"max-bps={bps}", config, flags=re.M)
    require("listening-ip=127.0.0.1\n" in config and "relay-ip=127.0.0.1\n" in config)
    require("bps-capacity=6000000\n" in config and "max-bps=" + str(bps) + "\n" in config)
    # 诊断旧配置时只改临时文件。限额数量保持大于按带宽计算的上限，以验证实际预留机制。
    config = re.sub(r"^total-quota=\d+$", "total-quota=32", config, flags=re.M)
    config = re.sub(r"^user-quota=\d+$", f"user-quota={per_user}", config, flags=re.M)
    with tempfile.TemporaryDirectory(prefix=".test-relay-", dir=ROOT) as temp:
        path = Path(temp) / "test.conf"
        path.write_text(config)
        os.chown(path, 0, 65532)
        path.chmod(0o640)
        name = "qianlimu-qa-relay-" + secrets.token_hex(6)
        cid = docker("run", "--rm", "-d", "--pull", "never", "--name", name, "--label", OWN,
                     "--network", "host", "--read-only", "--user", "65532:65532", "--cap-drop", "ALL",
                     "--cap-add", "NET_BIND_SERVICE", "--security-opt", "no-new-privileges", "--pids-limit", "96",
                     "--memory", "128m", "--cpus", "0.5", "--tmpfs", "/tmp:rw,nodev,nosuid,noexec,size=16m",
                     "--mount", f"type=bind,source={path},target=/etc/qlm-test.conf,readonly",
                     "--entrypoint", "turnserver", image, "-c", "/etc/qlm-test.conf")
        require(re.fullmatch("[0-9a-f]{64}", cid))
        try:
            await asyncio.sleep(1.5)
            require(docker("inspect", "--format", "{{.State.Running}}", cid) == "true")
            print("回环预演，单分配上限", bps, "字节/秒", flush=True)
            await batch(secret, expected)
            await batch(secret, min(per_user, expected), repeated=True)
            await batch(secret, expected)
            print("已回收，再次满额分配及回收通过", flush=True)
        finally:
            # 仅停止本次调用创建且核对过归属和随机名称的容器。
            owned = docker("ps", "-aq", "--no-trunc", "--filter", "label=" + OWN,
                           "--filter", "name=^/" + name + "$").splitlines()
            if owned == [cid]:
                docker("stop", "--time", "4", cid)
            for _ in range(24):
                if not docker("ps", "-aq", "--no-trunc", "--filter", "id=" + cid):
                    break
                await asyncio.sleep(0.25)
            else:
                raise RuntimeError("测试容器没有按时退出")


async def main():
    os.umask(0o077)
    require(os.geteuid() == 0 and Path.cwd() == ROOT and (ROOT / ".owner").read_text().strip() == "qianlimu-rtc-v1")
    sys.path.insert(0, str(ROOT))
    import manage
    import fcntl
    with open(".owner", "r") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        require(manage.current()[1] != LOOP)
        manage.available(LOOP)
        image, = re.findall(r"(?m)^    image: (coturn/coturn:[^\s]+@sha256:[a-f0-9]{64})$",
                            Path("compose.yaml").read_text())
        template = Path("turnserver.conf.in").read_text()
        await rehearse(image, template, 2000000, 3, 6)
        await rehearse(image, template, 600000, 10, 6)


if __name__ == "__main__":
    logging.disable(logging.CRITICAL)
    try:
        asyncio.run(main())
    except Exception as exc:
        import traceback
        at = [frame.lineno for frame in traceback.extract_tb(exc.__traceback__) if frame.filename.endswith("__main__.py")]
        print("回环配额预演未通过", type(exc).__name__, at, file=sys.stderr)
        sys.exit(1)
