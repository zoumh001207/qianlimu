"""在隔离浏览器中验证账号中心。只向测试套件提供的本机服务发送请求。"""
from pathlib import Path
from urllib.parse import urlsplit
import json
import os
import re
import secrets
import sys
import urllib.error
import urllib.request

from playwright.sync_api import sync_playwright, expect
from portal_sessions import check_sessions
from desktop_portal import native_flow


ORIGIN, box, out = sys.argv[1:4]
OUTBOX = Path(box)
OUTPUT = Path(out)
assert re.fullmatch(r"http://127\.0\.0\.1:[0-9]+", ORIGIN)
expect.set_options(timeout=5000)


def api(route, body=None, token=None, status=200):
    headers = {"X-Qlm-Request": "1", "Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    req = urllib.request.Request(ORIGIN + "/api/v1/" + route, headers=headers,
                                 data=None if body is None else json.dumps(body).encode())
    try:
        with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(req, timeout=5) as response:
            assert response.status == status, (route, response.status)
            return json.loads(response.read() or "{}")
    except urllib.error.HTTPError as e:
        assert e.code == status, (route, e.code)
        return json.loads(e.read())


def snap(page, file, *, full_page=True):
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), file
    # 只检查可见的页面标题，弹窗具有独立的标题和焦点范围。
    levels = page.evaluate("""() => document.querySelector('dialog[open]') ? [] :
        [...document.querySelectorAll('main :is(h1,h2,h3)')].filter(h => h.getClientRects().length)
          .map(h => Number(h.tagName[1]))""")
    if levels:
        assert levels[0] == 1 and levels.count(1) == 1, (file, levels)
        assert all(t <= s+1 for s,t in zip(levels,levels[1:])), (file, levels)
    page.screenshot(path=OUTPUT / (file + ".png"), full_page=full_page, animations="disabled")


