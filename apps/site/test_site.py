"""门户及官网的离线验收。只解析生成结果，不调用浏览器、账号接口或邮件应用。"""
from io import BytesIO
from html import unescape
from html.parser import HTMLParser
from hashlib import sha256
from pathlib import Path
import json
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
import verify_downloads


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
        resources.update({"orbit-island.webp", "orbit-peak.webp", "orbit-sky.webp", "orbit-train.webp",
                          "orbit-cafe.webp", "orbit-family.webp", "orbit.js", "orbit.css",
                          "orbit-license.txt", "orbit-manrope.woff2"})
        resources.update(f"orbit-cn-{n}.woff2" for n in range(1, 19))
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

    def test_device_code_instructions_match_clients(self):
        # 官网、下载页和教程使用相同入口，同时兼容收藏过的旧教程链接。
        guide = self.files["guide/index.html"].decode()
        self.assertTrue({"lan", "connect", "remote", "account", "transfer", "settings"} <=
                        set(self.pages["guide/index.html"].ids))
        for key in ("transfer", "settings"):
            self.assertIn(f'<a href="#{key}">', guide)
            self.assertIn(f'<h2 tabindex="-1" id="{key}">', guide)
        self.assertIn("保存收到的文件", guide)
        self.assertIn("本机访问", guide)
        self.assertIn(("a", "/guide/#connect"), self.pages["download/index.html"].refs)
        self.assertIn("启用设备码", guide)
        self.assertIn("手机连接电脑", guide)
        self.assertIn("9 位设备码", guide)
        self.assertIn("8 位设备登录码", guide)
        self.assertIn("6 位邮箱验证码", guide)
        self.assertEqual(self.files["desktop.png"], (site.ROOT / "docs/images/qianlimu-workspace-code.png").read_bytes())
        for path in ("index.html", "download/index.html", "guide/index.html", "orbit.js"):
            source = self.files[path].decode()
            for obsolete in ("同一局域网直连", "用 IP 直连", "ID/IP 双模式", "输入对方地址", "直连密码", "切换 IP"):
                self.assertNotIn(obsolete, source, path)

    def test_responsive_artwork_and_offline_demo(self):
        home = self.pages["index.html"]
        html = home.active
        self.assertIn("demo", home.ids)
        self.assertIn(("a", "/desktop.png"), home.refs)
        self.assertIn(("a", "/download/"), home.refs)
        self.assertIn(("a", "/account/"), home.refs)
        self.assertEqual(self.files["qianlimu.svg"], (site.BRAND / "qianlimu.svg").read_bytes())
        self.assertEqual(html.count("<li><strong>"), 3)
        self.assertEqual(len([attrs for _, attrs in self.pages["guide/index.html"].elements
                              if "data-tour" in attrs]), 1)
        for phrase in ("千里目首页", "随时回到", "你的电脑", "在线体验", "下载客户端", "账号登录"):
            self.assertIn(phrase, html)
        self.assertNotIn("开始第一次连接", html)
        self.assertIn(("a", "/guide/"), home.refs)
        self.assertNotIn("下载体验版", html)
        self.assertNotIn("关于本演示", html)
        self.assertNotIn("这个原型", html)
        self.assertNotIn("伴星", html)
        self.assertIn(("img", "/orbit-island.webp"), home.refs)
        self.assertIn(("img", "/orbit-peak.webp"), home.refs)
        self.assertIn(("script", "/orbit.js"), home.refs)
        self.assertIn(("link", "/orbit.css"), home.refs)
        # 首页仅预加载窗口壁纸和背景，场景配图延迟加载。
        eager = {attrs["src"] for tag, attrs in home.elements if tag=="img" and attrs.get("loading")!="lazy"}
        self.assertEqual(eager, {"/qianlimu.svg", "/orbit-island.webp", "/orbit-peak.webp"})
        self.assertLess(sum(len(self.files[n[1:]]) for n in eager), 680 * 1024)
        for name in site.EXPERIENCE_ART:
            if name.endswith(".webp"):
                self.assertEqual(self.files[name][8:12], b"WEBP")
            else:
                self.assertTrue(self.files[name].startswith(b"wOF2"))
        self.assertIn(b"SIL OPEN FONT LICENSE", self.files["orbit-license.txt"])
        self.assertNotIn(b"data:font", self.files["orbit.css"])
        for name, page in self.public.items():
            preloads = {attr["href"] for tag, attr in page.elements
                        if tag == "link" and attr.get("rel") == "preload"}
            if name == "index.html":
                self.assertEqual(preloads, {"/orbit-manrope.woff2", "/orbit-island.webp"})
            else:
                self.assertIn("/orbit-peak.webp", preloads)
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
        for name in ("site.css", "portal.css", "orbit.css"):
            self.assertNotIn(b"@import", self.files[name])
            self.assertNotIn(b"https://fonts.", self.files[name])

    def test_navigation_bundles_match_public_pages(self):
        import gzip
        self.assertNotIn(b"<template data-path", self.files["account/index.html"])
        for name, page in self.public.items():
            with self.subTest(page=name):
                self.assertNotIn("<template", page.active)
                if name == "index.html":
                    self.assertFalse(page.templates)
                    self.assertIn((site.EXPERIENCE / "bundle/splash.html").read_bytes(), self.files[name])
                    self.assertLess(len(gzip.compress(self.files[name], compresslevel=5)), 24 * 1024)
                    continue
                paths = {site.path_for(k) for k in site.PAGES if k not in ("home", "open-source")}
                self.assertNotIn("/account/", paths)
                paths.discard("/" + name.removesuffix("index.html"))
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
        old_routes = {"activate", "overview", "computers", "devices", "security", "activity"}
        for name, page in self.pages.items():
            with self.subTest(name=name):
                self.assertEqual(len(page.ids), len(set(page.ids)))
                self.assertIn(b"Lucide", self.files[name])
                for tag, ref in page.refs:
                    if ref.startswith("mailto:"):
                        self.assertEqual(tag, "a")
                        continue
                    url = urlsplit(urljoin(site.ORIGIN + "/" + name, ref))
                    self.assertEqual(url.scheme, "https")
                    if url.hostname != urlsplit(site.ORIGIN).hostname:
                        self.assertIn(url.hostname, {"github.com", "lucide.dev", "www.cloudflare.com", "resend.com"})
                        self.assertEqual(tag, "a")
                        continue
                    if url.path.startswith("/dl/"):
                        self.assertEqual(tag, "a")
                        self.assertIn(url.path[4:], site.DOWNLOADS)
                        self.assertEqual(url.query + url.fragment, "")
                        continue
                    target = url.path[1:] + ("index.html" if url.path.endswith("/") else "")
                    self.assertIn(target, self.files, ref)
                    if url.fragment:
                        if target == "index.html" and url.fragment in {"pc", "app"}:
                            # 这两个片段进入交互体验路由，浏览器用例另行验证。
                            continue
                        if target == "account/index.html" and url.fragment in old_routes:
                            continue
                        self.assertIn(url.fragment, self.pages[target].ids, ref)
        for css in ("portal.css", "site.css", "orbit.css"):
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
            with self.assertRaisesRegex(ValueError, "请求版本与存档批次不符"):
                verify_beta.verify(base, version="unknown")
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
                        scripts = {"/site.js", "/orbit.js"} if name == "index.html" else {"/site.js"}
                        self.assertIn(attrs.get("src"), scripts)
                refs = {ref for tag, ref in page.refs if tag == "a"}
                for link in ("/privacy/", "/terms/", "/account/", "/download/", "/guide/"):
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
        self.assertEqual(len(set(topics)), 5)

    def test_local_file_check_matches_only_current_downloads(self):
        # 普通下载页不暴露技术摘要或文件表单。当前版本的精确地址和字节数只进入本机判断。
        source = self.files["site.js"].decode()
        found = re.findall(r"^  const releaseFiles = (.+);$", source, re.M)
        self.assertEqual(len(found), 1)
        records = json.loads(found[0])
        page = self.pages["download/index.html"]
        links = [attrs["href"] for tag, attrs in page.elements if tag == "a" and "download" in attrs]
        self.assertCountEqual(records.keys(), links)
        self.assertEqual(len(links), 7)
        for key in ("portable", "installer", "mac_arm", "mac_intel", "linux_amd64", "linux_arm64", "android"):
            item = site.PACKAGES[key]
            check = records[site.ORIGIN + "/dl/" + item["name"]]
            self.assertEqual(check["sha256"], item["sha256"])
            self.assertEqual(check["bytes"], item["bytes"])
            self.assertIn(check["label"].split(" ")[-1], item["name"])
        self.assertIn('<div class="package-check" hidden>', page.active)
        for script in (b"", b"const releaseFiles = {};" * 2):
            with self.assertRaises(ValueError):
                site.download_script(script, site.download_parts())

    def test_public_release_downloads(self):
        packages = site.PACKAGES
        page = self.pages["download/index.html"]
        links = [a for tag, a in page.elements if tag == "a" and a.get("href", "").startswith(site.ORIGIN + "/dl/")]
        actual = {a["href"].split("/dl/")[1] for a in links}
        self.assertTrue(all("download" in a for a in links))
        current = {packages[k]["name"] for k in
                   ("installer", "portable", "android", "mac_arm", "mac_intel", "linux_amd64", "linux_arm64")}
        self.assertSetEqual(actual, current)
        self.assertEqual(len(links), len(current))
        for key in ("installer", "portable", "source", "mac_arm", "mac_intel", "linux_amd64", "linux_arm64"):
            self.assertIn(f'-v{site.VERSION}-{site.RELEASE["build"]}', packages[key]["name"])
        android = re.fullmatch(r"qianlimu-android-arm64-v(\d+\.\d+\.\d+)-(\d{8})\.apk", packages["android"]["name"])
        self.assertIsNotNone(android)
        for platform in ("Windows", "macOS", "Linux", "Android"):
            version = android[1] if platform == "Android" else site.VERSION
            self.assertIn(f'<h2>{platform} 版</h2>', page.active)
            self.assertIn(f'v{version} 内测版', page.active)
        self.assertIn("官网正式签名版可直接覆盖升级", page.active)
        self.assertIn("官网正式签名版可直接覆盖升级", self.pages["guide/index.html"].active)
        self.assertIn("先备份本地数据，再卸载旧版", page.active)
        guide = self.pages["guide/index.html"].active
        self.assertIn("9 位设备码", guide)
        self.assertNotIn("rtc.zoumh.com", guide)
        self.assertNotIn("189.24.71.159", guide)
        self.assertIn("当前 DEB 安装包未签名", page.active)
        self.assertIn("安装包尚未签名和公证", page.active)
        self.assertIn("Linux DEB 安装包未签名", self.pages["terms/index.html"].active)
        self.assertIn("macOS 电脑", self.pages["guide/index.html"].active)
        self.assertIn("Linux 电脑", self.pages["guide/index.html"].active)
        sources = self.pages["open-source/index.html"]
        for item in packages.values():
            if item["name"].startswith("qianlimu-source-"):
                self.assertIn(("a", site.ORIGIN + "/dl/" + item["name"]), sources.refs)
        self.assertIn(("a", site.ORIGIN + "/dl/" + site.RELEASE["manifest"]), sources.refs)
        # 交付清单留给发布程序和有需要的开发者，普通页面不要求用户计算或比对摘要。
        for path, document in self.pages.items():
            visible = re.sub(r"<[^>]*>", "", document.active)
            self.assertNotRegex(visible, r"(?i)sha-?256|校验值|核对校验|Get-FileHash|\b[a-f0-9]{64}\b", path)
            self.assertNotIn("data-digest", document.active, path)
        self.assertIn("CrossDesk v1.7.10", sources.active)
        self.assertIn(f'qianlimu-source-v{android[1]}-{android[2]}.tar.gz', sources.active)
        self.assertIn("TAR.GZ", self.pages["open-source/index.html"].active)
        self.assertNotIn("· ZIP ·", self.pages["open-source/index.html"].active)
        with patch.dict(packages["android"], {"name": "../index.html"}):
            with self.assertRaises(ValueError):
                site.render()
        with patch.dict(packages["source"], {"sha256": "0" * 64}):
            with self.assertRaises(ValueError):
                site.render()

    def test_downloads_match_sources_across_versions(self):
        # 保持清单有效，独立检查同日多版本、统一版本、缺少源码和非正式 APK 的处理。
        def with_android(name):
            # 模拟历史包作为主包时交换两个完整条目，避免清单出现两个同名 APK。
            packages = site.PACKAGES.copy()
            previous = next((k for k, item in packages.items() if item["name"] == name), None)
            if previous is not None:
                packages["android"], packages[previous] = packages[previous], packages["android"]
            else:
                packages["android"] = dict(packages["android"], name=name)
            with patch.dict(site.PACKAGES, packages):
                sums = "".join(f'{item["sha256"]}  {item["name"]}\n' for item in
                               sorted(site.PACKAGES.values(), key=lambda i: i["name"]))
                with patch.dict(site.RELEASE, {"manifestSha256": sha256(sums.encode()).hexdigest()}):
                    return site.download_parts()["source_links"]

        batch = site.RELEASE["build"]
        current = f'qianlimu-android-arm64-v{site.VERSION}-{batch}'
        unified = with_android(current + ".apk")
        self.assertIn(f"Windows、Android、macOS 和 Linux {site.VERSION}", unified)
        self.assertEqual(unified.count(site.PACKAGES["source"]["name"]), 1)
        previous = site.PACKAGES["previous_source"]["name"]
        mixed = with_android(previous.replace("-source-", "-android-arm64-").replace(".tar.gz", ".apk"))
        self.assertIn(f'Windows、macOS 和 Linux {site.VERSION}', mixed)
        self.assertIn(f'{previous}" download>', mixed)
        self.assertIn('Android ' + previous.split("-v")[1].split("-")[0], mixed)
        with self.assertRaisesRegex(ValueError, "对应版本的源码"):
            with_android(f'qianlimu-android-arm64-v0.0.0-{batch}.apk')
        with self.assertRaisesRegex(ValueError, "正式发布格式"):
            with_android(current + "-debug.apk")
        with patch.dict(site.PACKAGES["android"], {"sha256": site.PACKAGES["legacy_android"]["sha256"]}):
            with self.assertRaisesRegex(ValueError, "测试签名包"):
                with_android(current + ".apk")

    def test_home_rejects_stale_or_extra_downloads(self):
        script = self.files["orbit.js"]
        name = site.PACKAGES["installer"]["name"].encode()
        stale = b"qianlimu-win-x64-v0.0.0-20000101.exe"
        for wrong in (script.replace(name, stale), script + b" " + stale):
            with self.assertRaisesRegex(ValueError, "首页下载与清单不一致"):
                site.verify_home_downloads(wrong)

    def test_release_verifier_rejects_other_files_redirects_and_truncation(self):
        payload = b"verified-package"
        item = dict(name=site.PACKAGES["portable"]["name"], bytes=len(payload), sha256=sha256(payload).hexdigest())
        headers = {"Content-Disposition": "attachment", "Content-Length": str(len(payload)),
                   "Content-Type": "application/zip", "X-Content-Type-Options": "nosniff"}
        with patch.object(verify_downloads, "HTTPSConnection") as connect:
            with self.assertRaises(ValueError):
                verify_downloads.verify_file({**item, "name": "../private"}, full=True)
            connect.assert_not_called()
            client = connect.return_value
            reply = client.getresponse.return_value
            reply.status = 200
            reply.getheader.side_effect = headers.get
            reply.read.side_effect = BytesIO(payload).read
            self.assertEqual(verify_downloads.verify_file(item, full=True), item["name"])
            client.close.assert_called_once()
            self.assertEqual(client.request.call_args.args[:2], ("GET", "/dl/" + item["name"]))
            for status, content in ((302, payload), (200, payload[:-1]), (200, b"X" + payload[1:])):
                with self.subTest(status=status, content=content):
                    reply.status = status
                    reply.read.side_effect = BytesIO(content).read
                    with self.assertRaises(ValueError):
                        verify_downloads.verify_file(item, full=True)
            headers["Content-Type"] = "text/html"
            with self.assertRaises(ValueError):
                verify_downloads.verify_file(item, full=False)

    def test_privacy_explains_verification_mail_providers(self):
        privacy = self.pages["privacy/index.html"]
        self.assertIn(("a", "https://resend.com/legal/privacy-policy"), privacy.refs)
        self.assertIn(("a", "https://resend.com/docs/dashboard/domains/regions"), privacy.refs)
        self.assertIn("向你填写的邮箱发送一次性验证码", privacy.active)
        self.assertIn("收件邮箱服务商", privacy.active)
        guide = self.pages["guide/index.html"].active
        self.assertIn("完整邮箱地址或 QQ 号", guide)
        for text in ("6 位邮箱验证码", "8 位设备登录码", "9 位设备码", "依次验证原邮箱和新邮箱"):
            self.assertIn(text, guide)
        self.assertNotIn("服务通过 QQ 邮箱发送验证邮件", privacy.active)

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
