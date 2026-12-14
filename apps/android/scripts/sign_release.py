#!/usr/bin/env python3
"""本地给千里目 ARM64 非调试 APK 签名。预演不会留下签名私钥或可分发安装包。"""
import argparse
from datetime import datetime, timedelta, timezone
import getpass
import hashlib
import hmac
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import tempfile
from zipfile import ZipFile, BadZipFile

ANDROID = Path(__file__).resolve().parents[1]
ROOT = ANDROID.parents[1]
sys.path.insert(0, str(ANDROID / "test"))
from verify_apk import verify, verify_package_version


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def fingerprint(value):
    text = value.replace(":", "").lower()
    require(re.fullmatch("[a-f0-9]{64}", text), "需要完整的 SHA-256")
    return text


def invoke(tool, *args, secret=b""):
    # 密码只走标准输入，禁止通过命令行、环境变量、临时口令文件和外部工具错误输出泄露。
    result = subprocess.run([str(tool), *map(str, args)], input=secret, capture_output=True, timeout=150)
    require(result.returncode == 0, f"{Path(tool).name} 未通过，请核对工具版本、输入文件和密钥信息")
    return result.stdout


def inspect_apk(path, tools, version, code, unsigned):
    require(0 < path.stat().st_size < 256 * 1024 * 1024, "安装包体积异常")
    with ZipFile(path) as package:
        names = package.namelist()
        require(len(names) == len({name.casefold() for name in names}) and
                sum(entry.file_size for entry in package.infolist()) < 256 * 1024 * 1024, "安装包条目异常")
        require(not any(re.search(r"(\.(?:jks|p12|key|pfx|keystore)|(^|/)\.env)$", name, re.I)
                        for name in names), "安装包包含非发行文件")
        if unsigned:
            with path.open("rb") as file:
                file.seek(package.start_dir - 16)
                require(file.read(16) != b"APK Sig Block 42" and
                        not any(re.search(r"^META-INF/.+\.(SF|RSA|DSA|EC)$", name, re.I) for name in names),
                        "输入必须是未签名 Release 包")
        require(package.testzip() is None, "安装包校验失败")
        # 只对比包内文件，允许签名块和 ZIP 目录偏移发生改变。
        contents = {name: hashlib.sha256(package.read(name)).digest() for name in names}
    badging = invoke(tools / ("aapt2.exe" if os.name == "nt" else "aapt2"), "dump", "badging", path).decode("utf8")
    require("application-debuggable" not in badging and "testOnly" not in badging, "禁止签发调试包或测试包")
    verify_package_version(badging, version, code)
    verify(path)
    return contents


def trial_key(temp):
    # 随机密钥仅用于对签名工具链做完整自测，不是正式项目密钥。
    from cryptography import x509
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import rsa
    from cryptography.hazmat.primitives.serialization import pkcs12
    from cryptography.x509.oid import NameOID
    secret = secrets.token_hex(32).encode()
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "QLM ephemeral rehearsal")])
    now = datetime.now(timezone.utc)
    leaf = (x509.CertificateBuilder().serial_number(x509.random_serial_number())
            .subject_name(name).issuer_name(name).public_key(key.public_key())
            .not_valid_before(now - timedelta(hours=1)).not_valid_after(now + timedelta(days=1))
            .sign(key, hashes.SHA256()))
    path = temp / "ephemeral.p12"
    path.write_bytes(pkcs12.serialize_key_and_certificates(b"trial", key, leaf, None,
                                                         serialization.BestAvailableEncryption(secret)))
    return path, "trial", secret, secret, leaf.fingerprint(hashes.SHA256()).hex()


def owner_key(args):
    require(args.keystore and args.alias and args.cert_sha256, "请指定所有者的密钥库、别名和签名证书指纹")
    store = args.keystore.resolve(strict=True)
    require(store.is_file() and not store.is_relative_to(ROOT) and not args.keystore.is_symlink()
            and store.name.lower() != "debug.keystore", "请使用项目目录外的专用发行密钥库")
    require(re.fullmatch("[A-Za-z0-9._-]{1,96}", args.alias) and args.alias.lower() not in {"androiddebugkey", "trial"},
            "需要有效的发行密钥别名")
    pin = fingerprint(args.cert_sha256)
    require(sys.stdin.isatty() and sys.stderr.isatty(), "请在本地交互终端输入密码")
    password = getpass.getpass("密钥库口令 ").encode("utf8")
    keypass = getpass.getpass("私钥口令，和密钥库相同可直接回车 ").encode("utf8") or password
    require(password and b"\n" not in password + keypass and b"\r" not in password + keypass, "口令格式异常")
    return store, args.alias, password, keypass, pin


