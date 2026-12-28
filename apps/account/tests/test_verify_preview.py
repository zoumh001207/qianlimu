"""以固定发布包和模拟回环响应验证只读上线检查，不依赖真实网络或数据库。"""
from contextlib import closing
from http.client import HTTPResponse
from io import BytesIO
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "deploy"))
import verify_preview as preview


class Replay:
    def __init__(self, data):
        self.data = data

    def makefile(self, *args, **kwargs):
        return BytesIO(self.data)


class VerifyPreviewTest(unittest.TestCase):
    def setUp(self):
        self.bundle = self.enterContext(ZipFile(BytesIO(), "w"))
        self.bodies = {}
        for name in preview.ASSETS:
            content = ("测试资源 " + name).encode()
            self.bodies["/" + name] = content
            self.bundle.writestr("BOOT-INF/classes/static/" + name, content)
        self.bodies["/"] = self.bodies["/index.html"]
        self.cfg = dict(testMailbox=True, email=True, wechat=False, signedIn=False, qqOnly=True,
                        serverTime=100, agreement="测试版本", operator="", contact="")
        self.bodies["/api/v1/health"] = b'{"status":"UP","service":"qianlimu-account"}'
        self.get_function = preview.get
        self.reader = self.enterContext(patch.object(preview, "get", side_effect=self.body))

    def body(self, path, media, limit):
        if path == "/api/v1/config" and path not in self.bodies:
            return json.dumps(self.cfg).encode()
        return self.bodies[path]

    def test_reads_only_public_configuration_and_static_files(self):
        preview.inspect_endpoints(self.bundle)
        paths = [c.args[0] for c in self.reader.call_args_list]
        self.assertEqual(len(paths), 9)
        self.assertEqual(preview.ASSETS["panorama.webp"], ("image/webp",))
        self.assertEqual(preview.ASSETS["landscape.webp"], ("image/webp",))
        self.assertEqual(set(paths), set(self.bodies) | {"/api/v1/config"})

    def test_rejects_real_sign_in_and_ambiguous_config(self):
        for key, value in (("wechat", True), ("testMailbox", False), ("signedIn", True), ("email", 1),
                           ("unknown", "模拟敏感值"), ("serverTime", True), ("agreement", "")):
            with self.subTest(key=key), patch.dict(self.cfg, {key: value}):
                with self.assertRaises(preview.Refused) as exc:
                    preview.inspect_endpoints(self.bundle)
                self.assertNotIn("模拟敏感值", str(exc.exception))
        self.bodies["/api/v1/config"] = b'{"email":true,"email":false}'
        with self.assertRaisesRegex(preview.Refused, "重复"):
            preview.inspect_endpoints(self.bundle)

    def test_password_and_recovery_flags_are_versioned_booleans(self):
        for valid in ({"password":True}, {"password":True,"passwordRecovery":True}):
            with patch.dict(self.cfg,valid):
                preview.inspect_endpoints(self.bundle)
        for bad in ({"password":1}, {"passwordRecovery":True}, {"password":True,"passwordRecovery":"yes"}):
            with patch.dict(self.cfg,bad), self.assertRaises(preview.Refused):
                preview.inspect_endpoints(self.bundle)

    def test_stops_on_wrong_health_or_stale_page(self):
        for name in self.bodies:
            with self.subTest(name=name), patch.dict(self.bodies, {name: b"{}"}):
                with self.assertRaises(preview.Refused):
                    preview.inspect_endpoints(self.bundle)

    @staticmethod
    def response(status=200, headers=None, data=b"abc"):
        values = {**preview.HEADERS, "Content-Type":"text/html;charset=UTF-8",
                  "Content-Security-Policy":"; ".join(sorted(preview.POLICY)), **(headers or {})}
        head = f"HTTP/1.1 {status} Test\r\n" + "".join(f"{k}: {v}\r\n" for k, v in values.items())
        response = HTTPResponse(Replay((head + "\r\n").encode() + data))
        response.begin()
        return response

    def test_header_checks_and_read_limits(self):
        with closing(self.response()) as result:
            self.assertEqual(preview.read_response(result, ("text/html",), 3), b"abc")
        for key in [*preview.HEADERS, "Content-Security-Policy", "Content-Type", "Content-Encoding",
                    "Location", "Access-Control-Allow-Origin", "Set-Cookie"]:
            with self.subTest(key=key), closing(self.response(headers={key:"other"})) as result:
                with self.assertRaises(preview.Refused):
                    preview.read_response(result, ("text/html",), 3)
        for status, data in ((302, b"a"), (200, b""), (200, b"abcd")):
            with closing(self.response(status=status, data=data)) as result:
                with self.assertRaises(preview.Refused):
                    preview.read_response(result, ("text/html",), 3)

    def test_no_proxy_redirect_or_cookie(self):
        with patch.object(preview, "HTTPConnection") as connect:
            conn = connect.return_value
            conn.getresponse.return_value = self.response(302, {"Location":"https://example.invalid"})
            with self.assertRaises(preview.Refused):
                self.get_function("/", ("text/html",), 3)
            connect.assert_called_once_with("127.0.0.1", 18581, timeout=5)
            conn.request.assert_called_once_with("GET", "/", headers={"Connection":"close", "Accept-Encoding":"identity"})
            conn.close.assert_called_once()

    def test_only_the_expected_package_can_be_checked(self):
        with patch.object(preview.project, "local_project") as local:
            with self.assertRaises(preview.Refused):
                preview.check("invalid")
            local.assert_not_called()
        with patch.object(preview, "project") as project, patch.object(preview, "ZipFile") as jar:
            project.HASH.fullmatch.return_value = True
            project.check_running.side_effect = [("a", "b"), ("c", "b")]
            jar.return_value.__enter__.return_value = self.bundle
            with self.assertRaisesRegex(preview.Refused, "发生变化"):
                preview.check("a" * 64)
            project.inspect_jar.assert_called_once_with(project.ACTIVE, "a" * 64)


if __name__ == "__main__":
    unittest.main()
