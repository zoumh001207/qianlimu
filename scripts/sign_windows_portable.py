#!/usr/bin/env python3
"""本地核验或签发千里目 Windows x64 便携包。默认只核验，绝不修改输入文件。"""
import argparse
import ctypes
from hashlib import sha256
import hmac
import io
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
import tempfile
from urllib.parse import urlsplit
from zipfile import BadZipFile, ZipFile

from package_account_preview import ROOT, DESKTOP_FILES, check, check_source, ensure_folder
sys.path.insert(0, str(ROOT / "apps/rtc"))
from package_beta import CONFIG, INTRO, checked_zip, put, version
from make_profile import portable_config
from rtc_profile import load_leaf

OWN = ("QianLiMu.exe", "qianlimu_service.exe", "qianlimu_session_helper.exe",
       "qianlimu_privacy_cursor_helper.exe", "qianlimu_privacy_window.dll", "wgc_plugin.dll")
ICON = ROOT / "apps/desktop/resources/windows/crossdesk.ico"


def pin(value, length=64):
    value = (value or "").replace(":", "").lower()
    check(len(value) == length and re.fullmatch("[0-9a-f]+", value), "需要完整的证书或文件摘要")
    return value


def ico_images(data):
    reserved, kind, count = struct.unpack_from("<HHH", data)
    check(reserved == 0 and kind == 1 and 3 <= count <= 32, "项目图标格式异常")
    images = []
    for i in range(count):
        length, offset = struct.unpack_from("<II", data, 6 + i * 16 + 8)
        check(0 < length <= len(data) - offset, "项目图标资源长度异常")
        images.append(sha256(data[offset:offset+length]).digest())
    return sorted(images)


def resource_images(path):
    # 仅映射 PE 的资源数据。禁止加载依赖项或执行任何程序入口。
    library = ctypes.WinDLL("kernel32", use_last_error=True)
    pointer, size = ctypes.c_void_p, ctypes.c_uint32

    def function(name, result, *arguments):
        item = getattr(library, name)
        item.restype = result
        item.argtypes = arguments
        return item

    load = function("LoadLibraryExW", pointer, ctypes.c_wchar_p, pointer, size)
    free = function("FreeLibrary", ctypes.c_int, pointer)
    callback = ctypes.WINFUNCTYPE(ctypes.c_int, pointer, pointer, pointer, ctypes.c_ssize_t)
    enum = function("EnumResourceNamesW", ctypes.c_int, pointer, pointer, callback, ctypes.c_ssize_t)
    find = function("FindResourceW", pointer, pointer, pointer, pointer)
    acquire = function("LoadResource", pointer, pointer, pointer)
    lock = function("LockResource", pointer, pointer)
    length = function("SizeofResource", size, pointer, pointer)
    handle = load(str(path), None, 0x20 | 0x40)
    check(handle, "无法只读映射文件资源")
    identifiers = []

    @callback
    def receive(module, kind, name, data):
        if name and name <= 65535:
            identifiers.append(name)
        return 1

    try:
        check(enum(handle, 3, receive, 0) and 0 < len(identifiers) <= 64, "缺少应用图标 " + path.name)
        images = []
        for name in identifiers:
            entry = find(handle, name, 3)
            check(entry, "无法找到图标条目")
            n = length(handle, entry)
            body = acquire(handle, entry)
            check(body and 0 < n < 2 * 1024 * 1024, "图标位数或大小异常")
            address = lock(body)
            check(address, "无法读取图标条目")
            images.append(sha256(ctypes.string_at(address, n)).digest())
        return sorted(images)
    finally:
        free(handle)


def check_architecture(data):
    check(len(data) >= 256 and data[:2] == b"MZ", "输入不属于 Windows 程序")
    offset, = struct.unpack_from("<I", data, 60)
    check(data[offset:offset+6] == b"PE\0\0\x64\x86", "需要 Windows x64 文件")


def powershell(code, **values):
    shell = shutil.which("pwsh.exe")
    check(shell, "请安装 PowerShell 7")
    # 脚本是固定文本，外部参数仅作为单独的值传递，不允许拼接命令。
    result = subprocess.run([shell, "-NoProfile", "-NonInteractive", "-Command",
                             "$ErrorActionPreference='Stop'\n" + code],
                            env={**os.environ, **values}, capture_output=True, timeout=125)
    check(result.returncode == 0, "Windows 版本、证书或签名预检失败")


