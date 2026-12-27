"""本地 HTTPS 浏览器联测，使用模拟身份和邮件。禁止测试浏览器访问外部授权页面。"""
from html import escape
from pathlib import Path
import os
import re
import secrets
import sys
import time
from urllib.parse import parse_qs, urlencode, urlsplit
from playwright.sync_api import expect, sync_playwright


ORIGIN, TEMP, ARTIFACTS, PIN = sys.argv[1:5]
if not __debug__ or not re.fullmatch(r"https://127\.0\.0\.1:[0-9]{1,5}", ORIGIN):
    raise SystemExit("必须以断言模式连接本机测试服务器")
assert re.fullmatch(r"[A-Za-z0-9+/]{43}=", PIN)
expect.set_options(timeout=6500)


def run(browser):
    context = browser.new_context(locale="zh-CN", timezone_id="Asia/Shanghai",
                                  viewport={"width": 1366, "height": 900}, service_workers="block")
    page = context.new_page()
    page.set_default_timeout(8000)
    attempts, outside, errors = [], [], []
    account_a = "qa" + secrets.token_hex(6) + "@qq.com"
    account_b = "qa" + secrets.token_hex(6) + "@qq.com"
    account_c = "qb" + secrets.token_hex(6) + "@qq.com"

    def filter_requests(route):
        req = route.request
        if req.url.startswith(ORIGIN + "/"):
            route.continue_()
            return
        parts = urlsplit(req.url)
        if (parts.scheme, parts.netloc, parts.path) == ("https", "open.weixin.qq.com", "/connect/qrconnect"):
            # 浏览器在网络层本地完成这一步，绝无真实扫码、密钥或对外请求。
            query = parse_qs(parts.query)
            assert req.method == "GET" and req.is_navigation_request()
            assert set(query) == {"appid", "redirect_uri", "response_type", "scope", "state"}
            assert query["appid"] == ["wx0000000000000000"] and query["scope"] == ["snsapi_login"]
            assert query["response_type"] == ["code"]
            callback = ORIGIN + "/api/v1/wechat/callback"
            assert query["redirect_uri"] == [callback]
            state = query["state"][0]
            assert re.fullmatch(r"[0-9a-zA-Z_-]{43}", state) and state not in attempts
            attempts.append(state)
            links = []
            for name in ["cancel", "a", "b", "busy"]:
                params = {"state": state}
                if name != "cancel":
                    params["code"] = "synthetic-code-" + name
                dest = escape(callback + "?" + urlencode(params), quote=True)
                links.append(f'<a href="{dest}" id="test-{name}">Test {name}</a>')
            route.fulfill(status=200, content_type="text/html", body="<h1>Local test fixture</h1>" + " ".join(links))
            return
        if parts.path != "/favicon.ico":
            outside.append(parts.hostname)
        route.abort()

    def submit():
        page.locator("#dialog-inner button[type=submit]").click()

    def goto_security():
        page.locator("[data-section=security]").click()
        expect(page.locator("#security")).to_be_visible()

    def signout():
        page.locator("#signout").click()
        expect(page.locator("#login")).to_be_visible()

    def confirm_identity(name):
        page.locator("#test-" + name).click()
        expect(page).to_have_url(re.compile("^" + re.escape(ORIGIN) + r"/(#.*)?$"))

    def request_proof(address, selector):
        proof = Path(TEMP) / (address + ".code")
        proof.unlink(missing_ok=True)
        page.locator(selector).click()
        expect(page.locator(selector)).to_contain_text("秒后重发")
        value = proof.read_text(encoding="ascii")
        assert re.fullmatch("[0-9]{6}", value)
        proof.unlink()
        return value

    def close_wechat_only():
        goto_security()
        page.locator("#close-account").click()
        expect(page.locator("#verify-code")).to_have_count(0)
        page.locator("#confirm-delete").fill("注销账号")
        submit()
        expect(page.locator("#login")).to_be_visible()

    def configured_methods(email, wechat, qq_only=True):
        # 仅改变测试页读到的开关，便于逐项核对不同登录方式的显示及协议确认。
        def configure(route):
            flags = {**original_config, "email":email, "wechat":wechat, "qqOnly":qq_only}
            route.fulfill(status=200, json=flags)
        page.route(ORIGIN + "/api/v1/config", configure, times=1)
        page.reload(wait_until="networkidle")

    def hold_wechat_start(selector):
        saved = []
        page.route(ORIGIN + "/api/v1/wechat/start", lambda route: saved.append(route), times=1)
        page.locator(selector).click()
        deadline = time.monotonic() + 3
        while not saved and time.monotonic() < deadline:
            page.wait_for_timeout(25)
        assert len(saved) == 1
        return saved[0]

    def finish_after_cancel(route):
        # 不创建真实微信流程。取消后的响应即使带有合法跳转地址，也不能触发跳转。
        url = "https://open.weixin.qq.com/connect/qrconnect"
        route.fulfill(status=200, json={"url":url})
        page.wait_for_load_state("networkidle")
        assert page.url.startswith(ORIGIN + "/")

    context.route("**/*", filter_requests)
    page.on("pageerror", lambda error: errors.append(type(error).__name__))
    try:
        # 由已固定临时公钥的浏览器读取实际配置，测试桩不额外发出 HTTPS 请求。
        with page.expect_response(ORIGIN + "/api/v1/config") as config:
            page.goto(ORIGIN + "/", wait_until="networkidle")
        assert config.value.ok
        original_config = config.value.json()
        # 模拟通用收件策略，输入、补全、换邮箱均不访问真实发件服务。
        configured_methods(True, False, qq_only=False)
        expect(page.locator("#mail-label")).to_have_text("邮箱地址")
        email_field = page.locator("#email")
        email_field.fill("studio")
        expect(page.locator(".mail-suffix")).to_be_hidden()
        email_field.fill("１２３４５６７８")
        email_field.press("Enter")
        expect(email_field).to_have_value("12345678@qq.com")
        expect(page.locator("#send-code")).to_be_focused()
        page.locator("#code").fill("123456")
        page.locator("#agreed").check()
        email_field.fill("studio+one@sub.example.org")
        expect(page.locator(".mail-suffix")).to_be_hidden()
        expect(page.locator("#code")).to_have_value("")
        expect(page.locator("#agreed")).not_to_be_checked()
        email_field.press("Enter")
        expect(page.locator("#send-code")).to_be_focused()
        email_field.fill("a" * 65 + "@example.org")
        email_field.press("Enter")
        expect(page.locator("#email-error")).to_be_visible()
        assert not attempts
        configured_methods(False, False)
        expect(page.locator("#intro")).to_contain_text("暂未开放")
        expect(page.locator("#login-form")).to_be_hidden()
        expect(page.locator("#wx-go")).to_be_hidden()
        expect(page.locator("#login-note")).to_contain_text("设备码连接")
        page.screenshot(path=Path(ARTIFACTS) / "login-disabled.png", animations="disabled")
        page.locator("#check-availability").click()
        expect(page.locator("#mail-label")).to_have_text("QQ 邮箱")
        expect(page.locator("#wx-go")).to_be_enabled()
        expect(page.locator("#wx-go")).to_contain_text("微信扫码登录")
        expect(page.locator("#intro")).to_contain_text("已有账号请用原方式登录")
        page.screenshot(path=Path(ARTIFACTS) / "login-simulated.png", full_page=True, animations="disabled")
        page.locator("#wx-go").click()
        expect(page.locator("#login")).to_be_visible()
        assert not attempts
        page.locator("#agreed").check()
        suspended = hold_wechat_start("#wx-go")
        expect(page.locator("#login-go")).to_be_disabled()
        page.locator("#agreed").uncheck()
        finish_after_cancel(suspended)
        expect(page.locator("#login-go")).to_be_enabled()
        assert not attempts
        # 从设备确认入口扫码后取消，允许改用邮箱，但不替用户勾选协议或自动确认。
        page.goto(ORIGIN + "/#activate")
        expect(page.locator("#login-title")).to_have_text("登录并确认设备")
        page.locator("#agreed").check()
        page.locator("#wx-go").click()
        confirm_identity("cancel")
        expect(page.locator("#wechat-note")).to_contain_text("微信授权未完成")
        expect(page.locator("#wechat-note")).to_contain_text("使用 QQ 邮箱登录")
        expect(page.locator("#login-title")).to_have_text("登录并确认设备")
        expect(page.locator("#agreed")).not_to_be_checked()
        expect(page.locator("#login")).to_be_visible()
        expect(page).to_have_url(ORIGIN + "/")
        assert not context.cookies(ORIGIN) and not page.evaluate("sessionStorage.length")
        page.set_viewport_size({"width":390, "height":840})
        page.screenshot(path=Path(ARTIFACTS) / "login-wechat-return.png", full_page=True, animations="disabled")
        page.locator("#agreed").check()
        page.locator("#wx-go").click()
        confirm_identity("busy")
        expect(page.locator("#wechat-note")).to_contain_text("微信授权暂时不可用")
        expect(page.locator("#wechat-note")).to_contain_text("已绑定 QQ 邮箱")
        expect(page.locator("#login-title")).to_have_text("登录并确认设备")
        expect(page.locator("#agreed")).not_to_be_checked()
        expect(page).to_have_url(ORIGIN + "/")
        assert not context.cookies(ORIGIN) and not page.evaluate("sessionStorage.length")

        page.locator("#email").fill("not-qq@example.invalid")
        page.locator("#send-code").click()
        expect(page.locator("#toast")).to_contain_text("邮箱")
        page.set_viewport_size({"width":320, "height":700})
        page.locator("#email").fill(account_a.split("@")[0])
        expect(page.locator(".mail-suffix")).to_be_visible()
        assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
        page.locator(".mail-suffix").click()
        expect(page.locator("#email")).to_have_value(account_a)
        expect(page.locator(".mail-suffix")).to_be_hidden()
        assert not (Path(TEMP) / (account_a + ".code")).exists()
        page.set_viewport_size({"width":1366, "height":900})
        page.locator("#send-code").click()
        expect(page.locator("#send-code")).to_contain_text("秒后重发")
        code = (Path(TEMP) / (account_a + ".code")).read_text(encoding="ascii")
        assert re.fullmatch("[0-9]{6}", code)
        # 发送合成粘贴事件，不读写操作系统剪贴板。
        paste = """(input, value) => {
            const data = new DataTransfer();
            data.setData('text/plain',value);
            input.dispatchEvent(new ClipboardEvent('paste',{clipboardData:data,cancelable:true}));
        }"""
        page.locator("#code").evaluate(paste, code + "7")
        expect(page.locator("#code")).to_have_value("")
        fullwidth = "".join(chr(ord(ch) + 0xfee0) for ch in code)
        page.locator("#code").evaluate(paste, fullwidth[:3] + " " + fullwidth[3:])
        assert page.locator("#code").input_value() == code
        page.locator("#agreed").check()
        page.locator("#login-go").click()
        expect(page.locator("#pair-code")).to_be_visible()
        expect(page.locator("#pair-code")).to_have_value("")
        page.keyboard.press("Escape")
        expect(page.locator("#devices")).to_be_visible()
        number = page.locator("#user-no").inner_text()
        assert account_a not in page.locator("body").inner_text()
        cookies = context.cookies(ORIGIN)
        assert len(cookies) == 1 and cookies[0]["name"] == "__Host-qlm"
        assert cookies[0]["secure"] and cookies[0]["httpOnly"] and cookies[0]["sameSite"] == "Lax"
        assert not page.evaluate("document.cookie")
        goto_security()
        expect(page.locator("#identity-help")).to_contain_text("绑定微信")
        expect(page.locator("#verify-window")).to_contain_text("有效至")
        page.locator("#identities").get_by_text("立即绑定").click()
        confirm_identity("cancel")
        expect(page.locator("#security")).to_be_visible()
        expect(page.locator("#toast")).to_contain_text("微信绑定未完成")
        page.locator("#identities").get_by_text("立即绑定").click()
        confirm_identity("busy")
        expect(page.locator("#toast")).to_contain_text("微信授权暂时不可用")
        expect(page.locator("#security")).to_be_visible()
        expect(page.locator("#user-no")).to_have_text(number)
        expect(page.locator("#identities")).to_contain_text("未绑定")
        assert context.cookies(ORIGIN)[0]["value"] == cookies[0]["value"]
        assert not page.evaluate("sessionStorage.length")
        page.locator("#identities").get_by_text("立即绑定").click()
        confirm_identity("a")
        expect(page.locator("#toast")).to_contain_text("微信绑定成功")
        expect(page.locator("#identity-help")).to_contain_text("两种登录方式")
        expect(page.locator("#sessions .until time")).to_have_attribute("datetime",re.compile(r"\d{4}-\d{2}-\d{2}T.*Z"))
        expect(page.locator("#user-no")).to_have_text(number)
        expect(page.locator("#identities")).to_contain_text("qa***@qq.com")
        page.locator("#identities .record").first.get_by_text("解除绑定").click()
        expect(page.locator("#dialog-title")).to_have_text("重新验证身份")
        expect(page.locator("#verify-code")).to_have_count(0)
        expect(page.locator("#dialog-inner")).to_contain_text("使用已绑定的微信验证")
        suspended = hold_wechat_start("#verify-wx")
        page.keyboard.press("Escape")
        finish_after_cancel(suspended)
        expect(page.locator("#security")).to_be_visible()
        assert len(attempts) == 5
        page.locator("#identities .record").first.get_by_text("解除绑定").click()
        page.locator("#verify-wx").click()
        confirm_identity("cancel")
        expect(page.locator("#security")).to_be_visible()
        expect(page.locator("#toast")).to_contain_text("身份验证未完成")
        expect(page.locator("#identities .record").first).to_contain_text("本次登录")
        assert context.cookies(ORIGIN)[0]["value"] == cookies[0]["value"]
        assert not page.evaluate("sessionStorage.length")
        page.locator("#identities .record").first.get_by_text("解除绑定").click()
        page.locator("#verify-wx").click()
        confirm_identity("a")
        expect(page.locator("#toast")).to_contain_text("身份已验证")
        expect(page.locator("#security")).to_be_visible()
        expect(page.locator("#user-no")).to_have_text(number)
        expect(page.locator("#identities .record").last).to_contain_text("本次登录")
        expect(page.locator("#identities")).to_contain_text("qa***@qq.com")
        assert context.cookies(ORIGIN)[0]["value"] != cookies[0]["value"]
        page.locator("#verify-session").click()
        expect(page.locator("#verify-code")).to_be_visible()
        expect(page.locator("#verify-wx")).to_be_visible()
        page.screenshot(path=Path(ARTIFACTS) / "reauth-both.png", full_page=True, animations="disabled")
        page.keyboard.press("Escape")
        # 手工修改地址或拿过期的标签页重载，不应显示成功提示或再次唤起设备确认。
        for result in ["wechat-bound", "wechat-verified"]:
            page.goto(ORIGIN + "/#" + result)
            page.evaluate("""sessionStorage.setItem('qlm-wechat',JSON.stringify({
              purpose:'verify',activate:true,started:Date.now()-360000
            }))""")
            page.reload(wait_until="networkidle")
            expect(page.locator("#security")).to_be_visible()
            expect(page.locator("#toast")).to_be_hidden()
            expect(page.locator("dialog")).to_be_hidden()
            assert not page.evaluate("sessionStorage.length")
        signout()

        page.goto(ORIGIN + "/#activate")
        expect(page.locator("#login-title")).to_have_text("登录并确认设备")
        page.locator("#agreed").check()
        page.locator("#wx-go").click()
        confirm_identity("a")
        expect(page.locator("#pair-code")).to_be_visible()
        expect(page.locator("#user-no")).to_have_text(number)
        assert not page.evaluate("sessionStorage.length")
        page.keyboard.press("Escape")
        goto_security()
        page.locator("#identities .record").first.get_by_text("解除绑定").click()
        submit()
        expect(page.locator("#toast")).to_contain_text("已解除绑定")
        expect(page.locator("#identities")).not_to_contain_text("qa***@qq.com")
        close_wechat_only()

        # 浏览器禁用会话存储不应阻止微信登录。只开通微信时无需填写邮箱。
        page.add_init_script("""Object.defineProperty(window,'sessionStorage',{
          get(){throw new DOMException('Storage blocked','SecurityError');}
        });""")
        configured_methods(False, True)
        expect(page.locator("#intro")).to_contain_text("首次使用微信授权")
        for item in ("#email","#code","#send-code","#login-go","#other-methods"):
            expect(page.locator(item)).to_be_hidden()
        expect(page.locator("#agreed")).to_be_visible()
        expect(page.locator("#wx-go")).to_be_enabled()
        page.screenshot(path=Path(ARTIFACTS) / "login-wechat-only.png", animations="disabled")
        page.set_viewport_size({"width":320,"height":620})
        assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
        page.locator("#wx-go").click()
        assert len(attempts) == 8
        page.locator("#agreed").check()
        page.locator("#wx-go").click()
        confirm_identity("b")
        expect(page.locator("#overview")).to_be_visible()
        second_number = page.locator("#user-no").inner_text()
        assert second_number != number
        # 此时回调已返回支持两种方式的真实测试配置。按微信注册、绑定邮箱、邮箱登录的顺序再走一次。
        goto_security()
        expect(page.locator("#identity-help")).to_contain_text("绑定 QQ 邮箱")
        expect(page.locator("#compact-help")).to_be_visible()
        page.locator("#compact-help").click()
        expect(page.locator("dialog")).to_contain_text("不会自动合并账号")
        expect(page.locator("dialog")).to_contain_text("释放名额")
        page.keyboard.press("Escape")
        assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
        page.locator("#identities").get_by_text("立即绑定").click()
        page.locator("#bind-mail").fill(account_b.split("@")[0])
        page.locator("dialog .mail-suffix").click()
        expect(page.locator("#bind-mail")).to_have_value(account_b)
        page.locator("#verify-code").fill(request_proof(account_b, "dialog button.inline:not(.mail-suffix)"))
        submit()
        expect(page.locator("#identities")).to_contain_text("qa***@qq.com")
        expect(page.locator("#user-no")).to_have_text(second_number)
        assert account_b not in page.locator("body").inner_text()
        # 仅借助两个模拟收件箱更换地址，核对微信、账号 ID 和会话轮换。
        (Path(TEMP) / "after-bind").touch()
        before = next(c["value"] for c in context.cookies(ORIGIN) if c["name"] == "__Host-qlm")
        # 模拟提交期间断网。只核对当前登录态，不保留表单凭据或自动重放请求。
        change_api = ORIGIN + "/api/v1/email/change"
        failed = []

        def disconnect(route):
            failed.append(1)
            route.abort("internetdisconnected")

        page.route(change_api, disconnect)
        page.locator("#change-mail").click()
        page.locator("#change-address").fill(account_c)
        page.locator("#change-old").fill("111111")
        page.locator("#change-new").fill("222222")
        submit()
        expect(page.locator("#loading")).to_contain_text("没有收到完整的换绑结果")
        expect(page.locator("#change-old")).to_have_count(0)
        expect(page.locator("#change-new")).to_have_count(0)
        page.locator("#retry").click()
        expect(page.locator("#user-no")).to_have_text(second_number)
        expect(page.locator("#identities")).to_contain_text("qa***@qq.com")
        assert failed == [1]
        page.unroute(change_api, disconnect)
        sibling = context.new_page()
        sibling.goto(ORIGIN + "/#security", wait_until="networkidle")
        expect(sibling.locator("#identities")).to_contain_text("qa***@qq.com")
        sibling.locator("#change-mail").click()
        sibling.locator("#change-old").fill("111111")
        page.locator("#change-mail").click()
        expect(page.locator("#dialog-title")).to_have_text("更换登录邮箱")
        expect(page.locator("#change-address")).to_be_focused()
        expect(page.locator("#dialog-inner")).to_contain_text("qa***@qq.com")
        assert account_b not in page.content()
        for width in (320, 390, 768, 1366):
            page.set_viewport_size({"width":width, "height":740 if width < 768 else 900})
            for element in ("dialog", "#dialog-inner", "#identities"):
                assert page.locator(element).evaluate("e => e.scrollWidth <= e.clientWidth")
            if width in (390, 1366):
                filename = "change-email-phone.png" if width == 390 else "change-email.png"
                page.screenshot(path=Path(ARTIFACTS) / filename, animations="disabled")
        page.locator("#change-old").fill("111111")
        page.locator("#change-new").fill("222222")
        page.locator("#change-address").fill(account_c.split("@")[0])
        expect(page.locator("#change-old")).to_have_value("")
        expect(page.locator("#change-new")).to_have_value("")
        expect(page.locator("dialog .mail-suffix")).to_have_count(1)
        page.locator("dialog .mail-suffix").click()
        expect(page.locator("#change-address")).to_have_value(account_c)
        original = request_proof(account_b, "#send-old")
        expect(page.locator("#dialog-note")).to_contain_text("原邮箱验证码已发送")
        page.locator("#change-old").fill(original)
        updated = request_proof(account_c, "#send-new")
        expect(page.locator("#dialog-note")).to_contain_text("新邮箱验证码已发送")
        for selector in ("#change-new-hint", "#change-old-hint"):
            expect(page.locator(selector)).to_contain_text("后到期")
        page.set_viewport_size({"width":320, "height":640})
        assert page.locator("dialog").evaluate("e => e.scrollWidth <= e.clientWidth")
        page.set_viewport_size({"width":1366, "height":900})
        expect(page.locator("#change-old")).to_have_value(original)
        page.locator("#change-new").fill("100000" if updated != "100000" else "100001")
        submit()
        expect(page.locator("#dialog-note")).to_contain_text("验证码不正确")
        expect(page.locator("#change-address")).to_be_enabled()
        expect(page.locator("#send-old")).to_be_disabled()
        page.locator("#change-new").fill(updated)
        submitted = []
        page.on("request", lambda r: submitted.append(1) if r.url == ORIGIN + "/api/v1/email/change" else None)
        page.locator("dialog form").evaluate("f => { f.requestSubmit(); f.requestSubmit(); }")
        expect(page.locator("dialog")).not_to_be_visible()
        expect(page.locator("#identities")).to_contain_text("qb***@qq.com")
        expect(page.locator("#identities .record").last).to_contain_text("已绑定")
        expect(page.locator("#user-no")).to_have_text(second_number)
        assert len(submitted) == 1 and account_c not in page.content() and account_b not in page.content()
        assert next(c["value"] for c in context.cookies(ORIGIN) if c["name"] == "__Host-qlm") != before
        expect(sibling.locator("#change-old")).to_have_count(0)
        expect(sibling.locator("#identities")).to_contain_text("qb***@qq.com")
        expect(sibling.locator("#user-no")).to_have_text(second_number)
        sibling.close()
        page.locator("[data-section=activity]").click()
        expect(page.locator("#events")).to_contain_text("更换登录邮箱")
        signout()
        (Path(TEMP) / "after-change").touch()
        page.locator("#email").fill(account_c)
        login_code = request_proof(account_c, "#send-code")
        page.locator("#code").fill(login_code)
        page.locator("#agreed").check()
        page.locator("#login-go").click()
        expect(page.locator("#user-no")).to_have_text(second_number)
        goto_security()
        expect(page.locator("#identities .record").first).to_contain_text("本次登录")
        page.locator("#identities .record").last.get_by_text("解除绑定").click()
        expect(page.locator("#dialog-title")).to_have_text("解除微信绑定？")
        submit()
        expect(page.locator("#identities .record").last).to_contain_text("未绑定")
        # 登录使用过的验证码不能注销账号。注销需重新投递专用验证码。
        page.locator("#close-account").click()
        page.locator("#verify-code").fill(login_code)
        page.locator("#confirm-delete").fill("注销账号")
        submit()
        expect(page.locator("#dialog-note")).to_contain_text("验证码不正确")
        expect(page.locator("#user-no")).to_have_text(second_number)
        expect(page.locator("dialog button.inline")).to_be_disabled()
        expect(page.locator("#verify-code-hint")).to_contain_text("同一邮箱共用发送间隔")
        (Path(TEMP) / "after-login").touch()
        # 和服务端的模拟时钟同步跨过发送间隔，不改变操作系统时间。
        page.evaluate("""() => {
            const now = Date.now;
            Date.now = () => now() + 61000;
            document.dispatchEvent(new Event('visibilitychange'));
        }""")
        expect(page.locator("dialog button.inline")).to_be_enabled()
        page.locator("#verify-code").fill(request_proof(account_c, "dialog button.inline"))
        submit()
        expect(page.locator("#login")).to_be_visible()
        assert not context.cookies(ORIGIN)
        assert not page.evaluate("Object.keys(localStorage).length")
        assert len(attempts) == 9 and not outside and not errors
        print("通过：模拟 QQ 邮箱注册、微信取消与绑定、延迟返回、暂停入口、仅微信入口、会话存储不可用、已绑定微信复核、跨方式登录、授权页面恢复、解绑、独立微信注册、反向绑定 QQ 邮箱、更换邮箱时双向验证、会话轮换、凭两种方式登录同一账号、专用验证码注销。")
    finally:
        context.close()


with sync_playwright() as pw:
    channel = os.getenv("QLM_TEST_BROWSER", "chrome")
    browser = pw.chromium.launch(headless=True, args=[
        "--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1",
        "--ignore-certificate-errors-spki-list=" + PIN,
    ], **({"channel": channel} if channel != "chromium" else {}))
    try:
        run(browser)
    finally:
        browser.close()
