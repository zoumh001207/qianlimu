"""从当前工作树的已验证产物组装账号预览。所有输入均为白名单，绝不遍历个人配置目录。"""
from hashlib import sha256
from pathlib import Path
from tempfile import NamedTemporaryFile
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED
import os
import re
import shutil
import subprocess
import sys
import tempfile

from account_preview_receipt import evidence_name, report_html


ROOT = Path(__file__).resolve().parents[1]
PROJECT = ROOT / "apps/account"
SOURCE = PROJECT / "preview"
PREVIEW_ASSETS = ("index.html", "preview.css", "preview.js", "verification.css", "setup.html", "setup.css", "setup.js")
QA = ROOT / "build/qianlimu-checks"
APK = ROOT / "apps/android/app/build/outputs/apk/debug/app-debug.apk"
# 预览版只接收已经逐项核对的发行文件。新增便携依赖时应同步更新此清单。
DESKTOP_FILES = frozenset({
    "QianLiMu.exe", "qianlimu_service.exe", "qianlimu_session_helper.exe", "qianlimu_privacy_cursor_helper.exe",
    "qianlimu_privacy_window.dll", "slint_cpp.dll", "wgc_plugin.dll", "LICENSE", "PRIVACY.md",
    "VBCABLE_Driver_Pack46.zip", "usbmmidd_v2/deviceinstaller.exe", "usbmmidd_v2/deviceinstaller64.exe",
    "usbmmidd_v2/idd_instructions.txt", "usbmmidd_v2/License.txt", "usbmmidd_v2/usbmmidd.bat",
    "usbmmidd_v2/usbmmidd.cat", "usbmmidd_v2/usbmmIdd.inf", "usbmmidd_v2/Win32/usbmmIdd.dll",
    "usbmmidd_v2/x64/usbmmIdd.dll",
})


def digest(path):
    hasher = sha256()
    with path.open("rb") as data:
        for chunk in iter(lambda: data.read(1024 * 1024), b""):
            hasher.update(chunk)
    return hasher.hexdigest()


def check(condition, reason):
    if not condition:
        raise RuntimeError(reason)


def check_webp(data, name):
    # 文本换行转换可能只删掉压缩数据中的几个字节，签名仍在，但 RIFF 声明的长度会不符。
    check(len(data) >= 20 and data[:4] == b"RIFF" and data[8:12] == b"WEBP"
          and int.from_bytes(data[4:8], "little") == len(data) - 8,
          f"WebP 配图损坏或长度不符 {name}")


def ensure_folder(folder):
    allowed = ROOT / "build"
    check(folder.is_relative_to(allowed) and folder.resolve().is_relative_to(allowed),
          "预览输出只能放在本项目的 build 目录中")
    base = ROOT
    for part in folder.relative_to(ROOT).parts:
        check(part not in (".", ".."), "输出路径不能穿越父目录")
        base = base / part
        check(not base.is_symlink() and not getattr(base, "is_junction", lambda: False)(),
              "输出目录及其上级不能是链接")
        base.mkdir(exist_ok=True)


def replace_data(path, data):
    ensure_folder(path.parent)
    check(not path.is_symlink(), f"文件不能是链接 {path.name}")
    with NamedTemporaryFile("wb", dir=path.parent, delete=False) as dest:
        dest.write(data)
        tmp = Path(dest.name)
    try:
        os.replace(tmp, path)
    finally:
        tmp.unlink(missing_ok=True)


def check_source(src):
    check(src.is_file() and src.is_relative_to(ROOT) and src.resolve() == src,
          f"输入文件不存在、是链接或位于项目之外 {src.name}")


def copy_one(src, dst):
    ensure_folder(dst.parent)
    check_source(src)
    if dst.exists() and not dst.is_symlink() and digest(src) == digest(dst):
        return
    replace_data(dst, src.read_bytes())
    check(digest(src) == digest(dst), f"复制结果不一致 {dst.name}")


def account_sources():
    return {
        "qianlimu-account.jar": PROJECT / "target/qianlimu-account.jar",
        "start-preview.cmd": PROJECT / "deploy/start-preview.cmd",
        "使用说明.md": SOURCE / "使用说明.md",
        "LICENSE": ROOT / "LICENSE",
        "PRIVACY.md": ROOT / "PRIVACY.md",
    }