def run(browser):
    context = browser.new_context(locale="zh-CN", viewport={"width": 1366, "height": 900},
                                  timezone_id="Asia/Shanghai", reduced_motion="reduce")
    page = context.new_page()
    page.set_default_timeout(6000)
    errors = []
    outside = []
    page.on("pageerror", lambda e: errors.append(str(e)[:150]))
    page.on("console", lambda entry: errors.append(entry.text[:160]) if entry.type == "error" else None)

    def local_only(route):
        if urlsplit(route.request.url).hostname != "127.0.0.1":
            outside.append(route.request.resource_type)
            return route.abort()
        return route.continue_()

    context.route("**/*", local_only)
    try:
        page.goto(ORIGIN + "/")
        expect(page.locator("#login")).to_be_visible()
        expect(page.locator("#wx-go")).to_be_hidden()
        expect(page.locator("#other-methods")).to_be_hidden()
        # 验证真实构建中的横竖配图和图标都能按预期格式加载，并检查主要控件触控范围。
        for path in ("landscape.webp", "panorama.webp"):
            art = context.request.get(ORIGIN + "/" + path)
            assert art.ok and art.headers["content-type"].split(";")[0] == "image/webp"
            assert 0 < len(art.body()) < 512 * 1024
        assert page.locator(".brand img").evaluate("image => image.complete && image.naturalWidth > 0")
        snap(page, "login")
        for width in (320, 390, 768, 1024, 1440):
            page.set_viewport_size({"width": width, "height": 844})
            expect(page.get_by_role("heading", level=1)).to_have_text("登录千里目")
            assert page.locator("#login .field, #login-go, #send-code").evaluate_all(
                "items => items.every(item => item.offsetHeight >= 44 && item.scrollWidth <= item.clientWidth)")
            assert page.locator("#login-go").bounding_box()["y"] + 50 <= 844
            snap(page, "login-" + str(width))
        page.set_viewport_size({"width": 1366, "height": 900})
        page.locator("#login [data-doc=privacy]").click()
        expect(page.locator("dialog")).to_contain_text("设备与访问记录")
        page.keyboard.press("Escape")
        page.locator("#help").click()
        expect(page.locator("dialog")).to_contain_text("无需注册")
        page.locator("#dismiss").click()
        assert api("config")["testMailbox"]
        # 注册说明、错误定位与设备确认意图独立，登录前没有隐式发信。
        page.locator("#login-go").click()
        expect(page.locator("#email")).to_be_focused()
        for name in ("email", "code", "agreed"):
            expect(page.locator("#" + name)).to_have_attribute("aria-invalid", "true")
            expect(page.locator("#" + name + "-error")).to_be_visible()
        expect(page.locator("#code")).to_have_attribute("aria-describedby", "code-error code-hint")
        page.locator("#delivery-help").click()
        expect(page.locator("#delivery-tips")).to_contain_text("测试信箱")
        page.locator("#delivery-help").click()
        page.evaluate("location.hash='activate'")
        expect(page.locator("#login-intent")).to_contain_text("8 位登录码")
        page.locator("#login-only").click()
        expect(page.locator("#login-intent")).to_be_hidden()
        expect(page.locator("#login-title")).to_have_text("登录千里目")
        assert not list(OUTBOX.glob("qlm-*.mail"))
        page.locator("#email").fill("test")
        expect(page.locator(".mail-suffix")).to_be_hidden()
        page.locator("#email").fill("demo@qianlimu.test")
        page.locator("#email").press("Enter")
        expect(page.locator("#email-error")).to_be_hidden()
        expect(page.locator("#send-code")).to_be_focused()
        assert not list(OUTBOX.glob("qlm-*.mail"))
        page.locator("#send-code").click()
        expect(page.locator("#send-code")).to_contain_text("秒后重发")
        page.locator("#email").fill("another@qianlimu.test")
        expect(page.locator("#send-code")).to_be_enabled()
        page.locator("#email").fill("DEMO@qianlimu.test")
        expect(page.locator("#send-code")).to_contain_text("秒后重发")
        mail = next(OUTBOX.glob("qlm-*.mail")).read_text(encoding="utf-8")
        code = re.search(r"验证码为 ([0-9]{6})", mail)[1]
        assert code not in page.locator("body").inner_text()
        page.locator("#code").fill(code + "9")
        expect(page.locator("#code")).to_have_value(code + "9")
        assert not page.locator("#code").evaluate("el => el.validity.valid")
        fullwidth = "".join(chr(ord("０") + int(n)) for n in code)
        page.locator("#code").fill(fullwidth[:3] + " " + fullwidth[3:])
        expect(page.locator("#code")).to_have_value(code)
        page.locator("#login-go").click()
        expect(page.locator("#login")).to_be_visible()
        page.locator("#agreed").check()
        page.locator("#login-go").click()
        expect(page.locator("#overview")).to_be_visible()
        expect(page.locator("#summary-computers")).to_have_text("0")
        expect(page.locator("#summary-devices")).to_have_text("0")
        expect(page.locator("[data-section=overview]")).to_have_attribute("aria-current","page")
        expect(page.locator("#overview-attention")).to_be_hidden()
        snap(page, "overview-new")
        page.locator("#summary-online").click()
        expect(page.locator("#computers")).to_be_visible()
        expect(page.locator("#computer-state")).to_have_value("online")
        page.locator("#clear-computers").click()
        expect(page.locator("#computer-empty-title")).to_have_text("还没有添加电脑")
        page.locator("#empty-enroll").click()
        expect(page.locator("#dialog-inner")).to_contain_text("加入我的电脑")
        page.keyboard.press("Escape")
        page.locator("[data-section=overview]").click()
        assert page.evaluate("document.cookie") == ""
        assert page.evaluate("Object.keys(localStorage).length") == 0
        page.locator("#rename").click()
        nickname = page.locator("#new-name")
        # 只比较实际提交的值。关闭、取消与系统返回均可撤回，隐藏的表单不能提交。
        original = nickname.input_value()
        nickname.fill(" " + original + " ")
        page.keyboard.press("Escape")
        expect(page.locator("#dialog")).not_to_be_visible()
        page.locator("#rename").click()
        nickname.fill("我还没写完")
        nickname.evaluate("input => input.setSelectionRange(1,3)")
        page.keyboard.down("Escape")
        page.keyboard.down("Escape")
        page.keyboard.up("Escape")
        keep = page.get_by_role("button",name="继续编辑")
        discard = page.get_by_role("button",name="放弃修改")
        expect(keep).to_be_focused()
        expect(page.locator("#discard-note")).to_contain_text("昵称")
        expect(nickname).to_be_hidden()
        page.keyboard.press("Control+s")
        page.locator("#dialog-inner form").evaluate("form => form.requestSubmit()")
        expect(keep).to_be_focused()
        snap(page, "profile-discard")
        page.keyboard.press("Enter")
        expect(nickname).to_be_focused()
        expect(nickname).to_have_value("我还没写完")
        assert nickname.evaluate("input => [input.selectionStart,input.selectionEnd]") == [1,3]
        page.locator("#dismiss").click()
        expect(keep).to_be_focused()
        page.keyboard.press("Escape")
        expect(nickname).to_be_focused()
        # 模拟系统返回发出的关闭请求。再次返回应恢复原表单。
        for _ in range(2):
            assert not page.locator("#dialog").evaluate(
                "el => el.dispatchEvent(new Event('cancel', {cancelable:true}))")
        expect(nickname).to_be_focused()
        page.locator("#dialog-inner").get_by_role("button",name="取消",exact=True).click()
        expect(keep).to_be_focused()
        discard.click()
        expect(page.locator("#dialog")).not_to_be_visible()
        expect(page.locator("#nickname")).to_have_text(original)
        page.locator("#rename").click()
        expect(nickname).to_have_value(original)
        # UTF-16 中的辅助平面字符也只计一个码点，不能在第 12 个表情处截断。
        nickname.fill("星" * 12 + "🌟" * 12)
        expect(nickname).to_have_value("星" * 12 + "🌟" * 12)
        expect(page.locator("#name-hint")).to_have_text("24 / 24")
        assert nickname.evaluate("el => el.validity.valid")
        for invalid in ("🌟" * 25,"名称\u202e隐藏","   "):
            nickname.fill(invalid)
            expect(nickname).to_have_attribute("aria-invalid","true")
            assert not nickname.evaluate("el => el.validity.valid")
        page.locator("#new-name").fill("一川")
        page.keyboard.press("Control+s")
        expect(page.locator("#nickname")).to_have_text("一川")
        page.goto(ORIGIN + "/#devices")
        page.reload()
        expect(page.locator("#nickname")).to_have_text("一川")
        expect(page.locator("#empty")).to_be_visible()
        snap(page, "empty")
        if os.getenv("QLM_TEST_NATIVE") == "1":
            native_flow(page, ORIGIN, OUTPUT)
        else:
            # 没有可用的本机测试程序时，也要创建足够多的事件覆盖第二页。
            page.locator("[data-section=overview]").click()
            for name in ("小川", "一川"):
                page.locator("#rename").click()
                page.locator("#new-name").fill(name)
                page.locator("#dialog-inner button[type=submit]").click()
                expect(page.locator("#nickname")).to_have_text(name)
            page.locator("[data-section=devices]").click()
        # 浏览器确认后先不让客户端领取，验证用户可以在本页单独撤销这一项。
        draft = api("client/start", {"platform":"android","label":"演示平板","installation":secrets.token_hex(24)})
        page.locator("#empty-add").click()
        paste = """(input, value) => {
            const data = new DataTransfer();
            data.setData('text/plain',value);
            input.dispatchEvent(new ClipboardEvent('paste',{clipboardData:data,cancelable:true}));
        }"""
        for extra in ("ABOI-2345", draft["code"] + "0", "https://example.invalid/" + draft["code"]):
            page.locator("#pair-code").evaluate(paste, extra)
            expect(page.locator("#pair-code")).to_have_value("")
            assert not page.locator("#pair-code").evaluate("el => el.validity.valid")
        page.locator("#pair-code").evaluate(paste, draft["code"].lower().replace("-", " – "))
        assert page.locator("#pair-code").input_value() == draft["code"]
        page.locator("#dialog-inner button[type=submit]").click()
        expect(page.locator("#dialog-title")).to_have_text("确认这台设备")
        page.locator("#dialog-inner button[type=submit]").click()
        expect(page.locator("#pending")).to_be_visible()
        expect(page.locator("#pending-list")).to_contain_text("演示平板")
        expect(page.locator("#device-count")).to_have_text("0")
        expect(page.locator("#quota-info")).to_have_text("已用 1 / 30 个设备名额，其中 1 个待领取")
        expect(page.locator("#quota-meter")).to_have_attribute("value","1")
        expect(page.locator("#empty")).to_be_hidden()
        assert draft["code"] not in page.locator("#pending").inner_text()
        assert draft["ticket"] not in page.content()
        snap(page,"pending")
        page.locator("[data-section=overview]").click()
        expect(page.locator("#pending-copy")).to_contain_text("等待客户端领取")
        snap(page, "overview-pending")
        page.locator("#overview-attention [data-go=devices]").click()
        expect(page.locator("#pending")).to_be_visible()
        page.set_viewport_size({"width":320,"height":700})
        snap(page,"pending-compact")
        page.locator("#pending-list button").click()
        expect(page.locator("#dialog-title")).to_have_text("撤销待领取的授权？")
        page.locator("#dialog-inner button[type=submit]").click()
        expect(page.locator("#pending")).to_be_hidden()
        expect(page.locator("#empty")).to_be_visible()
        expect(page.locator("#device-quota")).to_be_hidden()
        api("client/poll", {"ticket":draft["ticket"]}, status=404)
        page.set_viewport_size({"width":1366,"height":900})
        tokens = []
        installs = {}
        for platform, label in [("windows", "书房电脑"), ("android", "随身手机"), ("linux", "工作站")]:
            installs[platform] = secrets.token_hex(24)
            pending = api("client/start", {"platform":platform,"label":label,"installation":installs[platform]})
            ticket = {"ticket":pending["ticket"]}
            assert api("client/poll", ticket)["status"] == "waiting"
            if not tokens:
                page.goto(ORIGIN + "/#activate")
                expect(page.locator("#pair-code")).to_be_visible()
                assert page.url.endswith("#activate")
                page.reload()
                expect(page.locator("#pair-code")).to_be_visible()
            else:
                page.locator("#add").click()
            page.locator("#pair-code").fill(pending["code"].lower())
            page.locator("#dialog-inner button[type=submit]").click()
            expect(page.locator("#dialog-title")).to_have_text("确认这台设备")
            expect(page.locator("#pair-alias")).to_have_count(0)
            expect(page.locator("#dialog-inner")).to_contain_text(label)
            expect(page.locator("#pair-remaining")).to_contain_text("剩余确认时间")
            expect(page.locator("#pair-value")).to_have_text(pending["code"])
            expect(page.locator("#pair-value")).to_have_attribute("dir","ltr")
            expect(page.locator("#pair-account bdi").first).to_have_text("一川")
            expect(page.locator("#pair-account bdi").last).to_have_text(page.locator("#user-no").inner_text())
            expect(page.locator(".pair-summary .badge use")).to_have_attribute(
                "href", "#i-phone" if platform == "android" else "#i-device")
            expect(page.locator("#dialog-inner button.secondary")).to_be_focused()
            assert pending["ticket"] not in page.content()
            if not tokens:
                snap(page, "pair")
                for width in (320, 390, 768):
                    page.set_viewport_size({"width":width,"height":700})
                    for part in ("dialog","#pair-value","#pair-account"):
                        assert page.locator(part).evaluate("e => e.scrollWidth <= e.clientWidth")
                    snap(page, "pair-" + str(width), full_page=False)
                page.set_viewport_size({"width":1366,"height":900})
            page.locator("#dialog-inner button[type=submit]").click()
            expect(page.locator("dialog")).not_to_be_visible()
            expect(page.locator("#pair-value")).to_have_count(0)
            assert pending["code"] not in page.content()
            expect(page.locator("#pending")).to_be_visible()
            grant = api("client/poll", ticket)
            assert grant["confirmWithin"] == 120 and grant["expiresIn"] == 604800
            token = grant["token"]
            if not tokens:
                page.set_viewport_size({"width":320,"height":760})
                card = page.locator(".device").filter(has_text=label)
                expect(card).to_contain_text("待客户端确认", timeout=7500)
                expect(card).to_contain_text("返回客户端完成登录")
                assert card.evaluate("e => e.scrollWidth <= e.clientWidth")
                snap(page, "receipt-compact", full_page=False)
                page.locator('[data-section="security"]').click()
                row = page.locator("#sessions .record").filter(has_text=label)
                expect(row).to_contain_text("待客户端确认")
                expect(row.locator(".until")).to_contain_text("确认期限")
                assert row.evaluate("e => e.scrollWidth <= e.clientWidth")
                assert token not in page.content()
            brief = api("client/me", token=token)
            assert brief["nickname"] == "一川" and "pendingReceipt" not in brief
            if not tokens:
                expect(row.locator(".until")).to_contain_text("到期时间", timeout=7500)
                expect(row).not_to_contain_text("待客户端确认")
                page.locator('[data-section="devices"]').click()
                expect(card).to_contain_text("已登录")
                page.set_viewport_size({"width":1366,"height":900})
            tokens.append(token)
            expect(page.locator("#device-count")).to_have_text(str(len(tokens)), timeout=7500)
            expect(page.locator("#pending")).to_be_hidden()
        page.reload()
        expect(page.locator(".device")).to_have_count(3)
        expect(page.locator("#quota-info")).to_have_text("已用 3 / 30 个设备名额")
        expect(page.locator(".device").get_by_text("退出登录")).to_have_count(3)
        # 只在已读取的登记中筛选，搜索文字不能出现在请求、地址栏和浏览器存储中。
        search = page.locator("#device-search")
        status = page.locator("#device-state")
        visible = page.locator(".device:visible")
        matches = page.locator("#device-matches")
        clear = page.locator("#clear-devices")
        expect(search).to_be_visible()
        sent = []
        def capture(request):
            sent.append(request.method)
        page.on("request", capture)
        search.fill("ＡＮＤＲＯＩＤ  手机")
        expect(visible).to_have_count(1)
        expect(visible).to_contain_text("随身手机")
        expect(matches).to_contain_text("1 / 3")
        status.select_option("ended")
        expect(visible).to_have_count(0)
        expect(matches).to_contain_text("没有匹配")
        expect(page.locator("#empty")).to_be_hidden()
        status.select_option("active")
        expect(visible).to_have_count(1)
        assert not sent and "手机" not in page.url
        assert not page.evaluate("Object.keys(localStorage).length || Object.keys(sessionStorage).length")
        page.remove_listener("request",capture)
        search.fill("随身手机")
        page.locator("#profile-refresh").click()
        expect(page.locator("#profile-refresh")).to_be_enabled()
        expect(visible).to_have_count(1)
        expect(search).to_have_value("随身手机")
        expect(status).to_have_value("active")
        for width in (1440, 1024, 768, 390, 320):
            page.set_viewport_size({"width":width,"height":844})
            assert page.locator("#device-tools").evaluate("e => e.scrollWidth <= e.clientWidth")
            assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
            if width == 390:
                snap(page, "device-filter-phone")
        clear.focus()
        page.keyboard.press("Enter")
        expect(visible).to_have_count(3)
        expect(search).to_be_focused()
        expect(search).to_have_value("")
        expect(status).to_have_value("all")
        expect(matches).to_be_hidden()
        page.set_viewport_size({"width":1366,"height":900})
        print("通过  本地设备搜索、状态组合、无匹配、全角和大小写、刷新保留及键盘清除")
        expect(page.locator('.avatar')).to_have_text('一川')
        for card in page.locator(".device").all():
            label = card.locator("h2").inner_text()
            expect(card.get_by_text("重命名",exact=True)).to_have_accessible_name("重命名设备「"+label+"」")
            expect(card.get_by_text("移除设备",exact=True)).to_have_accessible_name("移除设备「"+label+"」")
        snap(page, "devices")
        for width in (320, 390, 768, 1024):
            page.set_viewport_size({"width":width,"height":844})
            assert page.locator(".device .row").evaluate_all(
                "rows => rows.every(r => r.scrollWidth <= r.clientWidth && Array.from(r.children).every(b => b.offsetHeight >= 44))")
            if width == 390:
                mobile = page.locator(".device").filter(has_text="随身手机")
                exit_phone = mobile.get_by_role("button", name="退出「随身手机」的账号登录")
                exit_phone.focus()
                page.keyboard.press("Enter")
                expect(page.locator("#dialog-inner")).to_contain_text("Android · 随身手机")
                expect(page.locator("#dialog-inner")).to_contain_text("保留设备名称")
                expect(page.locator("#dialog-inner")).to_contain_text("已建立的远控连接不受影响")
                expect(page.locator("#dialog-inner button.secondary")).to_be_focused()
                snap(page, "device-signout-phone", full_page=False)
                page.keyboard.press("Escape")
                expect(exit_phone).to_be_focused()
                assert api("client/me", token=tokens[1])["deviceLabel"] == "随身手机"
            snap(page, "devices-" + str(width))
        page.set_viewport_size({"width":1366,"height":900})
        # 同一台客户端使用不同名称重新申请。不能把本次填写的名称当作已登记的备注。
        repeat = api("client/start", {"platform":"linux", "label":"设计室电脑", "installation":installs["linux"]})
        page.locator("#add").click()
        page.locator("#pair-code").fill(repeat["code"])
        page.locator("#dialog-inner button[type=submit]").click()
        expect(page.locator("#pair-alias bdi")).to_have_text("工作站")
        expect(page.locator(".pair-summary h3")).to_have_text("设计室电脑")
        expect(page.locator("#pair-tip")).to_contain_text("替换这台设备的旧会话")
        assert repeat["ticket"] not in page.content()
        assert installs["linux"] not in page.content()
        snap(page, "pair-again")
        page.set_viewport_size({"width":320, "height":680})
        assert page.locator("dialog").evaluate("e => e.scrollWidth <= e.clientWidth")
        snap(page, "pair-again-phone", full_page=False)
        page.keyboard.press("Escape")
        expect(page.locator("#pair-alias")).to_have_count(0)
        api("client/cancel", {"ticket":repeat["ticket"]})
        page.set_viewport_size({"width":1366, "height":900})
        page.locator(".device").first.get_by_text("重命名").click()
        page.locator("#new-name").fill("<b>测试</b>")
        page.locator("#dismiss").click()
        expect(page.locator("#discard-note")).to_contain_text("设备名称")
        assert "<b>测试</b>" not in page.locator("#dialog").inner_text()
        page.keyboard.press("Escape")
        expect(page.locator("#new-name")).to_have_value("<b>测试</b>")
        page.locator("#dialog-inner button[type=submit]").click()
        expect(page.locator(".device-grid")).to_contain_text("<b>测试</b>")
        assert not page.locator(".device-grid b").count()
        page.locator(".device").first.get_by_text("移除设备").click()
        page.locator("#dialog-inner button[type=submit]").click()
        expect(page.locator(".device")).to_have_count(2)
        api("client/me", token=tokens[2], status=401)
        page.locator("[data-section=overview]").click()
        expect(page.locator("#overview-attention")).to_be_hidden()
        expect(page.locator("#summary-devices")).to_have_text("2")
        for width in (320, 390, 768, 900, 1024, 1366):
            page.set_viewport_size({"width":width,"height":844})
            page.evaluate("window.scrollTo(0,0)")
            snap(page, "overview-"+str(width), full_page=False)
            assert page.locator("#dashboard nav").evaluate("n => n.getBoundingClientRect().bottom <= innerHeight + 1")
            assert page.locator(".overview-hero").evaluate("n => n.scrollWidth <= n.clientWidth + 1")
        page.set_viewport_size({"width":1366,"height":900})
        for item in ["activity", "security"]:
            page.locator("[data-section="+item+"]").click()
            expect(page.locator("#"+item)).to_be_visible()
            page.reload()
            expect(page.locator("#"+item)).to_be_visible()
            snap(page, item)
            page.set_viewport_size({"width": 360,"height": 780})
            if item == "security":
                expect(page.locator("#identity-help")).to_contain_text("仅支持邮箱")
                expect(page.locator("#sessions .until time")).to_have_count(3)
                expect(page.locator("#verify-window")).to_contain_text("有效至")
                # 查找只筛选本页已读到的标题，切换类型不会对未显示的登录会话执行批量操作。
                toggle = page.locator("#session-toggle")
                session_query = page.locator("#session-search")
                session_type = page.locator("#session-type")
                shown = page.locator("#sessions .record:visible")
                expect(toggle).to_have_attribute("aria-expanded", "false")
                page.keyboard.press("Control+k")
                expect(session_query).to_be_focused()
                expect(toggle).to_have_attribute("aria-expanded", "true")
                expect(session_query).to_have_attribute("aria-keyshortcuts", "Control+K Meta+K")
                session_query.fill("随身　ＡＮＤＲＯＩＤ")
                expect(shown).to_have_count(1)
                expect(shown).to_contain_text("随身手机")
                expect(page.locator("#session-matches")).to_have_text("显示 1 / 3 个会话")
                expect(page.locator("#revoke-others")).to_be_hidden()
                assert "随身" not in page.url and not page.evaluate("localStorage.length || sessionStorage.length")
                page.keyboard.press("Meta+k")
                expect(session_query).to_be_focused()
                assert session_query.evaluate("el => el.selectionEnd - el.selectionStart === el.value.length")
                expect(shown).to_have_count(1)
                session_type.select_option("browser")
                expect(shown).to_have_count(0)
                expect(page.locator("#session-matches")).to_have_text("没有匹配的会话")
                page.locator("#clear-sessions").click()
                expect(session_query).to_be_focused()
                session_type.select_option("browser")
                expect(shown).to_have_count(1)
                expect(shown).to_contain_text("当前会话")
                expect(shown.locator("button")).to_have_count(0)
                session_type.select_option("other")
                expect(shown).to_have_count(2)
                session_type.select_option("client")
                session_query.fill("随身")
                expect(shown).to_have_count(1)
                assert shown.first.evaluate("""row => {
                    const bounds = row.getBoundingClientRect();
                    const nav = document.querySelector('nav').getBoundingClientRect();
                    return bounds.top >= 0 && bounds.bottom <= nav.top;
                }"""), "首条会话被手机导航遮挡"
                snap(page, "sessions-filter-phone", full_page=False)
                for width in (320,390,560,768,1024,1366):
                    page.set_viewport_size({"width":width,"height":780})
                    for selector in ("#sessions","#identities","#verification-status","#session-tools","#security"):
                        assert page.locator(selector).evaluate("e => e.scrollWidth <= e.clientWidth")
                session_query.press("Escape")
                expect(shown).to_have_count(3)
                expect(session_query).to_be_focused()
                session_query.press("Escape")
                expect(page.locator("#session-tools")).to_be_hidden()
                expect(toggle).to_be_focused()
                expect(page.locator("#revoke-others")).to_be_visible()
                page.set_viewport_size({"width":360,"height":780})
            snap(page, item+"-phone")
            page.set_viewport_size({"width": 1366,"height": 900})
        page.locator("[data-section=activity]").click()
        # 筛选在服务器分页之前进行。登录记录和昵称变更可能已经落在第二页。
        expect(page.locator("[data-section=activity]")).to_be_enabled()
        page.locator("[data-events=login]").click()
        expect(page.locator("[data-events=login]")).to_have_attribute("aria-pressed","true")
        expect(page.locator("#session-hint")).to_be_visible()
        expect(page.locator("#events time").first).to_contain_text(re.compile(r"\d\d:\d\d:\d\d"))
        expect(page.locator("#events")).to_contain_text("邮箱验证码登录")
        expect(page.locator("#events")).to_contain_text("注册千里目账号")
        expect(page.locator("#events")).not_to_contain_text("移除设备")
        expect(page.locator("#more-events")).to_be_hidden()
        page.locator("#refresh").click()
        expect(page.locator("#refresh")).to_be_enabled()
        expect(page.locator("[data-events=login]")).to_have_attribute("aria-pressed","true")
        for width in (320,360,390,560,768,1024,1440):
            page.set_viewport_size({"width":width, "height":800})
            for selector in (".event-filters","#events","#activity"):
                assert page.locator(selector).evaluate("e => e.scrollWidth <= e.clientWidth")
            if width == 390:
                snap(page, "activity-login-phone")
        page.set_viewport_size({"width":1366,"height":900})
        page.locator("[data-events=devices]").click()
        expect(page.locator("#session-hint")).to_be_hidden()
        expect(page.locator("#events")).to_contain_text("移除设备")
        expect(page.locator("#events")).not_to_contain_text("邮箱验证码登录")
        page.locator("[data-events=account]").focus()
        page.keyboard.press("Enter")
        expect(page.locator("#events")).to_contain_text("修改昵称")
        expect(page.locator("#events")).not_to_contain_text("移除设备")
        page.locator("[data-events=all]").click()
        expect(page.locator("[data-events=all]")).to_have_attribute("aria-pressed","true")
        expect(page.locator("#more-events")).to_be_visible()
        page.locator("#more-events").click()
        expect(page.locator("#more-events")).to_be_hidden()
        assert 12 < page.locator("#events .record").count() <= 24
        page.locator("[data-events=login]").click()
        page.locator("#manage-sessions").click()
        expect(page.locator("#session-title")).to_be_focused()
        expect(page.locator("#security")).to_be_visible()
        expect(page.locator("#session-hint")).to_be_hidden()
        page.locator("#account-export").click()
        expect(page.locator("#dialog-inner")).to_contain_text("脱敏邮箱")
        with page.expect_download() as download_info:
            page.locator("#dialog-inner button[type=submit]").click()
        downloaded = download_info.value
        try:
            assert re.fullmatch(r"QianLiMu-account-[0-9-]+\.json", downloaded.suggested_filename)
            raw = downloaded.path().read_text(encoding="utf-8")
            profile = json.loads(raw)
            assert profile["昵称"] == "一川" and profile["邮箱"] == "de***@qianlimu.test"
            assert len(profile["登录设备"]) == 2 and len(profile["活动记录"]) > 12
            assert profile["我的电脑"] == []
            assert not profile["已绑定微信"] and len(profile["协议记录"]) == 1
            assert not any(credential in raw for credential in tokens + ["demo@qianlimu.test","ticket","session"])
        finally:
            downloaded.delete()
        expect(page.locator("dialog")).not_to_be_visible()
        # 先核对并单独退出手机，保留桌面登录，再验证全部退出。
        phone = page.locator("#sessions .record").filter(has_text="随身手机")
        expect(phone).to_contain_text("Android")
        phone.get_by_role("button", name="退出 Android · 随身手机 的会话").click()
        expect(page.locator("#dialog-inner")).to_contain_text("Android · 随身手机")
        expect(page.locator("#dialog-inner")).to_contain_text("登录于")
        page.keyboard.press("Escape")
        expect(page.locator("#sessions .record")).to_have_count(3)
        toggle.click()
        session_query.fill("随身")
        phone.get_by_role("button").click()
        page.locator("#dialog-inner button[type=submit]").click()
        expect(page.locator("#sessions .record")).to_have_count(2)
        expect(page.locator("#session-matches")).to_have_text("没有匹配的会话")
        expect(page.locator("#revoke-others")).to_be_hidden()
        toggle.click()
        expect(toggle).to_be_hidden()
        expect(page.locator("#session-title")).to_be_focused()
        expect(shown).to_have_count(2)
        api("client/me", token=tokens[1], status=401)
        assert api("client/me", token=tokens[0])["nickname"] == "一川"
        page.locator("#revoke-others").click()
        page.locator("#dialog-inner button[type=submit]").click()
        expect(page.locator("#sessions .record")).to_have_count(1)
        for token in tokens[:2]:
            api("client/me", token=token, status=401)
        page.locator("[data-section=devices]").click()
        expect(page.locator(".session-state.inactive")).to_have_count(2)
        status.select_option("active")
        expect(visible).to_have_count(0)
        status.select_option("ended")
        expect(visible).to_have_count(2)
        clear.click()
        old_cookie = next(c for c in context.cookies(ORIGIN) if c["name"] == "qlm_local")
        (OUTBOX / "test-session-aged").touch()
        # 模拟客户端从浏览器新文档进入，保证读取服务端推进后的复核时限。
        # 同页片段跳转和带片段刷新已在首次添加设备时单独验证。
        page.goto("about:blank")
        page.goto(ORIGIN + "/#activate")
        expect(page.locator("#dialog-title")).to_have_text("重新验证身份")
        expect(page.locator("#pair-code")).to_have_count(0)
        expect(page.locator("#verify-code")).to_be_visible()
        snap(page, "reauth-email")
        page.locator("#dialog-inner button.inline").click()
        expect(page.locator("#dialog-inner button.inline")).to_contain_text("秒后重发")
        fresh_mail = next(text for f in OUTBOX.glob("qlm-*.mail")
                          if "重新验证千里目账号" in (text := f.read_text(encoding="utf-8")))
        proof = re.search(r"验证码为 ([0-9]{6})", fresh_mail)[1]
        page.locator("#verify-code").fill(proof)
        page.locator("#dialog-inner button[type=submit]").click()
        expect(page.locator("#pair-code")).to_be_visible()
        new_cookie = next(c for c in context.cookies(ORIGIN) if c["name"] == "qlm_local")
        assert old_cookie["value"] != new_cookie["value"]
        assert new_cookie["httpOnly"] and new_cookie["sameSite"] == "Lax"
        assert proof not in page.url and proof not in page.locator("body").inner_text()
        page.keyboard.press("Escape")
        page.locator("[data-section=security]").click()
        expect(page.locator("#sessions .record")).to_have_count(1)
        page.locator("#close-account").click()
        expect(page.locator("#confirm-delete")).to_be_visible()
        page.keyboard.press("Escape")
        page.locator("#signout").click()
        expect(page.locator("#login")).to_be_visible()
        assert "一川" not in page.locator("body").text_content()
        assert not page.locator("#dialog-inner input").count()
        assert not outside, outside
        assert not errors, errors
        print("浏览器登录、三端确认、撤销待领取的授权、分页记录、脱敏下载、会话撤销、过期后邮箱复核、恢复设备确认、注销前取消与退出均通过，未请求任何外部资源。")
    except Exception:
        print("浏览器错误", errors, "外部请求", outside, "提示", page.locator("#toast").text_content())
        page.screenshot(path=OUTPUT / "failure.png", full_page=True)
        raise
    finally:
        context.close()


