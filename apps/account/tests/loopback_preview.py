"""在已启动的千里目回环预览中验证发布包、设备登录和测试账号清理。"""
from getpass import getpass
from hashlib import sha256
from pathlib import Path
import os
import re
import secrets
import sys
import time
from zipfile import ZipFile

from playwright.sync_api import expect, sync_playwright

from desktop_portal import desktop_program, native_flow

SITE = "http://127.0.0.1:18581"
PROJECT = Path(__file__).resolve().parents[1]
OUTPUT = PROJECT / "target" / "browser"


def read_code(address, action):
    print(f"请在千里目预览窗口核对收件人 {address} 和用途「{action}」", flush=True)
    code = getpass("请输入本次六位测试验证码 > ")
    if not re.fullmatch("[0-9]{6}", code):
        raise ValueError("测试验证码必须为六位数字")
    return code


def preflight(api):
    # 只接受当前本机打包的预览程序，未满足全部前置条件之前不发起写请求。
    desktop_program()
    health = api.get(SITE + "/api/v1/health", max_redirects=0)
    assert health.ok and health.json() == {"status":"UP", "service":"qianlimu-account"}
    config = api.get(SITE + "/api/v1/config", max_redirects=0).json()
    assert config["testMailbox"] is True and config["email"] is True
    assert config["wechat"] is False and config["signedIn"] is False
    with ZipFile(PROJECT / "target/qianlimu-account.jar") as jar:
        for name in ("index.html", "portal.js", "portal.css", "qianlimu.svg", "landscape.webp", "panorama.webp"):
            expected = sha256(jar.read("BOOT-INF/classes/static/" + name)).digest()
            response = api.get(SITE + "/" + name, max_redirects=0)
            assert response.ok and sha256(response.body()).digest() == expected, name
    print("预览环境、健康状态和发布包内的六份静态资源核对通过。", flush=True)


def run(browser):
    context = browser.new_context(locale="zh-CN", viewport={"width":1280,"height":820},
                                  service_workers="block")
    errors = []

    def restrict(route):
        if route.request.url.startswith(SITE + "/"):
            route.continue_()
            return
        errors.append("请求越过回环地址")
        route.abort()

    context.route("**/*", restrict)
    try:
        api = context.request
        preflight(api)
        address = "preview-" + secrets.token_hex(12) + "@qianlimu.test"
        page = context.new_page()
        page.set_default_timeout(12000)
        page.on("pageerror", lambda _: errors.append("页面运行异常"))
        page.goto(SITE + "/", wait_until="load")
        expect(page.locator("#demo")).to_be_visible()
        page.locator("#email").fill(address)
        page.locator("#send-code").click()
        expect(page.locator("#send-code")).to_contain_text("秒后重发")
        after_cooldown = time.monotonic() + 62
        page.locator("#code").fill(read_code(address, "注册或登录千里目"))
        page.locator("#agreed").check()
        page.locator("#login-go").click()
        expect(page.locator("#overview")).to_be_visible()
        expect(page.locator("#summary-computers")).to_have_text("0")
        expect(page.locator("#summary-devices")).to_have_text("0")
        me = api.get(SITE + "/api/v1/me", max_redirects=0).json()
        assert me["email"] == "pr***@qianlimu.test" and not me["wechat"]
        assert not me["devices"] and not me["approvals"] and len(me["sessions"]) == 1
        assert me["sessions"][0]["current"] and me["nickname"].startswith("千里目用户 ")
        print("独立测试账号首次登录通过。", flush=True)
        # 成功登录后无论桌面端是否通过，均尝试注销这一随机创建的测试账号。
        try:
            page.locator("#rename").click()
            page.locator("#new-name").fill("一川")
            page.locator("#dialog-inner button[type=submit]").click()
            expect(page.locator("#nickname")).to_have_text("一川")
            page.locator("[data-section=devices]").click()
            expect(page.locator("#empty")).to_be_visible()
            native_flow(page, SITE, OUTPUT)
            assert not errors, errors
        finally:
            if page.url.split("#")[0] != SITE + "/":
                raise RuntimeError("预览站点已变化，禁止提交注销操作")
            page.reload(wait_until="networkidle")
            page.locator("[data-section=security]").click()
            expect(page.locator("#security")).to_be_visible()
            expect(page.locator("#user-no")).to_have_text("ID " + me["userId"])
            current = api.get(SITE + "/api/v1/me", max_redirects=0).json()
            assert me["userId"] == current["userId"] and current["email"] == me["email"]
            assert not current["wechat"] and len(current["sessions"]) == 1
            assert current["sessions"][0]["id"] == me["sessions"][0]["id"]
            page.locator("#close-account").click()
            page.locator("#confirm-delete").fill("注销账号")
            print("等待本次测试邮箱的发送间隔，再接收专用注销验证码。", flush=True)
            time.sleep(max(0, after_cooldown - time.monotonic()))
            page.locator("#dialog-inner button.inline").click()
            expect(page.locator("#dialog-inner button.inline")).to_contain_text("秒后重发")
            page.locator("#verify-code").fill(read_code(address, "永久注销千里目账号"))
            page.locator("#dialog-inner button[type=submit]").click()
            expect(page.locator("#login")).to_be_visible()
            assert api.get(SITE + "/api/v1/me", max_redirects=0).status == 401
            print("已注销本次创建的测试账号，旧会话已失效。", flush=True)
        assert not errors, errors
    finally:
        context.close()


if __name__ == "__main__":
    if not __debug__ or not sys.stdin.isatty():
        raise SystemExit("请在交互式终端启用 Python 断言后运行。")
    OUTPUT.mkdir(parents=True, exist_ok=True)
    expect.set_options(timeout=12000)
    with sync_playwright() as pw:
        channel = os.getenv("QLM_TEST_BROWSER", "chrome")
        browser = pw.chromium.launch(headless=True, args=[
            "--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1",
        ], **({"channel":channel} if channel != "chromium" else {}))
        try:
            run(browser)
        finally:
            browser.close()