def package_account(out, version):
    account = out / "account"
    ensure_folder(account)
    sources = account_sources()
    for name, source in sources.items():
        check_source(source)
        if name.endswith(".cmd"):
            replace_data(account / name, source.read_text(encoding="ascii").replace("\n", "\r\n").encode("ascii"))
        else:
            copy_one(source, account / name)
    with ZipFile(account / "qianlimu-account.jar") as jar:
        check(jar.testzip() is None and len(jar.namelist()) == len(set(jar.namelist())), "JAR 校验失败")
        classes = "BOOT-INF/classes/"
        resources = PROJECT / "src/main/resources"
        known = {file.relative_to(resources).as_posix(): file for file in resources.rglob("*") if file.is_file()}
        for name in ("qianlimu.svg", "panorama.webp"):
            known["static/" + name] = ROOT / "apps/desktop/resources/brand" / name
        for name, source in known.items():
            check_source(source)
            data = jar.read(classes + name)
            check(data == source.read_bytes(), f"账号服务资源与源码不匹配 {name}")
            if name.endswith(".webp"):
                check_webp(data, name)
        archived = {entry[len(classes):] for entry in jar.namelist()
                    if entry.startswith(classes) and not entry.endswith(("/", ".class"))}
        check(archived == set(known), "账号服务含未识别资源，请核对构建目录")
        check(classes + "cn/qianlimu/account/LocalPreview.class" in jar.namelist(), "账号服务缺少本机演示入口")
        check(not any(n.endswith((".env", ".p12", ".key", ".jks", ".mail")) for n in jar.namelist()), "JAR 存在私有资源")
    bundle = out / f"QianLiMu-{version}-account-local.zip"
    with tempfile.TemporaryDirectory(dir=out, prefix="account-package-") as work:
        temp = Path(work) / "bundle.zip"
        with ZipFile(temp, "w", compression=ZIP_DEFLATED, compresslevel=4) as archive:
            for name in sources:
                # 固定 ZIP 内的时间与普通文件权限，重复打包相同的应用得到相同校验值。
                info = ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
                info.create_system = 3
                info.external_attr = 0o100644 << 16
                archive.writestr(info, (account / name).read_bytes(), compress_type=ZIP_DEFLATED, compresslevel=4)
        with ZipFile(temp) as check_zip:
            check(check_zip.testzip() is None and set(check_zip.namelist()) == set(sources), "本机预览压缩包校验失败")
        os.replace(temp, bundle)
    return [bundle] + [account / name for name in sources]


def unpack_desktop(archive):
    # 用户可能已经使用解压后的便携软件。只写入本次压缩包中的文件，保留客户端生成的数据。
    target = archive.with_suffix("")
    release = ROOT / "build/windows/x64/release"
    ensure_folder(target)
    result = []
    check(not archive.is_symlink(), "便携包不能是符号链接")
    with ZipFile(archive) as bundle:
        files = [i for i in bundle.infolist() if not i.is_dir()]
        names = {i.filename for i in files}
        check(len(files) == len(names) and names == DESKTOP_FILES, "便携包文件清单不符")
        check(sum(i.file_size for i in bundle.infolist()) < 256 * 1024 * 1024 and bundle.testzip() is None,
              "便携包大小或校验不符")
        for item in files:
            name = item.filename
            check(not re.search(r"(^/|:|\\|(^|/)\.\.(/|$)|\.key$|\.ini$|\.log$|\.pdb$|password|identity|personal|private)",
                                name, re.I), f"拒绝未知路径 {name}")
            path = target / name
            ensure_folder(path.parent)
            src = (ROOT if name in ("LICENSE", "PRIVACY.md") else release) / name
            check(not src.is_symlink() and src.resolve().is_relative_to(ROOT), "发行源文件超出项目范围")
            data = bundle.read(item)
            proof = sha256(data).hexdigest()
            check(src.is_file() and proof == digest(src), f"便携包与当前构建不匹配 {name}")
            check(path.resolve().is_relative_to(target.resolve()) and not path.is_symlink(), "解压路径超出范围")
            if not path.exists() or digest(path) != proof:
                replace_data(path, data)
            result.append(path)
    return result


