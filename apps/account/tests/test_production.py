"""验证千里目正式配置工具，不连接网络或真实邮箱、微信，容器操作均为替身。"""
from contextlib import redirect_stderr, redirect_stdout
import copy
import getpass
import io
import json
import os
from pathlib import Path
import secrets
import sys
import tempfile
import unittest
from unittest.mock import patch
import warnings

DEPLOY = Path(__file__).resolve().parents[1] / "deploy"
sys.path.insert(0, str(DEPLOY))
import production as prod
import upgrade


def resend_key():
    return "re_" + secrets.token_hex(17)[:33]


def resolved(values):
    # 这里模拟 docker compose config 对测试输入的展开，真实展开另由服务器上的 rehearse 验证。
    env = {k: v for k, v in values.items() if k not in {"QLM_DB_ROOT", "QLM_AUTHORITY"}}
    env.update(QLM_DB_USER="qianlimu", QLM_DB_URL="jdbc:mysql://db:3306/qianlimu?sslMode=REQUIRED")
    db = {"MYSQL_DATABASE": "qianlimu", "MYSQL_USER": "qianlimu", "MYSQL_PASSWORD": values["QLM_DB_PASSWORD"],
          "MYSQL_ROOT_PASSWORD": values["QLM_DB_ROOT"]}
    return {"services": {"account": {"environment": env, "healthcheck": {"test": ["Host: " + values["QLM_AUTHORITY"]]},
                                       "networks": {"front": None, "data": None}},
                         "db": {"environment": db, "image": "mysql:8.4", "networks": {"data": None},
                                "volumes": [{"type": "volume", "source": "account-data", "target": "/var/lib/mysql"}]}},
            "volumes": {"account-data": {"name": "qianlimu-live_account-data"}},
            "networks": {"data": {"internal": True, "name": "qianlimu-live_data"},
                         "front": {"name": "qianlimu-live_front"}}}


