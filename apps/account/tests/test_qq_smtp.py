"""发信工具的断网测试。只用虚构地址和模拟响应，不连接真实邮箱。"""
import contextlib
from email.parser import BytesParser
from email.policy import default
import io
from pathlib import Path
import smtplib
import ssl
import sys
from unittest.mock import Mock, patch
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import qq_smtp


class MailTest(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch.dict(qq_smtp.os.environ, {"SSLKEYLOGFILE": ""}))
        self.factory = self.enterContext(patch.object(qq_smtp.smtplib, "SMTP_SSL"))
        self.client = self.factory.return_value
        self.client.esmtp_features = {"auth": "LOGIN PLAIN"}
        self.client.ehlo.return_value = (250, b"")
        self.client.auth.return_value = (235, b"")
        for action in ("mail", "rcpt", "data"):
            getattr(self.client, action).return_value = (250, b"private-response")
        self.sender = "qlm-synthetic@qq.com"
        self.target = "qlm-receiver@qq.com"
        self.secret = "TestValueOnly_2026"
        self.entries = [self.sender, self.target, "SEND", self.secret]

    def attempt(self, mode="send", entries=None):
        stream = io.StringIO()
        prompt = Mock(side_effect=self.entries if entries is None else entries)
        with contextlib.redirect_stdout(stream), contextlib.redirect_stderr(stream):
            result = qq_smtp.run(mode, prompt=prompt)
        for secret in (self.sender, self.target, self.secret, "private-response"):
            self.assertNotIn(secret, stream.getvalue())
        return result, stream.getvalue(), prompt

    def test_handshake_default_no_account(self):
        result, _, prompt = self.attempt("tls")
        self.assertEqual(result, 0)
        self.assertEqual(self.factory.call_args.args, ("smtp.qq.com", 465))
        ctx = self.factory.call_args.kwargs["context"]
        self.assertTrue(ctx.check_hostname)
        self.assertEqual(ctx.verify_mode, ssl.CERT_REQUIRED)
        self.assertGreaterEqual(ctx.minimum_version, ssl.TLSVersion.TLSv1_2)
        prompt.assert_not_called()
        self.client.auth.assert_not_called()
        self.client.data.assert_not_called()

    def test_login_only_never_sends(self):
        result, _, _ = self.attempt("login", [self.sender, self.secret])
        self.assertEqual(result, 0)
        self.client.auth.assert_called_once()
        for fn in (self.client.mail, self.client.rcpt, self.client.data):
            fn.assert_not_called()
        self.assertIsNone(self.client.password)

    def test_only_one_fixed_plain_text_to_one_address(self):
        result, log, _ = self.attempt()
        self.assertEqual(result, 0)
        self.assertIn("250", log)
        self.client.auth.assert_called_once()
        self.client.mail.assert_called_once_with(self.sender)
        self.client.rcpt.assert_called_once_with(self.target)
        self.client.data.assert_called_once()
        raw = self.client.data.call_args.args[0]
        message = BytesParser(policy=default).parsebytes(raw)
        self.assertEqual(message["Subject"], "千里目远程桌面 · 发信测试")
        self.assertEqual(message["To"], self.target)
        self.assertEqual(message["From"].addresses[0].addr_spec, self.sender)
        self.assertEqual(message.get_content_type(), "text/plain")
        self.assertNotRegex(message.get_content(), r"https?://|\d{6}")
        self.assertFalse(message.is_multipart())
        self.assertNotIn(self.secret.encode(), raw)
        for header in ("Cc", "Bcc", "Reply-To", "Disposition-Notification-To"):
            self.assertIsNone(message[header])

    def test_no_consent_no_login(self):
        self.assertEqual(self.attempt(entries=[self.sender, self.target, "no"])[0], 2)
        self.factory.assert_not_called()

    def test_header_injection_multiple_recipients_and_other_domains(self):
        for bad in ("a@qq.com\r\nBcc: b@qq.com", "c@qq.com,d@qq.com", "a@foo.test",
                    "a@qq.com.invalid", "a..b@qq.com", "bad", "a.@qq.com"):
            with self.subTest(bad=bad):
                self.assertEqual(self.attempt(entries=[self.sender, bad, "SEND", self.secret])[0], 1)
        self.factory.assert_not_called()

    def test_bad_cert_no_login(self):
        self.factory.side_effect = ssl.SSLCertVerificationError(self.secret)
        self.assertEqual(self.attempt()[0], 1)
        self.client.auth.assert_not_called()
        self.client.data.assert_not_called()

    def test_wrong_server_no_auth(self):
        self.client.esmtp_features["auth"] = "PLAIN"
        self.assertEqual(self.attempt()[0], 1)
        self.client.auth.assert_not_called()

    def test_failed_auth_no_fallback_or_data(self):
        self.client.auth.side_effect = smtplib.SMTPAuthenticationError(535, b"private-response")
        self.assertEqual(self.attempt()[0], 1)
        self.client.auth.assert_called_once()
        self.assertIsNone(self.client.password)
        self.client.mail.assert_not_called()
        self.client.data.assert_not_called()

    def test_refused_recipient_no_data(self):
        self.client.rcpt.return_value = (550, b"private-response")
        self.assertEqual(self.attempt()[0], 1)
        self.client.data.assert_not_called()

    def test_unconfirmed_delivery_and_cleanup_do_not_retry(self):
        self.client.data.side_effect = smtplib.SMTPServerDisconnected("private-response")
        self.client.quit.side_effect = TimeoutError(self.secret)
        self.assertEqual(self.attempt()[0], 3)
        self.client.data.assert_called_once()
        self.client.close.assert_called_once()

    def test_quit_failure_cannot_invalidate_accepted_message(self):
        self.client.quit.side_effect = OSError(self.secret)
        self.assertEqual(self.attempt()[0], 0)
        self.client.data.assert_called_once()
        self.client.close.assert_called_once()

    def test_explicit_negative_response_is_not_retried(self):
        self.client.data.return_value = (451, b"private-response")
        self.assertEqual(self.attempt()[0], 1)
        self.client.data.assert_called_once()

    def test_unsafe_environment_stops_before_reading_account(self):
        with patch.dict(qq_smtp.os.environ, {"SSLKEYLOGFILE": "never-write-this"}):
            result, _, prompt = self.attempt()
        self.assertEqual(result, 1)
        prompt.assert_not_called()
        self.factory.assert_not_called()

    def test_arguments_never_echo_personal_values_or_start_network(self):
        for extra in (["--login", self.secret], ["--send-one", self.target],
                      ["--login", "--send-one"], ["--send"]):
            output = io.StringIO()
            with patch.object(qq_smtp.sys, "argv", ["qq_smtp.py", *extra]), \
                    contextlib.redirect_stderr(output), self.assertRaises(SystemExit) as raised:
                qq_smtp.main()
            self.assertEqual(raised.exception.code, 2)
            self.assertNotIn(self.secret, output.getvalue())
            self.assertNotIn(self.target, output.getvalue())
        self.factory.assert_not_called()

    def test_piped_secret_is_refused(self):
        with patch.object(qq_smtp.sys, "stdin", io.StringIO(self.secret)), \
                patch.object(qq_smtp.getpass, "getpass") as read_hidden:
            with self.assertRaises(ValueError):
                qq_smtp.hidden("测试")
            read_hidden.assert_not_called()


if __name__ == "__main__":
    unittest.main()