def image_sources():
    return {
        "qianlimu.svg": ROOT / "apps/desktop/resources/brand/qianlimu.svg",
        "panorama.webp": ROOT / "apps/desktop/resources/brand/panorama.webp",
        **{name + ".png": PROJECT / "target/browser" / (name + ".png") for name in (
            "login", "login-390", "login-simulated", "login-wechat-only", "login-wechat-return", "login-disabled",
            "devices", "device-filter-phone", "device-signout-phone", "pair", "pair-390", "pair-again", "pair-again-phone", "pending", "pending-compact", "receipt-compact", "security", "reauth-both",
            "security-phone", "activity", "activity-login-phone", "change-email", "change-email-phone")},
        **{"portal-" + name + ".png": QA / "snapshots" / ("portal-" + name + ".png") for name in (
            "empty", "home", "intro", "named", "checked", "qq", "disabled", "wait", "confirming", "ready")},
        **{"android-" + name + ".png": QA / "avd-tests" / ("gallery-account-" + name + ".png") for name in (
            "home", "intro", "checked", "pending", "signed", "revoked")},
    }


def images(out):
    files = []
    for name, source in image_sources().items():
        dst = out / "images" / name
        copy_one(source, dst)
        if name.endswith(".png"):
            with dst.open("rb") as stream:
                check(stream.read(8) == b"\x89PNG\r\n\x1a\n", f"预览图片无效 {name}")
        elif name.endswith(".webp"):
            check_webp(dst.read_bytes(), name)
        files.append(dst)
    return files


def render_index(template, version, packages):
    # 摘要和长度直接从本次打包输入生成，离线核验无需读取用户目录或发送网络请求。
    prefix = f"QianLiMu-{version}-"
    result = template.replace("@@VERSION@@", version)
    for path in packages:
        check_source(path)
        # Windows 便携版还提供首屏快捷下载，两个入口必须对应同一份真实文件。
        links = 2 if path.name == prefix + "windows-x64-portable.zip" else 1
        check(path.name.startswith(prefix) and result.count(f'href="{path.name}" download') == links,
              "预览页的下载链接与本次安装包不符")
        suffix = path.name[len(prefix):]
        for kind, value in (("bytes", str(path.stat().st_size)), ("sha256", digest(path))):
            token = f"@@{kind}:{suffix}@@"
            check(result.count(token) == 1, "预览页缺少唯一的包摘要或长度标记")
            result = result.replace(token, value)
    check("@@" not in result, "预览页有未填充的内容")
    return result


def receipt_assets():
    return sorted(set(PREVIEW_ASSETS) | {"images/" + name for name in image_sources()})


def receipt_name(out, proofs):
    # 三个包的摘要覆盖程序和随包文档，另行绑定截图、静态网页及验收页模板。
    # 模板不含验收正文，先生成通用记录、再补充验收结果时路径保持不变。
    value = sha256(evidence_name(proofs).encode("ascii"))
    for name in receipt_assets() + ["verification.html"]:
        path = SOURCE / name if name == "verification.html" else out / name
        check_source(path)
        value.update(f"{digest(path)}  {name}\n".encode("utf-8"))
    return value.hexdigest() + ".md"


def package_receipt(out, version, packages):
    proofs = {path.name: digest(path) for path in packages}
    source = QA / "verified" / receipt_name(out, proofs)
    detailed = source.is_file()
    print(f"本次验收记录对应的文件 {source.relative_to(ROOT)}")
    if not detailed:
        source = SOURCE / "verification.md"
    check_source(source)
    check(source.stat().st_size <= 131072, "验收记录过大")
    markdown = source.read_text(encoding="utf-8")
    template = SOURCE / "verification.html"
    check_source(template)
    html = report_html(markdown, proofs, template.read_text(encoding="utf-8"), version, detailed)
    replace_data(out / "verification.md", markdown.encode("utf-8"))
    replace_data(out / "verification.html", html.encode("utf-8"))
    return [out / "verification.md", out / "verification.html"]


