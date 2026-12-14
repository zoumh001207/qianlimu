"""使用本机临时 SQLite 和随机密钥验证备份，测试不依赖真实设备库。"""
from contextlib import chdir, closing, redirect_stdout
import io
import os
from pathlib import Path
import sqlite3
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "deploy"))
if sys.platform == "linux":
    import snapshot as snap


@unittest.skipUnless(sys.platform == "linux", "部署检查在 Linux 运行")
class SnapshotTests(unittest.TestCase):
    def setUp(self):
        self.temp = self.enterContext(tempfile.TemporaryDirectory())
        self.enterContext(chdir(self.temp))
        self.enterContext(patch.object(snap, "DEVICE_UID", os.geteuid()))
        self.out = self.enterContext(redirect_stdout(io.StringIO()))
        snap.DEVICES.mkdir(mode=0o700, parents=True)
        snap.KEY.parent.mkdir(mode=0o700)
        self.file = snap.DEVICES / "fixture.db"
        self.db = self.enterContext(closing(sqlite3.connect(self.file)))
        self.assertEqual(self.db.execute("PRAGMA journal_mode=WAL").fetchone()[0], "wal")
        self.db.execute("PRAGMA wal_autocheckpoint=0")
        for name in snap.TABLES:
            self.db.execute(f"CREATE TABLE {name} (id INTEGER PRIMARY KEY, value TEXT)")
        self.db.execute("INSERT INTO devices VALUES(1,'temporary-device-data')")
        self.db.commit()

    def test_committed_wal_rows_are_included_and_uncommitted_rows_excluded(self):
        self.db.execute("INSERT INTO devices VALUES(2,'uncommitted')")
        data = snap.capture()
        self.assertEqual(data[18:20], b"\1\1")
        with closing(sqlite3.connect(":memory:")) as restored:
            restored.deserialize(data)
            self.assertEqual(restored.execute("SELECT * FROM devices").fetchall(), [(1, "temporary-device-data")])
        self.assertEqual(self.db.execute("PRAGMA journal_mode").fetchone()[0], "wal")
        self.assertTrue(self.db.in_transaction)

    def test_rehearsal_leaves_no_persistent_output(self):
        snap.create(False)
        self.assertFalse(snap.KEY.exists() or snap.BACKUPS.exists())
        self.assertNotIn("temporary-device-data", self.out.getvalue())

    def test_authenticated_blob_and_random_nonces(self):
        key = os.urandom(32)
        data = snap.capture()
        encrypted = snap.seal(data, key)
        self.assertNotEqual(encrypted, snap.seal(data, key))
        self.assertNotIn(b"temporary-device-data", encrypted)
        self.assertEqual(data, snap.validate(encrypted, key))
        for bad, secret in [(encrypted[:-1], key), (b"bad", key), (encrypted, os.urandom(32)),
                            (encrypted[:-1] + bytes([encrypted[-1] ^ 1]), key)]:
            with self.assertRaises(RuntimeError):
                snap.validate(bad, secret)

    def test_wrong_database_rejected(self):
        self.db.execute("DROP TABLE device_id_seq")
        self.db.commit()
        with self.assertRaises(RuntimeError):
            snap.capture()

    def test_inconsistent_foreign_key_rejected_on_restoration(self):
        self.db.execute("CREATE TABLE refs (id INTEGER REFERENCES devices(id))")
        self.db.execute("INSERT INTO refs VALUES(1999)")
        self.db.commit()
        with self.assertRaisesRegex(RuntimeError, "外键"):
            snap.create(False)

    def test_reject_links_and_multiple_databases(self):
        other = snap.DEVICES / "second.db"
        other.symlink_to(self.file.absolute())
        with self.assertRaises(RuntimeError):
            snap.capture()
        other.unlink()
        other.write_bytes(snap.SQL)
        with self.assertRaises(RuntimeError):
            snap.capture()

    def test_name_must_be_a_generated_backup(self):
        for unsafe in ("", None, "../other.qlmbak", "device-2020.db", "/tmp/test"):
            with self.assertRaises(RuntimeError):
                snap.restore(unsafe, False)

    def test_size_limit_checked_before_copy(self):
        with patch.object(snap, "LIMIT", 128), self.assertRaises(RuntimeError):
            snap.capture()

    def test_private_writer_never_overwrites_files(self):
        target = Path("keep")
        target.write_bytes(b"keep")
        with self.assertRaises(FileExistsError):
            snap.write_private(target, b"other")
        self.assertEqual(target.read_bytes(), b"keep")
        self.assertFalse(list(Path(".").glob(".new-*")))

    @unittest.skipUnless(hasattr(os, "geteuid") and os.geteuid() == 0, "需在隔离环境验证 root 权限")
    def test_save_verify_export_to_new_directory_only(self):
        snap.create(True)
        original = next(snap.BACKUPS.glob("*.qlmbak"))
        key = snap.KEY.read_bytes()
        for item in (snap.KEY, original):
            self.assertEqual(item.stat().st_mode & 0o777, 0o600)
        self.assertNotIn(b"temporary-device-data", original.read_bytes())
        self.db.execute("INSERT INTO devices VALUES(2,'later')")
        self.db.commit()
        snap.restore(original.name, False)
        self.assertEqual(len(list(snap.BACKUPS.iterdir())), 1)
        snap.restore(original.name, True)
        restored = next(snap.BACKUPS.glob("recovery-*/devices.sqlite"))
        self.assertEqual(restored.stat().st_mode & 0o777, 0o600)
        with closing(sqlite3.connect(restored)) as check:
            self.assertEqual(check.execute("SELECT COUNT(*) FROM devices").fetchone(), (1,))
        self.assertEqual(self.db.execute("SELECT COUNT(*) FROM devices").fetchone(), (2,))
        snap.create(True)
        self.assertEqual(len(list(snap.BACKUPS.glob("*.qlmbak"))), 2)
        self.assertEqual(snap.KEY.read_bytes(), key)
        self.assertNotIn(key.hex(), self.out.getvalue())

    @unittest.skipUnless(hasattr(os, "geteuid") and os.geteuid() == 0, "需在隔离环境验证 root 权限")
    def test_key_loss_and_permission_failures_do_not_overwrite(self):
        snap.create(True)
        snap.KEY.chmod(0o644)
        with self.assertRaises(RuntimeError):
            snap.prepare(True)
        snap.KEY.unlink()
        with self.assertRaises(RuntimeError):
            snap.prepare(True)
        self.assertFalse(snap.KEY.exists())
