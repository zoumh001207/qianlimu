#!/usr/bin/env python3
"""使用本机新建的 QlmRtc35 模拟器与临时合成画面进行双端验收。没有真实设备入口。"""
import argparse
import asyncio
import contextlib
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile

from run_native_pair import ERROR, STATUS

ADB = ("adb", "-P", "15146", "-s", "emulator-5584")
APP = "cn.qianlimu.mobile.test/androidx.test.runner.AndroidJUnitRunner"
CLASS = "cn.crossdesk.mobile.SyntheticRtcTest"
HOST_OK = re.compile(rb"PASS mobile-host path=(direct|relay) frames=\d+ echo=verified")
MOBILE_OK = re.compile(rb"PASS frames=(\d+) light=1 dark=1 srtp=1 ack=1")
DETAIL = re.compile(rb"connected=(?:true|false)(?: [A-Za-z]+=(?:true|false|\d+)){12}(?: imageIssue=[0-4])?")
STAGE = re.compile(rb"STAGE [a-z_]{2,25}")
FIXED_ERRORS = (b"signaling", b"pair format", b"challenge format", b"policy")


def adb(*args):
    return subprocess.run((*ADB, *args), stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                          timeout=15, check=True).stdout.strip().replace(b"\r", b"")


def check_avd():
    if (adb("emu", "avd", "name").splitlines()[:1] != [b"QlmRtc35"] or
            adb("shell", "getprop", "ro.kernel.qemu") != b"1" or
            adb("shell", "getprop", "sys.boot_completed") != b"1" or
            b"arm64-v8a" not in adb("shell", "getprop", "ro.product.cpu.abilist").split(b",")):
        raise ValueError("需要专用的空白模拟器")


def diagnostics(result):
    # 设备号、口令、原始协议消息和原生异常都不转发到日志。
    detail = DETAIL.search(result)
    if detail:
        print(detail.group().decode("ascii"), flush=True)
    for err in FIXED_ERRORS:
        if b"AssertionError: " + err in result:
            print("Android", err.decode("ascii"))
    for line in result.splitlines():
        if STATUS.fullmatch(line) or ERROR.fullmatch(line) or STAGE.fullmatch(line):
            print(line.decode("ascii"))
        if re.fullmatch(rb"[\w.$]+(?:Error|Exception)(?:: [^\n]*)?", line):
            print("Android", line.split(b":", 1)[0].decode("ascii"))
        loc = re.search(rb"SyntheticRtcTest\.java:\d+", line)
        if loc:
            print(loc.group().decode("ascii"))


