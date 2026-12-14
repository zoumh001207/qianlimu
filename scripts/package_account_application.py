#!/usr/bin/env python3
"""离线整理千里目登录申请资料。只读取指定文案和已有品牌资源，绝不读取任何账号配置。"""
from hashlib import sha256
from io import BytesIO
import struct
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

from package_account_preview import ROOT, check, check_source, replace_data

BRAND = ROOT / "apps/desktop/resources"
GUIDE = ROOT / "apps/account/APPLICATION_ZH.md"
NAME = "QianLiMu-login-application"
SIZES = (32, 48, 64, 96, 128, 256)


def icons(data):
    # 直接取出 ICO 中已有的 PNG 文件，不进行绘图、转码或缩放。
    check(len(data) >= 6, "图标缺少文件头")
    reserved, kind, count = struct.unpack_from("<HHH", data)
    head = 6 + 16 * count
    check(reserved == 0 and kind == 1 and 1 <= count <= 32 and head <= len(data), "图标目录无效")
    entries = {}
    for i in range(count):
        w, h, length, offset = struct.unpack_from("<BB6xII", data, 6 + i * 16)
        size = w or 256
        check(w == h and size not in entries and offset >= head and 33 <= length <= len(data) - offset,
              "图标尺寸、位置或长度无效")
        image = data[offset:offset + length]
        check(image[:16] == b"\x89PNG\r\n\x1a\n\0\0\0\rIHDR" and
              struct.unpack_from(">II", image, 16) == (size, size) and
              image.endswith(b"\0\0\0\0IEND\xaeB\x60\x82"), "嵌入的 PNG 格式或尺寸不符")
        entries[size] = image
    check(set(SIZES) <= entries.keys(), "缺少申请材料所使用的图标尺寸")
    return {f"QianLiMu-{size}.png": entries[size] for size in SIZES}


def package():
    icon, vector = BRAND / "windows/crossdesk.ico", BRAND / "brand/qianlimu.svg"
    for path in (GUIDE, icon, vector):
        check_source(path)
    guide = GUIDE.read_text(encoding="utf-8")
    check("https://id.example.com/api/v1/wechat/callback" in guide and "@qq.com" in guide,
          "申请表应包含回调示例和 QQ 邮箱说明")
    files = icons(icon.read_bytes())
    files["申请资料.md"] = guide.encode("utf-8")
    files["QianLiMu.svg"] = vector.read_bytes()
    files["SHA256SUMS.txt"] = "".join(
        f"{sha256(data).hexdigest()}  {name}\n" for name, data in sorted(files.items())
    ).encode("utf-8")
    stream = BytesIO()
    with ZipFile(stream, "w") as archive:
        for name, data in sorted(files.items()):
            info = ZipInfo(f"{NAME}/{name}", (2026, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            archive.writestr(info, data, compress_type=ZIP_DEFLATED)
    with ZipFile(stream) as archive:
        check(len(archive.infolist()) == len(files) and
              all(archive.read(f"{NAME}/{name}") == data for name, data in files.items()),
              "申请资料回读失败")
    return stream.getvalue()


def main():
    path = ROOT / "build/outputs/operations" / (NAME + ".zip")
    raw = package()
    digest = sha256(raw).hexdigest()
    replace_data(path, raw)
    replace_data(path.with_suffix(".zip.sha256"), f"{digest}  {path.name}\n".encode("ascii"))
    print(path)
    print("申请资料 SHA-256", digest)


if __name__ == "__main__":
    main()
