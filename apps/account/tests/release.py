"""核对千里目账号预览的发行包。只解析文件内容，不运行包内程序或安装驱动。"""
import argparse
from hashlib import sha256
import os
from pathlib import Path
import re
import struct
import sys
from zipfile import ZipFile

import pefile


ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "scripts"))
from package_account_preview import DESKTOP_FILES, APK, PROJECT, check, checked_manifest, digest, output_version


def package_entry(package, item, file, original):
    check(file.is_file() and not file.is_symlink() and original.resolve().is_relative_to(ROOT),
          "压缩包文件对应的构建产物不存在")
    check(sha256(package.read(item)).hexdigest() == digest(file) == digest(original),
          "压缩包、解压文件和构建源不一致 " + item)


def windows(folder, version, hashes):
    archive_name = f"QianLiMu-{version}-windows-x64-portable.zip"
    archive = folder / archive_name
    tree = archive.with_suffix("")
    build = ROOT / "build/windows/x64/release"
    check(archive_name in hashes, "缺少便携包校验项")
    with ZipFile(archive) as packed:
        names = [i.filename for i in packed.infolist() if not i.is_dir()]
        check(len(names) == len(set(names)) and set(names) == DESKTOP_FILES, "便携包文件清单有变化")
        for name in names:
            check(tree.name + "/" + name in hashes, "缺少便携包展开校验项")
            source = (ROOT if name in ("LICENSE", "PRIVACY.md") else build) / name
            package_entry(packed, name, tree / name, source)

    modules = {}
    try:
        for name in names:
            if "/" in name or not name.lower().endswith((".dll", ".exe")):
                continue
            binary = pefile.PE(str(tree / name), fast_load=True)
            modules[name.lower()] = binary
            check(binary.FILE_HEADER.Machine == 0x8664 and binary.OPTIONAL_HEADER.Magic == 0x20b,
                  "根目录应全部为 x64 程序或库 " + name)
            binary.parse_data_directories(directories=[
                pefile.DIRECTORY_ENTRY["IMAGE_DIRECTORY_ENTRY_" + table] for table in ("IMPORT", "EXPORT", "RESOURCE")])
        check(len(modules) == 7, "根目录程序和库数量异常")
        count = 0
        for binary in modules.values():
            for dependency in getattr(binary, "DIRECTORY_ENTRY_IMPORT", []):
                name = dependency.dll.decode("ascii").lower()
                check(re.fullmatch("[0-9a-z_+.-]+", name), "程序依赖名无效")
                if name not in modules:
                    if sys.platform == "win32" and not name.startswith(("api-ms-", "ext-ms-")):
                        check((Path(os.environ["SystemRoot"]) / "System32" / name).is_file(),
                              "缺少系统依赖 " + name)
                    continue
                symbols = modules[name].DIRECTORY_ENTRY_EXPORT.symbols
                names = {symbol.name for symbol in symbols}
                ids = {symbol.ordinal for symbol in symbols}
                for symbol in dependency.imports:
                    check(symbol.name in names if symbol.name else symbol.ordinal in ids, "本地依赖缺少导出 " + name)
                    count += 1
        check(count > 0, "未找到可验证的本地导入")
        main = modules["qianlimu.exe"]
        entries = main.FileInfo[0][0].StringTable[0].entries
        expected = {b"CompanyName": "QianLiMu", b"OriginalFilename": "QianLiMu.exe", b"ProductName": "千里目远程桌面",
                    b"FileDescription": "QianLiMu Portable", b"ProductVersion": version, b"FileVersion": version}
        check(all(entries[k].decode("utf-8") == v for k,v in expected.items()), "版本资源与千里目信息不符")
        check(b"CrossDesk" in entries[b"LegalCopyright"], "未保留上游版权信息")

        def resource(kind):
            return [main.get_data(child.data.struct.OffsetToData, child.data.struct.Size)
                    for top in main.DIRECTORY_ENTRY_RESOURCE.entries if top.id == kind
                    for parent in top.directory.entries for child in parent.directory.entries]

        file = (ROOT / "apps/desktop/resources/windows/crossdesk.ico").read_bytes()
        sizes = [struct.unpack_from("<II", file, 14 + 16*i) for i in range(int.from_bytes(file[4:6],"little"))]
        icons = [file[offset:offset + size] for size,offset in sizes]
        check(len(icons) == 8 and sorted(icons) == sorted(resource(3)), "主程序图标有变化")
        check(b'level="asInvoker"' in resource(24)[0], "主程序未使用普通用户权限清单")
        print(f"Windows 已核对 {len(DESKTOP_FILES)} 个文件、{len(modules)} 个根目录 x64 程序和库、"
              f"{count} 个本地导入、{len(icons)} 个图标资源及权限清单")
    finally:
        for binary in modules.values():
            binary.close()