def check_recovery_failures(browser):
    # 仅模拟本机回执，复现旧服务、重发、切换邮箱、回包缺失以及提交结果不确定的情况。
    context = browser.new_context(locale="zh-CN",viewport={"width":320,"height":740})
    context.route("**/*",lambda route: route.continue_() if urlsplit(route.request.url).netloc == urlsplit(ORIGIN).netloc else route.abort())
    page = context.new_page()
    page.set_default_timeout(6000)
    address = "retry@qianlimu.test"
    endpoint = ORIGIN + "/api/v1/password/recovery/"
    receipts, submitted = [], []

    def reply(route):
        if route.request.url.endswith("/request"):
            challenge = secrets.token_urlsafe(32)
            receipts.append(challenge)
            body = {"expiresIn":300,"retryAfter":1}
            if len(receipts) != 3:
                body["challenge"] = challenge
            route.fulfill(json=body)
        else:
            submitted.append(route.request.post_data_json["challenge"])
            if len(submitted) == 1:
                route.fulfill(status=429,headers={"Retry-After":"2"},body="unavailable")
            elif len(submitted) == 2:
                route.fulfill(status=400,json={"error":"invalid_code"})
            else:
                route.fulfill(status=502,body="unknown")

    def fill_password():
        page.locator("#recovery-code").fill("123456")
        page.locator("#new-password").fill("仅供隔离测试-1234")
        page.locator("#confirm-password").fill("仅供隔离测试-1234")

    try:
        page.route(endpoint + "*",reply)
        legacy = api("config")
        del legacy["passwordRecovery"]
        page.route(ORIGIN + "/api/v1/config",lambda route: route.fulfill(json=legacy))
        page.goto(ORIGIN + "/")
        page.locator("#mode-password").click()
        page.locator("#forgot-password").click()
        expect(page.locator("dialog")).to_contain_text("暂不支持直接找回密码")
        page.get_by_role("button",name="使用验证码登录").click()
        expect(page.locator("#code")).to_be_enabled()
        assert not receipts
        page.unroute(ORIGIN + "/api/v1/config")
        page.reload()
        page.locator("#mode-password").click()
        page.locator("#email").fill(address)
        page.locator("#forgot-password").click()
        send = page.locator("#recovery-form button[data-mail-action]")
        save = page.locator("#recovery-form button[type=submit]")
        send.click()
        expect(send).to_be_disabled()
        fill_password()
        send.click()
        expect(page.locator("#recovery-code")).to_have_value("")
        fill_password()
        save.click()
        expect(save).to_be_disabled()
        expect(save).to_contain_text("秒后重试")
        page.locator("#recovery-form").evaluate("form => form.requestSubmit()")
        assert submitted == [receipts[1]]
        expect(send).to_be_enabled()
        expect(save).to_be_enabled()
        save.click()
        expect(page.locator("#dialog-note")).to_contain_text("请检查绑定邮箱")
        assert submitted == [receipts[1],receipts[1]]
        send.click()
        expect(page.locator("#recovery-code-hint")).to_contain_text("没有收到完整的找回凭证")
        fill_password()
        save.click()
        expect(page.locator("#dialog-note")).to_contain_text("请在本窗口获取")
        send.click()
        expect(send).to_be_disabled()
        fill_password()
        page.locator("#recovery-email").fill("another@qianlimu.test")
        for key in ("recovery-code","new-password","confirm-password"):
            expect(page.locator("#" + key)).to_have_value("")
        fill_password()
        save.click()
        expect(page.locator("#dialog-note")).to_contain_text("请在本窗口获取")
        assert submitted == [receipts[1],receipts[1]]
        send.click()
        expect(send).to_be_disabled()
        fill_password()
        save.click()
        expect(page.locator("#loading")).to_contain_text("暂时无法确认密码是否已重置")
        expect(page.locator("#recovery-form")).to_have_count(0)
        assert len(receipts) == 5 and submitted == [receipts[1],receipts[1],receipts[4]]
        print("找回密码兼容旧服务，重发和切换邮箱不会混用凭证，回执不完整或提交结果丢失时不自动重试。")
    finally:
        context.close()


