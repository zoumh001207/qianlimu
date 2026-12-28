"""Linux 部署工具的本地单元测试。所有容器调用均由替身处理，不启动真实服务。"""
from contextlib import redirect_stdout
import gzip
import io
import json
import os
from pathlib import Path
import secrets
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "deploy"))
import backup
import upgrade
import preview_mailbox
import rehearse_upgrade as rehearsal


class TestMailboxReader(unittest.TestCase):
    name = "qlm-01234567-89ab-4def-b012-34567890abcd.mail"
    template = "收件人 demo@qianlimu.test\n千里目远程桌面 · {0}\n您正在{0}。\n\n验证码为 001234\n"

    def test_supported_purposes(self):
        for action in ("注册或登录千里目", "为当前账号绑定邮箱", "永久注销千里目账号", "重新验证千里目账号",
                       "更换千里目登录邮箱并验证原邮箱", "更换千里目登录邮箱并验证新邮箱", "设置或重置千里目账号登录密码", "找回千里目账号密码"):
            with patch.object(preview_mailbox, "account", return_value=self.template.format(action)):
                self.assertEqual(preview_mailbox.read_message(self.name), ("demo@qianlimu.test", action, "001234"))

    def test_unrelated_messages_and_file_names_not_shown(self):
        message = self.template.format("注册或登录千里目")
        for text in (self.template.format("未知用途"), message.replace(".test", ".example"),
                     message.replace("001234", "0012345"), message.replace("您正在注册", "您正在更换"),
                     "任意内容\n" + message, "空白"):
            with patch.object(preview_mailbox, "account", return_value=text):
                self.assertIsNone(preview_mailbox.read_message(self.name))
        with patch.object(preview_mailbox, "account") as command:
            self.assertIsNone(preview_mailbox.read_message("../" + self.name))
            command.assert_not_called()