class ProductionTest(unittest.TestCase):
    def setUp(self):
        self.workspace = tempfile.TemporaryDirectory()
        self.addCleanup(self.workspace.cleanup)
        self.root = Path(self.workspace.name) / "account-live"
        self.root.mkdir(mode=0o700)
        self.env = self.root / ".env"
        for obj, key, val in ((prod, "ROOT", self.root), (prod, "ENV", self.env),
                              (upgrade, "ROOT", self.root), (upgrade, "PROJECT", "qianlimu-live"),
                              (upgrade, "LIVE", True), (upgrade, "PUBLISHED", "18582")):
            p = patch.object(obj, key, val)
            p.start()
            self.addCleanup(p.stop)
        self.common = prod.initial("Id.Qianlimu.CN", "测试服务主体", "contact@example.invalid")
        self.qq = prod.with_qq(self.common, "mailbox-test@qq.com", secrets.token_hex(12))
        self.wx = prod.with_wechat(self.common, "wx" + secrets.token_hex(8), secrets.token_hex(16))
        self.both = prod.with_wechat(self.qq, self.wx["QLM_WECHAT_ID"], self.wx["QLM_WECHAT_SECRET"])

    def test_isolated_template(self):
        preview = (DEPLOY / "compose.yaml").read_text(encoding="utf8")
        live = prod.render_compose(preview)
        self.assertTrue(live.startswith("name: qianlimu-live\n"))
        self.assertIn("127.0.0.1:18582:18581", live)
        self.assertNotIn("127.0.0.1:18581:18581", live)
        self.assertNotIn("QLM_OUTBOX", live)
        self.assertIn("QLM_AUTHORITY:?", live)
        self.assertIn("QLM_RTC_INDEX: /run/qlm-rtc/online", live)
        self.assertIn("source: ./rtc-presence", live)
        self.assertIn("create_host_path: false", live)
        self.assertNotIn("rtc-presence", preview)
        self.assertIn("QLM_ORIGIN:?", live)
        with self.assertRaises(upgrade.Refused):
            prod.render_compose(live)
        with self.assertRaises(upgrade.Refused):
            prod.render_compose(preview.replace("127.0.0.1:18581", "0.0.0.0:18581"))

    def test_index_only_allows_the_read_only_live_directory(self):
        jar = {"type":"bind", "read_only":True, "source":str(upgrade.ACTIVE), "target":"/app/qianlimu.jar"}
        index = {"type":"bind", "read_only":True, "source":str(self.root / "rtc-presence"), "target":"/run/qlm-rtc"}
        path = "/run/qlm-rtc/online"
        upgrade.verify_app_mounts([jar], None)
        upgrade.verify_app_mounts([index, jar], path)
        for mounts, value in (([jar], path), ([jar,index], None), ([jar,index], "/tmp/online"),
                              ([jar,index,index], path), ([index,index], path), ([jar,dict(index,read_only=False)], path),
                              ([jar,dict(index,source="/opt/qianlimu/rtc")], path), ([jar,dict(index,type="volume")], path)):
            with self.assertRaises(upgrade.Refused):
                upgrade.verify_app_mounts(mounts, value)
        with patch.object(upgrade, "LIVE", False), self.assertRaises(upgrade.Refused):
            upgrade.verify_app_mounts([jar,index], path)

    @unittest.skipUnless(sys.platform.startswith("linux"), "摘要目录权限和归属检查适用于 Linux")
    def test_index_directory_rejects_wrong_permissions_and_links(self):
        with patch.object(upgrade.os, "geteuid", return_value=0):
            wrong = self.root / "rtc-presence"
            wrong.mkdir(mode=0o700)
            with self.assertRaises(upgrade.Refused):
                upgrade.check_index_directory(create=True)
            self.assertEqual(wrong.stat().st_mode & 0o777, 0o700)
            wrong.rmdir()
            wrong.symlink_to(self.root)
            with self.assertRaises(upgrade.Refused):
                upgrade.check_index_directory(create=True)

    def test_real_hostname_required(self):
        self.assertEqual(self.common["QLM_ORIGIN"], "https://id.qianlimu.cn")
        for name in ("localhost", "10.0.0.1", "127.1", "https://example.cn", "example.cn/path", "test.invalid",
                     "www.example.com", "id.a.test", "foo.0xff", "demo@site.cn", "abc..cn", "服务.cn", "[::1]", "x.cn:443"):
            with self.subTest(name=name), self.assertRaises(upgrade.Refused):
                prod.origin(name)
        with self.assertRaises(upgrade.Refused):
            prod.initial("id.qianlimu.cn", "", "user")
        with self.assertRaises(upgrade.Refused):
            prod.initial("id.qianlimu.cn", "user", "contact", "127.0.0.1, 127.0.0.2")

    def test_private_credential_handling(self):
        for x in ("x\nQLM_DB_ROOT=bad", "x'", "x\\", "$abc", " " * 2, "a\tb", "\x00", "a" * 321):
            with self.assertRaises(upgrade.Refused):
                prod.serialize(dict(self.qq, QLM_OPERATOR=x))
        for sender, code in (("x@foxmail.com", secrets.token_hex(10)), ("u@qq.com", "bad"),
                             ("<sender>@qq.com", secrets.token_hex(10)), ("x@qq.com", "!" * 18)):
            with self.assertRaises(upgrade.Refused):
                prod.with_qq(self.common, sender, code)
        with self.assertRaises(upgrade.Refused):
            prod.with_wechat(self.common, "bad", secrets.token_hex(12))
        with self.assertRaises(upgrade.Refused):
            prod.with_wechat(self.wx, "wx" + secrets.token_hex(8), secrets.token_hex(16))
        with self.assertRaises(upgrade.Refused):
            prod.with_qq(self.qq, "other@qq.com", secrets.token_hex(12))

    def test_no_noninteractive_or_echo_fallback(self):
        with patch.object(sys.stdin, "isatty", return_value=False), patch.object(getpass, "getpass") as read:
            with self.assertRaises(upgrade.Refused):
                prod.ask_secret("测试")
            read.assert_not_called()
        def unsafe(*args):
            warnings.warn("unsafe", getpass.GetPassWarning)
            return "unexpected"
        with patch.object(sys.stdin, "isatty", return_value=True), patch.object(sys.stderr, "isatty", return_value=True), \
             patch.object(getpass, "getpass", side_effect=unsafe), self.assertRaises(getpass.GetPassWarning):
            prod.ask_secret("测试")

    def test_independent_keys_and_strict_file(self):
        self.assertEqual(len({self.common[k] for k in ("QLM_SECRET", "QLM_DB_ROOT", "QLM_DB_PASSWORD")}), 3)
        self.assertNotEqual(self.common["QLM_SECRET"], prod.initial("id.qianlimu.cn", "a", "b")["QLM_SECRET"])
        raw = prod.serialize(self.both)
        self.assertEqual(prod.parse(raw), self.both)
        for data in (raw + b"EXTRA='X'\n", raw + raw, raw.replace(b"QLM_SECRET=", b""),
                     raw.replace(b"\n", b"\r\n"), raw + b"\n", b""):
            with self.assertRaises(upgrade.Refused):
                prod.parse(data)

    def test_all_modes_sanitize_output(self):
        modes = []

        def render(*, candidate):
            values = prod.parse(candidate.read_bytes())
            modes.append(prod.mode(values))
            return resolved(values)
        output = io.StringIO()
        with patch.object(upgrade, "settings_check", side_effect=render), redirect_stdout(output):
            prod.rehearse()
        self.assertCountEqual(modes, ("qq", "wechat", "both", "resend", "resend-wechat"))
        self.assertNotIn("qianlimu.invalid", output.getvalue())
        self.assertNotIn("@qq.com", output.getvalue())
        self.assertNotIn("re_", output.getvalue())
        self.assertFalse(list(self.root.iterdir()))
        for mode, values in (("qq", self.qq), ("wechat", self.wx), ("both", self.both)):
            with patch.object(upgrade, "settings_check", return_value=resolved(values)):
                self.assertEqual(prod.verify(values, None), mode)

    def test_resend_provider_uses_hidden_input_and_preserves_recipient_policy(self):
        sender, key = "no-reply@mail.qianlimu.cn", resend_key()
        for mode in ("resend", "resend-wechat"):
            output = io.StringIO()
            with self.subTest(mode=mode), patch("builtins.input", side_effect=[sender, self.wx["QLM_WECHAT_ID"]]), \
                 patch.object(prod, "ask_secret", side_effect=[key, self.wx["QLM_WECHAT_SECRET"]]), \
                 redirect_stdout(output), redirect_stderr(output):
                values = prod.provider(self.common, mode)
                base = self.common if mode == "resend" else self.wx
                self.assertEqual(values, dict(base, QLM_DELIVERY="smtp", QLM_QQ_ONLY="true",
                                              QLM_SMTP_HOST="smtp.resend.com", QLM_SMTP_PORT="2587",
                                              QLM_SMTP_USER="resend", QLM_SMTP_FROM=sender, QLM_SMTP_PASSWORD=key))
                with patch.object(upgrade, "settings_check", return_value=resolved(values)):
                    self.assertEqual(prod.verify(values, None), mode)
                self.assertNotIn(key, output.getvalue())
                self.assertNotIn(self.wx["QLM_WECHAT_SECRET"], output.getvalue())

    def test_resend_rejects_invalid_sender_and_key_without_disclosure(self):
        sender, key = "no-reply@mail.qianlimu.cn", resend_key()
        for bad in ("no-reply", "x@y@z.cn", "<x>@mail.qlm.cn", "x@127.0.0.1", "x@localhost", "x@mail.invalid",
                    "x@example.com", "x@mail..qlm.cn", "x@mail.qlm.cn\r\nBcc: attacker@qlm.cn"):
            with self.subTest(sender=bad):
                with self.assertRaises(upgrade.Refused) as exc:
                    prod.with_resend(self.common, bad, key)
                self.assertNotIn(key, str(exc.exception))
        for bad in ("", "re_short", key[3:], key + "\n", key + "$"):
            with self.assertRaises(upgrade.Refused) as exc:
                prod.with_resend(self.common, sender, bad)
            if bad:
                self.assertNotIn(bad, str(exc.exception))
        rehearsal = prod.with_resend(self.common, "x@mail.invalid", key, rehearsal=True)
        with patch.object(upgrade, "settings_check", return_value=resolved(rehearsal)):
            self.assertEqual(prod.verify(rehearsal, None, rehearsal=True), "resend")
            with self.assertRaises(upgrade.Refused):
                prod.verify(rehearsal, None)

    def test_resend_config_cannot_redirect_credentials(self):
        values = prod.with_resend(self.common, "no-reply@mail.qianlimu.cn", resend_key())
        # 回切 QQ 或手工修改配置时，不能把 Resend 密钥当作 QQ 授权码发送。
        key = values["QLM_SMTP_PASSWORD"]
        with self.assertRaises(upgrade.Refused):
            prod.with_qq(values, self.qq["QLM_SMTP_FROM"], key)
        wrong = dict(self.qq, QLM_SMTP_PASSWORD=key)
        with patch.object(upgrade, "settings_check", return_value=resolved(wrong)), self.assertRaises(upgrade.Refused):
            prod.verify(wrong, None)
        for field, replacement in (("QLM_SMTP_HOST", "smtp.qq.com"), ("QLM_SMTP_HOST", "smtp.resend.com.other.cn"),
                                   ("QLM_SMTP_USER", "other"), ("QLM_SMTP_PORT", "25"), ("QLM_QQ_ONLY", "no"),
                                   ("QLM_SMTP_PASSWORD", self.qq["QLM_SMTP_PASSWORD"])):
            bad = dict(values, **{field: replacement})
            with self.subTest(field=field), patch.object(upgrade, "settings_check", return_value=resolved(bad)):
                with self.assertRaises(upgrade.Refused) as exc:
                    prod.verify(bad, None)
                self.assertNotIn(bad["QLM_SMTP_PASSWORD"], str(exc.exception))

    def test_resend_migration_rotation_and_rollback(self):
        self.both["QLM_ADMIN_EMAILS"] = "first@qq.com,second@qq.com"
        def render(*, candidate):
            return resolved(prod.parse(candidate.read_bytes()))

        # 只替换 Linux 的权限和目录刷盘操作，读写临时配置仍走正式的检查和原子替换。
        with patch.object(upgrade, "settings_check", side_effect=render), patch.object(upgrade, "sync_dir"), \
             patch.object(upgrade, "owned", side_effect=lambda path, **kwargs: path.stat()):
            self.env.write_bytes(prod.serialize(self.both))
            sender = "no-reply@mail.qianlimu.cn"
            migrated = prod.with_resend(self.both, sender, resend_key())
            self.assertEqual(prod.save(migrated, self.both), "resend-wechat")
            self.assertEqual(prod.read_env(), migrated)
            self.assertTrue(self.env.read_bytes().endswith(b"QLM_ADMIN_EMAILS=first@qq.com,second@qq.com\n"))
            # 变更收件范围独立于发件凭据。原 QQ 用户、管理员和微信配置不能受影响。
            general = prod.with_recipients(migrated, "all")
            self.assertEqual(general, dict(migrated, QLM_QQ_ONLY="false"))
            self.assertEqual(prod.save(general, migrated), "resend-wechat")
            self.assertEqual(prod.read_env(), general)
            self.assertEqual(prod.with_resend(general, sender, resend_key())["QLM_QQ_ONLY"], "false")
            with self.assertRaises(upgrade.Refused):
                prod.save(dict(migrated, QLM_SMTP_PASSWORD=resend_key()), general)
            with self.assertRaises(upgrade.Refused):
                prod.with_recipients(self.both, "all")
            self.assertEqual(prod.save(prod.with_recipients(general, "qq"), general), "resend-wechat")
            self.assertEqual(prod.read_env(), migrated)
            for bad in (self.wx, dict(migrated, QLM_ADMIN_EMAILS="other@qq.com"),
                        {k:v for k,v in migrated.items() if k != "QLM_ADMIN_EMAILS"}):
                with self.assertRaises(upgrade.Refused):
                    prod.save(bad, migrated)
            rotated = prod.with_resend(migrated, sender, resend_key())
            self.assertEqual(prod.save(rotated, migrated), "resend-wechat")
            self.assertNotEqual(migrated["QLM_SMTP_PASSWORD"], rotated["QLM_SMTP_PASSWORD"])
            for change in ({"QLM_SMTP_FROM": "other@mail.qianlimu.cn"}, {"QLM_SECRET": secrets.token_urlsafe(48)},
                           {"QLM_DB_PASSWORD": secrets.token_hex(32)}, {"QLM_WECHAT_ID": "wx" + secrets.token_hex(8)}):
                with self.assertRaises(upgrade.Refused):
                    prod.save(dict(rotated, **change), rotated)
                self.assertEqual(prod.read_env(), rotated)
            rollback = prod.with_qq(rotated, self.qq["QLM_SMTP_FROM"], self.qq["QLM_SMTP_PASSWORD"])
            self.assertEqual(prod.save(rollback, rotated), "both")
            self.assertEqual(prod.read_env(), self.both)
            other = prod.with_qq(self.wx, "other@qq.com", secrets.token_hex(12))
            with self.assertRaises(upgrade.Refused):
                prod.save(other, rollback)
            self.assertEqual(list(self.root.iterdir()), [self.env])

    def test_legacy_admin_extension_is_optional_and_strict(self):
        base = prod.serialize(self.qq)
        line = b"QLM_ADMIN_EMAILS=a@qq.com\n"
        self.assertEqual(prod.serialize(prod.parse(base + line)), base + line)
        for raw in (line + base, base + line + line, base + b"QLM_ADMIN_EMAILS=admin#x\n",
                    base + b"QLM_ADMIN_EMAILS=a@qq.com\nADMIN=other\n"):
            with self.assertRaises(upgrade.Refused):
                prod.parse(raw)

    def test_invalid_settings_cannot_escape(self):
        for change in ({"QLM_DELIVERY":"outbox"}, {"QLM_QQ_ONLY":"false"}, {"QLM_SMTP_HOST":"other.qq.com"},
                       {"QLM_OPERATOR":self.both["QLM_WECHAT_SECRET"]}, {"QLM_DB_ROOT":self.both["QLM_SECRET"]}):
            values = dict(self.both, **change)
            with patch.object(upgrade, "settings_check", return_value=resolved(values)), self.assertRaises(upgrade.Refused) as exc:
                prod.verify(values, None)
            self.assertNotIn(self.both["QLM_WECHAT_SECRET"], str(exc.exception))
        with patch.object(upgrade, "settings_check", return_value=resolved(self.qq)), self.assertRaises(upgrade.Refused):
            prod.verify(self.both, None)

    def test_reject_other_volume_or_network(self):
        cfg = resolved(self.both)
        upgrade.verify_live_scope(cfg)
        for path, replacement in ((("volumes","account-data","name"), "qianlimu_account-data"),
                                  (("volumes","account-data","driver_opts"), {"device":"/opt"}),
                                  (("networks","data","internal"), False),
                                  (("networks","front","name"), "qianlimu_front"),
                                  (("services","db","network_mode"), "host"),
                                  (("services","account","privileged"), True),
                                  (("services","account","environment","QLM_DELIVERY"), "outbox")):
            bad = copy.deepcopy(cfg)
            key = bad
            for name in path[:-1]:
                key = key[name]
            key[path[-1]] = replacement
            with self.assertRaises(upgrade.Refused):
                upgrade.verify_live_scope(bad)

    def test_production_gateway(self):
        with patch.object(prod, "ROOT", DEPLOY):
            rendered = prod.gateway("login.qianlimu.cn")
            self.assertIn("server_name login.qianlimu.cn;", rendered)
            self.assertIn("proxy_pass http://127.0.0.1:18582;", rendered)
            self.assertIn("access_log off;", rendered)
            self.assertNotIn("18581", rendered)
            self.assertNotIn("@ACCOUNT_HOST@", rendered)
            self.assertNotIn(self.qq["QLM_SMTP_PASSWORD"], rendered)
            for wrong in ("id.example.com", "q.cn; return 200;", "q.cn:123", "q.cn/"):
                with self.assertRaises(upgrade.Refused):
                    prod.gateway(wrong)

    def test_existing_instances(self):
        database = "d" * 64
        application = "a" * 64
        db_mount = [{"Type":"volume", "Destination":"/var/lib/mysql", "Name":"qianlimu-live_account-data"}]
        app_mount = [{"Type":"bind", "Destination":"/app/qianlimu.jar", "Source":str(upgrade.ACTIVE), "RW":False}]
        bindings = {"18581/tcp":[{"HostIp":"127.0.0.1","HostPort":"18582"}]}
        base = [database + "\n" + application, f"{self.root}\ndb\nnull\n" + json.dumps(db_mount),
                f"{self.root}\naccount\n" + json.dumps(bindings) + "\n" + json.dumps(app_mount)]
        with patch.object(upgrade, "run", side_effect=base):
            self.assertEqual(prod.containers(), {"account": application, "db": database})
        app_mount.append({"Type":"bind","Destination":"/run/qlm-rtc","Source":str(self.root / "rtc-presence"),"RW":False})
        extended = base[:2] + [f"{self.root}\naccount\n" + json.dumps(bindings) + "\n" + json.dumps(app_mount)]
        with patch.object(upgrade, "run", side_effect=extended), patch.object(upgrade, "check_index_directory") as check:
            self.assertEqual(prod.containers(), {"account": application, "db": database})
            check.assert_called_once_with()
        with patch.object(upgrade, "run", side_effect=[s.replace("rtc-presence","other") for s in extended]), \
             self.assertRaises(upgrade.Refused):
            prod.containers()
        for original, replacement in ((str(self.root), "other"), ("qianlimu-live_", "qianlimu_"),
                                      ("127.0.0.1", "0.0.0.0"), ("18582", "18581"), ('"RW": false','"RW": true')):
            with patch.object(upgrade, "run", side_effect=[s.replace(original, replacement) for s in base]), \
                 self.assertRaises(upgrade.Refused):
                prod.containers()

    def test_start_checks_fresh_scope_or_retains_existing_database(self):
        target = {"account":"a" * 64, "db":"d" * 64}
        for existing in ({}, {"account":"b" * 64,"db":target["db"]}):
            with patch.object(upgrade, "local_project"), patch.object(prod, "read_env", return_value=self.both), \
                 patch.object(prod, "verify", return_value="both"), patch.object(prod, "fresh_project") as fresh, \
                 patch.object(prod, "containers", side_effect=[existing, target]), \
                 patch.object(upgrade, "run") as call, patch.object(upgrade, "digest", return_value="1"*64), \
                 patch.object(upgrade, "inspect_jar"), patch.object(upgrade, "recreate") as recreate, \
                 patch.object(upgrade, "container", return_value=(target["db"], "healthy")), \
                 patch.object(upgrade, "check_running", return_value=(target["account"], target["db"])), \
                 redirect_stdout(io.StringIO()):
                prod.start()
                self.assertIn("never", call.call_args.args[0])
                self.assertIn("--no-build", call.call_args.args[0])
                if existing:
                    recreate.assert_called_once_with("1"*64, target["db"])
                    fresh.assert_not_called()
                    self.assertIn("--no-recreate", call.call_args.args[0])
                    self.assertEqual("db", call.call_args.args[0][-1])
                else:
                    fresh.assert_called_once()
                    recreate.assert_not_called()

    def test_no_takeover(self):
        for index in range(3):
            with patch.object(upgrade, "run", side_effect=[""] * index + ["busy"]), self.assertRaises(upgrade.Refused):
                prod.fresh_project()

    def test_confirm_live_container(self):
        cid = "a" * 64
        data = f"qianlimu-live\naccount\n{self.root}\nhealthy\n"
        mapping = json.dumps({"18581/tcp": [{"HostIp":"127.0.0.1", "HostPort":"18582"}]})
        with patch.object(upgrade, "run", side_effect=[cid, data + mapping]):
            self.assertEqual(upgrade.container("account"), (cid, "healthy"))
        with patch.object(upgrade, "run", side_effect=[cid, data + mapping.replace("18582", "18581")]), \
             self.assertRaises(upgrade.Refused):
            upgrade.container("account")

    @unittest.skipUnless(sys.platform.startswith("linux"), "正式部署只在 Linux 环境落盘")
    def test_create_then_add_provider(self):
        def render(*, candidate):
            return resolved(prod.parse(candidate.read_bytes()))
        with patch.object(upgrade, "settings_check", side_effect=render):
            self.assertEqual(prod.save(self.qq), "qq")
            self.assertEqual(self.env.stat().st_mode & 0o777, 0o600)
            with self.assertRaises(FileExistsError):
                prod.save(self.wx)
            self.assertEqual(prod.read_env(), self.qq)
            self.assertEqual(prod.save(self.both, self.qq), "both")
            with self.assertRaises(upgrade.Refused):
                prod.save(dict(self.both, QLM_SECRET=secrets.token_urlsafe(48)), self.both)
            with self.assertRaises(upgrade.Refused):
                prod.save(self.both, self.qq)
            self.assertEqual(prod.read_env(), self.both)
        self.assertEqual(list(self.root.iterdir()), [self.env])

    @unittest.skipUnless(sys.platform.startswith("linux"), "私有目录和链接检查适用于 Linux")
    def test_failed_check_keeps_configuration(self):
        self.env.write_bytes(prod.serialize(self.qq))
        self.env.chmod(0o600)
        with patch.object(upgrade, "settings_check", side_effect=upgrade.Refused("预检失败")), self.assertRaises(upgrade.Refused):
            prod.save(self.both, self.qq)
        self.assertEqual(prod.read_env(), self.qq)
        self.assertFalse(list(self.root.glob(".candidate-*")))
        link = self.root / "link"
        os.link(self.env, link)
        with self.assertRaises(upgrade.Refused):
            prod.read_env()
        link.unlink()
        self.env.chmod(0o644)
        with self.assertRaises(upgrade.Refused):
            prod.read_env()


if __name__ == "__main__":
    unittest.main()
