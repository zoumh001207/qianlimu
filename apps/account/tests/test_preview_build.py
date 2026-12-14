"""只在工作树的临时子目录中模拟打包，不使用发布包中的用户目录或服务器配置。"""
from pathlib import Path
import os
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "scripts"))
import package_account_preview as build
from account_preview_receipt import evidence_name, report_html


def packages():
    return {"QianLiMu-1.7.10-windows-x64-portable.zip": "1" * 64,
            "QianLiMu-1.7.10-android-arm64-debug.apk": "2" * 64,
            "QianLiMu-1.7.10-account-local.zip": "3" * 64}


class ReceiptTest(unittest.TestCase):
    def test_evidence_follows_each_file_not_input_order(self):
        current = packages()
        self.assertEqual(evidence_name(current), evidence_name(dict(reversed(list(current.items())))))
        for name in current:
            self.assertNotEqual(evidence_name(current), evidence_name({**current, name:"a" * 64}))
        with self.assertRaises(ValueError):
            evidence_name({"QianLiMu-a.zip":"a" * 64})
        with self.assertRaises(ValueError):
            evidence_name({**current, "../private.zip":"b" * 64})

    def render(self, text):
        return report_html("# 测试\n" + text, packages(), "<h1>@@TITLE@@</h1>@@REPORT@@", "1.7.10")

    def test_section_links_use_unique_safe_numbers_and_escape_text(self):
        template = "<aside>@@CONTENTS@@</aside><article>@@REPORT@@</article>"
        title = "账号 <a> & 重复标题"
        content = report_html("# 报告\n## " + title + "\n## " + title, packages(), template, "1.7.10")
        self.assertNotIn("<a>", content)
        for index in (1, 2):
            self.assertEqual(content.count(f'href="#part-{index}"'), 1)
            self.assertEqual(content.count(f'id="part-{index}"'), 1)
        self.assertEqual(content.count("账号 &lt;a&gt; &amp; 重复标题"), 4)

    def test_text_is_escaped_and_only_approved_links_render(self):
        html = self.render("<script>unsafe()</script>\n\n- [说明](index.html) `<img>` @@HASHES@@")
        self.assertNotIn("<script>", html)
        self.assertNotIn("<img>", html)
        self.assertIn('href="index.html"', html)
        self.assertIn("@@HASHES@@", html)
        for address in ("https://example.invalid/", "//example.invalid", "javascript:void", "../../private.md",
                        "server-private/preview.cmd", "account/%2E%2e/.env", "file:///etc/hosts"):
            with self.subTest(address=address), self.assertRaises(ValueError):
                self.render("[不应打开](" + address + ")")

    def test_reports_require_well_formed_tables(self):
        self.assertIn('scope="row"', self.render("| 项目 | 结果 |\n| --- | --- |\n| A | B |"))
        for bad in ("| 表格 |", "| A | B |\n| --- | --- |\n| A | B | C |", "# 重复标题"):
            with self.assertRaises(ValueError):
                self.render(bad)