class EncryptedBackupTests(unittest.TestCase):
    def test_restore_uses_production_foreign_key_collation(self):
        ident = "4" * 64
        with patch.object(backup, "command", side_effect=[ident.encode(), b"1\n", b""]) as command, \
                patch.object(backup, "temporary_exists", return_value=True):
            with backup.isolated_mysql() as (container, _):
                self.assertEqual(container, ident)
        launch = command.call_args_list[0].args[0]
        self.assertIn("--network=none", launch)
        template = (Path(backup.__file__).parent / "compose.yaml").read_text(encoding="utf8")
        for option in ("--character-set-server=utf8mb4", "--collation-server=utf8mb4_bin"):
            self.assertIn(option, launch)
            self.assertIn(option, template)

    def test_separate_nonces_secret_and_integrity(self):
        key = secrets.token_bytes(32)
        content = ("模拟备份" * 100).encode("utf-8")
        a, b = backup.seal(content, key), backup.seal(content, key)
        self.assertNotEqual(a, b)
        self.assertNotIn(content[:36], a)
        self.assertEqual(backup.unseal(a, key), content)
        wrong = bytearray(a)
        wrong[-1] ^= 128
        for blob in (a[:-10], bytes(wrong), b"test", b"fake" + a):
            with self.assertRaises(ValueError):
                backup.unseal(blob, key)
        with self.assertRaises(ValueError):
            backup.unseal(a, secrets.token_bytes(32))

    def test_size_limits_apply_before_and_after_decompression(self):
        key = secrets.token_bytes(32)
        with patch.object(backup, "LIMIT", 1024):
            for size in (0, 1025):
                with self.assertRaises(ValueError):
                    backup.seal(b"x" * size, key)
            nonce = secrets.token_bytes(12)
            encrypted = backup.AESGCM(key).encrypt(nonce, gzip.compress(b"x" * 2048), backup.MAGIC)
            with self.assertRaises(ValueError):
                backup.unseal(backup.MAGIC + nonce + encrypted, key)

    def test_no_unreviewed_tables_or_ephemeral_data(self):
        legacy = backup.DURABLE | backup.EPHEMERAL | backup.OPTIONAL
        tables = legacy | backup.COMPUTERS
        result = b"\n".join(t.encode("ascii") for t in tables)
        with patch.object(backup, "command", return_value=result):
            self.assertEqual(backup.tables_in_project(), tables)
        self.assertTrue(backup.known_tables(legacy))
        for name in backup.COMPUTERS:
            self.assertFalse(backup.known_tables(legacy | {name}))
        for bad in (result + b"\nother", b"qlm_user"):
            with patch.object(backup, "command", return_value=bad):
                with self.assertRaises(ValueError):
                    backup.tables_in_project()
        with tempfile.TemporaryDirectory() as tmp:
            with patch.object(backup, "tables_in_project", return_value=tables), \
                    patch.object(backup, "dump", side_effect=[b"schema", b"durable"]) as dump:
                with redirect_stdout(io.StringIO()):
                    backup.create(Path(tmp), secrets.token_bytes(32))
                schema = dump.call_args_list[0].args[0]
                items = dump.call_args_list[1].args[0]
                for name in backup.TRANSIENT:
                    self.assertIn(name, schema)
                    self.assertNotIn(name, items)
                for name in backup.DURABLE | backup.OPTIONAL | {"qlm_computer"}:
                    self.assertIn(name, items)

    def test_dump_has_deadline_before_eof_and_caps_streams(self):
        def run(program, timeout=3):
            return backup.dump([sys.executable, "-B", "-c", program], timeout=timeout)
        self.assertEqual(run("print('schema')"), b"schema\n")
        for data in ("", "print('sample', flush=True); "):
            with self.assertRaisesRegex(RuntimeError, "导出超时"):
                run("import time; " + data + "time.sleep(12)", timeout=0.3)
        with patch.object(backup, "LIMIT", 1024):
            with self.assertRaises(ValueError):
                run("print('x' * 1024)")
        with self.assertRaisesRegex(RuntimeError, "导出失败"):
            run("print('partial'); raise SystemExit(5)")

    def test_restore_requires_empty_sessions_valid_migrations_and_account_links(self):
        names = backup.DURABLE | backup.EPHEMERAL | backup.OPTIONAL | backup.COMPUTERS
        tables = "\n".join(sorted(names)).encode("ascii")
        expected = len(backup.TRANSIENT) + 9
        clean = [b"0"] * expected
        with patch.object(backup, "command", side_effect=[tables, b"\n".join(clean)]) as command:
            self.assertEqual(backup.check_restored(["mock"]), len(names))
            queries = command.call_args_list[-1].kwargs["input"]
            self.assertIn(b"LEFT JOIN qlm_identity", queries)
            self.assertIn(b"LEFT JOIN qlm_user_agreement", queries)
            self.assertIn(b"SELECT COUNT(*) FROM qlm_computer_status", queries)
            self.assertIn(b"LEFT JOIN qlm_device", queries)
        legacy = "\n".join(sorted(names - backup.COMPUTERS)).encode("ascii")
        with patch.object(backup, "command", side_effect=[legacy, b"\n".join(clean[:-2])]):
            self.assertEqual(backup.check_restored(["mock"]), len(names) - 2)
        for index in range(expected):
            values = list(clean)
            values[index] = b"1"
            with patch.object(backup, "command", side_effect=[tables, b"\n".join(values)]), \
                    self.assertRaisesRegex(RuntimeError, "账号归属"):
                backup.check_restored(["mock"])
        with patch.object(backup, "command", return_value=tables + b"\nunknown"), self.assertRaises(RuntimeError):
            backup.check_restored(["mock"])

    def test_backup_read_rejects_linked_and_special_files(self):
        with tempfile.TemporaryDirectory() as tmp:
            value = Path(tmp, "data")
            backup.private_write(value, b"abc")
            pair = Path(tmp, "link")
            os.link(value, pair)
            for file in (value, pair, Path(tmp)):
                with self.assertRaises(ValueError):
                    backup.safe_file(file, 1024)
            fifo = Path(tmp, "queue")
            os.mkfifo(fifo, 0o600)
            with self.assertRaises(ValueError):
                backup.safe_file(fifo, 1024)
            incomplete = Path(tmp, "partial")
            with patch.object(backup.os, "fsync", side_effect=OSError("模拟写入异常")), self.assertRaises(OSError):
                backup.private_write(incomplete, b"abc")
            self.assertFalse(incomplete.exists())

    def test_environment_is_scoped_to_local_docker(self):
        injected = {"COMPOSE_FILE":"other.yaml", "DOCKER_CONTEXT":"other", "DOCKER_HOST":"fake",
                    "QLM_DB_PASSWORD":"not-used", "MYSQL_ROOT_PASSWORD":"unused"}
        with patch.dict(os.environ, injected, clear=True):
            self.assertEqual(upgrade.docker_environment(), {"DOCKER_HOST":"unix:///var/run/docker.sock"})
        self.assertIn(str(upgrade.ROOT / "compose.yaml"), backup.COMPOSE)
        self.assertIn(str(upgrade.ROOT / ".env"), backup.COMPOSE)

    def test_backup_paths_remain_private(self):
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp, "data")
            backup.private_write(file, b"abc")
            self.assertEqual(backup.safe_file(file, 3), b"abc")
            with self.assertRaises(FileExistsError):
                backup.private_write(file, b"override")
            link = Path(tmp, "link")
            link.symlink_to(file)
            with self.assertRaises(ValueError):
                backup.safe_file(link, 3)
            with self.assertRaises(ValueError):
                backup.safe_file(file, 2)
            file.chmod(0o640)
            with self.assertRaises(ValueError):
                backup.safe_file(file, 3)


