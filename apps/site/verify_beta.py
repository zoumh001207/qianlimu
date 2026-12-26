"""在运营端只读核对 1.7.10 内测文件及其关联的源码快照。不会解压、打包、上传或发信。"""
from hashlib import sha256
import json
from pathlib import Path
import sys
from zipfile import ZipFile, BadZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_site import ROOT

# 该批次由原验收清单的摘要确定，不能只按同名版本或当前 Git 基线选择文件。
BATCH = "1.7.10"
MINIRTC = "deps/submodules/minirtc"
SOURCE = f"QianLiMu-{BATCH}-beta-source.zip"
BETA = f"QianLiMu-{BATCH}-public-beta/"
WINDOWS = BETA + f"QianLiMu-{BATCH}-windows-x64-beta.zip"
ANDROID = BETA + f"QianLiMu-{BATCH}-android-arm64-beta-debug.apk"
ARTIFACTS = {
    WINDOWS: "c82ea8d01e32e26b388ccdebaafb96cf1ebc201edf7a10642983e8c362e54627",
    ANDROID: "3bd84e528256b40d5fb276e20b6dd5572f75b32dfbc21c4be125b867a8548b80",
    SOURCE: "35c026794a800e1c76f3f5e1ea8d1bded8d3251dcf4dbb98e11723c83abf2e3e",
}


def require(value, message):
    if not value:
        raise ValueError(message)


def verify(outputs, *, version=BATCH):
    # 此工具只核对 12 月 13 日的存档。当前官网升级不会改变存档的版本与固定摘要。
    require(version == BATCH, "请求版本与存档批次不符，请核实并登记新批次")
    for name, expected in ARTIFACTS.items():
        path = outputs / name
        require(path.is_file() and path.resolve() == path, f"缺少原始文件或路径包含链接，{name}")
        digest = sha256()
        with path.open("rb") as stream:
            for part in iter(lambda: stream.read(1024 * 1024), b""):
                digest.update(part)
        require(digest.hexdigest() == expected, f"文件与验收批次不匹配，{name}")

    prefix = Path(SOURCE).stem + "/"
    with ZipFile(outputs / SOURCE) as archive:
        names = archive.namelist()
        require(all(name.startswith(prefix) for name in names) and len(names) == len(set(names)),
                "源码快照目录或条目有误")
        manifest = prefix + "SOURCE-SHA256SUMS.txt"
        files = sorted(name for name in names if name != manifest)
        calculated = "".join(sha256(archive.read(name)).hexdigest() + "  " + name[len(prefix):] + "\n"
                             for name in files)
        require(calculated.encode() == archive.read(manifest), "源码快照内部清单不符")
        info = json.loads(archive.read(prefix + "SOURCE-SNAPSHOT.json"))
        require(info["project"] == "qianlimu" and info["isModified"] is True and
                info["base"] == "d994960e71b9c6bcd9509611db57fa6819dc9d19" and
                info["minirtc"] == "19446f00578167c5ca64c88d5d0b66790d732dae", "源码快照基线不符")
        for required in ("docs/BUILD.md", "xmake.lua", "apps/rtc/README.md", "apps/rtc/make_profile.py",
                         MINIRTC + "/LICENSE", MINIRTC + "/src/ws/ws_client.cpp"):
            require(prefix + required in files, "源码快照缺少必要文件")
        license_text = archive.read(prefix + "LICENSE")
        privacy = archive.read(prefix + "PRIVACY.md")
    require(license_text == (ROOT / "LICENSE").read_bytes(), "官网许可证与该批次不同")
    for name, notice, policy in ((WINDOWS, "LICENSE", "PRIVACY.md"),
                                 (ANDROID, "assets/about/licenses/crossdesk/0.txt", "assets/PRIVACY.md")):
        with ZipFile(outputs / name) as client:
            require(client.testzip() is None, "客户端文件校验失败")
            require(client.read(notice).replace(b"\r\n", b"\n") == license_text.replace(b"\r\n", b"\n"),
                    "客户端与源码中的 GPL 许可不一致")
            require(client.read(policy) == privacy, "客户端与该批次源码内的隐私说明不一致")
    return len(files)


if __name__ == "__main__":
    try:
        count = verify(ROOT / "build/outputs")
    except (OSError, KeyError, ValueError, BadZipFile) as error:
        sys.exit("核验失败，" + (str(error) if type(error) is ValueError else type(error).__name__))
    print(f"已匹配 {BATCH} 两个客户端和源码快照，核对 {count} 份内容及其清单。")
    print("仅验证原验收批次、完整性和随附说明，不代表可重复构建或已获分发授权。")
