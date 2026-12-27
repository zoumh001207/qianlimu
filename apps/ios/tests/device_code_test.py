"""使用 Swift 编译器核对设备码的格式化和输入边界。"""

from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


@unittest.skipUnless(shutil.which("swiftc") or (sys.platform == "darwin" and shutil.which("xcrun")),
                     "需要 Swift 编译器")
class DeviceCodeTest(unittest.TestCase):
    def test_grouping_and_rejected_targets(self):
        source = Path(__file__).resolve().parents[1] / "CrossDeskMobile/DeviceCode.swift"
        with tempfile.TemporaryDirectory() as folder:
            main = Path(folder) / "main.swift"
            main.write_text(r'''
precondition(DeviceCode.compact("１２３　456 ７８９\n") == "123456789")
precondition(DeviceCode.formatted("０１２３４５６７８") == "012 345 678")
precondition(DeviceCode.valid("000123456"))
precondition(DeviceCode.formatted("1234") == "123 4")
precondition(DeviceCode.formatted("") == "")
for value in ["192.168.2.9:52888", "[::1]:52888", "office.example", "123.456.789",
              "9876543210", "01234567", "+123456789", "123456789@password"] {
    precondition(!DeviceCode.valid(DeviceCode.compact(value)))
    if value.utf8.count >= 9 { precondition(DeviceCode.formatted(value) == value) }
}
''', encoding="utf-8")
            binary = Path(folder) / "check"
            compiler = ["xcrun", "swiftc"] if sys.platform == "darwin" else ["swiftc"]
            subprocess.run([*compiler, str(source), str(main), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
