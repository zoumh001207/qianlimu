"""离线测试公网入口的只读检查和受信任来源，不接触正式环境。"""
import copy
from contextlib import redirect_stdout
import gzip
import io
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import MagicMock, patch

EDGE = Path(__file__).resolve().parents[1] / "deploy/edge"
sys.path.insert(0, str(EDGE))
import check_site
import trust_proxy


class EdgeTest(unittest.TestCase):
    def setUp(self):
        self.address = "172.20.10.4"
        self.directory = Path("/opt/qianlimu/account-edge")
        self.container = {
            "State": {"Running": True},
            "Config": {"User": "101:101", "Labels": {
                "com.docker.compose.project": "qianlimu-edge",
                "com.docker.compose.service": "gateway",
                "com.docker.compose.project.working_dir": str(self.directory)}},
            "HostConfig": {"ReadonlyRootfs": True, "Privileged": False, "PortBindings": {
                "8443/tcp": [{"HostIp": "0.0.0.0", "HostPort": "8443"}]}},
            "NetworkSettings": {"Networks": {"qianlimu-live_front": {"IPAddress": self.address}}}}

    def test_single_gateway(self):
        expected = "QLM_EDGE_IP=" + self.address
        self.assertEqual(trust_proxy.gateway_ip(self.container, self.directory, expected), self.address)
        for keys, value in (
                (("State", "Running"), False),
                (("Config", "User"), "0:0"),
                (("Config", "Labels", "com.docker.compose.project"), "other"),
                (("Config", "Labels", "com.docker.compose.project.working_dir"), "/tmp/other"),
                (("HostConfig", "Privileged"), True),
                (("HostConfig", "ReadonlyRootfs"), False),
                (("HostConfig", "PortBindings"), {}),
                (("NetworkSettings", "Networks", "qianlimu-live_data"), {}),
                (("NetworkSettings", "Networks", "qianlimu-live_front", "IPAddress"), "172.20.10.5")):
            item = copy.deepcopy(self.container)
            target = item
            for key in keys[:-1]:
                target = target[key]
            target[keys[-1]] = value
            with self.subTest(keys=keys), self.assertRaises(ValueError):
                trust_proxy.gateway_ip(item, self.directory, expected)

    def test_compression_only_for_static_resources(self):
        config = (EDGE / "nginx.conf").read_text("utf8")
        before, pages = config.split("root /srv/qlm/current;")
        static, api = pages.split("location ^~ /api/v1/")
        self.assertNotIn("gzip on;", before + api)
        self.assertIn("gzip on;", static)
        self.assertIn("gzip_vary on;", static)
        self.assertIn("gzip_types text/css application/javascript", static)
        self.assertIn('add_header Cache-Control "no-store, no-transform" always;', static)
        self.assertIn("proxy_cache off;", api)

    def test_hostname_and_http_boundary(self):
        host = check_site.site()
        config = (EDGE / "nginx.conf").read_text("utf8")
        self.assertIn('^' + host.replace(".", "[.]") + '(:443)?$', config)
        path = "/api/v1/health?probe=redirect&version=1"
        response = MagicMock(status=301)
        with patch.object(check_site, "HTTPConnection") as plain, patch.object(check_site, "HTTPSConnection") as tls:
            plain.return_value.getresponse.return_value = response
            for destination in ("http://" + host + path, "https://example.invalid" + path, "https://" + host):
                response.getheader.return_value = destination
                with self.subTest(destination=destination), self.assertRaises(ValueError):
                    check_site.request(host, path, secure=False)
            response.getheader.return_value = "https://" + host + path
            check_site.request(host, path, secure=False)
            tls.assert_not_called()
            self.assertTrue(all(call.args == ("GET", path) for call in plain.return_value.request.call_args_list))

    def test_anonymous_checks_do_not_send_mail_or_credentials(self):
        response = MagicMock(status=200)
        headers = {"Cache-Control": "no-store, no-transform", "X-Content-Type-Options": "nosniff",
                   "Content-Security-Policy": "script-src 'self'; frame-ancestors 'none'"}
        response.getheader.side_effect = headers.get
        response.read.return_value = b"OK"
        with patch.object(check_site, "HTTPSConnection") as tls:
            tls.return_value.getresponse.return_value = response
            self.assertEqual(check_site.request(check_site.site(), "/"), b"OK")
            tls.return_value.request.assert_called_once_with("GET", "/", headers={
                "Accept-Encoding": "identity", "Connection": "close"})
            for invalid in ("public", "no-store", "no-transform", "x-no-store, no-transform"):
                headers["Cache-Control"] = invalid
                with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                    check_site.request(check_site.site(), "/")

    def test_compressed_page_requires_valid_coding_and_bounded_content(self):
        headers = {"Cache-Control": "no-store, no-transform", "X-Content-Type-Options": "nosniff",
                   "Content-Security-Policy": "script-src 'self'; frame-ancestors 'none'",
                   "Content-Encoding": "gzip", "Vary": "Origin, Accept-Encoding"}
        host = check_site.site()
        with patch.object(check_site, "HTTPSConnection") as tls:
            response = tls.return_value.getresponse.return_value
            response.status = 200
            response.getheader.side_effect = headers.get
            content = b"public markup"
            response.read.return_value = gzip.compress(content)
            self.assertEqual(check_site.request(host, "/", compressed=True), content)
            tls.return_value.request.assert_called_once_with("GET", "/", headers={
                "Accept-Encoding": "gzip", "Connection": "close"})
            for values in ({"Vary": "Origin"}, {"Content-Encoding": "identity"}):
                with patch.dict(headers, values), self.assertRaises(ValueError):
                    check_site.request(host, "/", compressed=True)
            for data in (b"corrupt", gzip.compress(content)[:-2], gzip.compress(b"x" * (check_site.LIMIT + 1))):
                response.read.return_value = data
                with self.assertRaises(ValueError):
                    check_site.request(host, "/", compressed=True)

    def test_rollout_requires_public_details_and_matching_site(self):
        build = check_site.build_site
        pages = {"/" + name.removesuffix("index.html"): body for name, body in build.render().items()}
        cfg = dict(email=True, qqOnly=True, testMailbox=False, wechat=False, signedIn=False,
                   operator=build.OPERATOR, contact=build.CONTACT, agreement=build.ACCOUNT_AGREEMENT)

        def read(host, path, *, secure=True, mime=None, compressed=False):
            self.assertEqual("https://" + host, build.ORIGIN)
            if not secure:
                return None
            if path == "/api/v1/health":
                return b'{"service":"qianlimu-account","status":"UP"}'
            if path == "/api/v1/config":
                return json.dumps(cfg).encode()
            self.assertIsNotNone(mime)
            return pages[path]

        with patch.object(check_site, "request", side_effect=read) as fetch, redirect_stdout(io.StringIO()):
            check_site.check()
            self.assertTrue(set(pages) <= {call.args[1] for call in fetch.call_args_list})
            self.assertCountEqual([call.args[1] for call in fetch.call_args_list if call.kwargs.get("compressed")],
                                  ["/", "/site.css", "/site.js", "/orbit.css", "/orbit.js"])
            with patch.dict(cfg, {"qqOnly": False}):
                check_site.check("all")
                with self.assertRaises(ValueError):
                    check_site.check("qq")
            with self.assertRaises(ValueError):
                check_site.check("all")
            with patch.dict(cfg, {"qqOnly": 0}), self.assertRaises(ValueError):
                check_site.check()
            for field in ("operator", "contact", "agreement"):
                with self.subTest(field=field), patch.dict(cfg, {field: "different"}), self.assertRaises(ValueError):
                    check_site.check()
            for path in ("/", "/account/", "/privacy/", "/open-source/", "/GPL-3.0.txt", "/orbit.js", "/orbit.css"):
                with self.subTest(path=path), patch.dict(pages, {path: b"stale"}), self.assertRaises(ValueError):
                    check_site.check()


if __name__ == "__main__":
    unittest.main()