def verify_signer(output, expected):
    matches = re.findall(r"(?m)^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})\r?$", output)
    require(len(matches) == 1 and hmac.compare_digest(matches[0].lower(), expected), "签名证书与预期不符")
    require("Android Debug" not in output and
            all(re.search(rf"(?m)^Verified using v{v} scheme .+: true\r?$", output) for v in (2, 3)),
            "签名方案或证书不合格")


def save_signed(source, version, cert):
    folder = ROOT / "build/outputs/operations/signed"
    current = ROOT
    for part in folder.relative_to(ROOT).parts:
        current /= part
        require(not current.is_symlink() and current.resolve() == current, "输出路径不能包含链接")
        current.mkdir(exist_ok=True)
    digest = hashlib.sha256(source.read_bytes()).hexdigest()
    dst = folder / f"QianLiMu-{version}-android-arm64-{digest[:12]}.apk"
    manifest = dst.with_suffix(".apk.sha256")
    require(not manifest.exists() and not dst.exists(), "签名文件已存在，拒绝覆盖")
    with dst.open("xb") as out, source.open("rb") as raw:
        shutil.copyfileobj(raw, out)
    require(hashlib.sha256(dst.read_bytes()).hexdigest() == digest, "保存后校验失败")
    with manifest.open("x", encoding="ascii", newline="\n") as out:
        out.write(f"{digest}  {dst.name}\n")
    print("签名证书 SHA-256", cert)
    print("已保存", dst)


def main(args):
    os.umask(0o077)
    if args.rehearse:
        require(not any([args.keystore, args.alias, args.cert_sha256]), "预演不能使用正式密钥")
    version, = re.findall(r"(?m)^crossdeskVersionName=([0-9.]+)$", (ANDROID / "gradle.properties").read_text())
    code, = re.findall(r"(?m)^crossdeskVersionCode=([0-9]+)$", (ANDROID / "gradle.properties").read_text())
    source = args.apk.resolve(strict=True)
    require(source.is_file() and source.suffix.lower() == ".apk" and source.stat().st_size < 256 * 1024 * 1024
            and any(source.is_relative_to(root) for root in (ROOT / "build", ANDROID / "app/build")),
            "请选择本项目构建目录内的 Release APK")
    expected = fingerprint(args.unsigned_sha256)
    tools = args.build_tools.resolve(strict=True)
    signer = tools / "lib/apksigner.jar"
    java, keytool = shutil.which("java"), shutil.which("keytool")
    require(signer.is_file() and java and keytool, "请使用 Android SDK Build Tools 和 JDK 17")
    with tempfile.TemporaryDirectory(prefix="qlm-apk-") as private:
        temp = Path(private)
        original, output = temp / "input.apk", temp / "output.apk"
        shutil.copyfile(source, original)
        require(hmac.compare_digest(hashlib.sha256(original.read_bytes()).hexdigest(), expected), "待签名包摘要不符")
        contents = inspect_apk(original, tools, version, code, True)
        store, alias, password, keypass, pin = trial_key(temp) if args.rehearse else owner_key(args)
        cert = invoke(keytool, "-exportcert", "-keystore", store, "-alias", alias, secret=password + b"\n")
        require(hmac.compare_digest(hashlib.sha256(cert).hexdigest(), pin), "密钥库公钥与指定指纹不匹配")
        invoke(java, "-jar", signer, "sign", "--ks", store, "--ks-key-alias", alias,
               "--ks-pass", "stdin", "--key-pass", "stdin", "--v1-signing-enabled", "false",
               "--v2-signing-enabled", "true", "--v3-signing-enabled", "true", "--v4-signing-enabled", "false",
               "--out", output, original, secret=password + b"\n" + keypass + b"\n")
        result = invoke(java, "-jar", signer, "verify", "--verbose", "--print-certs", output).decode("utf8")
        verify_signer(result, pin)
        require(inspect_apk(output, tools, version, code, False) == contents, "签名前后包内容不一致")
        if args.rehearse:
            print("PASS 临时签名、证书指纹、APK v2/v3、ARM64、16 KB 对齐及文件内容比对")
        else:
            save_signed(output, version, pin)
    if args.rehearse:
        require(not temp.exists(), "临时签名目录未清理")
        print("预演密钥与临时签名包已清理")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--unsigned-sha256", required=True)
    parser.add_argument("--build-tools", type=Path, required=True)
    parser.add_argument("--rehearse", action="store_true")
    parser.add_argument("--keystore", type=Path)
    parser.add_argument("--alias")
    parser.add_argument("--cert-sha256")
    try:
        main(parser.parse_args())
    except (ValueError, BadZipFile, OSError, subprocess.SubprocessError, KeyError) as exc:
        print("签名前检查或签名失败", str(exc) if type(exc) is ValueError else type(exc).__name__, file=sys.stderr)
        sys.exit(1)
