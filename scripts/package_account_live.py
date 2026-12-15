"""构建无凭据的千里目正式账号部署包。部署人员须在全新目录验收。"""
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import sys
from tarfile import TarFile, TarInfo, DIRTYPE
import gzip
from zipfile import ZipFile

from package_account_preview import ROOT, check_source, check, ensure_folder, replace_data

ACCOUNT = ROOT / "apps/account"
DEPLOY = ACCOUNT / "deploy"
sys.path.insert(0, str(DEPLOY))
import production


def entries():
    files = {name: DEPLOY / name for name in ("backup.py", "check_config.py", "upgrade.py", "production.py",
                                              "gateway.nginx.in", "PRODUCTION.md")}
    for name in ("rehearse_production.py", "rehearse_upgrade.py"):
        files["stage/" + name] = ACCOUNT / "tests" / name
    files["qianlimu-account.jar"] = ACCOUNT / "target/qianlimu-account.jar"
    files["LICENSE"] = ROOT / "LICENSE"
    check_source(DEPLOY / "compose.yaml")
    for source in files.values():
        check_source(source)
    result = {name: src.read_bytes() for name, src in files.items()}
    with ZipFile(BytesIO(result["qianlimu-account.jar"])) as jar:
        names = jar.namelist()
        check(jar.testzip() is None and "BOOT-INF/classes/cn/qianlimu/account/QianlimuAccount.class" in names,
              "正式包缺少应用入口或文件校验失败")
        check(not any(n.endswith((".key", ".pfx", ".p12", ".jks", ".pem", ".env")) for n in names),
              "正式包中不得包含测试私钥或运行凭据")
    template = (DEPLOY / "compose.yaml").read_text(encoding="utf8")
    result["compose.yaml"] = production.render_compose(template).encode("utf8")
    result[".owner"] = (production.TAG + "\n").encode("ascii")
    result["SHA256SUMS.txt"] = "".join(f"{sha256(data).hexdigest()}  {name}\n"
                                      for name, data in sorted(result.items())).encode("utf8")
    return result


def package(files):
    out = BytesIO()
    with gzip.GzipFile(fileobj=out, mode="wb", compresslevel=4, mtime=0) as compressed:
        with TarFile(fileobj=compressed, mode="w") as archive:
            for directory in ("account-live", "account-live/stage"):
                folder = TarInfo(directory)
                folder.type = DIRTYPE
                folder.mode = 0o700
                archive.addfile(folder)
            for name, data in sorted(files.items()):
                entry = TarInfo("account-live/" + name)
                entry.mode = 0o644 if name == "qianlimu-account.jar" else 0o600
                entry.size = len(data)
                archive.addfile(entry, BytesIO(data))
    raw = out.getvalue()
    with TarFile.open(mode="r:gz", fileobj=BytesIO(raw)) as archive:
        members = [m for m in archive if m.isfile()]
        check(len(members) == len(files) and all(archive.extractfile(m).read() == files[m.name.removeprefix("account-live/")]
              for m in members), "归档校验未通过")
    return raw


def main():
    folder = ROOT / "build/outputs/operations"
    ensure_folder(folder)
    files = entries()
    data = package(files)
    name = "QianLiMu-account-live.tar.gz"
    replace_data(folder / name, data)
    replace_data(folder / (name + ".sha256"), (sha256(data).hexdigest() + "  " + name + "\n").encode("ascii"))
    print(folder / name)
    print("正式包 SHA-256", sha256(data).hexdigest())
    print("服务 JAR SHA-256", sha256(files["qianlimu-account.jar"]).hexdigest())


if __name__ == "__main__":
    main()
