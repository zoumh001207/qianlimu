#!/usr/bin/env python3
"""在本机保存千里目实际工作树及 MiniRTC 对应源码。排除部署状态、客户端身份和任何生产私钥。"""
import argparse
from hashlib import sha256
import io
import json
from pathlib import Path, PurePosixPath
import re
import subprocess
import sys
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

from package_account_preview import ROOT, check, check_source, ensure_folder, replace_data
sys.path.insert(0, str(ROOT / "apps/rtc"))
from rtc_profile import load_leaf
from package_beta import checked_zip, version

SUBMODULE = "deps/submodules/minirtc"
# 只允许上游已公开的 Android 回环 TLS 测试夹具，按 Git 对象逐一核验，保留测试可重现性。
FIXTURES = {
    "apps/android/test/android/assets/tls/root.pem": "89c6cdbd31341c833defdbc34cef45d2a5efb393",
    "apps/android/test/android/assets/tls/valid.p12": "6f7e0011771b380db1a447028cc52150b524a92c",
    "apps/android/test/android/assets/tls/wrong-host.p12": "d583debb38329d9f54e7b1ff49ca81f2745cbf24",
}
DENY_DIR = {".git", ".svn", ".idea", "build", "node_modules", "__pycache__", "target",
            ".gradle", "server-private", ".venv", "dist", ".cache", ".ssh", ".history"}
DENY_FILE = {"id_rsa", "id_ed25519", "known_hosts", "authorized_keys", ".netrc", ".npmrc",
             "local.properties", "gradle-local.properties", "bind.env", "config.ini", "signal.env"}
BLOCKED = {".env", ".pem", ".key", ".crt", ".der", ".keystore", ".jks", ".pfx", ".p12", ".kdbx",
           ".db", ".sqlite", ".sqlite3", ".log", ".bkp", ".bak", ".apk", ".aab", ".pyc"}
SECRET = re.compile(rb"-----BEGIN (?:[A-Z0-9]+ )*PRIVATE KEY-----\s+[A-Za-z0-9+/=]{32}|"
                    rb"(?:gh[pousr]_[a-zA-Z0-9]{36,}|github_pat_[a-zA-Z0-9_]{50,})|"
                    rb"(?im:^(?:COTURN_AUTH_SECRET|static-auth-secret|QLM_WECHAT_APP_SECRET)="
                    rb"[A-Za-z0-9_-]{24,}\s*$)")


def git(folder, *args):
    return subprocess.check_output(["git", *args], cwd=folder)


def revision(folder):
    head = git(folder, "rev-parse", "HEAD").strip().decode("ascii")
    check(re.fullmatch("[0-9a-f]{40}", head), "缺少 Git 基线")
    return head


def safe_name(name):
    path = PurePosixPath(name)
    check(path.as_posix() == name and not path.is_absolute() and ".." not in path.parts
          and not re.search(r'[:\\\r\n\x00]', name) and not any(
              part.casefold() in DENY_DIR or part.endswith((" ", ".")) for part in path.parts),
          "检测到不适合归档的路径")
    if name not in FIXTURES and name != SUBMODULE + "/config/config.ini":
        check(path.name.lower() not in DENY_FILE and path.suffix.lower() not in BLOCKED
              and not path.name.lower().startswith((".env", ".password", ".secret")), "检测到运行时文件或密钥文件")
    return path


def collect(folder, prefix=""):
    paths = git(folder, "ls-files", "-z", "-co", "--exclude-standard").split(b"\0")
    modes = {}
    for entry in git(folder, "ls-files", "-sz").split(b"\0"):
        if not entry:
            continue
        info, filename = entry.split(b"\t", 1)
        mode, _, stage = info.split()
        check(stage == b"0", "索引中存在待解决的冲突")
        modes[filename] = mode
    for raw in sorted(set(paths) - {b""}):
        name = prefix + raw.decode("utf8")
        if not prefix and name == SUBMODULE:
            continue
        path = ROOT.joinpath(*safe_name(name).parts)
        if not path.exists() and not path.is_symlink() and raw in modes:
            # 工作树已删除的跟踪文件不从历史版本复活。
            continue
        check_source(path)
        check(path.stat().st_size < 48 * 1024 * 1024, "存在过大的单文件")
        if name in FIXTURES:
            check(git(ROOT, "hash-object", "--", name).strip().decode() == FIXTURES[name], "测试夹具已改变")
        if name == SUBMODULE + "/config/config.ini":
            check(not git(folder, "status", "--porcelain", "--", "config/config.ini"), "子模块样例配置有本地修改")
        data = path.read_bytes()
        check(not SECRET.search(data), "疑似包含私钥或令牌，拒绝生成源码快照")
        yield name, data, modes.get(raw) == b"100755" or name.endswith(".sh") or name.endswith("/gradlew")