def android(folder, version, hashes):
    name = f"QianLiMu-{version}-android-arm64-debug.apk"
    check(name in hashes and digest(APK) == hashes[name], "Android 调试包与本地构建不一致")
    with ZipFile(folder / name) as app:
        check(app.testzip() is None and len(app.namelist()) == len(set(app.namelist())), "Android 压缩包异常")
        files = [entry for entry in app.namelist() if entry.startswith("lib/") and entry.endswith(".so")]
        check(files == ["lib/arm64-v8a/libcrossdesk_android.so"], "Android 本地库清单有变化")
        build = ROOT / "apps/android/app/build/intermediates/stripped_native_libs/debug/stripDebugDebugSymbols/out"
        data = app.read(files[0])
        check(sha256(data).hexdigest() == digest(build / files[0]), "Android 本地库与当前构建不一致")
        check(data[:6] == b"\x7fELF\x02\x01" and struct.unpack_from("<H", data,18)[0] == 183,
              "Android 本地库应为 64 位 ARM ELF")
        start = struct.unpack_from("<Q", data, 32)[0]
        length, number = struct.unpack_from("<HH", data,54)
        segments = [start + length*i for i in range(number) if struct.unpack_from("<I",data,start+length*i)[0] == 1]
        check(segments and all(struct.unpack_from("<Q",data,pos+48)[0] >= 16384 for pos in segments),
              "Android 本地库段对齐异常")
        info = app.getinfo(files[0])
        with (folder/name).open("rb") as stream:
            stream.seek(info.header_offset + 26)
            title, extra = struct.unpack("<HH",stream.read(4))
        check(info.compress_type == 0 and (info.header_offset+30+title+extra)%16384 == 0, "Android APK 对齐异常")
        # Android 的打包工具会为无密度资源补充限定符，校验时同时核对实际字节与唯一性。
        for leaf, source in {
            "mobile_brand.png": ROOT / "apps/android/app/src/main/res/drawable-nodpi/mobile_brand.png",
            "panorama.webp": ROOT / "apps/desktop/resources/brand/panorama.webp",
        }.items():
            pattern = rf"res/drawable-nodpi(?:-v[0-9]+)?/{re.escape(leaf)}"
            resources = [entry for entry in app.namelist() if re.fullmatch(pattern, entry)]
            check(len(resources) == 1 and app.read(resources[0]) == source.read_bytes(),
                  f"Android 品牌图片缺失或内容不一致 {leaf}")
        for drawable in ("drawable/qianlimu_mark", "drawable/qianlimu_sky",
                         "mipmap-anydpi-v26/ic_launcher", "mipmap-anydpi-v33/ic_launcher"):
            entry = "res/" + drawable + ".xml"
            check(entry in app.namelist() and app.getinfo(entry).file_size > 0, f"缺少启动图标资源 {entry}")
        notices = sum(entry.startswith("assets/about/licenses/") for entry in app.namelist())
        check(notices > 10 and app.read("assets/PRIVACY.md") == (ROOT / "PRIVACY.md").read_bytes(),
              "Android 第三方许可或隐私说明不完整")
        print(f"Android 已核对 ARM64 库、16 KB 对齐、启动图标与插图、{notices} 项第三方许可资源和隐私说明")