class RehearsalTests(unittest.TestCase):
    def test_upgrade_preserves_logins_with_only_known_profile_additions(self):
        older = {"userId":"demo", "deviceLabel":"升级演练", "expiresAt":1000, "nickname":"测试"}
        original = {**older, "avatar":"", "passwordSet":False}
        current = {**original, "avatarRevision":"a" * 64}
        for baseline in (older, original, current):
            self.assertTrue(rehearsal.same_client_login(baseline, current))
            for changed in ({"avatar":"avatar-1"}, {"passwordSet":True}, {"expiresAt":900},
                            {"avatarRevision":"无效"}, {"deviceLabel":"别的设备"}, {"email":"其他字段"}):
                self.assertFalse(rehearsal.same_client_login(baseline, {**current, **changed}))
        self.assertFalse(rehearsal.same_client_login(current, {**current, "avatarRevision":"b" * 64}))

    def test_only_verified_staged_names_and_compatible_schema(self):
        root = Path("/example")
        self.assertEqual(rehearsal.candidate(root, "release.jar"), root / "stage/release.jar")
        for name in ("../release.jar", "/app.jar", "s/a.jar", "-test.jar", "a.jar.zip", "x.jar\n", "."):
            with self.assertRaises(RuntimeError):
                rehearsal.candidate(root, name)
        migrations = Path(__file__).resolve().parents[1] / "src/main/resources/db/migration"
        actual = {file.name: upgrade.digest(file) for file in migrations.glob("*.sql")}
        for name, digest in upgrade.ADDITIVE.items():
            self.assertEqual(actual[name], digest)
        self.assertEqual(set(actual), set(rehearsal.MIGRATIONS))
        for count in range(3, len(rehearsal.MIGRATIONS) + 1):
            previous = {k: actual[k] for k in rehearsal.MIGRATIONS[:count]}
            rehearsal.compatible(previous, actual)
            self.assertEqual(upgrade.compatible(previous, actual), list(rehearsal.MIGRATIONS[count:]))
        old = {k: v for k, v in actual.items() if not k.startswith("V7__")}
        gap = {k: v for k, v in actual.items() if not k.startswith("V5__")}
        with self.assertRaises(upgrade.Refused):
            upgrade.compatible(old, {**actual, "V7__client_profile.sql": "modified"})
        for before, after in ((old, old), ({}, actual), (old, {**actual, "V1__account.sql": "modified"}),
                              (gap, actual), (old, gap), (actual, old),
                              (actual, {**actual, "V6__user_status.sql": "modified"}),
                              (old, {**actual, "V8__unexpected.sql": "new"})):
            with self.assertRaises(RuntimeError):
                rehearsal.compatible(before, after)

    def test_verified_rollback_is_selected_by_digest_only(self):
        root = Path("/example")
        current, previous = "a" * 64, "b" * 64
        archived = root / "stage" / ("rollback-" + previous + ".jar")
        with patch.object(upgrade,"inspect_jar") as inspect, patch.object(upgrade,"owned") as owned, \
                patch.object(upgrade,"digest",return_value=previous) as digest:
            self.assertEqual(rehearsal.baseline(upgrade,root,current,None),(upgrade.ACTIVE,current))
            inspect.assert_called_once_with(upgrade.ACTIVE,current)
            for text in ("", "b"*63, "../x.jar", previous+"\n", "z"*64):
                with self.assertRaises(RuntimeError):
                    rehearsal.baseline(upgrade,root,current,text)
            owned.assert_not_called()
            self.assertEqual(rehearsal.baseline(upgrade,root,current,previous),(archived,previous))
            owned.assert_called_once_with(archived,private=True)
            digest.return_value = current
            with self.assertRaisesRegex(RuntimeError,"摘要不符"):
                rehearsal.baseline(upgrade,root,current,previous)

    def test_waiting_session_cannot_be_extended_during_downgrade(self):
        waiting = {"id":"one", "expiresAt":130000, "pendingReceipt":True}
        snapshot = {"sessions":[waiting],"serverTime":10000}
        self.assertEqual(rehearsal.verify_waiting(snapshot,waiting),120000)
        legacy = {"id":"one","expiresAt":130000}
        self.assertEqual(rehearsal.verify_waiting({"sessions":[legacy],"serverTime":50000},waiting),80000)
        expired = {"sessions":[],"serverTime":130001}
        self.assertEqual(rehearsal.verify_waiting(expired,waiting),0)
        for changed in ([], [waiting, waiting], [{**waiting,"expiresAt":130001}],
                        [{**waiting,"pendingReceipt":False}]):
            with self.assertRaises(RuntimeError):
                rehearsal.verify_waiting({**snapshot,"sessions":changed}, waiting)
        with self.assertRaises(RuntimeError):
            rehearsal.verify_waiting({**snapshot,"serverTime":9999}, waiting)

    def test_expiry_rehearsal_accepts_only_explicit_unauthorized_result(self):
        with patch.object(backup,"command") as command:
            client = rehearsal.Client(command, "a"*64)
            command.return_value = b"HTTP/1.1 401 Unauthorized\r\n\r\n{}"
            self.assertEqual(client.request("client/me",token="a"*43,expected=401),({},None))
            with self.assertRaises(RuntimeError):
                client.request("client/me", token="a"*43)
            for head in (b"200 OK", b"4010 Fake", b"302 Found", b"500 Internal Server Error"):
                command.return_value = b"HTTP/1.1 " + head + b"\r\n\r\n{}"
                with self.assertRaises(RuntimeError):
                    client.request("client/me",token="a"*43,expected=401)

    def test_no_network_or_unknown_container_may_be_used(self):
        ident = "a" * 64
        with patch.object(backup, "command") as command:
            for invalid in ("", "a" * 12, "qianlimu", "a" * 64 + "\n"):
                with self.assertRaises(RuntimeError):
                    rehearsal.isolated(command, invalid)
                with self.assertRaises(RuntimeError):
                    rehearsal.running(command, invalid)
            command.assert_not_called()
            for info in (b"other none", b"restore-check host", b"restore-check bridge"):
                command.return_value = info
                with self.assertRaises(RuntimeError):
                    rehearsal.isolated(command, ident)
            command.return_value = b"restore-check none\n"
            rehearsal.isolated(command, ident)
            command.return_value = (ident + "\n").encode()
            self.assertTrue(rehearsal.running(command, ident))
            self.assertIn("label=" + rehearsal.LABEL, command.call_args.args[0])

    def test_curl_credentials_only_go_through_stdin_and_refuse_redirects(self):
        sample = secrets.token_urlsafe(32)
        success = b"HTTP/1.1 200 OK\r\nSet-Cookie: qlm_local=" + sample.encode() + b"; HttpOnly\r\n\r\n{}"
        with patch.object(backup, "command", return_value=success) as command:
            client = rehearsal.Client(command, "a" * 64)
            result, cookie = client.request("email/login", {"code": "888555"})
            self.assertEqual(result, {})
            self.assertEqual(cookie, sample)
            self.assertNotIn("888555", str(command.call_args.args))
            self.assertIn(b"888555", command.call_args.kwargs["input"])
            client.request("me", cookie=cookie)
            self.assertNotIn(sample, str(command.call_args.args))
            self.assertIn(sample.encode(), command.call_args.kwargs["input"])
            self.assertIn("--noproxy", command.call_args.args[0])
            self.assertNotIn("--location", command.call_args.args[0])
            with self.assertRaises(RuntimeError):
                client.request("client/me", cookie=cookie, token=cookie)
            with self.assertRaises(RuntimeError):
                client.request("client/me", token="untrusted\r\n")
            command.return_value = b"HTTP/1.1 302 Found\r\nLocation: https://example.invalid/\r\n\r\n"
            with self.assertRaises(RuntimeError):
                client.request("config")


class UpgradeTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.live = self.root / "qianlimu-account.jar"
        self.stage = self.root / "stage"
        self.stage.mkdir(mode=0o700)
        self.next = self.stage / "release.jar"
        self.old = self.write(self.live, 1)
        self.new = self.write(self.next, 2)
        self.enterContext(patch.multiple(upgrade, ROOT=self.root, ACTIVE=self.live, STAGE=self.stage))
        self.shell = self.enterContext(patch.object(upgrade, "run", return_value="qianlimu-20261213T000000Z-12345678.qlmbak"))
        self.enterContext(redirect_stdout(io.StringIO()))

    def write(self, path, build):
        with ZipFile(path, "w") as jar:
            jar.writestr(upgrade.APP, bytes([build]))
            jar.writestr(upgrade.SCHEMA + "V1__start.sql", b"example")
        path.chmod(0o600)
        return upgrade.digest(path)

    def test_fingerprint_and_migrations(self):
        current = upgrade.inspect_jar(self.live, self.old)
        other = upgrade.inspect_jar(self.next, self.new)
        self.assertEqual(upgrade.compatible(current, other), [])
        self.assertEqual(upgrade.compatible(current, {**other, **upgrade.ADDITIVE}), list(upgrade.ADDITIVE))
        for bad in ({}, {"V1__start.sql": "edited"}, {**other, "V4__change.sql":"unknown"}):
            with self.assertRaises(upgrade.Refused):
                upgrade.compatible(current, bad)
        with self.assertRaises(upgrade.Refused):
            upgrade.inspect_jar(self.next, self.old)
        link = self.stage / "link.jar"
        link.symlink_to(self.next)
        with self.assertRaises(upgrade.Refused):
            upgrade.inspect_jar(link, self.new)
        self.shell.assert_not_called()

    def test_unchanged_on_failed_backup_or_digest_mismatch(self):
        for result, desired in (("invalid", self.new), ("qianlimu-20261213T000000Z-12345678.qlmbak", "0" * 64)):
            self.shell.return_value = result
            with patch.object(upgrade, "recreate") as start, self.assertRaises(upgrade.Refused):
                upgrade.upgrade(self.next, self.old, desired, "db")
            self.assertEqual(upgrade.digest(self.live), self.old)
            start.assert_not_called()
            self.assertFalse(list(self.root.glob(".qlm-jar-*")))

    def test_success_saves_previous_package(self):
        with patch.object(upgrade, "recreate") as start:
            upgrade.upgrade(self.next, self.old, self.new, "db")
            start.assert_called_once_with(self.new, "db")
        self.assertEqual(upgrade.digest(self.live), self.new)
        archive = self.stage / ("rollback-" + self.old + ".jar")
        self.assertEqual(upgrade.digest(archive), self.old)
        self.assertEqual(archive.stat().st_mode & 0o777, 0o600)
        self.assertEqual(self.live.stat().st_mode & 0o777, 0o644)

    def test_health_failure_restores_previous_application_only(self):
        with patch.object(upgrade, "recreate", side_effect=[upgrade.Refused("模拟故障"), None]) as start:
            with self.assertRaisesRegex(upgrade.Refused, "已恢复原应用"):
                upgrade.upgrade(self.next, self.old, self.new, "db")
            self.assertEqual(start.call_args_list[0].args, (self.new, "db"))
            self.assertEqual(start.call_args_list[1].args, (self.old, "db"))
        self.assertEqual(upgrade.digest(self.live), self.old)
        self.assertEqual(self.shell.call_count, 1)

    def test_reject_unexpected_bindings_or_other_projects(self):
        key = "a" * 64
        declaration = "qianlimu\naccount\n" + str(self.root) + "\nhealthy\n"
        ports = {"18581/tcp":[{"HostIp":"127.0.0.1","HostPort":"18581"}]}
        self.shell.side_effect = [key, declaration + json.dumps(ports)]
        self.assertEqual(upgrade.container("account"), (key, "healthy"))
        for scenario in [declaration.replace("qianlimu", "other") + json.dumps(ports),
                         declaration + json.dumps(ports).replace("127.0.0.1", "0.0.0.0")]:
            self.shell.side_effect = [key, scenario]
            with self.assertRaises(upgrade.Refused):
                upgrade.container("account")

    def test_project_lock(self):
        with upgrade.exclusive():
            with self.assertRaises(upgrade.Refused), upgrade.exclusive():
                self.fail("不可同时升级")
        with upgrade.exclusive():
            self.assertTrue((self.root / "upgrade.lock").is_file())


if __name__ == "__main__":
    if not sys.platform.startswith("linux"):
        sys.exit("请在 Linux 项目环境中运行部署测试")
    unittest.main()
