#!/usr/bin/env python3
"""同一开发机上的两份原生进程。身份只在匿名管道传递，不接受外部设备号或外部口令。"""
import argparse
import asyncio
import contextlib
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile

RESULT = re.compile(rb"PASS (?:host|client) path=(?:direct|relay) frames=\d+ bytes=\d+ ms=\d+")
LIVE = re.compile(rb"LIVE seconds=\d+ signal=-?\d+ session=-?\d+ frames=\d+ rounds=\d+ gap=\d+"
                  rb"(?: secure=[01] rtt=-?\d+ loss_per_mille=\d+ video_kbps=\d+ transport=[012])?")
STATUS = re.compile(rb"STATUS signal=-?\d+ session=-?\d+ decoded=\d+ relay=[01] fault=\d+ width=\d+ height=\d+ echoed=\d+")
ERROR = re.compile(rb"FAIL (?:assignment|signal|options|pipe|session|init|join|echo|finish|payload|video|data|"
                   rb"streams|path|media|test-id|workspace|reliable|frame-gap|encryption|Invalid private directory owner or type|"
                   rb"Device identity store unavailable or invalid|Invalid private directory|Cannot create private directory)")


async def run(binary, policy, duration, client_binary=None):
    token = secrets.token_hex(32).encode("ascii") + b"\n"
    root = Path(__file__).resolve().parents[3] / "build" / "tests"
    root.mkdir(parents=True, exist_ok=True)
    processes = []

    async def spawn(role, work):
        program = client_binary if role == "client" and client_binary is not None else binary
        path = Path(work) / role
        path.mkdir(mode=0o700)
        proc = await asyncio.create_subprocess_exec(
            str(program), role, policy, str(duration), cwd=path,
            creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0,
            stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT)
        processes.append((role, proc))
        proc.stdin.write(token)
        await proc.stdin.drain()
        return proc

    async def collect(role, proc, notify=None):
        if role == "host":
            proc.stdin.close()
        success = False
        async for raw in proc.stdout:
            line = raw.strip()
            if LIVE.fullmatch(line):
                print(policy, role, line.decode("ascii"), flush=True)
            elif RESULT.fullmatch(line) and line.startswith(f"PASS {role} ".encode()):
                success = True
                print(policy, line.decode("ascii"), flush=True)
                if notify is not None:
                    notify.write(b"VERIFIED\n")
                    await notify.drain()
                    notify.close()
            elif role == "client" and re.fullmatch(rb"VIDEO max_gap_ms=\d+", line):
                print(policy, line.decode("ascii"), flush=True)
            elif STATUS.fullmatch(line) or ERROR.fullmatch(line):
                print(role, line.decode("ascii"), file=sys.stderr, flush=True)
        await proc.wait()
        if proc.returncode != 0 or not success:
            print(f"{role} 未通过，返回码 {proc.returncode}", file=sys.stderr, flush=True)
            return False
        return True

    with contextlib.ExitStack() as stack:
        work = stack.enter_context(tempfile.TemporaryDirectory(prefix="qlm-rtc-", dir=root))
        client_work = work
        if client_binary is not None and client_binary.suffix.lower() == ".exe" and os.name != "nt":
            # WSL 互操作下让 Windows 进程使用本机 NTFS 目录，Linux 端保留独立的 0700 身份目录。
            build = next((p for p in client_binary.parents if p.name == "build"), None)
            if not build or not (build.parent / "apps/rtc/tests/native_pair.cpp").is_file():
                raise ValueError("Windows 客户端须使用本项目的 build 目录")
            (build / "tests").mkdir(exist_ok=True)
            client_work = stack.enter_context(tempfile.TemporaryDirectory(prefix="qlm-rtc-", dir=build / "tests"))
        try:
            async with asyncio.timeout(duration + 128):
                host = await spawn("host", work)
                while True:
                    row = await asyncio.wait_for(host.stdout.readline(), 22)
                    if not row:
                        return await collect("host", host)
                    if row.startswith(b"PAIR "):
                        break
                    # 配对之前也只允许固定的诊断字段。不能回显底层异常、设备身份或握手报文。
                    if STATUS.fullmatch(row.strip()) or ERROR.fullmatch(row.strip()):
                        print("host", row.strip().decode("ascii"), file=sys.stderr, flush=True)
                identity = row[5:].strip()
                if len(identity) > 384 or b"@" not in identity or b"\x00" in identity:
                    raise ValueError("测试设备身份无效")
                client = await spawn("client", client_work)
                client.stdin.write(identity + b"\n")
                await client.stdin.drain()
                tasks = [asyncio.create_task(collect("host", host, client.stdin)),
                         asyncio.create_task(collect("client", client))]
                try:
                    for done in asyncio.as_completed(tasks):
                        if not await done:
                            return False
                    return True
                finally:
                    for task in tasks:
                        if not task.done():
                            task.cancel()
                    await asyncio.gather(*tasks, return_exceptions=True)
        finally:
            for _, proc in processes:
                if proc.returncode is None:
                    with contextlib.suppress(ProcessLookupError):
                        proc.kill()
                    await proc.wait()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("binary", type=Path)
    parser.add_argument("--client-binary", type=Path, help="可选。使用同一项目的另一套原生构建作为控制端")
    parser.add_argument("--mode", choices=["auto", "udp", "tcp"], default="auto")
    parser.add_argument("--seconds", type=int, choices=range(5, 1201), metavar="5..1200", default=6)
    args = parser.parse_args()
    binary = args.binary.resolve(strict=True)
    other = args.client_binary.resolve(strict=True) if args.client_binary else None
    if any(p and p.name not in {"qianlimu_rtc_pair_test.exe", "qianlimu_rtc_pair_test"} for p in (binary, other)):
        parser.error("请使用本项目专用测试程序")
    try:
        ok = asyncio.run(run(binary, args.mode, args.seconds, other))
    except (TimeoutError, OSError, ValueError) as exc:
        print("双端测试失败", type(exc).__name__, file=sys.stderr)
        sys.exit(1)
    sys.exit(0 if ok else 1)