def public_files(version):
    stem = f"QianLiMu-{version}"
    desktop = stem + "-windows-x64-portable"
    return {
        desktop + ".zip", stem + "-android-arm64-debug.apk", stem + "-account-local.zip",
        *PREVIEW_ASSETS, "verification.md", "verification.html",
        *("account/" + name for name in account_sources()),
        *("images/" + name for name in image_sources()),
        *(desktop + "/" + name for name in DESKTOP_FILES),
    }


def stage_preview(staging, portable, version):
    # 先在独立目录验证和展开，不让损坏的 APK、JAR、图片或报告覆盖上一次可用的预览。
    local_portable = staging / portable.name
    copy_one(portable, local_portable)
    android = staging / f"QianLiMu-{version}-android-arm64-debug.apk"
    copy_one(APK, android)
    with ZipFile(android) as apk:
        check(len(apk.namelist()) == len(set(apk.namelist())) and apk.testzip() is None
              and apk.read("assets/PRIVACY.md") == (ROOT / "PRIVACY.md").read_bytes(),
              "Android 安装包或离线隐私说明校验失败")
    service = package_account(staging, version)
    deliverables = [local_portable, android] + service
    deliverables.extend(unpack_desktop(local_portable))
    deliverables.extend(images(staging))
    packages = [local_portable, android, service[0]]
    for name in PREVIEW_ASSETS:
        check_source(SOURCE / name)
        template = (SOURCE / name).read_text(encoding="utf-8")
        content = render_index(template, version, packages) if name == "index.html" else template.replace("@@VERSION@@", version)
        replace_data(staging / name, content.encode("utf-8"))
        deliverables.append(staging / name)
    deliverables.extend(package_receipt(staging, version, packages))
    names = [path.relative_to(staging).as_posix() for path in deliverables]
    check(len(names) == len(set(names)) and set(names) == public_files(version), "预览交付文件清单不符")
    lines = []
    for name in sorted(names):
        path = staging / name
        check_source(path)
        lines.append(f"{digest(path)}  {name}\n")
    replace_data(staging / "SHA256SUMS.txt", "".join(lines).encode("utf-8"))
    return sorted(names) + ["SHA256SUMS.txt"]


def output_version(folder):
    match = re.fullmatch(r"QianLiMu-([0-9]+(?:\.[0-9]+){1,3}(?:-[0-9]+)*)-account-preview", folder.name)
    check(match and folder.is_relative_to(ROOT / "build/outputs") and folder.resolve() == folder
          and folder.is_dir(), "请指定本项目构建输出中的账号预览目录，不能使用链接")
    return match.group(1)


def checked_manifest(folder, version):
    # 清单只能提供摘要，不能决定读取哪些路径。先核对所有名字、顺序和长度，再读固定清单里的文件。
    public = sorted(public_files(version))
    for name in public:
        check(not re.search(r"(^/|:|\\|(^|/)\.\.?(/|$)|//)", name)
              and "server-private" not in name.lower().split("/"), "整包清单不能包含私有路径或越界文件")
    summary = folder / "SHA256SUMS.txt"
    check_source(summary)
    expected_size = sum(67 + len(name.encode("utf-8")) for name in public)
    check(summary.stat().st_size == expected_size, "校验清单长度与预定交付清单不符")
    content = summary.read_bytes()
    lines = content.split(b"\n")
    check(len(lines) == len(public) + 1 and not lines[-1], "校验清单行数或换行不符")
    entries = {}
    for name, line in zip(public, lines):
        check(re.fullmatch(rb"[a-f0-9]{64}", line[:64]) and line[64:] == b"  " + name.encode("utf-8"),
              "校验清单包含未知条目、重复项或异常摘要")
        entries[name] = line[:64].decode("ascii")
    for name, proof in entries.items():
        source = folder / name
        check_source(source)
        check(digest(source) == proof, "文件与校验清单不符 " + name)
    return entries, sha256(content).hexdigest()