def content(cert, pin):
    sub = ROOT / SUBMODULE
    check(sub.is_dir() and sub.resolve() == sub and (sub / ".git").exists(), "请初始化 MiniRTC 子模块")
    mini = revision(sub)
    check(git(ROOT, "rev-parse", "HEAD:" + SUBMODULE).strip().decode() == mini,
          "MiniRTC 检出版本与主项目基线不一致，请核实后再打包")
    base = revision(ROOT)
    host, der, expiry = load_leaf(cert, pin)
    import ssl
    files = {}
    for directory, prefix in ((ROOT, ""), (sub, SUBMODULE + "/")):
        for name, data, executable in collect(directory, prefix):
            check(name not in files, "源文件路径重复")
            files[name] = (data, executable)
    check(all(name in files for name in (*FIXTURES, "LICENSE", "PRIVACY.md", "xmake.lua",
                  SUBMODULE + "/LICENSE", SUBMODULE + "/src/ws/ws_client.cpp",
                  "apps/rtc/make_profile.py", "apps/rtc/README.md", "apps/account/deploy/PRODUCTION.md",
                  "apps/android/scripts/sign_release.py")), "源文件不完整")
    check(len({name.casefold() for name in files}) == len(files), "跨平台文件名冲突")
    for name in ("SOURCE-SNAPSHOT.json", "SOURCE-SHA256SUMS.txt", "public-signal.crt"):
        check(name not in files, "快照附加文件重名")
    # 重新编码公开叶证书，不按原始输入复制任何附加内容。
    files["public-signal.crt"] = (ssl.DER_cert_to_PEM_cert(der).encode("ascii"), False)
    manifest = {"schema": 1, "project": "qianlimu", "base": base, "minirtc": mini, "isModified": True,
                "signalIPv4": host, "leafSHA256": sha256(der).hexdigest(), "leafExpiresUTC": expiry.isoformat(),
                "instructions": "apps/rtc/README.md", "testFixtures": sorted(FIXTURES)}
    files["SOURCE-SNAPSHOT.json"] = ((json.dumps(manifest, ensure_ascii=False, indent=2) + "\n").encode("utf8"), False)
    sums = "".join(f"{sha256(data).hexdigest()}  {name}\n" for name, (data, _) in sorted(files.items()))
    files["SOURCE-SHA256SUMS.txt"] = (sums.encode("utf8"), False)
    return files


def archive(files, prefix):
    out = io.BytesIO()
    with ZipFile(out, "w") as target:
        for name, (data, execute) in sorted(files.items()):
            entry = ZipInfo(prefix + "/" + name, (2026, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = (0o100755 if execute else 0o100644) << 16
            target.writestr(entry, data, compress_type=ZIP_DEFLATED, compresslevel=6)
    with ZipFile(io.BytesIO(out.getvalue())) as source:
        check(checked_zip(source, 256) == {prefix + "/" + name for name in files}, "压缩包文件名不完整")
        for name, (data, _) in files.items():
            check(source.read(prefix + "/" + name) == data, "回读校验失败")
    return out.getvalue()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cert", type=Path, required=True)
    parser.add_argument("--sha256", required=True)
    args = parser.parse_args()
    files = content(args.cert, args.sha256)
    name = f"QianLiMu-{version()}-beta-source"
    data = archive(files, name)
    digest = sha256(data).hexdigest()
    out = ROOT / "build/outputs"
    ensure_folder(out)
    path = out / (name + ".zip")
    side = path.with_suffix(".zip.sha256")
    if path.exists() or side.exists():
        check_source(path)
        check_source(side)
        check(side.read_text(encoding="ascii") == f"{sha256(path.read_bytes()).hexdigest()}  {path.name}\n",
              "已有源码包不是本工具生成的完整文件，拒绝覆盖")
    replace_data(path, data)
    replace_data(side, f"{digest}  {path.name}\n".encode("ascii"))
    check(sha256(path.read_bytes()).hexdigest() == digest, "源码包保存后摘要不符")
    print(path.name, len(files), "files", digest)


if __name__ == "__main__":
    main()
