"""门户及官网的离线验收。只解析生成结果，不调用浏览器、账号接口或邮件应用。"""
from html import unescape
from html.parser import HTMLParser
from hashlib import sha256
from pathlib import Path
import re
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from urllib.parse import parse_qs, urljoin, urlsplit
from xml.etree import ElementTree

sys.path.insert(0, str(Path(__file__).resolve().parent))
import build_site as site
import verify_beta

# 本站直下的发布文件。安装包不进构建产物，由部署侧放入服务器 /dl/ 目录。
DOWNLOAD_FILES = {
    f"qianlimu-win-x64-v{site.RELEASE}.exe",
    f"qianlimu-win-x64-portable-v{site.RELEASE}.zip",
    f"qianlimu-android-arm64-v{site.RELEASE}.apk",
    f"qianlimu-macos-arm64-v{site.RELEASE}.pkg",
    f"qianlimu-macos-x64-v{site.RELEASE}.pkg",
    f"qianlimu-source-v{site.RELEASE}.tar.gz",
    "SHA256SUMS.txt",
}
PLACEHOLDER_KEYS = ("WIN_EXE", "WIN_ZIP", "APK", "MAC_ARM", "MAC_X64", "SOURCE")


class Page(HTMLParser):
    # 模板不属于当前文档的有效内容，单独解析后与各自的直达页面逐字核对。
    routes = re.compile(
        r'<template data-path="([^"]+)" data-section="([^"]+)" data-title="([^"]+)" '
        r'data-description="([^"]+)">(<main [^>]*>.*?</main>)</template>', re.S)

    def __init__(self, data):
        super().__init__()
        self.ids = []
        self.refs = []
        self.elements = []
        html = data.decode()
        self.templates = self.routes.findall(html)
        self.active = self.routes.sub("", html)
        self.feed(self.active)
        self.close()

    def handle_starttag(self, tag, attrs):
        item = dict(attrs)
        self.elements.append((tag, item))
        if "id" in item:
            self.ids.append(item["id"])
        for attr in ("href", "src", "srcset"):
            if attr in item:
                self.refs.append((tag, item[attr]))


