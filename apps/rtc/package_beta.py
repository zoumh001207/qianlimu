#!/usr/bin/env python3
"""离线组装千里目公网内测包。只接收已经完成构建和签名自检的本项目文件。"""
import argparse
from datetime import timedelta, timezone
from hashlib import sha256
import io
from pathlib import Path
import re
import struct
import subprocess
import sys
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

from make_profile import ROOT, portable_config
from rtc_profile import load_leaf, PORT, TURN_PORT

sys.path.insert(0, str(ROOT / "scripts"))
from package_account_preview import DESKTOP_FILES, check, check_source, check_webp, digest, ensure_folder, replace_data

ASSETS = ROOT / "apps/rtc/guide"
NATIVE = "lib/arm64-v8a/libcrossdesk_android.so"
CONFIG = "QianLiMu/data/config.ini"
INTRO = "使用说明.txt"
TIME_ZONE = timezone(timedelta(hours=8))


def version():
    value = subprocess.check_output(
        [sys.executable, "-B", "scripts/version.py", "show", "desktop", "--field", "version"],
        cwd=ROOT, text=True).strip()
    check(re.fullmatch(r"\d+(\.\d+){1,3}(-\d+)*", value), "桌面版本无效")
    mobile = (ROOT / "apps/android/gradle.properties").read_text(encoding="utf8").splitlines()
    check("crossdeskVersionName=" + value in mobile, "请先核对桌面和 Android 两端版本")
    return value


def read_build(path):
    check_source(path)
    check(path.is_relative_to(ROOT / "build") and 0 < path.stat().st_size < 256 * 1024**2, "输入应为本项目构建产物")
    return path.read_bytes()


def config_from_profile(profile, host):
    p = profile / "config.ini"
    expected = portable_config(host).encode("ascii")
    check(read_build(p) == expected, "预填配置出现额外字段、自动联网或不匹配的服务器")
    return expected


def checked_zip(archive, limit):
    names = archive.namelist()
    check(len(names) == len(set(names)) and len(names) == len({name.casefold() for name in names}),
          "压缩包中存在重名文件")
    check(sum(entry.file_size for entry in archive.infolist()) < limit * 1024**2, "压缩包体积超出预期")
    for name in names:
        # Windows 的 zipfile 会先把反斜杠转成斜杠。必须先核对原始名称避免路径歧义。
        check(archive.getinfo(name).orig_filename == name and "//" not in name
              and not any(part == "." or part.endswith((" ", ".")) for part in name.split("/")),
              "压缩包中的路径会被操作系统改写")
        check(not re.search(r"^/|:|\\|(?:^|/)\.\.(?:/|$)|\x00", name)
              and archive.getinfo(name).external_attr >> 28 != 10, "压缩包中存在不安全的路径")
    check(archive.testzip() is None, "压缩包完整性校验失败")
    return set(names)


def put(archive, name, data):
    info = ZipInfo(name, (2026, 1, 1, 0, 0, 0))
    info.external_attr = 0o100644 << 16
    archive.writestr(info, data, compress_type=ZIP_DEFLATED, compresslevel=6)


def windows(raw, der, config, intro):
    release = ROOT / "build/windows/x64/release"
    buf = io.BytesIO()
    with ZipFile(io.BytesIO(raw)) as original, ZipFile(buf, "w") as out:
        check(checked_zip(original, 256) == DESKTOP_FILES, "Windows 输入文件清单不符")
        for name in sorted(DESKTOP_FILES):
            data = original.read(name)
            if name in {"LICENSE", "PRIVACY.md"}:
                source = ROOT / name
            elif name.startswith("usbmmidd_v2/") or name.endswith(".zip"):
                source = ROOT / "apps/desktop/resources/windows" / name
            else:
                source = release / name
            check_source(source)
            check(sha256(data).hexdigest() == digest(source), "Windows 压缩包与当前构建不一致 " + name)
            if name == "QianLiMu.exe":
                check(data.startswith(b"MZ") and data.count(der) == 1, "Windows 主程序没有嵌入指定证书")
            put(out, name, data)
        put(out, CONFIG, config)
        put(out, INTRO, intro)
    result = buf.getvalue()
    with ZipFile(io.BytesIO(result)) as archive:
        check(checked_zip(archive, 256) == DESKTOP_FILES | {CONFIG, INTRO}, "Windows 发行包清单异常")
        check(archive.read(CONFIG) == config and archive.read(INTRO) == intro, "预填配置或说明异常")
    return result


