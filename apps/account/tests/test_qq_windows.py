"""仅使用临时目录测试 Windows 凭据保护。既不读取真实设置，也不连接 QQ。"""
from contextlib import nullcontext
import os
from pathlib import Path
import secrets
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "windows"))
import qq_account as app


@unittest.skipUnless(os.name == "nt", "仅适用于 Windows 本机目录与 DPAPI")
class LocalAccountTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name) / "QianLiMu" / "QQAccount"
        self.root.mkdir(parents=True)
        self.profile = ["fixture-" + secrets.token_hex(8) + "@qq.com",
                        secrets.token_hex(12), secrets.token_hex(32), secrets.token_hex(32)]
        self.file = self.root / app.PROFILE

    def test_scope_and_exclusive_profile(self):
        with self.assertRaises(app.LocalError):
            app.private_directory(self.root.parent)
        app.private_directory(self.root)
        with app.exclusive(self.root):
            self.assertIsNone(app.load(self.root))
            with self.assertRaises(app.LocalError), app.exclusive(self.root):
                self.fail("其他进程不应取得相同的锁")
        with app.exclusive(self.root):
            app.save(self.root, self.profile)
        self.assertEqual(app.load(self.root), self.profile)

    def test_ciphertext_and_damage(self):
        app.save(self.root, self.profile)
        raw = self.file.read_bytes()
        for value in self.profile:
            self.assertNotIn(value.encode("ascii"), raw)
        self.assertEqual(app.load(self.root), self.profile)
        damaged = raw[:-1] + bytes([raw[-1] ^ 1])
        self.file.write_bytes(damaged)
        with self.assertRaises(app.LocalError):
            app.load(self.root)
        self.assertEqual(self.file.read_bytes(), damaged)

    def test_orphaned_database_is_not_overwritten(self):
        database = self.root / "account.mv.db"
        database.write_bytes(b"fixture")
        with self.assertRaises(app.LocalError):
            app.load(self.root)
        self.assertFalse(self.file.exists())
        self.assertEqual(database.read_bytes(), b"fixture")

    def test_refuses_hard_link(self):
        other = self.root.parent / "unrelated"
        other.write_bytes(b"fixture")
        os.link(other, self.file)
        with self.assertRaises(app.LocalError):
            app.private_directory(self.root)
        with self.assertRaises(app.LocalError), app.exclusive(self.root):
            self.fail("不能读取硬链接")
        self.assertEqual(other.read_bytes(), b"fixture")

    def configure(self, service):
        updated = ["second-" + secrets.token_hex(8) + "@qq.com", secrets.token_hex(16)]
        with patch.object(sys.stdin, "isatty", return_value=True), patch.object(sys.stderr, "isatty", return_value=True), \
                patch.object(app.getpass, "getpass", side_effect=updated), patch.object(app, "service", service), \
                patch("builtins.print"):
            app.configure(self.root, self.profile)
        return updated

    def test_rotate_sender_after_verification_preserves_keys(self):
        app.save(self.root, self.profile)
        checks = []
        def verify(root, values, *, check=False):
            self.assertTrue(check)
            self.assertEqual(app.load(root), self.profile)
            checks.append(values[:2])
            return nullcontext()
        updated = self.configure(verify)
        self.assertEqual(checks, [updated])
        self.assertEqual(app.load(self.root), updated + self.profile[2:])

    def test_failed_check_leaves_old_settings_intact(self):
        app.save(self.root, self.profile)
        before = self.file.read_bytes()
        def rejected(*args, **kwargs):
            raise app.LocalError("模拟登录失败")
        with self.assertRaises(app.LocalError):
            self.configure(rejected)
        self.assertEqual(self.file.read_bytes(), before)
        self.assertEqual(list(self.root.iterdir()), [self.file])

    def test_failed_replace_leaves_no_plain_or_temporary_files(self):
        app.save(self.root, self.profile)
        with patch.object(app.os, "replace", side_effect=PermissionError), self.assertRaises(PermissionError):
            app.save(self.root, self.profile)
        self.assertEqual(list(self.root.iterdir()), [self.file])
        self.assertEqual(app.load(self.root), self.profile)

    def test_no_plaintext_setup_through_redirected_input(self):
        with patch.object(sys.stdin, "isatty", return_value=False), patch.object(app.getpass, "getpass") as prompt, \
                patch.object(app, "service") as service, self.assertRaises(app.LocalError):
            app.configure(self.root, None)
        prompt.assert_not_called()
        service.assert_not_called()
        self.assertFalse(self.file.exists())

    def test_open_only_after_local_qq_checks(self):
        config = {"localQq": True, "qqOnly": True, "email": True, "wechat": False, "testMailbox": False}
        with patch.object(app.socket, "socket"), patch.object(app, "service"), patch("builtins.print"), \
                patch.object(app, "HTTPConnection") as http, patch.object(app.os, "startfile") as show, \
                patch("builtins.input", return_value="") as wait:
            response = http.return_value.getresponse.return_value
            response.status = 200
            for field in config:
                response.read.return_value = app.json.dumps({**config, field: not config[field]}).encode()
                with self.assertRaises(app.LocalError):
                    app.start(self.root, self.profile, open_page=True)
            show.assert_not_called()
            wait.assert_not_called()
            response.read.return_value = app.json.dumps(config).encode()
            app.start(self.root, self.profile, open_page=True)
            show.assert_called_once_with("http://127.0.0.1:18581/")
            wait.assert_called_once()

    def test_busy_port_does_not_create_database(self):
        with patch.object(app.socket, "socket") as socket, patch.object(app, "service") as service:
            socket.return_value.__enter__.return_value.bind.side_effect = OSError
            with self.assertRaisesRegex(app.LocalError, "18581"):
                app.start(self.root, self.profile, verify=True)
            service.assert_not_called()
        self.assertFalse((self.root / "account.mv.db").exists())

    def test_no_credentials_in_environment_or_arguments(self):
        with patch.dict(os.environ, {"QLM_SMTP_PASSWORD": self.profile[1], "SPRING_CONFIG_LOCATION": "file:bad",
                                    "JAVA_TOOL_OPTIONS": "-Dtest", "MAVEN_ARGS": "-X", "SSLKEYLOGFILE": "probe"}), \
                patch.object(app.shutil, "which", return_value=r"C:\test\mvn.cmd"):
            args, env = app.command(self.root, True)
        self.assertNotIn(self.profile[1], str(args))
        self.assertNotIn(self.profile[1], str(env))
        self.assertFalse({"SPRING_CONFIG_LOCATION", "JAVA_TOOL_OPTIONS", "MAVEN_ARGS", "SSLKEYLOGFILE"} & env.keys())
        self.assertIn("-Dspring-boot.run.arguments=--local-qq-check", args)
        self.assertNotIn("package", args)


if __name__ == "__main__":
    unittest.main()