class SiteChecks(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.files = site.render()
        cls.pages = {name: Page(content) for name, content in cls.files.items() if name.endswith(".html")}
        cls.public = {key: item for key, item in cls.pages.items() if key != "account/index.html"}

    def test_public_files_are_explicit_and_deterministic(self):
        resources = {"portal.css", "portal.js", "landscape.webp", "panorama.webp", "qianlimu.svg",
                     "desktop.png", "site.css", "site.js", "GPL-3.0.txt", "sitemap.xml", "robots.txt",
                     "scroll.webp", "duet.webp", "duet-small.webp", "bridge.webp", "sail.webp", "lookout.webp",
                     "brush.woff2", "serif.woff2", "brush-license.txt", "serif-license.txt"}
        paths = {"", "guide/", "download/", "open-source/", "privacy/", "terms/", "account/", "support/"}
        self.assertEqual(set(self.files), resources | {path + "index.html" for path in paths})
        self.assertEqual(self.files, site.render())
        self.assertEqual(len(site.manifest(self.files).splitlines()), len(self.files))
        self.assertEqual(self.files["GPL-3.0.txt"], (site.ROOT / "LICENSE").read_bytes())
        self.assertIn(b"Copyright (c) 2026 JUNKUN DI.", self.files["open-source/index.html"])
        for name, body in self.files.items():
            with self.subTest(name=name):
                self.assertLess(len(body), 1024 * 1024)
                self.assertNotIn(b"-----BEGIN PRIVATE KEY-----", body)
                self.assertNotIn(b"-----BEGIN RSA PRIVATE KEY-----", body)
                self.assertNotIn(b"QLM_SMTP_", body)
                self.assertNotIn(b"QLM_DB_", body)
                self.assertNotIn(b"/opt/qianlimu/", body)
                self.assertNotIn(b"file:///", body)

    def test_responsive_artwork_and_offline_demo(self):
        home = self.pages["index.html"]
        html = home.active
        self.assertIn(("a", "#demo"), home.refs)
        self.assertIn(("a", "/desktop.png"), home.refs)
        self.assertIn(("a", "/download/"), home.refs)
        self.assertEqual(self.files["qianlimu.svg"], (site.BRAND / "qianlimu.svg").read_bytes())
        self.assertEqual(html.count("<li><strong>"), 3)
        self.assertEqual(len([attrs for _, attrs in home.elements if "data-tour" in attrs]), 1)
        self.assertIn(("source", "/duet-small.webp"), home.refs)
        self.assertIn(("img", "/duet.webp"), home.refs)
        self.assertLess(len(self.files["duet-small.webp"]), len(self.files["duet.webp"]) / 2)
        # 首屏限制主视觉与小景总量，防止误传原图。两档设备图不会同时下载。
        shared = sum(len(self.files[n]) for n in ("scroll.webp", "bridge.webp", "sail.webp", "lookout.webp"))
        self.assertLess(shared + len(self.files["duet.webp"]), 320 * 1024)
        self.assertLess(shared + len(self.files["duet-small.webp"]), 215 * 1024)
        for name, page in self.public.items():
            preloads = {attr["href"] for tag, attr in page.elements
                        if tag == "link" and attr.get("rel") == "preload"}
            self.assertIn("/serif.woff2", preloads)
            self.assertEqual("/brush.woff2" in preloads, name == "index.html")
            for tag, attr in page.elements:
                if attr.get("as") == "font":
                    self.assertIn("crossorigin", attr)
        for asset in site.ARTWORK:
            if asset.endswith(".webp"):
                self.assertEqual(self.files[asset][8:12], b"WEBP")
            if asset.endswith(".woff2"):
                self.assertTrue(self.files[asset].startswith(b"wOF2"))
                license_name = asset.replace(".woff2", "-license.txt")
                self.assertIn(b"SIL OPEN FONT LICENSE", self.files[license_name])
                self.assertIn(("a", "/" + license_name), self.pages["open-source/index.html"].refs)
        for tag, attrs in home.elements:
            if tag == "img":
                for attr in ("alt", "width", "height"):
                    self.assertIn(attr, attrs)
        for name in ("site.css", "portal.css"):
            self.assertNotIn(b"@import", self.files[name])
            self.assertNotIn(b"https://fonts.", self.files[name])

    def test_navigation_bundles_match_public_pages(self):
        import gzip
        self.assertNotIn(b"<template data-path", self.files["account/index.html"])
        for name, page in self.public.items():
            with self.subTest(page=name):
                self.assertNotIn("<template", page.active)
                paths = {site.path_for(k) for k in site.PAGES}
                self.assertNotIn("/account/", paths)
                paths.remove("/" + name.removesuffix("index.html"))
                self.assertCountEqual((values[0] for values in page.templates), paths)
                for path, key, title, description, markup in page.templates:
                    expected = self.public[path[1:] + "index.html"].active
                    self.assertEqual(path, site.path_for(key))
                    self.assertEqual(unescape(title), re.search(r"<title>(.*?)</title>", expected)[1])
                    self.assertEqual(unescape(description), site.PAGES[key][2])
                    self.assertEqual(markup, re.search(r"<main [^>]*>.*?</main>", expected, re.S)[0])
                    self.assertNotIn("<script", markup)
                self.assertLess(len(gzip.compress(self.files[name], compresslevel=5)), 24 * 1024)

    def test_internal_links_fragments_and_resources(self):
        old_routes = {"activate", "devices", "security", "activity"}
        for name, page in self.pages.items():
            with self.subTest(name=name):
                self.assertEqual(len(page.ids), len(set(page.ids)))
                self.assertIn(b"Lucide", self.files[name])
                for tag, ref in page.refs:
                    if ref.startswith("mailto:"):
                        self.assertEqual(tag, "a")
                        continue
                    if ref.startswith("/dl/"):
                        # 安装包由服务器 /dl/ 目录直供，不进站点构建产物；只核对文件名在发布清单内。
                        self.assertEqual(tag, "a")
                        self.assertIn(ref.removeprefix("/dl/"), DOWNLOAD_FILES, ref)
                        continue
                    url = urlsplit(urljoin(site.ORIGIN + "/" + name, ref))
                    self.assertEqual(url.scheme, "https")
                    if url.hostname != urlsplit(site.ORIGIN).hostname:
                        self.assertIn(url.hostname, {"github.com", "lucide.dev", "www.cloudflare.com"})
                        self.assertEqual(tag, "a")
                        continue
                    target = url.path[1:] + ("index.html" if url.path.endswith("/") else "")
                    self.assertIn(target, self.files, ref)
                    if url.fragment:
                        if target == "account/index.html" and url.fragment in old_routes:
                            continue
                        self.assertIn(url.fragment, self.pages[target].ids, ref)
        for css in ("portal.css", "site.css"):
            for asset in re.findall(r"""url\(['"]?([^)'"]+)""", self.files[css].decode()):
                self.assertIn(asset.lstrip("/"), self.files)

    def test_write_never_reuses_changed_outputs(self):
        with TemporaryDirectory() as tmp, patch.object(site, "ROOT", Path(tmp).resolve()):
            dest = site.write(self.files)
            sums = site.write_manifest(self.files)
            self.assertEqual(sums.parent, dest.parent)
            self.assertEqual(sha256(sums.read_bytes()).hexdigest()[:16], dest.name)
            self.assertEqual(sums.read_bytes(), site.manifest(self.files).encode())
            self.assertEqual(site.write(self.files), dest)
            extra = dest / "unlisted.dat"
            extra.write_bytes(b"test")
            with self.assertRaises(ValueError):
                site.write(self.files)
            self.assertEqual(extra.read_bytes(), b"test")

    def test_beta_rejects_unmatched_file_and_version(self):
        with TemporaryDirectory() as tmp:
            base = Path(tmp).resolve()
            target = base / verify_beta.WINDOWS
            target.parent.mkdir()
            target.write_bytes(b"unrelated release")
            with self.assertRaisesRegex(ValueError, "文件与验收批次不匹配"):
                verify_beta.verify(base)
            with patch.object(verify_beta, "VERSION", "unknown"), self.assertRaisesRegex(ValueError, "官网版本"):
                verify_beta.verify(base)
            self.assertEqual(target.read_bytes(), b"unrelated release")

    def test_public_pages_keep_consent_and_private_actions_out(self):
        for name, page in self.public.items():
            with self.subTest(name=name):
                self.assertEqual(sum(tag == "h1" for tag, _ in page.elements), 1)
                self.assertIn(site.OPERATOR.encode(), self.files[name])
                self.assertIn(site.CONTACT.encode(), self.files[name])
                self.assertFalse(any(tag in ("iframe", "form", "input", "style", "object") for tag, _ in page.elements))
                for tag, attrs in page.elements:
                    self.assertFalse(any(k == "style" or k.startswith("on") for k in attrs))
                    if tag == "script":
                        self.assertEqual(attrs.get("src"), "/site.js")
                refs = {ref for tag, ref in page.refs if tag == "a"}
                for link in ("/support/#close", "/support/#delete", "/support/#report", "/privacy/",
                             "/terms/", "/open-source/#source", "/account/", "/download/", "/guide/"):
                    self.assertIn(link, refs)
        scripts = self.files["site.js"].decode()
        for forbidden in ("fetch(", "sendBeacon", "localStorage", "XMLHttpRequest", "document.cookie", "innerHTML"):
            self.assertNotIn(forbidden, scripts)
        self.assertIn("account.has(location.hash)", scripts)

    def test_manual_mail_templates(self):
        topics = []
        for name, page in self.public.items():
            for tag, href in page.refs:
                if not href.startswith("mailto:"):
                    continue
                with self.subTest(name=name):
                    parsed = urlsplit(href)
                    self.assertEqual(parsed.path, site.CONTACT)
                    if not parsed.query:
                        continue
                    fields = parse_qs(parsed.query, strict_parsing=True)
                    self.assertEqual(set(fields), {"subject", "body"})
                    self.assertEqual(len(fields["subject"]), 1)
                    self.assertEqual(len(fields["body"]), 1)
                    subject, body = fields["subject"][0], fields["body"][0]
                    self.assertNotRegex(subject, r"[\r\n]")
                    self.assertTrue(subject.startswith("千里目 · "))
                    topics.append((subject, body.replace("\r\n", "\n")))
        self.assertCountEqual(topics, [("千里目 · " + topic, body) for _, topic, body in site.DRAFTS.values()])
        self.assertEqual(len(set(topics)), len(site.DRAFTS))
        # 直下后不再保留内测或源码的邮件申请模板。
        for subject, _ in topics:
            self.assertNotIn("内测申请", subject)
            self.assertNotIn("源码申请", subject)

    def test_direct_downloads(self):
        download = self.files["download/index.html"].decode()
        home = self.files["index.html"].decode()
        # 下载页逐项列出全部发布文件；大小与校验值已填入真实值，不得残留占位符。
        for name in DOWNLOAD_FILES:
            self.assertIn(f'href="/dl/{name}"', download, name)
        for key in PLACEHOLDER_KEYS:
            self.assertNotIn(f"__SIZE_{key}__", download, key)
            self.assertNotIn(f"__SHA256_{key}__", download, key)
        # Linux 包本版暂未提供：如实说明且不挂任何 Linux 下载链接。
        self.assertIn("Linux 安装包暂未提供", download)
        self.assertNotIn('href="/dl/qianlimu-linux-', download)
        self.assertNotIn('href="/dl/qianlimu-virtual-desktop-', download)
        self.assertIn("SmartScreen", download)
        self.assertIn("Get-FileHash", download)
        self.assertIn("调试签名", download)
        self.assertIn("未签名、未公证", download)
        # 首页直链 Windows 安装版、便携版与 Android 包，并链到下载页看全部平台。
        for name in (f"qianlimu-win-x64-v{site.RELEASE}.exe",
                     f"qianlimu-win-x64-portable-v{site.RELEASE}.zip",
                     f"qianlimu-android-arm64-v{site.RELEASE}.apk"):
            self.assertIn(f'href="/dl/{name}"', home, name)
        self.assertIn(f"v{site.RELEASE}", home)
        self.assertIn('href="/download/"', home)
        # 开源页直链对应源码包与校验清单。
        opensource = self.files["open-source/index.html"].decode()
        self.assertIn(f'href="/dl/qianlimu-source-v{site.RELEASE}.tar.gz"', opensource)
        self.assertIn('href="/dl/SHA256SUMS.txt"', opensource)
        # /dl/ 链接必须带 download 属性，避免被站内路由拦截。
        for name, page in self.public.items():
            for tag, attrs in page.elements:
                if tag == "a" and attrs.get("href", "").startswith("/dl/"):
                    self.assertIn("download", attrs, (name, attrs["href"]))
        # 全站不再出现邮件申请内测的表述。
        for name in self.public:
            body = self.files[name].decode()
            for phrase in ("申请内测", "邮件申请", "内测申请", "下载与内测", "暂未开放安装包直接下载"):
                self.assertNotIn(phrase, body, (name, phrase))

    def test_no_other_real_mailboxes_in_static_content(self):
        # 复用的账号脚本含离线演示地址。除保留的 .test 地址外，只允许公示的联系邮箱。
        pattern = rb"[a-zA-Z0-9_.+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}"
        for name, content in self.files.items():
            if name.endswith((".html", ".js", ".css", ".svg", ".xml", ".txt")):
                addresses = [v for v in re.findall(pattern, content) if not v.endswith(b".test")]
                with self.subTest(name=name):
                    self.assertTrue(all(v == site.CONTACT.encode() for v in addresses),
                                    "公开内容中有未登记的邮件地址")

    def test_gateway_exact_paths_and_sitemap(self):
        cfg = (site.ROOT / "apps/account/deploy/edge/nginx.conf").read_text("utf-8")
        allowed = re.search(r"location ~ (\S+)\s*\{\s*root /srv/qlm/current;", cfg)[1]
        for name in self.files:
            self.assertRegex("/" + name, allowed)
            if name.endswith("index.html"):
                self.assertRegex("/" + name.removesuffix("index.html"), allowed)
        for extra in ("/.env", "/nginx.conf", "/build_site.py", "/download/setup.exe", "/download/build.zip",
                      "/source.zip", "/account/portal.js", "/versions/previous/index.html", "/api/v1/config"):
            self.assertNotRegex(extra, allowed)
        xml = ElementTree.fromstring(self.files["sitemap.xml"])
        self.assertCountEqual([loc.text for loc in xml.findall(".//{*}loc")],
                              [site.ORIGIN + site.path_for(key) for key in site.PAGES])

    def test_anonymous_portal_and_version(self):
        portal = self.files["account/index.html"].decode()
        self.assertIn('id="official-privacy"', portal)
        self.assertIn('id="official-terms"', portal)
        self.assertIn('href="/support/"', portal)
        self.assertIn('href="/privacy/#providers"', portal)
        self.assertIn('content="noindex"', portal)
        self.assertIn('type="checkbox" required id="agreed"', portal)
        self.assertNotRegex(portal, r'<input[^>]*\bchecked\b')
        self.assertIn("data-doc=\"privacy\"", portal)
        self.assertIn("data-doc=\"terms\"", portal)
        self.assertNotIn("official-terms", (site.PORTAL / "index.html").read_text("utf8"))
        self.assertNotRegex(self.files["portal.js"].decode(), r"""history\.replaceState\([^)]*,\s*['"]/['"]""")
        code = (site.ROOT / "apps/account/src/main/java/cn/qianlimu/account/AccountSettings.java").read_text("utf-8")
        self.assertIn(f'AGREEMENT = "{site.ACCOUNT_AGREEMENT}"', code)


if __name__ == "__main__":
    unittest.main()
