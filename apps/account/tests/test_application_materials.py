"""登录申请材料只含填表文案、图标和校验摘要，不接触真实账号。"""
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import struct
import sys
import unittest
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "scripts"))
import package_account_application as materials


class ApplicationMaterialsTests(unittest.TestCase):
    def test_whitelist_and_checksums(self):
        first = materials.package()
        self.assertEqual(first, materials.package())
        prefix = materials.NAME + "/"
        files = {"QianLiMu.svg", "申请资料.md"} | {
            f"QianLiMu-{n}.png" for n in (32, 48, 64, 96, 128, 256)}
        with ZipFile(BytesIO(first)) as package:
            self.assertEqual(sorted(package.namelist()), sorted(prefix + n for n in files | {"SHA256SUMS.txt"}))
            manifest = package.read(prefix + "SHA256SUMS.txt").decode()
            expected = "".join(f"{sha256(package.read(prefix + n)).hexdigest()}  {n}\n" for n in sorted(files))
            self.assertEqual(manifest, expected)
            self.assertIn("https://id.example.com/api/v1/wechat/callback",
                          package.read(prefix + "申请资料.md").decode())

    def test_each_png_matches_an_original_file(self):
        raw = (materials.BRAND / "windows/crossdesk.ico").read_bytes()
        images = materials.icons(raw)
        for size in materials.SIZES:
            image = images[f"QianLiMu-{size}.png"]
            self.assertIn(image, raw)
            self.assertEqual(struct.unpack_from(">II", image, 16), (size, size))

    def test_invalid_icon_fails_before_writing(self):
        raw = (materials.BRAND / "windows/crossdesk.ico").read_bytes()
        for data in (b"", raw[:20], raw[:-1], b"\x01" + raw[1:], raw[:6] + b"\x05" + raw[7:],
                     raw[:18] + b"\0" * 4 + raw[22:], raw.replace(b"IHDR", b"BAD!", 1)):
            with self.assertRaises(RuntimeError):
                materials.icons(data)


if __name__ == "__main__":
    unittest.main()
