"""信令域名预设、构建适配和交付包边界回归；不向网络发送任何请求。"""
import contextlib
import io
from pathlib import Path
import sys
import tempfile
import unittest
from zipfile import ZipFile, ZipInfo

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import make_profile
import package_beta
from rtc_profile import CheckError, HOST, LEGACY_HOST, PORT, TURN_PORT, preset


class ProfileTests(unittest.TestCase):
    def setUp(self):
        build = make_profile.ROOT / "build"
        build.mkdir(exist_ok=True)
        self.temp = Path(self.enterContext(tempfile.TemporaryDirectory(prefix="rtc-unit-", dir=build)))

    def test_preset_is_fixed_domain(self):
        self.assertEqual(preset(), ("rtc.zoumh.com", 19099))
        self.assertEqual((HOST, PORT, TURN_PORT), ("rtc.zoumh.com", 19099, 13478))
        self.assertEqual(LEGACY_HOST, "189.24.71.159")

    def test_source_checks_and_deterministic_profile(self):
        folder = self.temp / "profile"
        source = make_profile.SOURCE.read_text(encoding="utf8")
        with self.assertRaises(CheckError):
            make_profile.adapt(source + "\n")
        with contextlib.redirect_stdout(io.StringIO()):
            make_profile.generate(folder)
            snapshot = {file.name: file.read_bytes() for file in folder.iterdir()}
            make_profile.generate(folder)
        self.assertEqual(snapshot, {file.name: file.read_bytes() for file in folder.iterdir()})
        self.assertEqual(set(snapshot), {"config.ini", "qianlimu_rtc_profile.h", "qlm_ws_client.cpp"})
        joined = b"".join(snapshot.values())
        self.assertNotIn(b"PRIVATE KEY", joined)
        self.assertNotIn(b"kServerCertificate", joined)
        self.assertNotIn(LEGACY_HOST.encode(), joined)
        self.assertIn(b'#include "preset_signal.h"', snapshot["qlm_ws_client.cpp"])
        self.assertIn(b"qianlimu::rtc::VerifyHostname", snapshot["qlm_ws_client.cpp"])
        self.assertIn(b"qianlimu::rtc::Matches", snapshot["qlm_ws_client.cpp"])
        self.assertIn(b"LoadTlsSystemRootCertificates", snapshot["qlm_ws_client.cpp"])
        self.assertIn(b'kHost[] = "rtc.zoumh.com"', snapshot["qianlimu_rtc_profile.h"])
        self.assertIn(b"kSignalPort = 19099", snapshot["qianlimu_rtc_profile.h"])
        self.assertEqual(source, make_profile.SOURCE.read_text(encoding="utf8"))

    def test_ios_uses_platform_trust_for_unverified_chain(self):
        # iOS 的系统证书只在后续系统回调里校验。不能提前拒绝，也不能直接接受。
        adapted = make_profile.adapt(make_profile.SOURCE.read_text(encoding="utf8"))
        self.assertIn('#include <TargetConditionals.h>', adapted)
        condition = adapted.split("if (qlm_preset &&", 1)[1].split("!qianlimu::rtc::VerifyHostname", 1)[0]
        self.assertIn("#if defined(__APPLE__) && TARGET_OS_IPHONE", condition)
        self.assertIn("preverified &&", condition)
        self.assertNotIn("return true", condition)
        self.assertIn("VerifyTlsWithSystemTrust", adapted)
        self.assertIn("OnTlsVerify(", adapted.split("!qianlimu::rtc::VerifyHostname", 1)[1])

    def test_profile_must_stay_in_build(self):
        with self.assertRaises(CheckError):
            make_profile.generate(make_profile.ROOT / "apps/rtc")

    def test_portable_defaults_no_auto_connection_or_extra_fields(self):
        config = make_profile.portable_config().encode("ascii")
        file = self.temp / "config.ini"
        file.write_bytes(config)
        self.assertIn(b"connection_mode=id\n", config)
        self.assertIn(b"enable_ip_direct=false\n", config)
        self.assertIn(b"ip_direct_only=true\n", config)
        self.assertIn(b"signal_server_host=rtc.zoumh.com\n", config)
        self.assertEqual(package_beta.config_from_profile(self.temp), config)
        for changed in (config + b"password=test\n", config.replace(b"ip_direct_only=true", b"ip_direct_only=false"),
                        config.replace(b"enable_ip_direct=false", b"enable_ip_direct=true"),
                        config.replace(HOST.encode(), LEGACY_HOST.encode()),
                        config.replace(b"19099", b"19100")):
            file.write_bytes(changed)
            with self.assertRaises(RuntimeError):
                package_beta.config_from_profile(self.temp)
        with self.assertRaises(CheckError):
            make_profile.portable_config(LEGACY_HOST)

    def test_archive_rejects_ambiguous_and_escaping_paths(self):
        for name in ("../outside", "/outside", "D:/outside", "parent/../outside", "a\\b", "a//b", "a/./b", "a/b. ", "app.EXE"):
            with self.subTest(name=name):
                temp = io.BytesIO()
                with ZipFile(temp, "w") as z:
                    z.writestr("App.exe", b"a")
                    z.writestr(name, b"b")
                if name == "a\\b":
                    # Windows 写包时自动标准化名称，直接构造来自其他平台的原始反斜杠。
                    temp = io.BytesIO(temp.getvalue().replace(b"a/b", b"a\\b"))
                with ZipFile(temp) as z, self.assertRaises(RuntimeError):
                    package_beta.checked_zip(z, 5)

    def test_archive_rejects_links_and_oversized_resources(self):
        for attrs, size in [(0o120777, 6), (0o100644, 1024 * 1024 + 1)]:
            temp = io.BytesIO()
            with ZipFile(temp, "w") as z:
                info = ZipInfo("test.file")
                info.external_attr = attrs << 16
                z.writestr(info, b"x" * size)
            with ZipFile(temp) as z, self.assertRaises(RuntimeError):
                package_beta.checked_zip(z, 1)

    def test_generated_file_cannot_follow_an_existing_link(self):
        other = self.temp / "origin"
        other.write_bytes(b"original")
        try:
            (self.temp / "test").symlink_to(other)
        except OSError:
            self.skipTest("此系统未允许创建测试符号链接")
        with self.assertRaises(CheckError):
            make_profile.save(self.temp, "test", "replaced")
        self.assertEqual(other.read_bytes(), b"original")


if __name__ == "__main__":
    unittest.main()
