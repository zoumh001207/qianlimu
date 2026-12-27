"""用本地临时仓库验证 iOS 发版源码，只允许固定版本及仓库附带的完整补丁。"""
import hashlib
import importlib.util
from pathlib import Path
import subprocess
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "scripts/prepare_source_metadata.py"
SPEC = importlib.util.spec_from_file_location("metadata", SCRIPT)
metadata = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(metadata)
TAG = "v1.2.3-20261227"
PATCH = b"""diff --git a/client.cpp b/client.cpp
--- a/client.cpp
+++ b/client.cpp
@@ -1 +1 @@
-int state = 1;
+int state = 2;
diff --git a/test.cpp b/test.cpp
new file mode 100644
--- /dev/null
+++ b/test.cpp
@@ -0,0 +1 @@
+int check = 1;
"""


def git(path, *args):
    return subprocess.check_output(
        ["git", "-C", str(path), "-c", "user.name=Test", "-c", "user.email=test@example.test",
         "-c", "commit.gpgSign=false", "-c", "tag.gpgSign=false", *args]
    ).decode().strip()


class ReleaseSourceTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.addCleanup(setattr, metadata, "REPO", metadata.REPO)
        metadata.REPO = self.root
        self.mini = self.root / metadata.MINIRTC_PATH
        self.mini.mkdir(parents=True)
        for path in (self.root, self.mini):
            git(path, "init", "-q")
            git(path, "config", "core.autocrlf", "false")
        self.client = self.mini / "client.cpp"
        self.client.write_bytes(b"int state = 1;\n")
        git(self.mini, "add", "client.cpp")
        git(self.mini, "commit", "-qm", "固定依赖")
        self.pin = git(self.mini, "rev-parse", "HEAD")
        self.patch = self.root / metadata.PATCH_PATH
        self.patch.parent.mkdir(parents=True)
        self.patch.write_bytes(PATCH)
        lock = self.root / "apps/ios/licenses/sources.json"
        lock.parent.mkdir(parents=True)
        lock.write_text('{"components":[],"toolchain":{}}', encoding="utf-8")
        git(self.root, "add", "apps", ".github")
        git(self.root, "update-index", "--add", "--cacheinfo", "160000", self.pin, metadata.MINIRTC_PATH)
        git(self.root, "commit", "-qm", "发布测试")
        git(self.root, "tag", TAG)

    def assert_rejected(self):
        self.assertTrue(metadata.source_metadata()["isModified"])
        with self.assertRaises(ValueError):
            metadata.source_metadata(True, TAG)

    def test_clean_and_patched_release(self):
        clean = metadata.source_metadata(True, TAG)
        self.assertFalse(clean["isModified"])
        self.assertNotIn("miniRTCPatch", clean)
        git(self.mini, "apply", str(self.patch))
        before = git(self.mini, "status", "--porcelain")
        record = metadata.source_metadata(True, TAG)
        self.assertEqual(record["miniRTCRevision"], self.pin)
        self.assertFalse(record["isModified"])
        self.assertEqual(record["miniRTCPatch"]["sha256"], hashlib.sha256(PATCH).hexdigest())
        self.assertIn(clean["revision"], record["miniRTCPatch"]["sourceURL"])
        self.assertEqual(git(self.mini, "status", "--porcelain"), before)
        self.assertEqual(git(self.mini, "diff", "--cached", "--name-only"), "")
        with self.assertRaises(ValueError):
            metadata.source_metadata(True, "v1.2.4")

    def test_reject_other_or_incomplete_changes(self):
        git(self.mini, "apply", str(self.patch))
        for path in (self.client, self.mini / "test.cpp", self.patch):
            original = path.read_bytes()
            path.write_bytes(original + b"\n")
            self.assert_rejected()
            path.write_bytes(original)
        for directory in (self.root, self.mini):
            extra = directory / "extra.cpp"
            extra.write_bytes(b"unexpected")
            self.assert_rejected()
            extra.unlink()
        (self.mini / "test.cpp").unlink()
        self.assert_rejected()

    def test_reject_changed_index_and_replaced_revision(self):
        git(self.mini, "apply", str(self.patch))
        git(self.mini, "add", "client.cpp", "test.cpp")
        self.assert_rejected()
        git(self.mini, "commit", "-qm", "不同的依赖提交")
        self.assert_rejected()


if __name__ == "__main__":
    unittest.main()
