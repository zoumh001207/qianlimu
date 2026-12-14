"""只从指定的千里目自动化测试模拟器读取账号测试程序生成的预览图。"""
import os
from pathlib import Path
import re
import struct
import subprocess
import tempfile
import zlib


ROOT = Path(__file__).resolve().parents[3]
OUTPUT = ROOT / "build/qianlimu-checks/avd-tests"
SCENES = ("home", "intro", "checked", "pending", "signed", "revoked")


def check_png(data):
    if not data.startswith(b"\x89PNG\r\n\x1a\n") or not 512 < len(data) <= 12 * 1024 * 1024:
        raise ValueError("图片无效或大小超限")
    cursor = 8
    size = None
    pixels = False
    while cursor + 12 <= len(data):
        count, kind = struct.unpack(">I4s", data[cursor:cursor + 8])
        end = cursor + count + 8
        if end + 4 > len(data) or zlib.crc32(data[cursor+4:end]) != int.from_bytes(data[end:end+4], "big"):
            raise ValueError("PNG 校验失败")
        if cursor == 8:
            if kind != b"IHDR" or count != 13:
                raise ValueError("PNG 头无效")
            size = struct.unpack(">II", data[cursor+8:cursor+16])
            if not 320 <= size[0] < size[1] <= 8192:
                raise ValueError("请使用竖屏测试设备")
        elif kind == b"IDAT":
            pixels = True
        elif kind == b"IEND" and count == 0 and pixels and end + 4 == len(data):
            return size
        cursor = end + 4
    raise ValueError("PNG 内容不完整")


def main():
    serial, port = os.getenv("QLM_AVD_SERIAL", ""), os.getenv("QLM_AVD_PORT", "")
    if (os.getenv("QLM_EMULATOR") != "1" or not re.fullmatch(r"emulator-\d{4}", serial)
            or not re.fullmatch(r"[1-9]\d{3,4}", port) or int(port) > 65535 or int(port) == 5037):
        raise SystemExit("请指定专用模拟器和独立的 ADB 服务端口")
    adb = Path(os.environ["QLM_ADB"])
    if not adb.is_absolute() or not adb.is_file():
        raise SystemExit("QLM_ADB 需要指向独立开发环境的 adb 可执行文件")

    def command(*args):
        return subprocess.run([adb, "-P", port, "-s", serial, *args], stdin=subprocess.DEVNULL,
                              stdout=subprocess.PIPE, check=True, timeout=15).stdout

    if command("emu", "avd", "name").splitlines()[:1] != [b"Qlm35"]:
        raise SystemExit("只允许使用千里目专用虚拟设备 Qlm35")
    for part in (ROOT / "build", OUTPUT.parent, OUTPUT):
        if part.is_symlink() or getattr(part, "is_junction", lambda: False)() or not part.resolve().is_relative_to(ROOT):
            raise SystemExit("输出目录不可为链接")
        part.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=OUTPUT) as scratch:
        sizes = set()
        for scene in SCENES:
            content = command("exec-out", "run-as", "cn.qianlimu.mobile", "cat", f"files/qa-account-{scene}.png")
            sizes.add(check_png(content))
            (Path(scratch) / f"gallery-account-{scene}.png").write_bytes(content)
        if len(sizes) != 1:
            raise ValueError("本次测试的图片尺寸不一致")
        for picture in Path(scratch).iterdir():
            picture.replace(OUTPUT / picture.name)
    print("千里目 Android 测试画面校验完成", len(SCENES), sizes.pop())


if __name__ == "__main__":
    main()