async def run(binary, mode, work):
    check_avd()
    loop = asyncio.get_running_loop()
    connected = loop.create_future()
    channel = "localabstract:qlmTest" + secrets.token_hex(16)
    token = secrets.token_hex(32).encode("ascii")
    hosts = []
    outputs = []
    native = None

    def accept(reader, writer):
        if connected.done():
            writer.close()
            return
        connected.set_result((reader, writer))

    async def start(*argv, cwd=None):
        proc = await asyncio.create_subprocess_exec(*argv, cwd=cwd, stdin=asyncio.subprocess.PIPE,
                stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT)
        hosts.append(proc)
        return proc

    async def gather(proc):
        data = await proc.stdout.read()
        await proc.wait()
        outputs.append(data)
        return data

    async with await asyncio.start_server(accept, "127.0.0.1", 0, limit=512) as server:
        port = server.sockets[0].getsockname()[1]
        adb("reverse", "--no-rebind", channel, f"tcp:{port}")
        try:
            client = await start(*ADB, "shell", "am", "instrument", "-w", "-e", "qlmSynthetic",
                                 channel.split(":")[1], "-e", "class", CLASS, APP)
            monitor = asyncio.create_task(gather(client))
            await asyncio.wait([connected, monitor], timeout=25, return_when=asyncio.FIRST_COMPLETED)
            if not connected.done():
                raise RuntimeError("未连接测试通道")
            reader, writer = connected.result()
            if await asyncio.wait_for(reader.readline(), 36) != b"READY\n":
                raise RuntimeError("没有取得本机身份")
            # 启动原生临时端后才会签发这一对信息，仅经内存管道交给刚登记的模拟器。
            host_mode = "auto" if mode == "client-relay" else mode.removeprefix("host-")
            host = await start(binary, "mobile-host", host_mode, "16", cwd=work)
            host.stdin.write(token + b"\n")
            await host.stdin.drain()
            host.stdin.close()
            while True:
                line = await asyncio.wait_for(host.stdout.readline(), 24)
                if not line:
                    raise RuntimeError("合成画面端启动失败")
                if line.startswith(b"PAIR "):
                    break
                if STATUS.fullmatch(line.strip()) or ERROR.fullmatch(line.strip()):
                    outputs.append(line)
            identity = line[5:].rstrip(b"\r\n")
            if not re.fullmatch(rb"\d{9}@[^\x00\r\n]{1,374}", identity):
                raise ValueError("测试身份格式异常")
            native = asyncio.create_task(gather(host))
            # 两端指定相同协议时，手机端还须从真实媒体统计中核对实际中继传输。
            selected = mode if mode in ("udp", "tcp") else ("relay" if mode == "client-relay" else "auto")
            writer.write(selected.encode("ascii") + b"\n" + token + b"\n" + identity + b"\n")
            await writer.drain()
            response = (await asyncio.wait_for(reader.readline(), 69)).strip()
            screen = MOBILE_OK.fullmatch(response)
            if not screen or int(screen[1]) < 100:
                await asyncio.wait_for(monitor, 18)
                raise RuntimeError("手机端未通过")
            data = await asyncio.wait_for(native, 25)
            ok = next((HOST_OK.fullmatch(v) for v in data.splitlines() if HOST_OK.fullmatch(v)), None)
            if not ok or host.returncode != 0 or (mode != "auto" and ok[1] != b"relay"):
                raise RuntimeError("合成画面端未通过")
            writer.write(b"VERIFIED\n")
            await writer.drain()
            result = await asyncio.wait_for(monitor, 22)
            if client.returncode != 0 or not re.search(rb"(?m)^OK \(1 test\)\s*$", result):
                raise RuntimeError("手机端未确认最终回执")
            print(mode, ok[0].decode("ascii"), flush=True)
            print(mode, "Android", response.decode("ascii"), flush=True)
        finally:
            if connected.done() and not connected.cancelled():
                connected.result()[1].close()
            if len(hosts) == 2 and hosts[1].returncode is None and native is not None:
                with contextlib.suppress(TimeoutError):
                    await asyncio.wait_for(asyncio.shield(native), 4)
            for proc in hosts:
                if proc.returncode is None:
                    with contextlib.suppress(ProcessLookupError):
                        proc.kill()
                    await proc.wait()
            await asyncio.sleep(0)
            adb("reverse", "--remove", channel)
            for blob in outputs:
                diagnostics(blob)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("binary", type=Path)
    parser.add_argument("--mode", choices=("auto", "udp", "tcp", "host-udp", "host-tcp", "client-relay"), default="auto")
    args = parser.parse_args()
    path = args.binary.resolve(strict=True)
    if path.name not in {"qianlimu_rtc_pair_test", "qianlimu_rtc_pair_test.exe"} or sys.platform != "linux":
        parser.error("请在 Linux 或 WSL 上使用本项目的原生测试程序")
    parent = None
    if path.suffix == ".exe":
        # Windows 原生进程需要 NTFS 工作目录，防止身份目录落入个人配置目录。
        root = Path(__file__).resolve().parents[3]
        if path != root / "build/windows/x64/release/qianlimu_rtc_pair_test.exe":
            parser.error("Windows 测试程序必须来自当前项目的 release 目录")
        parent = root / "build/tests"
        if parent.resolve() != parent:
            parser.error("禁止使用链接目录")
        parent.mkdir(exist_ok=True)
    try:
        with tempfile.TemporaryDirectory(prefix="qlm-mobile-pair-", dir=parent) as directory:
            asyncio.run(asyncio.wait_for(run(path, args.mode, directory), 140))
    except (ValueError, RuntimeError, OSError, subprocess.SubprocessError) as exc:
        print("手机合成画面验证未通过", type(exc).__name__, file=sys.stderr)
        sys.exit(1)