def package_bundle(staging, version):
    """从刚刚核对过的公开文件生成整包，绝不扫描原有的本机预览目录。"""
    prefix = f"QianLiMu-{version}-account-preview"
    check(staging.name == prefix and re.fullmatch(r"[0-9]+(?:\.[0-9]+){1,3}(?:-[0-9]+)*", version),
          "账号验收包名称无效")
    ensure_folder(staging)
    expected, summary_proof = checked_manifest(staging, version)
    expected["SHA256SUMS.txt"] = summary_proof
    bundle = staging.parent / (prefix + ".zip")
    receipt = bundle.with_suffix(".zip.sha256")
    # 固定文件顺序、时间戳和普通文件属性。流式拷贝，避免一次把所有安装包读入内存。
    with ZipFile(bundle, "x", compression=ZIP_DEFLATED, compresslevel=4) as archive:
        for name in expected:
            entry = ZipInfo(prefix + "/" + name)
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            if Path(name).suffix.lower() not in (".zip", ".apk", ".jar", ".png"):
                entry.compress_type = ZIP_DEFLATED
            with (staging / name).open("rb") as src, archive.open(entry, "w") as dest:
                shutil.copyfileobj(src, dest, length=1024 * 1024)
    with ZipFile(bundle) as archive:
        check(archive.namelist() == [prefix + "/" + name for name in expected], "整包出现未授权的文件")
        for name, proof in expected.items():
            hasher = sha256()
            with archive.open(prefix + "/" + name) as item:
                for chunk in iter(lambda: item.read(1024 * 1024), b""):
                    hasher.update(chunk)
            check(hasher.hexdigest() == proof, f"整包文件摘要异常 {name}")
    replace_data(receipt, f"{digest(bundle)}  {bundle.name}\n".encode("ascii"))
    return [bundle.name, receipt.name]


def publish(staging, directory, names, portable):
    updates = []
    for name in names:
        check(not re.search(r"(^/|:|\\|(^|/)\.\.?(/|$)|//)", name)
              and "server-private" not in name.lower().split("/"), "拒绝发布目录外或私有文件")
        old, new = directory / name, staging / name
        ensure_folder(old.parent)
        check(not old.is_symlink() and (not old.exists() or old.is_file()), "拒绝覆盖链接或目录 " + name)
        check_source(new)
        if old.is_file() and digest(old) == digest(new):
            continue
        check(old != portable, "打包期间便携包发生变化，请重新核验")
        backup = None
        if old.is_file():
            backup = staging / "previous" / name
            ensure_folder(backup.parent)
            shutil.copy2(old, backup)
            check(digest(old) == digest(backup), "原文件已变更，请稍后再试")
        updates.append((new, old, backup))
    # 只替换名单中确实变化的文件。校验清单最后发布，便携版用户的其他文件始终保留。
    published = []
    try:
        for new, old, backup in updates:
            os.replace(new, old)
            published.append((old, backup))
    except OSError:
        for old, backup in reversed(published):
            if backup is None:
                old.unlink(missing_ok=True)
            else:
                os.replace(backup, old)
        raise


def main():
    version = subprocess.check_output([sys.executable, "-B", "scripts/version.py", "show", "desktop",
                                       "--field", "version"], cwd=ROOT, text=True).strip()
    check(re.fullmatch(r"[0-9]+(?:\.[0-9]+){1,3}(?:-[0-9]+)*", version), "版本号格式无效")
    out = ROOT / f"build/outputs/QianLiMu-{version}-account-preview"
    ensure_folder(out)
    portable = out / f"QianLiMu-{version}-windows-x64-portable.zip"
    check(portable.is_file(), "请先使用 -OutputName 参数生成账号预览目录内的便携包")
    with tempfile.TemporaryDirectory(dir=out, prefix=".assemble-") as work:
        base = Path(work)
        staging = base / out.name
        names = stage_preview(staging, portable, version)
        bundles = package_bundle(staging, version)
        # 解压目录、总包和摘要一起发布。任何一步遇到文件占用时，恢复上一套成品。
        outputs = [out.name + "/" + name for name in names] + bundles
        publish(base, out.parent, outputs, portable)
    print(f"已核对 {len(names)-1} 个文件，预览入口 {out / 'index.html'}")
    print(f"已生成独立验收包 {out.parent / bundles[0]}")


if __name__ == "__main__":
    main()
