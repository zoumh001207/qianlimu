"""验证信令摘要不泄漏设备或凭据，失效时不延长在线状态。"""
import hashlib
import importlib.util
import os
from pathlib import Path
import sqlite3
import stat
import sys
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("presence", Path(__file__).resolve().parents[1] / "deploy/presence.py")
presence = importlib.util.module_from_spec(spec)
spec.loader.exec_module(presence)


class PresenceTest(unittest.TestCase):
    now = 1800000000000

    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = Path(directory.name) / "devices.sqlite"
        self.db = sqlite3.connect(self.path)
        self.addCleanup(self.db.close)
        self.db.executescript("""
            CREATE TABLE devices(device_id TEXT,login_public_key TEXT,password_hash TEXT);
            CREATE TABLE device_presence(device_id TEXT,online INTEGER);
            CREATE TABLE server_runtime(id INTEGER,last_seen_at INTEGER);
            INSERT INTO server_runtime VALUES(1,1800000000);
        """)
        for peer, key, online in [
            ("123456789", "ab"*32, 1), ("123456790", "ab"*32, 0), ("C-123456789", "ab"*32, 1),
            ("web-12345", "cd"*32, 1), ("123456791", "", 1), ("123456792", "XY"*32, 1),
        ]:
            self.db.execute("INSERT INTO devices VALUES(?,?,'do-not-publish')", (peer, key))
            self.db.execute("INSERT INTO device_presence VALUES(?,?)", (peer, online))
        self.db.commit()

    def test_only_verified_rows_are_eligible(self):
        digest = hashlib.sha256(("qianlimu-rtc-1:123456789:" + "ab"*32).encode()).hexdigest()
        self.assertEqual(presence.snapshot(self.path, self.now), f"{self.now}\n{digest}\n".encode())
        self.db.execute("UPDATE device_presence SET online=0")
        self.db.commit()
        self.assertEqual(presence.snapshot(self.path, self.now), f"{self.now}\n".encode())

    def test_oversize_sample_does_not_publish_a_partial_list(self):
        self.db.execute("INSERT INTO devices VALUES ('234567891',?,'do-not-publish')", ("aa"*32,))
        self.db.execute("INSERT INTO device_presence VALUES ('234567891',1)")
        self.db.commit()
        with patch.object(presence, "MAX_ROWS", 1), self.assertRaises(ValueError):
            presence.snapshot(self.path, self.now)

    @unittest.skipUnless(sys.platform == "linux" and os.geteuid() == 0, "仅 Linux 本地权限演练")
    def test_private_installation_and_atomic_publication(self):
        # 只在系统临时目录建立同结构的两份测试目录，不访问服务器或真实部署文件。
        base = self.path.parent
        root, account = base / "rtc", base / "account-live"
        output = account / "rtc-presence"
        for folder in (root, account, root / "state", root / "state/devices", output):
            folder.mkdir(mode=0o700)
        os.chown(root / "state/devices", 65532, 65532)
        (root / ".owner").write_text("qianlimu-rtc-v1")
        (account / ".owner").write_text("qianlimu-live-v1")
        for name in ("manage.py", "snapshot.py", "presence.py"):
            (root / name).touch(mode=0o600)
        with patch.object(presence, "ROOT", root), patch.object(presence, "OUTPUT", output), \
             patch.object(presence, "__file__", str(root / "presence.py")), patch.object(Path, "cwd", return_value=root):
            presence.check_installation()
            data = presence.snapshot(self.path, self.now)
            with self.assertRaises(ValueError):
                presence.publish(data)
            os.chown(output, 0, 10001)
            output.chmod(0o750)
            presence.publish(data)
            current = output / "online"
            self.assertEqual(current.stat().st_gid, 10001)
            self.assertEqual(stat.S_IMODE(current.stat().st_mode), 0o640)
            with current.open("rb") as previous:
                presence.publish(b"1800000005000\n")
                self.assertEqual(previous.read(), data)
                self.assertEqual(current.read_bytes(), b"1800000005000\n")
            self.assertEqual(list(output.iterdir()), [current])
            (account / ".owner").write_text("other")
            with self.assertRaises(ValueError):
                presence.check_installation()
            (account / ".owner").write_text("qianlimu-live-v1")
            (root / "manage.py").unlink()
            (root / "manage.py").symlink_to(root / "snapshot.py")
            with self.assertRaises(ValueError):
                presence.check_installation()

    def test_stale_future_or_missing_database_fails_closed(self):
        for delta in (30000, -3000):
            with self.assertRaises(ValueError):
                presence.snapshot(self.path, self.now + delta)
        missing = self.path.with_name("missing.sqlite")
        with self.assertRaises(sqlite3.Error):
            presence.snapshot(missing, self.now)
        self.assertFalse(missing.exists())


if __name__ == "__main__":
    unittest.main()
