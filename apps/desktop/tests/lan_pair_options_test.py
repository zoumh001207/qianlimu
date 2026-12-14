"""只验证联测参数，在创建网络空间和加载二进制文件之前结束。"""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


@unittest.skipUnless(sys.platform == "linux", "只在 Linux 验证隔离脚本")
class PairOptions(unittest.TestCase):
    def invoke(self, expected, **flags):
        # 使用不存在的程序路径。有效参数应进入构建检查，错误参数须提前拒绝。
        script = Path(__file__).with_name("run_lan_pair.sh")
        env = {"PATH": os.defpath, **{"QIANLIMU_TEST_" + key: value for key, value in flags.items()}}
        with tempfile.TemporaryDirectory(prefix="qianlimu-args-") as scratch:
            result = subprocess.run(["bash", str(script), str(Path(scratch) / "missing")], timeout=4,
                                    text=True, encoding="utf-8", capture_output=True, env=env)
            self.assertEqual(result.returncode, expected, result.stderr)
            self.assertIn("请先构建" if expected == 1 else "仅支持" if len(flags) == 1 else "总量上限",
                          result.stderr)

    def test_boundaries(self):
        self.invoke(1)
        self.invoke(1, SECONDS="4", ROUNDS="1", FILE_KIB="128", DELAY="0", LOSS="0", IPV6="0")
        self.invoke(1, SECONDS="600", ROUNDS="60", FILE_KIB="2048", DELAY="1", LOSS="1", IPV6="1")
        self.invoke(1, ROUNDS="4", FILE_KIB="32768")
        self.invoke(2, ROUNDS="5", FILE_KIB="32768")
        self.invoke(2, ROUNDS="60", FILE_KIB="2185")

    def test_invalid_values(self):
        samples = {"SECONDS": ("3", "601"), "ROUNDS": ("0", "61"), "FILE_KIB": ("127", "32769"),
                   "IPV6": ("2", "4", "6"), "DELAY": ("2", "yes"), "LOSS": ("2", "0.5")}
        for option, out_of_range in samples.items():
            for value in (*out_of_range, "", "01", "+1", "-1", "4 ", "1.0", "1\n", "1+2", "9" * 40):
                with self.subTest(option=option, value=value):
                    self.invoke(2, **{option:value})


if __name__ == "__main__":
    unittest.main()