class DeliveryTest(unittest.TestCase):
    def setUp(self):
        build.ensure_folder(build.QA)
        temp = tempfile.TemporaryDirectory(dir=build.QA, prefix="release-check-")
        self.addCleanup(temp.cleanup)
        self.base = Path(temp.name)
        self.stage = self.base / "stage"
        self.out = self.base / "output"
        self.stage.mkdir()
        self.out.mkdir()
        self.portable = self.out / "portable.zip"

    def publish(self, names):
        build.publish(self.stage, self.out, names, self.portable)

    def test_webp_rejects_a_damaged_payload_even_if_the_header_survives(self):
        for art in (build.image_sources()["panorama.webp"],
                    build.PROJECT / "src/main/resources/static/landscape.webp"):
            with self.subTest(image=art.name):
                data = art.read_bytes()
                build.check_webp(data, art.name)
                # 模拟换行转换、截断和错误格式，避免把损坏的插图打进可分发包。
                for broken in (data[:32] + data[33:], data[:-1], b"RIFF", data[:8] + b"WAVE" + data[12:]):
                    with self.assertRaisesRegex(RuntimeError, "WebP"):
                        build.check_webp(broken, art.name)

    def test_private_paths_and_unlisted_zip_members_are_rejected(self):
        for name in ("../output/private", "server-private/private", "account/../secret", r"server-private\secret",
                     "/private", "C:/private", "./public"):
            with self.subTest(name=name), self.assertRaises(RuntimeError):
                self.publish([name])
        with ZipFile(self.portable, "w") as archive:
            archive.writestr("../private.ini", b"unlisted")
        with self.assertRaisesRegex(RuntimeError, "便携包文件清单不符"):
            build.unpack_desktop(self.portable)
        self.assertFalse((self.base / "private.ini").exists())

    def test_personal_state_and_current_archive_are_untouched(self):
        private = self.out / "settings.ini"
        private.write_text("user-owned")
        a = self.out / "preview.css"
        a.write_bytes(b"original")
        (self.stage / "preview.css").write_bytes(b"new")
        self.portable.write_bytes(b"current")
        (self.stage / "portable.zip").write_bytes(b"stale")
        with self.assertRaisesRegex(RuntimeError, "便携包发生变化"):
            self.publish(["preview.css", "portable.zip"])
        self.assertEqual(a.read_bytes(), b"original")
        self.assertEqual(self.portable.read_bytes(), b"current")
        self.publish(["preview.css"])
        self.assertEqual(a.read_bytes(), b"new")
        self.assertEqual(private.read_text(), "user-owned")

    def bundle_inputs(self, parent):
        prefix = "QianLiMu-1.7.10-account-preview"
        folder = parent / prefix
        folder.mkdir(parents=True)
        names = ["account/使用说明.md", "images/example.png", "index.html", "package.zip"]
        for name in names:
            source = folder / name
            source.parent.mkdir(exist_ok=True)
            source.write_bytes(("千里目 " + name).encode("utf-8"))
        (folder / "SHA256SUMS.txt").write_bytes(
            "".join(f"{build.digest(folder / name)}  {name}\n" for name in names).encode("utf-8"))
        return folder, names

    def test_bundle_is_repeatable_and_never_scans_private_or_extra_files(self):
        folder, names = self.bundle_inputs(self.stage)
        private = folder / "server-private"
        private.mkdir()
        (private / "配置.ini").write_bytes(b"local-only")
        (folder / "personal.ini").write_bytes(b"unlisted")
        second, _ = self.bundle_inputs(self.out)
        with patch.object(build, "public_files", return_value=set(names)):
            bundles = build.package_bundle(folder, "1.7.10")
            self.assertEqual(build.package_bundle(second, "1.7.10"), bundles)
        self.assertEqual(len(bundles), 2)
        for name in bundles:
            self.assertEqual((self.stage / name).read_bytes(), (self.out / name).read_bytes())
        with ZipFile(self.stage / bundles[0]) as archive:
            expected = [folder.name + "/" + name for name in names + ["SHA256SUMS.txt"]]
            self.assertEqual(archive.namelist(), expected)
            self.assertIsNone(archive.testzip())
            for item in archive.infolist():
                self.assertEqual(item.date_time, (1980, 1, 1, 0, 0, 0))
                self.assertEqual(item.external_attr >> 16, 0o100644)
        checksum = build.digest(self.stage / bundles[0]) + "  " + bundles[0] + "\n"
        self.assertEqual((self.stage / bundles[1]).read_text(), checksum)

    def test_manifest_rejects_unknown_names_before_opening_any_payload(self):
        folder,names = self.bundle_inputs(self.stage)
        manifest = folder / "SHA256SUMS.txt"
        valid = manifest.read_bytes()
        lines = valid.splitlines(keepends=True)
        differently_named = valid.replace(b"package.zip", b"private.ini")
        protected = valid.replace(b"package.zip", b"../data.txt")
        self.assertEqual(len(valid),len(differently_named))
        self.assertEqual(len(valid),len(protected))
        with patch.object(build, "public_files", return_value=set(names)):
            entries, summary_hash = build.checked_manifest(folder, "1.7.10")
            self.assertEqual(list(entries),names)
            self.assertEqual(summary_hash,build.digest(manifest))
            for invalid in (valid[:-1], valid + lines[0], valid.replace(b"\n",b"\r\n"), differently_named, protected,
                            b"".join(reversed(lines)), b"X" + valid[1:], valid.replace(b"  ", b"\t ",1)):
                manifest.write_bytes(invalid)
                with patch.object(build,"digest",side_effect=AssertionError("非法清单不应读取内容文件")), \
                        self.assertRaisesRegex(RuntimeError, "清单"):
                    build.checked_manifest(folder, "1.7.10")

    def test_manifest_does_not_follow_replaced_intermediate_directory_or_summary(self):
        folder,names = self.bundle_inputs(self.stage)
        resolve = Path.resolve
        for target in ("images/example.png", "SHA256SUMS.txt"):
            def replaced(path, *args, **kwargs):
                if path == folder / target:
                    return self.out / "unlisted"
                return resolve(path,*args,**kwargs)
            with patch.object(build,"public_files",return_value=set(names)), patch.object(Path,"resolve",replaced), \
                    self.assertRaisesRegex(RuntimeError, "链接"):
                build.checked_manifest(folder, "1.7.10")

    def test_bundle_rejects_content_changes_and_nested_private_paths(self):
        folder, names = self.bundle_inputs(self.stage)
        (folder / "index.html").write_bytes(b"recent edits")
        with patch.object(build, "public_files", return_value=set(names)), self.assertRaisesRegex(RuntimeError, "清单"):
            build.package_bundle(folder, "1.7.10")
        self.assertFalse((self.stage / (folder.name + ".zip")).exists())
        for path in ["private/Server-Private/secret", "../env", "data\\test", "data/./test"]:
            with self.subTest(path=path), patch.object(build, "public_files", return_value={path}), \
                    self.assertRaisesRegex(RuntimeError, "私有路径或越界文件"):
                build.package_bundle(folder, "1.7.10")
            with self.assertRaises(RuntimeError):
                self.publish([folder.name + "/" + path])

    def test_bundle_checksum_write_failure_rolls_back_directory_and_archive(self):
        folder, names = self.bundle_inputs(self.stage)
        with patch.object(build, "public_files", return_value=set(names)):
            bundles = build.package_bundle(folder, "1.7.10")
        outputs = [folder.name + "/" + name for name in names + ["SHA256SUMS.txt"]] + bundles
        current = self.out / folder.name
        current.mkdir()
        (current / "index.html").write_bytes(b"previous-home")
        (current / "local.ini").write_bytes(b"local-only")
        (self.out / bundles[0]).write_bytes(b"previous-archive")
        real_replace = os.replace

        def fail_on_receipt(src, dst):
            if src == self.stage / bundles[1]:
                raise PermissionError("模拟摘要文件占用")
            return real_replace(src,dst)

        with patch.object(build.os, "replace", side_effect=fail_on_receipt), self.assertRaises(PermissionError):
            self.publish(outputs)
        self.assertEqual((current / "index.html").read_bytes(), b"previous-home")
        self.assertEqual((current / "local.ini").read_bytes(), b"local-only")
        self.assertFalse((current / "SHA256SUMS.txt").exists())
        self.assertEqual((self.out / bundles[0]).read_bytes(), b"previous-archive")
        self.assertFalse((self.out / bundles[1]).exists())

    def test_failure_restores_changed_and_removes_only_new_files(self):
        names = ["first.css", "new.js", "last.html", "SHA256SUMS.txt"]
        for name in names:
            (self.stage / name).write_bytes(b"new-content")
            if name != "new.js":
                (self.out / name).write_bytes(b"before")
        real_replace = os.replace

        def fail_at_last(src, dst):
            if src == self.stage / "last.html":
                raise PermissionError("模拟文件占用")
            return real_replace(src, dst)

        with patch.object(build.os, "replace", side_effect=fail_at_last), self.assertRaises(PermissionError):
            self.publish(names)
        for name in names:
            if name == "new.js":
                self.assertFalse((self.out / name).exists())
            else:
                self.assertEqual((self.out / name).read_bytes(), b"before")

    def test_block_unexpected_folder_or_link(self):
        (self.out / "preview.js").mkdir()
        (self.stage / "preview.js").write_text("test")
        with self.assertRaisesRegex(RuntimeError, "链接或目录"):
            self.publish(["preview.js"])
        # 用指向工作区内其他文件的路径模拟链接，不要求本机具备创建符号链接的权限。
        normal = self.stage / "preview.js"
        with patch.object(Path, "resolve", return_value=self.out / "preview.js"), self.assertRaises(RuntimeError):
            build.check_source(normal)

    def prepare_gallery(self):
        for name in build.receipt_assets():
            target = self.out / name
            target.parent.mkdir(exist_ok=True, parents=True)
            target.write_bytes(b"revision-a")

    def test_index_requires_all_exact_package_names_sizes_and_hashes(self):
        files = []
        for name in packages():
            path = self.stage / name
            path.write_bytes(name.encode("utf-8"))
            files.append(path)
        template = (build.SOURCE / "index.html").read_text(encoding="utf-8")
        rendered = build.render_index(template, "1.7.10", files)
        self.assertNotIn("@@", rendered)
        for path in files:
            self.assertIn('data-bytes="' + str(path.stat().st_size) + '"', rendered)
            self.assertIn('data-sha256="' + build.digest(path) + '"', rendered)
        for invalid in (template.replace(" download ", " ", 1), template + "@@UNKNOWN@@",
                        template.replace("@@sha256:", "@@bad:", 1), template + template):
            with self.assertRaises(RuntimeError):
                build.render_index(invalid, "1.7.10", files)
        with self.assertRaises(RuntimeError):
            build.render_index(template, "1.7.11", files)

    def test_evidence_binds_gallery_and_setup_page_but_not_the_generated_text(self):
        self.prepare_gallery()
        original = build.receipt_name(self.out, packages())
        (self.out / "verification.md").write_bytes(b"added report")
        (self.out / "verification.html").write_bytes(b"rendered report")
        self.assertEqual(original, build.receipt_name(self.out, packages()))
        for name in ("setup.html", "setup.js", "index.html", "preview.css", "images/login.png", "images/panorama.webp"):
            asset = self.out / name
            asset.write_bytes(b"revision-b")
            self.assertNotEqual(original, build.receipt_name(self.out, packages()))
            asset.write_bytes(b"revision-a")
            self.assertEqual(original, build.receipt_name(self.out, packages()))
        (self.out / "images/login.png").unlink()
        with self.assertRaises(RuntimeError):
            build.receipt_name(self.out, packages())

    def test_updated_package_cannot_reuse_previous_record(self):
        dist = []
        for filename in packages():
            target = self.stage / filename
            target.write_bytes(b"build-a")
            dist.append(target)
        self.prepare_gallery()
        name = build.receipt_name(self.out, {item.name:build.digest(item) for item in dist})
        source = self.base / "verified" / name
        source.parent.mkdir()
        source.write_text("# 本次已验证\n\n仅属于本次构建。", encoding="utf-8")
        with patch.object(build, "QA", self.base):
            build.package_receipt(self.out, "1.7.10", dist)
            self.assertIn("本次已验证", (self.out / "verification.html").read_text(encoding="utf-8"))
            dist[1].write_bytes(b"build-b")
            build.package_receipt(self.out, "1.7.10", dist)
            self.assertNotIn("本次已验证", (self.out / "verification.html").read_text(encoding="utf-8"))
            self.assertEqual((self.out / "verification.md").read_text(encoding="utf-8"),
                             (build.SOURCE / "verification.md").read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
