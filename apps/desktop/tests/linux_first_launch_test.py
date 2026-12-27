#!/usr/bin/env python3
"""在断网的 Linux 测试容器中检查发行版首次启动，需要 xvfb、xauth 和 python3-xlib。

将 QIANLIMU_TEST_LINUX_BINARY 指向解包后的启动器，再运行此文件。
只在临时主目录内启动程序，使用独立的虚拟显示器，不读取桌面会话或真实用户配置。
"""
import configparser
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import time
import unittest


def observe(binary):
    from Xlib import X, display

    server = display.Display()
    try:
        root = server.screen().root
        child = subprocess.Popen([binary], stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                 stderr=subprocess.DEVNULL)
        try:
            deadline = time.monotonic() + 20
            last = None
            stable = 0
            while time.monotonic() < deadline:
                if child.poll() is not None:
                    raise RuntimeError("客户端提前退出")
                time.sleep(0.25)
                for window in root.query_tree().children:
                    if window.get_attributes().map_state != X.IsViewable:
                        continue
                    size = window.get_geometry()
                    if size.width < 900 or size.height < 560:
                        continue
                    # 固定虚拟屏幕尺寸，只比较首页左侧的启用按钮区域，不读取设备码和密码。
                    image = window.get_image(int(size.width * .32), int(size.height * .39),
                                             int(size.width * .17), int(size.height * .04),
                                             X.ZPixmap, 0xffffffff).data
                    if len(set(image)) < 8:
                        continue
                    stable = stable + 1 if image == last else 0
                    if stable >= 4:
                        return image
                    last = image
            raise TimeoutError("未能取得稳定的启用按钮")
        finally:
            if child.poll() is None:
                child.terminate()
                try:
                    child.wait(timeout=4)
                except subprocess.TimeoutExpired:
                    child.kill()
                    child.wait()
    finally:
        server.close()


def exercise(binary):
    cache = Path(os.environ["XDG_CACHE_HOME"]) / "QianLiMu"
    checks = unittest.TestCase()
    checks.assertEqual([name for _, name in socket.if_nameindex()], ["lo"])
    checks.assertTrue(Path.home().name.startswith("qianlimu-first-"))
    checks.assertEqual(cache, Path.home() / "cache" / "QianLiMu")
    checks.assertEqual(Path.cwd(), Path.home())
    checks.assertFalse(cache.exists())
    if os.environ.get("PREPARE_CACHE") == "1":
        cache.mkdir(parents=True)
    first = observe(binary)
    config = configparser.ConfigParser(interpolation=None)
    checks.assertTrue(config.read(cache / "config.ini", encoding="utf-8-sig"), "首次启动应保存配置")
    settings = config["Settings"]
    checks.assertTrue(settings.getboolean("enable_self_hosted"))
    checks.assertTrue(settings["signal_server_host"].strip())
    checks.assertGreater(settings.getint("signal_server_port"), 0)
    checks.assertTrue(settings.getboolean("ip_direct_only"), "未授权前不得启用联网")
    checks.assertFalse(settings.getboolean("enable_ip_direct"))
    again = observe(binary)
    checks.assertTrue(first == again, "首次启动和重启后的启用按钮必须一致")


@unittest.skipUnless(sys.platform == "linux" and os.getenv("QIANLIMU_TEST_LINUX_BINARY"),
                     "需要 Linux 发行包测试环境")
class FirstLaunchTest(unittest.TestCase):
    def test_fresh_cache(self):
        binary = Path(os.environ["QIANLIMU_TEST_LINUX_BINARY"]).absolute()
        self.assertTrue(binary.is_file())
        self.assertEqual([name for _, name in socket.if_nameindex()], ["lo"], "请使用断网的测试容器")
        for prepared in (False, True):
            with self.subTest(cache_exists=prepared):
                self.check_startup(binary, prepared)

    def check_startup(self, binary, prepared):
        with tempfile.TemporaryDirectory(prefix="qianlimu-first-") as tmp:
            env = dict(PATH=os.environ["PATH"], HOME=tmp, XDG_CACHE_HOME=tmp + "/cache",
                       XDG_CONFIG_HOME=tmp + "/config", XDG_RUNTIME_DIR=tmp, XDG_SESSION_TYPE="x11",
                       SDL_VIDEODRIVER="x11", SDL_AUDIODRIVER="dummy", LIBGL_ALWAYS_SOFTWARE="1",
                       SLINT_SCALE_FACTOR="1", LC_ALL="C.UTF-8", PREPARE_CACHE=str(int(prepared)))
            if "LD_LIBRARY_PATH" in os.environ:
                env["LD_LIBRARY_PATH"] = os.environ["LD_LIBRARY_PATH"]
            subprocess.run(["xvfb-run", "-a", "-s", "-screen 0 1440x900x24 -dpi 96 -nolisten tcp",
                            sys.executable, "-I", "-B", str(Path(__file__).absolute()),
                            "--virtual", str(binary)], check=True, env=env, cwd=tmp, timeout=60)


if __name__ == "__main__":
    if sys.argv[1:2] == ["--virtual"]:
        exercise(sys.argv[2])
    else:
        unittest.main()