def validate_components(directory, expected_version, publisher=""):
    expected = ico_images(ICON.read_bytes())
    for name in OWN:
        path = directory / name
        check_architecture(path.read_bytes())
        check(resource_images(path) == expected, "图标与千里目资源不一致 " + name)
    powershell(r"""
foreach ($name in $env:QLM_FILES.Split('|')) {
  $path = Join-Path $env:QLM_DIR $name
  $version = (Get-Item -LiteralPath $path).VersionInfo
  if ($version.OriginalFilename -cne $name -or $version.ProductName -cne '千里目远程桌面' -or
      $version.FileVersion -cne $env:QLM_VERSION -or $version.ProductVersion -cne $env:QLM_VERSION -or
      $version.LegalCopyright -notmatch 'CrossDesk contributors') { throw '产品信息不匹配' }
  if ($name -eq 'QianLiMu.exe' -and $version.FileDescription -cne 'QianLiMu Portable') {
    throw '不是便携版主程序'
  }
  $status = Get-AuthenticodeSignature -LiteralPath $path
  if ($env:QLM_PUBLISHER) {
    if ($status.Status -ne 'Valid' -or $null -eq $status.TimeStamperCertificate -or
        $status.SignerCertificate.GetCertHashString([System.Security.Cryptography.HashAlgorithmName]::SHA256) -ine $env:QLM_PUBLISHER) {
      throw '签名、时间戳或发布者不匹配'
    }
  } elseif ($status.Status -ne 'NotSigned') { throw '已签名或签名异常的输入不能重复签发' }
}
""", QLM_FILES="|".join(OWN), QLM_DIR=str(directory), QLM_VERSION=expected_version, QLM_PUBLISHER=publisher)
    print(f"PASS {len(OWN)} 个 Windows x64 组件，版本 {expected_version}，每个组件 {len(expected)} 个图标资源")


def verify_signing_inputs(args):
    check(args.signtool and args.timestamp_url, "签发需要 Windows SDK SignTool 及签发机构的时间戳地址")
    tool = args.signtool.resolve(strict=True)
    check(tool.is_file() and tool.name.lower() == "signtool.exe", "请选择 Windows SDK 的 SignTool")
    thumb, publisher = pin(args.thumbprint, 40), pin(args.certificate_sha256)
    url = urlsplit(args.timestamp_url)
    check(url.scheme in {"http", "https"} and url.hostname and not url.username and not url.password
          and not url.fragment and not url.query and not re.search(r"\s", args.timestamp_url), "时间戳服务地址格式有误")
    powershell(r"""
$tool = Get-AuthenticodeSignature -LiteralPath $env:QLM_TOOL
if ($tool.Status -ne 'Valid' -or $tool.SignerCertificate.Subject -notmatch 'O=Microsoft Corporation') {
  throw 'SignTool 来源校验失败'
}
$cert = Get-Item -LiteralPath ("Cert:\CurrentUser\My\" + $env:QLM_THUMB)
$usage = $cert.Extensions | Where-Object { $_.Oid.Value -eq '2.5.29.37' }
if (!$cert.HasPrivateKey -or $cert.NotAfter -le (Get-Date) -or $cert.NotBefore -gt (Get-Date) -or
    $cert.GetCertHashString([System.Security.Cryptography.HashAlgorithmName]::SHA256) -ine $env:QLM_PUBLISHER -or
    $null -eq $usage -or $usage.EnhancedKeyUsages.Value -notcontains '1.3.6.1.5.5.7.3.3') {
  throw '指定证书不支持当前签名操作'
}
""", QLM_TOOL=str(tool), QLM_THUMB=thumb, QLM_PUBLISHER=publisher)
    return tool, thumb, publisher


def sign(args, directory, expected_version):
    tool, thumb, publisher = verify_signing_inputs(args)
    for name in OWN:
        path = directory / name
        # SHA-1 指纹只用于精确选择所有者指定的证书，文件和 RFC 3161 时间戳使用 SHA-256。
        for operation in (["sign", "/sha1", thumb, "/fd", "SHA256", "/tr", args.timestamp_url, "/td", "SHA256"],
                          ["verify", "/pa", "/all", "/tw"]):
            result = subprocess.run([str(tool), *operation, str(path)], capture_output=True, timeout=240)
            check(result.returncode == 0, "签名或 Windows 信任校验失败 " + name)
    validate_components(directory, expected_version, publisher)


