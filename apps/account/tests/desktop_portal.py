"""使用独立的 C++ 账号网络模块与本机回环站点联测，不启动远程桌面主程序。"""
from pathlib import Path
import os
import re
import subprocess
import tempfile

from playwright.sync_api import expect


def desktop_program():
    # 使用本仓库的账号客户端测试程序，和本次测试中的真实 Java 服务互通。
    name = "account_client_test.exe" if os.name == "nt" else "account_client_test"
    base = Path(__file__).resolve().parents[3]
    binary = base / "build" / ("windows" if os.name == "nt" else "linux") / "x64" / "release" / name
    assert binary.is_file()
    assert not binary.is_symlink() and binary.resolve().is_relative_to(base)
    return binary


def native_flow(page, origin, output, *, local_qq=False):
    if not re.fullmatch(r"http://127\.0\.0\.1:[1-9][0-9]{0,4}", origin) or page.url.split("#")[0] != origin + "/":
        raise ValueError("桌面联测只允许通过当前本机账号中心进行")
    binary = desktop_program()
    with tempfile.TemporaryDirectory(dir=output) as work:
        mode = "--qq-local-integration" if local_qq else "--portal-integration"
        native = subprocess.Popen([str(binary), mode, origin], cwd=work,
                                  stdout=subprocess.PIPE, stderr=subprocess.PIPE, encoding="utf-8")
        try:
            code = native.stdout.readline().strip()
            assert re.fullmatch(r"[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}",code)
            page.locator("#empty-add").click()
            page.locator("#pair-code").fill(code)
            page.locator("#dialog-inner button[type=submit]").click()
            expect(page.locator("#dialog-title")).to_have_text("确认这台设备")
            expect(page.locator("#pair-value")).to_have_text(code)
            expect(page.locator("#pair-account bdi").first).to_have_text("一川")
            page.locator("#dialog-inner button[type=submit]").click()
            expect(page.locator("dialog")).not_to_be_visible()
            result, _ = native.communicate(timeout=28)
            assert native.returncode == 0 and "PASS" in result
            page.reload(wait_until="networkidle")
            expect(page.locator(".device")).to_have_count(1)
            page.locator(".device").get_by_text("移除设备").click()
            page.locator("#dialog-inner button[type=submit]").click()
            expect(page.locator("#empty")).to_be_visible()
            print("真实 C++ 客户端与 Java 账号服务、浏览器三方联测通过。")
        finally:
            if native.poll() is None:
                native.kill()
                native.wait(timeout=5)
