"""离线检查使用合成的 Compose 配置，测试不读取实际环境变量、站点或服务器文件。"""
import contextlib
import io
from pathlib import Path
import secrets
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "deploy"))
import check_config as cfg


class TestConfiguration(unittest.TestCase):
    def setUp(self):
        self.app = {
            "QLM_ORIGIN":cfg.LOCAL, "QLM_DELIVERY":"outbox", "QLM_SECRET":secrets.token_urlsafe(48),
            "QLM_DB_PASSWORD":secrets.token_hex(32), "QLM_DB_USER":"qianlimu", "QLM_QQ_ONLY":"true",
            "QLM_DB_URL":"jdbc:mysql://db:3306/qianlimu?sslMode=REQUIRED&connectionTimeZone=UTC",
        }
        self.db = {"MYSQL_USER":"qianlimu", "MYSQL_DATABASE":"qianlimu",
                   "MYSQL_PASSWORD":self.app["QLM_DB_PASSWORD"], "MYSQL_ROOT_PASSWORD":secrets.token_hex(32)}
        self.health = ["CMD","curl","-H","Host: 127.0.0.1:18581"]

    def live(self, smtp=True, wechat=True):
        self.app.update({"QLM_ORIGIN":"https://account.qlm.test:8443", "QLM_OPERATOR":"临时运营方",
                         "QLM_CONTACT":"help@qlm.test", "QLM_DELIVERY":"smtp" if smtp else "disabled"})
        self.health[-1] = "Host: account.qlm.test:8443"
        if smtp:
            self.app.update({"QLM_SMTP_HOST":"mail.qlm.test", "QLM_SMTP_PORT":"465", "QLM_SMTP_USER":"test-user",
                             "QLM_SMTP_PASSWORD":secrets.token_urlsafe(24), "QLM_SMTP_FROM":"sender@qlm.test"})
        if wechat:
            self.app.update({"QLM_WECHAT_ID":"wx123456789abcdef0", "QLM_WECHAT_SECRET":secrets.token_hex(16)})

    def problems(self, expect="current", **changes):
        return cfg.check_values({**self.app, **changes}, self.db, self.health, expect)

    def test_preview_and_disabled_stay_separate_from_live(self):
        self.assertFalse(self.problems("preview"))
        self.assertFalse(self.problems("disabled", QLM_DELIVERY="disabled"))
        self.assertTrue(self.problems("preview", QLM_DELIVERY="disabled"))
        self.assertTrue(self.problems(QLM_SMTP_PASSWORD="test-only"))
        self.assertTrue(self.problems(QLM_WECHAT_ID="wx123456789abcdef0"))
        text = " ".join(self.problems("both"))
        for key in ("QLM_OPERATOR", "QLM_CONTACT", "QLM_WECHAT_SECRET", "QLM_SMTP_PASSWORD"):
            self.assertIn(key, text)

    def test_local_qq_cannot_be_enabled_by_deployment_variables(self):
        self.assertTrue(self.problems(QLM_DELIVERY="local-qq"))
        self.live(True, False)
        self.assertTrue(self.problems("qq", QLM_DELIVERY="local-qq"))

    def test_valid_modes(self):
        self.live(True, False)
        self.assertFalse(self.problems("qq"))
        self.assertTrue(self.problems("wechat"))
        self.assertFalse(self.problems("smtp", QLM_QQ_ONLY="false"))
        self.assertTrue(self.problems("qq", QLM_QQ_ONLY="false"))
        self.setUp()
        self.live(False, True)
        self.assertFalse(self.problems("wechat"))
        self.assertTrue(self.problems("both"))
        self.live()
        self.assertFalse(self.problems("both"))
        self.assertTrue(self.problems("disabled"))

    def test_resend_modes_check_smtp_identity_and_recipient_scope(self):
        self.live(wechat=False)
        self.assertTrue(self.problems("resend"))
        self.app.update(QLM_SMTP_HOST="smtp.resend.com", QLM_SMTP_PORT="2587", QLM_SMTP_USER="resend",
                        QLM_SMTP_PASSWORD="re_" + secrets.token_hex(17)[:33], QLM_SMTP_FROM="no-reply@mail.qianlimu.cn")
        self.assertFalse(self.problems("resend"))
        self.assertFalse(self.problems("resend", QLM_QQ_ONLY="false"))
        self.assertFalse(self.problems("current"))
        self.assertTrue(self.problems("resend-wechat"))
        self.app.update(QLM_WECHAT_ID="wx" + secrets.token_hex(8), QLM_WECHAT_SECRET=secrets.token_hex(16))
        self.assertFalse(self.problems("resend-wechat"))
        self.assertFalse(self.problems("resend-wechat", QLM_QQ_ONLY="false"))
        for field, bad in (("QLM_DELIVERY", "disabled"), ("QLM_QQ_ONLY", "off"), ("QLM_SMTP_HOST", "smtp.qq.com"),
                           ("QLM_SMTP_USER", "other"), ("QLM_SMTP_PORT", "25"), ("QLM_SMTP_PASSWORD", "invalid"),
                           ("QLM_SMTP_FROM", "bad@user@mail.qianlimu.cn")):
            with self.subTest(field=field):
                problems = self.problems("resend-wechat", **{field: bad})
                self.assertTrue(problems)
                for key in ("QLM_SMTP_PASSWORD", "QLM_WECHAT_SECRET", "QLM_SMTP_FROM"):
                    self.assertNotIn(self.app[key], " ".join(problems))

    def test_authority_and_proxy(self):
        self.live()
        self.assertFalse(self.problems(QLM_TRUSTED_PROXY="2001:db8::a"))
        for proxy in ("192.168.2.1,192.168.2.2", "addr:8080", "::1%local", "example.test", "010.0.0.1"):
            self.assertTrue(self.problems(QLM_TRUSTED_PROXY=proxy))
        self.assertTrue(self.problems(QLM_ORIGIN="https://other.qlm.test:8443"))
        self.health[-1] = "Host: localhost"
        self.assertTrue(self.problems(QLM_ORIGIN="https://localhost"))

    def test_ambiguous_addresses_are_rejected(self):
        for origin in ("https://host:443", "https://host:01", "https://host:0", "https://:p@host",
                       "https://0x7f000001", "https://127.1","https://example.org#","https://a/",
                       "https://A.COM", "https://ex..ample", "https://x\n.example", "http://anything.test"):
            with self.subTest(origin=origin):
                self.assertIsNone(cfg.origin_host(origin))
        self.assertEqual(cfg.origin_host("https://[2001:db8::1]"), "[2001:db8::1]")

    def test_reused_or_invalid_secrets(self):
        self.live()
        for bad in ("a" * 64, "short", "!" * 50, "a" * 49):
            self.assertTrue(self.problems(QLM_SECRET=bad))
        self.assertTrue(self.problems(QLM_SMTP_PASSWORD=self.db["MYSQL_ROOT_PASSWORD"]))
        self.assertTrue(self.problems(QLM_CONTACT=self.app["QLM_SMTP_PASSWORD"]))
        self.assertTrue(self.problems(QLM_DB_ROOT=self.db["MYSQL_ROOT_PASSWORD"]))
        self.assertTrue(self.problems(QLM_DB_PASSWORD=secrets.token_hex(32)))

    def test_mail_fields_and_ports(self):
        self.live()
        self.assertFalse(self.problems(QLM_SMTP_PORT="587"))
        for bad in ("", "0", "65536", "587\r", "-1", "６５"):
            self.assertTrue(self.problems(QLM_SMTP_PORT=bad))
        for bad in ("broken", "x@y@z", "a\r\nb@qlm.test", "John <sender@qlm.test>"):
            self.assertTrue(self.problems(QLM_SMTP_FROM=bad))
        self.assertTrue(self.problems(QLM_SMTP_HOST="smtp://mail.qlm.test:465"))
        self.assertTrue(self.problems(QLM_WECHAT_SECRET=""))

    def test_no_output_of_private_values_or_server_changes(self):
        self.live()
        config = {"services":{"account":{"environment":self.app, "healthcheck":{"test":self.health}},
                              "db":{"environment":self.db}}}
        captured = io.StringIO()
        with patch.object(cfg.upgrade, "local_project"), patch.object(cfg.upgrade, "settings_check", return_value=config), \
                patch.object(cfg.upgrade, "run") as shell, contextlib.redirect_stdout(captured):
            self.assertEqual(cfg.audit("both"), 0)
            self.app["QLM_SMTP_PASSWORD"] = self.app["QLM_SECRET"]
            self.app["QLM_ORIGIN"] = "https://user:do-not-print@example.test"
            self.assertEqual(cfg.audit("both"), 2)
        shell.assert_not_called()
        for value in ["do-not-print", self.app["QLM_SECRET"], self.app["QLM_DB_PASSWORD"],
                      self.app["QLM_WECHAT_SECRET"], self.db["MYSQL_ROOT_PASSWORD"], self.app["QLM_SMTP_FROM"]]:
            self.assertNotIn(value, captured.getvalue())


if __name__ == "__main__":
    unittest.main()