def verify_apk(data, der):
    with ZipFile(io.BytesIO(data)) as apk:
        files = checked_zip(apk, 256)
        check({p for p in files if p.endswith(".so")} == {NATIVE}, "Android 原生库清单不符")
        check(not any(re.search(r"\.(?:p12|jks|key|keystore|pfx)$|(?:^|/)\.env$|(?:^|/)config\.ini$", n, re.I)
                      for n in files), "Android 安装包含有非发行配置")
        lib = apk.read(NATIVE)
        check(lib.startswith(b"\x7fELF\x02\x01") and struct.unpack_from("<H", lib, 18)[0] == 183
              and lib.count(der) == 1, "Android 架构或内测证书不匹配")
        entry = apk.getinfo(NATIVE)
        count, extra = struct.unpack_from("<HH", data, entry.header_offset + 26)
        check(not entry.compress_type and (entry.header_offset + 30 + count + extra) % 16384 == 0,
              "Android 原生库未按 16 KB 对齐")
        check(apk.read("assets/PRIVACY.md") == (ROOT / "PRIVACY.md").read_bytes()
              and sum(n.startswith("assets/about/licenses/") for n in files) > 10, "Android 隐私或许可资源未同步")
        # 真正的签名验证在 Android 构建脚本调用 apksigner。这里同时排除未签名包和测试代码包。
        check(data[apk.start_dir - 16:apk.start_dir] == b"APK Sig Block 42"
              and not any(b"RtcProfileTest;" in apk.read(n) or b"SyntheticRtcTest;" in apk.read(n)
                          for n in files if re.fullmatch(r"classes[0-9]*\.dex", n)),
              "请选择已校验签名的客户端 APK")


def render(name, values):
    source = ASSETS / name
    check_source(source)
    text = source.read_text(encoding="utf8")
    for key, value in values.items():
        text = text.replace("{{" + key + "}}", str(value))
    check("{{" not in text and "}}" not in text, "说明模板含未填写字段")
    return text


def build(args):
    current = version()
    base = ROOT / "build/outputs"
    folder = base / f"QianLiMu-{current}-public-beta"
    host, der, expiry = load_leaf(args.cert, args.sha256)
    windows_name = f"QianLiMu-{current}-windows-x64-beta.zip"
    android_name = f"QianLiMu-{current}-android-arm64-beta-debug.apk"
    values = {"VERSION": current, "SERVER": host, "PORT": PORT, "TURN": TURN_PORT,
              "EXPIRES": expiry.astimezone(TIME_ZONE).strftime("%Y-%m-%d %H:%M:%S"),
              "PIN": sha256(der).hexdigest(), "WINDOWS": windows_name, "ANDROID": android_name}
    config = config_from_profile(args.profile.absolute(), host)
    intro = render("guide.txt", values).replace("\n", "\r\n").encode("utf-8-sig")
    win = windows(read_build(args.windows.absolute()), der, config, intro)
    android = read_build(args.android.absolute())
    verify_apk(android, der)
    for name, body in (("WIN", win), ("APK", android)):
        values[name + "_SIZE"] = f"{len(body)/1048576:.1f} MB"
        values[name + "_HASH"] = sha256(body).hexdigest()
    files = {windows_name: win, android_name: android, INTRO: intro, "index.html": render("index.html", values).encode("utf8")}
    for name, path in {
        "guide.css": ASSETS / "guide.css",
        "qianlimu.svg": ROOT / "apps/desktop/resources/brand/qianlimu.svg",
        "panorama.webp": ROOT / "apps/desktop/resources/brand/panorama.webp",
        "desktop.png": ROOT / "docs/images/qianlimu-home.png",
        "LICENSE.txt": ROOT / "LICENSE",
        "PRIVACY.md": ROOT / "PRIVACY.md",
    }.items():
        check_source(path)
        files[name] = path.read_bytes()
    check_webp(files["panorama.webp"], "panorama.webp")
    manifest = "".join(f"{sha256(body).hexdigest()}  {name}\n" for name, body in sorted(files.items()))
    files["SHA256SUMS.txt"] = manifest.encode("utf8")
    ensure_folder(folder)
    # 已解压运行产生的身份文件、其他目录或临时凭据一律不纳入交付。
    check(not any(item.name not in files or not item.is_file() or item.is_symlink() for item in folder.iterdir()),
          "输出目录中存在其他文件，请选用干净的构建目录")
    for name, body in files.items():
        path = folder / name
        if not path.exists() or digest(path) != sha256(body).hexdigest():
            replace_data(path, body)
        check(digest(path) == sha256(body).hexdigest(), "写入后校验失败 " + name)
    combined = io.BytesIO()
    with ZipFile(combined, "w") as outer:
        for name, body in sorted(files.items()):
            put(outer, folder.name + "/" + name, body)
    with ZipFile(io.BytesIO(combined.getvalue())) as outer:
        check(checked_zip(outer, 256) == {folder.name + "/" + name for name in files}, "总包文件清单不一致")
    archive = base / (folder.name + ".zip")
    replace_data(archive, combined.getvalue())
    replace_data(archive.with_suffix(".zip.sha256"), f"{digest(archive)}  {archive.name}\n".encode("ascii"))
    print(folder / "index.html")
    print(archive.name, digest(archive))
    print(windows_name, values["WIN_HASH"])
    print(android_name, values["APK_HASH"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cert", required=True, type=Path)
    parser.add_argument("--sha256", required=True)
    parser.add_argument("--profile", type=Path, default=ROOT / "build/rtc-profile")
    parser.add_argument("--windows", type=Path, required=True)
    parser.add_argument("--android", type=Path, required=True)
    build(parser.parse_args())