def check_password(browser):
    # 只使用隔离信箱和本次测试的模拟时钟。网页设置的密码须可在客户端登录。
    address = "password-" + secrets.token_hex(26) + "@qianlimu.test"
    assert 64 < len(address) <= 254
    password = secrets.token_urlsafe(16)
    aged = OUTBOX / "test-session-aged"
    recovery_aged = OUTBOX / "test-recovery-aged"
    aged.unlink(missing_ok=True)
    context = browser.new_context(locale="zh-CN", viewport={"width": 390, "height": 844})
    context.set_default_timeout(6000)
    page = context.new_page()
    errors = []
    page.on("pageerror", lambda error: errors.append(str(error)[:120]))
    context.route("**/*", lambda route: route.continue_() if urlsplit(route.request.url).netloc == urlsplit(ORIGIN).netloc else route.abort())

    def proof(action):
        text = next(text for path in OUTBOX.glob("qlm-*.mail")
                    if address in (text := path.read_text("utf-8")) and action in text)
        return re.search(r"验证码为 ([0-9]{6})", text)[1]

    try:
        page.goto(ORIGIN + "/")
        page.locator("#mode-password").click()
        expect(page.locator("#code")).to_be_disabled()
        snap(page, "password-login-mobile")
        login_password = page.locator("#login-password")
        show_password = page.get_by_role("button", name="显示账号密码")
        expect(login_password).to_have_attribute("type", "password")
        login_password.fill("仅用于核对显示状态")
        show_password.press("Enter")
        expect(login_password).to_have_attribute("type", "text")
        expect(login_password).to_have_attribute("spellcheck", "false")
        expect(login_password).to_have_attribute("autocomplete", "current-password")
        expect(page.get_by_role("button", name="隐藏账号密码")).to_be_focused()
        page.evaluate("window.dispatchEvent(new PageTransitionEvent('pagehide'))")
        expect(login_password).to_have_attribute("type", "password")
        expect(login_password).to_have_value("仅用于核对显示状态")
        show_password.click()
        page.locator("#mode-code").click()
        page.locator("#mode-password").click()
        expect(login_password).to_have_attribute("type", "password")
        expect(login_password).to_have_value("")
        page.locator("#forgot-password").click()
        expect(page.locator("#dialog-title")).to_have_text("找回账号密码")
        expect(page.locator("#recovery-email")).to_be_focused()
        page.locator("#new-password").fill("仅供本地验证")
        page.get_by_role("button", name="显示新密码").click()
        expect(page.locator("#new-password")).to_have_attribute("type", "text")
        page.locator("#recovery-email").fill(address)
        expect(page.locator("#new-password")).to_have_attribute("type", "password")
        expect(page.locator("#new-password")).to_have_value("")
        page.locator("#dismiss").click()
        page.locator("#mode-code").click()
        expect(page.locator("#code")).to_be_enabled()
        page.locator("#email").fill(address)
        page.locator("#send-code").click()
        expect(page.locator("#send-code")).to_contain_text("秒后重发")
        page.locator("#code").fill(proof("注册或登录千里目"))
        page.locator("#agreed").check()
        page.locator("#login-go").click()
        expect(page.locator("#overview")).to_be_visible()
        aged.touch()
        page.reload()
        page.locator("#edit-avatar").click()
        save_avatar = page.get_by_role("button", name="保存头像")
        expect(save_avatar).to_be_disabled()
        # 模拟大图解码较慢。不能提前提交旧预设，后选的图案也不能被迟到的图片覆盖。
        slow_photo = """() => {
            const decode = window.createImageBitmap;
            window.createImageBitmap = source => new Promise(resolve => {
                window.finishPhoto = async () => {
                    window.createImageBitmap = decode;
                    resolve(await decode(source));
                };
            });
        }"""
        page.evaluate(slow_photo)
        page.locator("#dialog-inner input[type=file]").set_input_files(OUTPUT / "password-login-mobile.png")
        expect(save_avatar).to_be_disabled()
        expect(page.locator("#dialog-note")).to_contain_text("正在处理图片")
        page.keyboard.press("Escape")
        expect(page.locator("#discard-note")).to_contain_text("头像")
        assert page.locator("dialog").evaluate("e => e.scrollWidth <= e.clientWidth")
        snap(page, "avatar-discard", full_page=False)
        page.keyboard.press("Escape")
        expect(page.locator("#dialog-note")).to_be_visible()
        expect(page.locator("#dialog-note")).to_contain_text("正在处理图片")
        page.keyboard.press("Escape")
        page.get_by_role("button",name="放弃修改").click()
        page.locator("#edit-avatar").click()
        page.evaluate("finishPhoto()")
        expect(save_avatar).to_be_disabled()
        page.get_by_role("button", name="山峰").click()
        expect(save_avatar).to_be_enabled()
        page.evaluate(slow_photo)
        page.locator("#dialog-inner input[type=file]").set_input_files(OUTPUT / "password-login-mobile.png")
        expect(save_avatar).to_be_disabled()
        page.get_by_role("button", name="松树").click()
        page.locator("#dismiss").click()
        page.evaluate("finishPhoto()")
        expect(page.get_by_role("button", name="继续编辑")).to_be_focused()
        page.keyboard.press("Enter")
        expect(page.get_by_role("button", name="松树")).to_be_focused()
        expect(page.get_by_role("button", name="松树")).to_have_attribute("aria-pressed", "true")
        expect(save_avatar).to_be_enabled()
        snap(page, "avatar-choices")
        save_avatar.click()
        expect(page.locator("#avatar canvas")).to_be_visible()
        page.locator("[data-section=security]").click()
        page.locator("#edit-password").click()
        send = page.locator("#dialog-inner button[data-mail-action]")
        send.click()
        expect(send).to_contain_text("秒后重发")
        page.locator("#password-code").fill(proof("设置或重置千里目账号登录密码"))
        page.locator("#new-password").fill(password)
        page.locator("#confirm-password").fill("mismatch")
        page.get_by_role("button", name="显示新密码").click()
        expect(page.locator("#new-password")).to_have_attribute("type", "text")
        page.get_by_role("button", name="显示确认新密码").click()
        expect(page.locator("#new-password")).to_have_attribute("type", "password")
        expect(page.locator("#confirm-password")).to_have_attribute("type", "text")
        page.get_by_role("button", name="保存密码").click()
        expect(page.locator("#confirm-password")).to_have_attribute("type", "password")
        expect(page.locator("#dialog-note")).to_contain_text("不一致")
        page.locator("#confirm-password").fill(password)
        page.get_by_role("button", name="保存密码").click()
        expect(page.locator("#edit-password")).to_have_text("修改密码")
        data = {"email":address,"password":password,"platform":"android","installation":secrets.token_hex(16),"label":"随身手机"}
        token = api("client/password/login", data)["token"]
        initial = api("client/me", token=token)
        assert initial["avatar"] == "avatar-2"
        page.locator("[data-section=overview]").click()
        page.locator("#edit-avatar").click()
        page.get_by_role("button", name="月亮").click()
        page.get_by_role("button", name="松树").click()
        page.keyboard.press("Escape")
        expect(page.locator("#dialog")).not_to_be_visible()
        page.locator("#edit-avatar").click()
        page.get_by_role("button", name="月亮").click()
        # 打开编辑框后，由同一个账号的原生客户端先保存另一张头像。
        changed = api("client/profile", {
            "nickname":initial["nickname"],"deviceLabel":initial["deviceLabel"],
            "expectedNickname":initial["nickname"],"expectedDeviceLabel":initial["deviceLabel"],
            "avatar":"avatar-5","expectedAvatarRevision":initial["avatarRevision"]
        }, token=token)
        with page.expect_response(ORIGIN + "/api/v1/me/avatar") as conflict:
            save_avatar.click()
        assert conflict.value.status == 409
        expect(page.locator("#toast")).to_contain_text("头像已在其他地方更新")
        page.locator("#edit-avatar").click()
        expect(page.get_by_role("button", name="海浪")).to_have_attribute("aria-pressed", "true")
        page.locator("#dialog-inner input[type=file]").set_input_files(OUTPUT / "password-login-mobile.png")
        expect(save_avatar).to_be_enabled()
        save_avatar.click()
        expect(page.locator("#toast")).to_have_text("头像已更新")
        updated = api("client/me", token=token)
        assert updated["avatar"].startswith("/9j/") and updated["avatarRevision"] != changed["avatarRevision"]
        # 新设备首读前不能管理会话，首读后允许由现有原生客户端退出它。网页登录和本机均保留。
        second = api("client/password/login", {**data,"installation":secrets.token_hex(16),"label":"备用手机"})["token"]
        api("client/sessions", token=second, status=403)
        assert len(api("client/sessions", token=token)["sessions"]) == 1
        api("client/me", token=second)
        listing = api("client/sessions", token=token)
        first, remote = listing["sessions"]
        assert first["current"] and not remote["current"] and remote["label"] == "备用手机"
        assert set(remote) == {"id","label","platform","current","seenAt"}
        assert 0 < remote["seenAt"] <= listing["serverTime"]
        chosen = {"id":remote["id"],"expectedLabel":remote["label"]}
        remaining = api("client/sessions/revoke", chosen, token=token)["sessions"]
        assert len(remaining) == 1 and remaining[0]["id"] == first["id"]
        api("client/me", token=second, status=401)
        api("client/sessions/revoke", chosen, token=token, status=409)
        api("client/me", token=token)
        page.locator("#signout").click()
        page.set_viewport_size({"width": 1280, "height": 860})
        page.locator("#mode-password").click()
        page.locator("#email").fill(address)
        page.locator("#email").press("Enter")
        expect(page.locator("#login-password")).to_be_focused()
        page.locator("#login-password").fill(password)
        show_password.click()
        # 未勾协议时浏览器直接拦截提交，也应恢复遮挡且不丢失输入。
        page.locator("#login-go").click()
        expect(page.locator("#agreed-error")).to_be_visible()
        expect(login_password).to_have_attribute("type", "password")
        expect(login_password).to_have_value(password)
        show_password.click()
        page.locator("#agreed").check()
        page.locator("#login-go").click()
        expect(page.locator("#overview")).to_be_visible()
        expect(page.locator("#login-password")).to_have_value("")
        expect(login_password).to_have_attribute("type", "password")
        page.locator("[data-section=security]").click()
        expect(page.locator("#sessions")).to_contain_text("密码登录")
        page.locator("#edit-password").click()
        snap(page, "password-change")
        page.locator("#current-password").fill(password)
        page.get_by_role("button", name="显示当前密码").click()
        expect(page.locator("#current-password")).to_have_attribute("type", "text")
        page.get_by_role("button", name="隐藏当前密码").click()
        expect(page.locator("#current-password")).to_have_attribute("type", "password")
        page.locator("#new-password").fill(password + "新")
        page.locator("#confirm-password").fill(password + "新")
        page.get_by_role("button", name="保存密码").click()
        expect(page.locator("#sessions .record")).to_have_count(1)
        api("client/me", token=token, status=401)
        # 再向前推进测试时钟，进入专用找回窗口。重置成功后仍须用户手动登录。
        page.locator("#signout").click()
        expect(page.locator("#login")).to_be_visible()
        recovery_aged.touch()
        old = api("client/password/login", {**data,"password":password + "新"})["token"]
        api("client/me", token=old)
        page.locator("#mode-password").click()
        page.locator("#email").fill(address)
        page.locator("#forgot-password").click()
        email = page.locator("#recovery-email")
        send = page.locator("#recovery-form button[data-mail-action]")
        save = page.get_by_role("button",name="重置密码")
        expect(email).to_have_value(address)
        long_address = "a" * 243 + "@qianlimu.test"
        email.fill(long_address)
        expect(email).to_have_value(long_address)
        assert not email.evaluate("el => el.checkValidity()")
        email.fill(address)
        assert email.evaluate("el => el.checkValidity()")
        for width in (320,390,1280):
            page.set_viewport_size({"width":width,"height":844})
            assert page.locator("#dialog, #recovery-form .field, #recovery-form .actions").evaluate_all(
                "els => els.every(el => el.scrollWidth <= el.clientWidth && el.offsetHeight >= 44)")
            snap(page,"recovery-"+str(width))
        page.set_viewport_size({"width":390,"height":844})
        traffic = []
        page.on("request", lambda req: traffic.append(urlsplit(req.url).path) if req.method == "POST" else None)
        with page.expect_response(ORIGIN + "/api/v1/password/recovery/request") as issued:
            send.click()
        assert issued.value.status == 200
        receipt = issued.value.json()
        assert set(receipt) == {"expiresIn","retryAfter","challenge"}
        expect(send).to_be_disabled()
        expect(page.locator("#recovery-code-hint")).to_contain_text("后到期")
        snap(page,"recovery-wait")
        assert receipt["challenge"] not in page.content()
        assert page.evaluate("!localStorage.length && !sessionStorage.length")
        latest = proof("找回千里目账号密码")
        page.locator("#recovery-code").fill(latest)
        fresh = secrets.token_urlsafe(18)
        page.locator("#new-password").fill(fresh)
        page.locator("#confirm-password").fill("mismatch")
        save.click()
        expect(page.locator("#dialog-note")).to_contain_text("不一致")
        page.locator("#confirm-password").fill(fresh)
        page.locator("#recovery-code").fill("000001" if latest == "000000" else "000000")
        save.click()
        expect(page.locator("#dialog-note")).to_contain_text("请检查绑定邮箱")
        page.locator("#recovery-code").fill(latest[:3] + "-" + latest[3:])
        save.click()
        expect(page.locator("#intro")).to_contain_text("密码已重置")
        expect(page.locator("#login-password")).to_be_focused()
        expect(page.locator("#login-password")).to_have_value("")
        expect(page.locator("#email")).to_have_value(address)
        expect(page.locator("#agreed")).not_to_be_checked()
        assert not context.cookies(ORIGIN)
        assert traffic == ["/api/v1/password/recovery/request"] + ["/api/v1/password/recovery/reset"] * 2
        assert len([p for p in OUTBOX.glob("qlm-*.mail") if address in (text := p.read_text("utf-8"))
                    and "找回千里目账号密码" in text]) == 1
        api("client/me", token=old, status=401)
        api("client/password/login", {**data,"password":password + "新"}, status=400)
        page.locator("#login-password").fill(fresh)
        page.locator("#agreed").check()
        page.locator("#login-go").click()
        expect(page.locator("#overview")).to_be_visible()
        assert not errors, errors
        print("浏览器邮箱验证、头像裁剪与跨端冲突保护、密码登录、单台退出、网页改密、单封邮件找回和长邮箱回归通过。")
    finally:
        recovery_aged.unlink(missing_ok=True)
        aged.touch()
        context.close()


with sync_playwright() as pw:
    channel = os.getenv("QLM_TEST_BROWSER", "chrome")
    browser = pw.chromium.launch(headless=True, **({"channel":channel} if channel != "chromium" else {}))
    try:
        run(browser)
        check_password(browser)
        check_recovery_failures(browser)
        check_sessions(browser, ORIGIN, OUTBOX, api)
    finally:
        browser.close()
