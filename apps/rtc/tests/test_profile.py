"""内测叶证书、构建适配和交付包边界回归；不向网络发送任何请求。"""
import contextlib
from datetime import datetime, timedelta, timezone
from hashlib import sha256
import io
import ipaddress
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile, ZipInfo

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import ExtendedKeyUsageOID, NameOID

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import make_profile
import package_beta
from rtc_profile import CheckError, load_leaf

ADDRESS = "8.8.8.8"


class ProfileTests(unittest.TestCase):
    def setUp(self):
        build = make_profile.ROOT / "build"
        build.mkdir(exist_ok=True)
        self.temp = Path(self.enterContext(tempfile.TemporaryDirectory(prefix="rtc-unit-", dir=build)))
        self.certificate = self.temp / "test.crt"

    def create(self, hosts=(ADDRESS,), ca=False, client=False, start=-1, days=7, signs_ca=False):
        key = ec.generate_private_key(ec.SECP256R1())
        subject = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "QLM local test")])
        names = [x509.DNSName(h) if h.endswith(".test") else x509.IPAddress(ipaddress.ip_address(h))
                 for h in hosts]
        now = datetime.now(timezone.utc)
        leaf = (x509.CertificateBuilder().subject_name(subject).issuer_name(subject).public_key(key.public_key())
                .serial_number(x509.random_serial_number())
                .not_valid_before(now + timedelta(days=start)).not_valid_after(now + timedelta(days=days))
                .add_extension(x509.BasicConstraints(ca=ca, path_length=None), critical=True)
                .add_extension(x509.KeyUsage(True, False, False, False, False, signs_ca, False, False, False),
                               critical=True)
                .add_extension(x509.ExtendedKeyUsage([ExtendedKeyUsageOID.CLIENT_AUTH if client
                                                     else ExtendedKeyUsageOID.SERVER_AUTH]), critical=False)
                .add_extension(x509.SubjectAlternativeName(names), critical=False)
                .sign(key, hashes.SHA256()))
        self.certificate.write_bytes(leaf.public_bytes(serialization.Encoding.PEM))
        return leaf.fingerprint(hashes.SHA256()).hex()

    def test_accept_only_expected_leaf(self):
        pin = self.create()
        host, der, expiry = load_leaf(self.certificate, pin.upper())
        self.assertEqual(host, ADDRESS)
        self.assertEqual(sha256(der).hexdigest(), pin)
        self.assertGreater(expiry, datetime.now(timezone.utc))
        for wrong in ["", "not-a-hash", "00" * 32]:
            with self.assertRaises(CheckError):
                load_leaf(self.certificate, wrong)
        self.create()
        with self.assertRaises(CheckError):
            load_leaf(self.certificate, pin)

    def test_reject_chain_or_private_material(self):
        pin = self.create()
        pem = self.certificate.read_bytes()
        for malformed in (pem + pem, b"-----BEGIN PRIVATE KEY-----\n" + pem, pem + b"unexpected", b" " * 8192 + pem):
            self.certificate.write_bytes(malformed)
            with self.assertRaises(CheckError):
                load_leaf(self.certificate, pin)

    def test_refuse_non_public_or_multi_name(self):
        for values in [("127.0.0.1",), ("0.0.0.0",), ("10.0.0.1",), ("224.1.1.1",),
                       ("192.168.2.3",), ("169.254.169.254",), ("100.64.2.1",), ("::1",),
                       ("2001:4860:4860::8888",), ("example.test",), (ADDRESS, "example.test"),
                       (ADDRESS, "8.8.4.4")]:
            with self.subTest(hosts=values), self.assertRaises(CheckError):
                load_leaf(self.certificate, self.create(hosts=values))

    def test_reject_wrong_usage_or_dates(self):
        for fields in [{"ca": True}, {"client": True}, {"signs_ca": True},
                       {"start": 1}, {"days": 1}, {"start": -4, "days": -2}]:
            with self.subTest(fields=fields), self.assertRaises(CheckError):
                load_leaf(self.certificate, self.create(**fields))

    def test_source_checks_and_deterministic_profile(self):
        pin = self.create()
        folder = self.temp / "profile"
        source = make_profile.SOURCE.read_text(encoding="utf8")
        with self.assertRaises(CheckError):
            make_profile.adapt(source + "\n")
        with contextlib.redirect_stdout(io.StringIO()):
            make_profile.generate(self.certificate, pin, folder)
            snapshot = {file.name: file.read_bytes() for file in folder.iterdir()}
            make_profile.generate(self.certificate, pin, folder)
        self.assertEqual(snapshot, {file.name: file.read_bytes() for file in folder.iterdir()})
        self.assertEqual(set(snapshot), {"config.ini", "qianlimu_rtc_profile.h", "qlm_ws_client.cpp"})
        self.assertNotIn(b"PRIVATE KEY", b"".join(snapshot.values()))
        self.assertIn(b"qianlimu::rtc::Verify", snapshot["qlm_ws_client.cpp"])
        self.assertIn(b"LoadTlsSystemRootCertificates", snapshot["qlm_ws_client.cpp"])
        self.assertIn(b"qianlimu::rtc::Matches", snapshot["qlm_ws_client.cpp"])
        self.assertEqual(source, make_profile.SOURCE.read_text(encoding="utf8"))

    def test_profile_must_stay_in_build(self):
        pin = self.create()
        with self.assertRaises(CheckError):
            make_profile.generate(self.certificate, pin, make_profile.ROOT / "apps/rtc")

    def test_portable_defaults_no_auto_connection_or_extra_fields(self):
        config = make_profile.portable_config(ADDRESS).encode("ascii")
        file = self.temp / "config.ini"
        file.write_bytes(config)
        self.assertIn(b"connection_mode=ip\n", config)
        self.assertIn(b"ip_direct_only=true\n", config)
        self.assertEqual(package_beta.config_from_profile(self.temp, ADDRESS), config)
        for changed in (config + b"password=test\n", config.replace(b"ip_direct_only=true", b"ip_direct_only=false"),
                        config.replace(ADDRESS.encode(), b"8.8.4.4"), config.replace(b"19099", b"19100")):
            file.write_bytes(changed)
            with self.assertRaises(RuntimeError):
                package_beta.config_from_profile(self.temp, ADDRESS)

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