def account(folder, version, hashes):
    name = f"QianLiMu-{version}-account-local.zip"
    check(name in hashes, "缺少本机账号包")
    sources = {
        "qianlimu-account.jar": PROJECT / "target/qianlimu-account.jar",
        "LICENSE": ROOT / "LICENSE",
        "PRIVACY.md": ROOT / "PRIVACY.md",
        "使用说明.md": PROJECT / "preview/使用说明.md",
        "start-preview.cmd": PROJECT / "deploy/start-preview.cmd",
    }
    with ZipFile(folder / name) as package:
        check(sorted(package.namelist()) == sorted(sources), "本机账号包清单有变化")
        for entry, src in sources.items():
            path = folder / "account" / entry
            check("account/"+entry in hashes, "缺少本机账号包展开校验项")
            if entry.endswith(".cmd"):
                expected = src.read_text(encoding="ascii").replace("\n", "\r\n").encode("ascii")
                check(package.read(entry) == path.read_bytes() == expected, "预览启动脚本不符")
            else:
                package_entry(package, entry, path, src)
    with ZipFile(folder / "account/qianlimu-account.jar") as jar:
        check(jar.testzip() is None and len(jar.namelist()) == len(set(jar.namelist())), "服务 JAR 不完整")
        static = PROJECT / "src/main/resources"
        for src in static.rglob("*"):
            if src.is_file():
                check(jar.read("BOOT-INF/classes/" + src.relative_to(static).as_posix()) == src.read_bytes(),
                      "服务包页面、配置或 SQL 与源码不匹配")
        for image in ("qianlimu.svg", "panorama.webp"):
            logo = ROOT / "apps/desktop/resources/brand" / image
            check(jar.read("BOOT-INF/classes/static/" + image) == logo.read_bytes() == (folder / "images" / image).read_bytes(),
                  f"账号中心与预览页的品牌资源不一致 {image}")
        check(not any(entry.endswith((".env",".p12",".key",".mail",".pfx",".jks",".qlmbak"))
                      for entry in jar.namelist()), "服务包含私密文件")
    print("已核对本机服务、启动脚本、页面、迁移和授权说明")


def combined(folder, hashes, manifest_proof):
    """对照已核验的目录，检查整包及其旁边的独立摘要，不接触任何个人目录。"""
    archive = folder.parent / (folder.name + ".zip")
    receipt = folder.parent / (archive.name + ".sha256")
    for path in (archive, receipt):
        check(path.is_file() and not path.is_symlink() and path.resolve() == path, "整包或摘要路径异常")
    check(receipt.read_bytes() == f"{digest(archive)}  {archive.name}\n".encode("ascii"), "验收包整体摘要不符")
    check(digest(folder / "SHA256SUMS.txt") == manifest_proof, "核对期间校验清单发生变化")
    expected = {**hashes, "SHA256SUMS.txt":manifest_proof}
    with ZipFile(archive) as zipped:
        names = [folder.name + "/" + name for name in expected]
        check(zipped.namelist() == names, "验收包必须只包含预览文件和公开清单")
        for name, proof in expected.items():
            member = zipped.getinfo(folder.name + "/" + name)
            check(member.external_attr >> 16 == 0o100644 and member.file_size == (folder / name).stat().st_size,
                  "验收包文件属性或大小异常 " + name)
            actual = sha256()
            with zipped.open(member) as stream:
                for chunk in iter(lambda: stream.read(1024 * 1024), b""):
                    actual.update(chunk)
            check(actual.hexdigest() == proof, "验收包条目摘要不符 " + name)
    print(f"独立验收包 {len(expected)} 项与目录一致，整包 SHA-256 校验通过")


def main():
    parser = argparse.ArgumentParser(description="核对本次构建的账号预览")
    parser.add_argument("folder", type=Path)
    folder = parser.parse_args().folder.absolute()
    version = output_version(folder)
    hashes, manifest_proof = checked_manifest(folder, version)
    windows(folder, version, hashes)
    android(folder, version, hashes)
    account(folder, version, hashes)
    combined(folder, hashes, manifest_proof)
    print("已核对公开文件摘要", len(hashes))


if __name__ == "__main__":
    main()