def read_package(args):
    path = args.zip.absolute()
    check_source(path)
    check(path.is_relative_to(ROOT / "build") and 0 < path.stat().st_size < 256 * 1024**2, "只接受项目内的便携包")
    original = path.read_bytes()
    check(hmac.compare_digest(sha256(original).hexdigest(), pin(args.sha256)), "未签名包摘要不符")
    with ZipFile(io.BytesIO(original)) as source:
        names = checked_zip(source, 256)
        beta = names == DESKTOP_FILES | {CONFIG, INTRO}
        check(beta or names == DESKTOP_FILES, "便携包文件清单不符")
        contents = {name: source.read(name) for name in names}
    for name in ["LICENSE", "PRIVACY.md"]:
        check(contents[name] == (ROOT / name).read_bytes(), "许可或隐私文件不同步")
    if beta:
        check(args.cert and args.leaf_sha256, "内测包还需核对信令公开证书和指纹")
        host, der, _ = load_leaf(args.cert, args.leaf_sha256)
        check(contents[CONFIG] == portable_config(host).encode("ascii") and contents[OWN[0]].count(der) == 1,
              "内测包预填地址或信令证书不符")
    else:
        check(not args.cert and not args.leaf_sha256, "普通便携包不使用附加的联网参数")
    return contents, beta


def publish(contents, beta, expected_version):
    if beta:
        message = contents[INTRO].decode("utf8")
        before = "便携版没有正式代码签名，不要关闭系统安全保护。"
        check(message.count(before) == 1, "需要同步内测包签名说明")
        contents[INTRO] = message.replace(before, "请核对千里目发布者的数字签名和文件摘要。").encode("utf8")
    result = io.BytesIO()
    with ZipFile(result, "w") as package:
        for name, data in sorted(contents.items()):
            put(package, name, data)
    raw = result.getvalue()
    with ZipFile(io.BytesIO(raw)) as check_again:
        check(checked_zip(check_again, 256) == set(contents), "发行文件清单异常")
        for name, data in contents.items():
            check(check_again.read(name) == data, "发行包回读失败")
    folder = ROOT / "build/outputs/operations/signed"
    ensure_folder(folder)
    tag = "beta" if beta else "portable"
    checksum = sha256(raw).hexdigest()
    file = folder / f"QianLiMu-{expected_version}-windows-x64-{tag}-{checksum[:12]}-signed.zip"
    manifest = file.with_suffix(".zip.sha256")
    check(not file.exists() and not manifest.exists(), "已存在同名文件，拒绝覆盖")
    with file.open("xb") as dst:
        dst.write(raw)
    check(sha256(file.read_bytes()).hexdigest() == checksum, "签名包摘要异常")
    with manifest.open("x", encoding="ascii", newline="\n") as dst:
        dst.write(f"{checksum}  {file.name}\n")
    print(file, checksum)


def main(args):
    check(os.name == "nt", "请在 Windows 上执行检查")
    if not args.sign:
        check(not any([args.signtool, args.thumbprint, args.certificate_sha256, args.timestamp_url]),
              "预检不需要签名参数")
    contents, beta = read_package(args)
    current = version()
    staging = ROOT / "build/tests"
    ensure_folder(staging)
    with tempfile.TemporaryDirectory(prefix="qlm-sign-", dir=staging) as temporary:
        work = Path(temporary)
        for name in OWN:
            (work / name).write_bytes(contents[name])
        validate_components(work, current)
        if not args.sign:
            print("PASS 便携包签名前核验，未读取个人证书或签发文件")
            return
        sign(args, work, current)
        for name in OWN:
            contents[name] = (work / name).read_bytes()
        publish(contents, beta, current)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--zip", type=Path, required=True)
    parser.add_argument("--sha256", required=True)
    parser.add_argument("--cert", type=Path)
    parser.add_argument("--leaf-sha256")
    parser.add_argument("--sign", action="store_true")
    parser.add_argument("--signtool", type=Path)
    parser.add_argument("--thumbprint")
    parser.add_argument("--certificate-sha256")
    parser.add_argument("--timestamp-url")
    try:
        main(parser.parse_args())
    except (ValueError, RuntimeError, BadZipFile, OSError, KeyError, struct.error, subprocess.SubprocessError) as exc:
        print("便携包检查未通过", str(exc) if type(exc) is RuntimeError else type(exc).__name__, file=sys.stderr)
        sys.exit(1)
