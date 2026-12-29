"""用同源的多个浏览器标签页复现会话变化、迟到的响应和登录后断网。"""
import re
import secrets
import time
from datetime import datetime, timedelta, timezone
from urllib.parse import urlsplit

from playwright.sync_api import expect


def check_sessions(browser, origin, mailbox, client_api):
    if not re.fullmatch(r"http://127\.0\.0\.1:\d+", origin):
        raise ValueError("仅允许本次隔离测试服务")
    base = origin + "/api/v1/"
    errors, external = [], []

    def local(route):
        if urlsplit(route.request.url).netloc != urlsplit(origin).netloc:
            external.append(route.request.resource_type)
            return route.abort()
        return route.continue_()

    def new_context():
        context = browser.new_context(locale="zh-CN", reduced_motion="reduce")
        context.set_default_timeout(5500)
        context.route("**/*", local)
        context.on("weberror", lambda error: errors.append(type(error.error).__name__))
        return context

    def tab(context):
        page = context.new_page()
        # 新建的隔离标签页应完成配置读取，直接等待登录表单可用，避免依靠网络静默时长。
        page.goto(origin + "/")
        expect(page.locator("#login")).to_be_visible()
        return page

    def proof(address):
        for path in mailbox.glob("qlm-*.mail"):
            text = path.read_text(encoding="utf-8")
            if "收件人 " + address in text:
                return re.search(r"验证码为 ([0-9]{6})", text)[1]
        raise AssertionError("临时测试信箱没有收到预期的测试邮件")

    def login(page, address, *, after_error=False):
        expect(page.locator("#login")).to_be_visible()
        page.locator("#email").fill(address)
        page.locator("#send-code").click()
        expect(page.locator("#send-code")).to_contain_text("秒后重发")
        page.locator("#code").fill(proof(address))
        page.locator("#agreed").check()
        page.locator("#login-form").evaluate("form => { form.requestSubmit(); form.requestSubmit(); }")
        if not after_error:
            expect(page.locator("#dashboard")).to_be_visible()

    def held_request(page, path, click):
        saved = []

        def hold(route):
            saved.append((route, route.fetch(max_redirects=0)))

        page.route(base + path, hold, times=1)
        click()
        deadline = time.monotonic() + 5
        while not saved and time.monotonic() < deadline:
            page.wait_for_timeout(30)
        assert len(saved) == 1 and saved[0][1].ok
        return saved[0]

    # 只在这个虚拟标签页中调整时钟，验证睡眠和改时不会给过期验证码续期。
    context = new_context()
    try:
        page = tab(context)
        page.set_viewport_size({"width":320, "height":720})
        page.locator("#email").fill("first-wait@qianlimu.test")
        delayed, data = held_request(page, "email/request", page.locator("#send-code").click)
        page.locator("#email").fill("second-wait@qianlimu.test")
        page.locator("#code").fill("123456")
        delayed.fulfill(response=data)
        expect(page.locator("#send-code")).to_be_enabled()
        expect(page.locator("#code")).to_have_value("123456")
        expect(page.locator("#code-hint")).to_be_hidden()
        expect(page.locator("#toast")).to_be_hidden()
        page.locator("#send-code").click()
        expect(page.locator("#code-hint")).to_contain_text("后到期")
        expect(page.locator("#code")).to_have_value("")
        expect(page.locator("#send-code")).to_be_disabled()
        page.evaluate("""() => {
            window.normalClock = Date.now;
            Date.now = () => normalClock() + 301000;
            document.dispatchEvent(new Event('visibilitychange'));
        }""")
        expect(page.locator("#code-hint")).to_contain_text("已到期")
        expect(page.locator("#send-code")).to_be_enabled()
        page.evaluate("""() => {
            Date.now = window.normalClock;
            document.dispatchEvent(new Event('visibilitychange'));
        }""")
        expect(page.locator("#code-hint")).to_contain_text("已到期")
        # 重发失败时旧码已经失效。界面清掉旧值和剩余时间，继续遵守服务端给出的等待时间。
        page.locator("#email").fill("fail-send@qianlimu.test")
        page.locator("#send-code").click()
        expect(page.locator("#code-hint")).to_contain_text("后到期")
        page.locator("#code").fill("123456")
        page.evaluate("""() => {
            Date.now = () => normalClock() + 65000;
            document.dispatchEvent(new Event('visibilitychange'));
        }""")
        expect(page.locator("#send-code")).to_be_enabled()
        page.route(base + "email/request",lambda route: route.fulfill(status=503,
                   json={"error":"mail_failed","message":"本次验证码未能投递，请稍后重新获取。","retryAfter":52}),times=1)
        page.locator("#send-code").click()
        expect(page.locator("#send-code")).to_contain_text("秒后重发")
        expect(page.locator("#code")).to_have_value("")
        expect(page.locator("#code-hint")).to_be_hidden()
        expect(page.locator("#toast")).to_contain_text("未能投递")
        page.evaluate("Date.now = normalClock")
        page.locator("#email").fill("hour-wait@qianlimu.test")
        expect(page.locator("#code-hint")).to_be_hidden()
        page.route(base + "email/request", lambda r: r.fulfill(status=429,
                   json={"error":"slow_down", "message":"请稍后重试", "retryAfter":3600}), times=1)
        page.locator("#send-code").click()
        expect(page.locator("#send-code")).to_have_text(re.compile(r"\d\d:\d\d 后重发"))
        expect(page.locator("#send-code")).to_be_disabled()
        assert page.locator("#mail-inputs").evaluate("e => e.scrollWidth <= e.clientWidth")
        page.locator("#email").fill("free@qianlimu.test")
        expect(page.locator("#send-code")).to_be_enabled()
        # 邮件先于接口到达时，不得清空用户刚输入的验证码。网络中断只提示核对，不代用户再次发信。
        requests = []
        page.on("request", lambda r: requests.append(1) if r.url == base + "email/request" else None)
        send = page.locator("#send-code")
        field = page.locator("#code")
        hint = page.locator("#code-hint")
        page.locator("#email").fill("delayed-receipt@qianlimu.test")
        delayed, data = held_request(page, "email/request", send.click)
        field.fill("123675")
        delayed.fulfill(response=data)
        expect(hint).to_contain_text("后到期")
        expect(field).to_have_value("123675")
        page.locator("#email").fill("no-receipt@qianlimu.test")
        field.fill("551122")
        delayed, data = held_request(page, "email/request", send.click)
        delayed.abort("connectionreset")
        expect(hint).to_contain_text("发送结果待确认")
        expect(page.locator("#toast")).to_contain_text("请先查看测试信箱")
        expect(field).to_have_value("")
        expect(send).to_be_enabled()
        page.evaluate("window.dispatchEvent(new Event('online'))")
        assert len(requests) == 2
        assert page.locator("#mail-inputs").evaluate("e => e.scrollWidth <= e.clientWidth")
        page.locator("#email").fill("partial-receipt@qianlimu.test")
        expect(hint).to_be_hidden()
        page.route(base + "email/request", lambda r: r.fulfill(status=200,json={"expiresIn":300}), times=1)
        send.click()
        expect(hint).to_contain_text("发送结果待确认")
        expect(page.locator("#toast")).not_to_contain_text("已写入")
        page.locator("#email").fill("late@qianlimu.test")
        expect(hint).to_be_hidden()
        paused = []
        page.route(base + "email/request", lambda r: paused.append(r), times=1)
        with page.expect_request(base + "email/request"):
            send.click()
        page.locator("#email").fill("other@qianlimu.test")
        page.locator("#email").fill("late@qianlimu.test")
        field.fill("243165")
        paused[0].abort("connectionreset")
        expect(send).to_be_enabled()
        expect(field).to_have_value("243165")
        expect(hint).to_be_hidden()
        assert len(requests) == 4
        print("通过  验证码先到、回复丢失、回复缺项、切换邮箱后旧请求失败时不覆盖新输入或重复发信")
        assert not page.evaluate("Object.keys(localStorage).length || Object.keys(sessionStorage).length")
    finally:
        context.close()

    context = new_context()
    try:
        first, second = tab(context), tab(context)
        logins = []
        context.on("request", lambda req: logins.append(1) if req.url == base + "email/login" else None)
        login(first, "tabs-a@qianlimu.test")
        expect(second.locator("#dashboard")).to_be_visible()
        old_id = first.locator("#user-no").inner_text()
        expect(second.locator("#user-no")).to_have_text(old_id)
        assert len(logins) == 1
        for current in (first,second):
            current.locator("[data-section=security]").click()
            current.locator("#verify-session").click()
            expect(current.locator("dialog button.inline")).to_be_disabled()
            expect(current.locator("#verify-code-hint")).to_contain_text("同一邮箱共用发送间隔")
            current.keyboard.press("Escape")
            current.locator("#change-mail").click()
            expect(current.locator("#send-old")).to_be_disabled()
            expect(current.locator("#send-new")).to_be_enabled()
            expect(current.locator("#change-old-hint")).to_be_visible()
            expect(current.locator("#change-new-hint")).to_be_hidden()
            current.keyboard.press("Escape")
            current.locator("[data-section=devices]").click()
            expect(current.locator("[data-section=devices]")).to_be_enabled()

        def navigate(fragment):
            assert first.evaluate("""fragment => new Promise(resolve => {
                if (location.hash === '#' + fragment) return resolve(false);
                addEventListener('hashchange', () => resolve(true), {once:true});
                location.hash = fragment;
            })""", fragment)

        # 配置和账号资料都可能比用户打开的设备确认链接更晚到达。
        for path in ("config", "me"):
            paused, data = held_request(first, path, lambda: first.reload(wait_until="domcontentloaded"))
            navigate("activate")
            paused.fulfill(response=data)
            expect(first.locator("#pair-code")).to_be_visible()
            assert first.url.endswith("#activate")
            navigate("devices")
            expect(first.locator("dialog")).not_to_be_visible()
            expect(first).to_have_url(origin + "/#devices")
            # 用户已经返回，则迟到的资料不能再次打开授权界面。
            paused, data = held_request(first, path, lambda: first.reload(wait_until="domcontentloaded"))
            navigate("activate")
            navigate("devices")
            paused.fulfill(response=data)
            expect(first.locator("#dashboard")).to_be_visible()
            expect(first.locator("#pair-code")).to_have_count(0)
            expect(first).to_have_url(origin + "/#devices")

        # 保留一个已在服务端处理完的旧请求。关闭表单并打开新窗口后才让它抵达浏览器。
        first.locator("[data-section=overview]").click()
        first.locator("#rename").click()
        first.locator("#new-name").fill("分屏联测")
        delayed, response = held_request(first, "me/rename",
                                        first.locator("#dialog-inner button[type=submit]").click)
        expect(first.locator("#new-name")).not_to_be_editable()
        first.keyboard.press("Escape")
        first.locator("#shortcut-pair").click()
        expect(first.locator("#pair-code")).to_be_visible()
        delayed.fulfill(response=response)
        expect(first.locator("#nickname")).to_have_text("分屏联测")
        expect(first.locator("#pair-code")).to_be_visible()
        first.keyboard.press("Escape")

        # 旧的资料请求在另一个标签页退出后才返回，不能恢复上一个账号的显示。
        first.locator("[data-section=activity]").click()
        expect(first.locator("[data-section=activity]")).to_be_enabled()
        # 空分类、旧分类回复和临时断网均不应在新选择下混入上一批活动。
        delayed, response = held_request(first, "account/activity", first.locator("[data-events=login]").click)
        first.locator("[data-events=devices]").click()
        expect(first.locator("#events-empty")).to_be_visible()
        expect(first.locator("#event-count")).to_have_text("共 0 条记录")
        delayed.fulfill(response=response)
        expect(first.locator("#events")).to_be_empty()
        expect(first.locator("[data-events=devices]")).to_have_attribute("aria-pressed","true")
        first.route(base + "account/activity", lambda r: r.abort("internetdisconnected"), times=1)
        first.locator("[data-events=account]").click()
        expect(first.locator("#toast")).to_contain_text("服务连接失败")
        expect(first.locator("[data-events=devices]")).to_have_attribute("aria-pressed","true")
        first.locator("[data-events=account]").click()
        expect(first.locator("#events")).to_contain_text("修改昵称")
        first.locator("[data-events=all]").click()
        expect(first.locator("[data-events=all]")).to_have_attribute("aria-pressed","true")
        delayed, response = held_request(first, "me", first.locator("#refresh").click)
        first.locator("[data-section=overview]").click()
        first.locator("#rename").click()
        first.locator("#new-name").fill("过期的输入")
        first.keyboard.press("Escape")
        expect(first.locator("#discard-note")).to_be_visible()
        second.locator("#signout").click()
        expect(second.locator("#login")).to_be_visible()
        expect(first.locator("#login")).to_be_visible()
        delayed.fulfill(response=response)
        expect(first.locator("#refresh")).to_be_enabled()
        expect(first.locator("#dialog")).not_to_be_visible()
        expect(first.locator("#new-name")).to_have_count(0)
        expect(first.locator("#discard-note")).to_have_count(0)
        assert "分屏联测" not in first.locator("body").text_content()
        assert old_id not in first.locator("body").text_content()

        # 登录已成功，首次读取资料时断网。恢复后仅重读资料，不提交第二次登录。
        second.route(base + "me", lambda route: route.abort("internetdisconnected"), times=1)
        login(second, "tabs-b@qianlimu.test", after_error=True)
        expect(second.locator("#loading")).to_contain_text("邮箱验证已完成")
        expect(second.locator("#code")).to_have_value("")
        expect(first.locator("#dashboard")).to_be_visible()
        current_id = first.locator("#user-no").inner_text()
        assert current_id != old_id
        second.locator("#retry").click()
        expect(second.locator("#user-no")).to_have_text(current_id)
        assert len(logins) == 2

        # 服务端当前时间和浏览器本机时钟可能不同。仅改变一次测试响应中的剩余秒数。
        headers = {"X-Qlm-Request":"1","Content-Type":"application/json"}
        isolated = browser.new_context()
        try:
            client = isolated.request
            result = client.post(base + "client/start", headers=headers, max_redirects=0,
                                 data={"label":"جهاز 这是设备名称 <b>示例</b>", "platform":"android", "installation":"preview-only-tablet-0001"})
            assert result.ok
            pending = result.json()

            def almost_expired(route):
                response = route.fetch(max_redirects=0)
                assert response.ok
                body = response.json()
                body["serverTime"] = body["expiresAt"] - 1400
                route.fulfill(response=response, json=body)

            first.route(base + "devices/review", almost_expired, times=1)
            first.locator("[data-section=devices]").click()
            first.locator("#empty-add").click()
            first.locator("#pair-code").fill(pending["code"])
            first.locator("#dialog-inner button[type=submit]").click()
            expect(first.locator("#pair-retry")).to_be_visible()
            expect(first.locator("#dialog-inner button[type=submit]")).to_have_count(0)
            expect(first.locator("#pair-value")).to_have_count(0)
            assert pending["code"] not in first.content()
            first.locator("#pair-retry").click()
            first.locator("#pair-code").fill(pending["code"])
            first.locator("#dialog-inner button[type=submit]").click()
            expect(first.locator("#pair-remaining")).to_contain_text("剩余确认时间")
            first.set_viewport_size({"width":320,"height":560})
            expect(first.locator("#pair-value")).to_have_text(pending["code"])
            expect(first.locator(".pair-summary h3")).to_have_attribute("dir","auto")
            expect(first.locator(".pair-summary h3 b")).to_have_count(0)
            assert first.locator("dialog").evaluate("e => e.scrollWidth <= e.clientWidth")
            assert client.post(base + "client/cancel", headers=headers, max_redirects=0,
                               data={"ticket":pending["ticket"]}).ok
            first.locator("#dialog-inner button[type=submit]").click()
            expect(first.locator("#pair-retry")).to_be_visible()
            expect(first.locator("#pair-remaining")).to_contain_text("已取消")
            expect(first.locator("#pair-value")).to_have_count(0)
            first.keyboard.press("Escape")
            expect(first.locator("#pending")).not_to_be_visible()

            # 服务端已经批准，但浏览器没收到回包。恢复过程只能读取资料，不能再发批准请求。
            result = client.post(base + "client/start", headers=headers, max_redirects=0,
                                 data={"label":"测试笔记本", "platform":"windows", "installation":"local-preview-laptop-0001"})
            assert result.ok
            pending = result.json()
            submissions = []
            first.on("request", lambda req: submissions.append(req.method) if req.url == base + "devices/approve" else None)
            first.locator("#empty-add").click()
            first.locator("#pair-code").fill(pending["code"])
            first.locator("#dialog-inner button[type=submit]").click()
            expect(first.locator("#pair-value")).to_be_visible()
            lost, reply = held_request(first, "devices/approve", first.locator("#dialog-inner button[type=submit]").click)
            assert reply.ok
            expect(first.locator("#pair-remaining")).to_contain_text("正在提交")
            lost.abort("connectionreset")
            expect(first.locator("#dialog-title")).to_have_text("请核对登录结果")
            expect(first.locator("#pair-value")).to_have_count(0)
            expect(first.locator("#dialog-inner button[type=submit]")).to_have_count(0)
            assert pending["code"] not in first.content()
            first.route(base + "me", lambda route: route.abort("internetdisconnected"), times=1)
            first.locator("#pair-check-result").click()
            expect(first.locator("#dialog-note")).to_contain_text("服务连接失败")
            first.locator("#pair-check-result").click()
            expect(first.locator("#dialog")).not_to_be_visible()
            expect(first.locator("#pending-list")).to_contain_text("测试笔记本")
            assert submissions == ["POST"]
            first.locator("#pending-list button").click()
            first.locator("#dialog-inner button[type=submit]").click()
            expect(first.locator("#pending")).not_to_be_visible()
            assert client.post(base + "client/poll",headers=headers,max_redirects=0,
                               data={"ticket":pending["ticket"]}).status == 404
        finally:
            isolated.close()

        assert not first.evaluate("Object.keys(localStorage).length")
        assert not second.evaluate("document.cookie")
        second.locator("#signout").click()
        expect(first.locator("#login")).to_be_visible()
        print("通过：多标签登录和退出同步、重复提交合并、切换对话框、过期响应与登录后断网恢复。")
    finally:
        context.close()

    # 登录回包不完整、身份复核断网、注销中断、退出成功但回包丢失时，只允许重新读状态。
    context = new_context()
    try:
        page = tab(context)
        requests = []
        page.on("request", lambda req: requests.append(req.url[len(base):])
                if req.method == "POST" and req.url.startswith(base) else None)
        address = "interrupted@qianlimu.test"
        lost, response = held_request(page, "email/login", lambda:login(page,address,after_error=True))
        # 保留真实登录回包的 Cookie，模拟成功响应被截断。
        lost.fulfill(response=response,body='{"unfinished":')
        expect(page.locator("#loading")).to_contain_text("没有收到完整的登录结果")
        expect(page.locator("#code")).to_have_value("")
        expect(page.locator("#email")).to_have_value("")
        expect(page.locator("#agreed")).not_to_be_checked()
        page.locator("#retry").click()
        expect(page.locator("#dashboard")).to_be_visible()
        identity = page.locator("#user-no").inner_text()
        assert requests.count("email/login") == requests.count("email/request") == 1

        def enter_security():
            page.locator("[data-section=security]").click()
            expect(page.locator("[data-section=security]")).to_be_enabled()

        enter_security()
        for path,title,trigger in (
                ("email/verify-session", "没有收到完整的验证结果", "#verify-session"),
                ("account/close", "没有收到完整的注销结果", "#close-account")):
            page.route(base + path, lambda route: route.abort("internetdisconnected"), times=1)
            page.locator(trigger).click()
            page.locator("#verify-code").fill("123456")
            if path == "account/close":
                page.locator("#confirm-delete").fill("注销账号")
            page.locator("#dialog-inner form").evaluate("f => {f.requestSubmit();f.requestSubmit()}")
            expect(page.locator("#loading")).to_contain_text(title)
            expect(page.locator("#verify-code")).to_have_count(0)
            expect(page.locator("#confirm-delete")).to_have_count(0)
            expect(page.locator("#dashboard")).to_be_hidden()
            assert identity not in page.content()
            page.locator("#retry").click()
            expect(page.locator("#user-no")).to_have_text(identity)
            expect(page.locator("#security")).to_be_visible()
            assert requests.count(path) == 1

        lost, _ = held_request(page, "logout", page.locator("#signout").click)
        lost.abort("connectionreset")
        expect(page.locator("#loading")).to_contain_text("暂时无法确认是否已经退出")
        expect(page.locator("#nickname")).to_be_empty()
        page.locator("#retry").click()
        expect(page.locator("#login")).to_be_visible()
        assert requests.count("logout") == 1 and requests.count("email/login") == 1
        assert context.request.get(base + "me", max_redirects=0).status == 401
    finally:
        context.close()

    # 换了登录身份之后才收到旧请求的网络错误，不能遮住新资料。
    context = new_context()
    try:
        active, other_tab = tab(context), tab(context)
        login(active, "old-access@qianlimu.test")
        expect(other_tab.locator("#dashboard")).to_be_visible()
        previous_id = active.locator("#user-no").inner_text()
        active.locator("[data-section=security]").click()
        active.locator("#verify-session").click()
        active.locator("#verify-code").fill("123456")
        late = []
        active.route(base + "email/verify-session", lambda route:late.append(route), times=1)
        with active.expect_request(base + "email/verify-session"):
            active.locator("#dialog-inner button[type=submit]").click()
        expect(active.locator("#dialog-inner button[type=submit]")).to_be_disabled()
        other_tab.locator("#signout").click()
        expect(active.locator("#login")).to_be_visible()
        login(other_tab,"new-access@qianlimu.test")
        new_id = other_tab.locator("#user-no").inner_text()
        assert previous_id != new_id and len(late) == 1
        expect(active.locator("#user-no")).to_have_text(new_id)
        with active.expect_event("requestfailed"):
            late[0].abort("connectionreset")
        active.wait_for_load_state("networkidle")
        expect(active.locator("#dashboard")).to_be_visible()
        expect(active.locator("#loading")).to_be_hidden()
        expect(active.locator("#user-no")).to_have_text(new_id)
        other_tab.locator("#signout").click()
        expect(active.locator("#login")).to_be_visible()
    finally:
        context.close()

    # 禁用此测试上下文的广播接口，检查不支持跨标签页通知时的服务端并发保护。
    context = new_context()
    try:
        # 仅推进这两个测试标签页的时钟。避免机器繁忙时，短会话先于弹窗或断网操作到期。
        start = datetime.now(timezone.utc).replace(microsecond=0)
        context.clock.install(time=start - timedelta(minutes=1))
        context.clock.pause_at(start)
        context.add_init_script("Object.defineProperty(globalThis,'BroadcastChannel',{value:undefined});")
        stale = tab(context)
        anonymous = tab(context)
        login(stale, "guard-a@qianlimu.test")
        stale.locator("#rename").click()
        stale.locator("#new-name").fill("仅旧账号可用")
        headers = {"X-Qlm-Request": "1", "Origin": origin, "Content-Type": "application/json"}

        def call(path, body=None):
            if body is None:
                result = context.request.get(base + path, max_redirects=0)
            else:
                result = context.request.post(base + path, data=body, headers=headers, max_redirects=0)
            assert result.ok, (path, result.status)
            return result.json() if result.body() else {}

        old_session = next(s["id"] for s in call("me")["sessions"] if s["current"])
        call("logout", {})
        address = "guard-b@qianlimu.test"
        call("email/request", {"email":address, "purpose":"login"})
        call("email/login", {"email":address, "code":proof(address), "agreement":call("config")["agreement"]})
        other = call("me")
        with stale.expect_response(base + "me/rename") as response:
            stale.locator("#dialog-inner button[type=submit]").click()
        assert response.value.status == 409
        assert response.value.request.headers["x-qlm-session"] == old_session
        expect(stale.locator("#user-no")).to_have_text("ID  " + other["userId"])
        expect(stale.locator("#dialog")).not_to_be_visible()
        assert call("me")["nickname"] == other["nickname"]
        anonymous.locator("#email").fill("no-delivery@qianlimu.test")
        with anonymous.expect_response(base + "email/request") as response:
            anonymous.locator("#send-code").click()
        assert response.value.status == 409
        assert response.value.request.headers["x-qlm-session"] == "anonymous"
        expect(anonymous.locator("#user-no")).to_have_text("ID  " + other["userId"])
        assert all("no-delivery@qianlimu.test" not in f.read_text(encoding="utf-8")
                   for f in mailbox.glob("qlm-*.mail"))
        # 在另一个客户端重新登录、回包丢失和断网时，核对本次点击始终只影响当时显示的会话。
        installation = secrets.token_hex(24)
        label = "我的平板 · 家庭"

        def register(name):
            pending = client_api("client/start", {"platform":"android","label":name,"installation":installation})
            call("devices/approve", {"code":pending["code"]})
            token = client_api("client/poll", {"ticket":pending["ticket"]})["token"]
            assert client_api("client/me", token=token)["deviceLabel"] == label
            return token

        def show_exit():
            card.get_by_role("button", name="退出「" + label + "」的账号登录").click()
            expect(stale.locator("#dialog-inner")).to_contain_text("Android · " + label)
            expect(stale.locator("#dialog-inner")).to_contain_text("登录于")

        client = register(label)
        stale.reload()
        expect(stale.locator("#dashboard")).to_be_visible()
        stale.locator("[data-section=devices]").click()
        card = stale.locator(".device").filter(has_text=label)
        submit = stale.locator("#dialog-inner button[type=submit]")
        show_exit()
        replacement = register("重新申请")
        client_api("client/me", token=client, status=401)
        with stale.expect_response(base + "sessions/revoke") as response:
            submit.click()
        assert response.value.status == 404
        expect(stale.locator("#toast")).to_contain_text("这台设备有新的登录")
        expect(card).to_contain_text("已登录")
        assert client_api("client/me", token=replacement)["deviceLabel"] == label

        sent = []
        stale.on("request", lambda req: sent.append(1) if req.url == base + "sessions/revoke" else None)
        show_exit()
        stale.route(base + "sessions/revoke", lambda route: route.abort("internetdisconnected"), times=1)
        submit.click()
        expect(stale.locator("#toast")).to_contain_text("仍在列表中")
        assert len(sent) == 1
        show_exit()
        delayed, response = held_request(stale, "sessions/revoke", submit.click)
        delayed.abort("connectionreset")
        expect(stale.locator("#toast")).to_contain_text("已核对，此会话已结束")
        expect(card).to_contain_text("已退出")
        expect(card.get_by_text("退出登录")).to_have_count(0)
        expect(card.get_by_text("移除设备")).to_be_visible()
        assert len(sent) == 2
        client_api("client/me", token=replacement, status=401)
        third = register("名称保持不变")
        # 缩短仅此页面看到的剩余时限，不修改服务端记录。到期应只更新界面，不发送任何撤销请求。
        def short_sessions(route):
            response = route.fetch(max_redirects=0)
            assert response.ok
            data = response.json()
            end = data["serverTime"] + 1850
            data["freshUntil"] = end
            data["maxDevices"] = 2
            data["reservedUntil"] = [end]
            device = next(s for s in data["sessions"] if s["deviceId"])
            device["expiresAt"] = end
            data["approvals"] = [{"id":"display-only","platform":"windows","label":"即将过期的申请",
                                  "expiresAt":end,"approvedAt":data["serverTime"]}]
            route.fulfill(response=response,json=data)

        stale.route(base + "me", short_sessions, times=1)
        stale.reload(wait_until="domcontentloaded")
        expect(stale.locator("#pending-list")).to_contain_text("即将过期的申请")
        expect(stale.locator("#device-help")).to_contain_text("已登记设备仍可重新登录")
        expect(stale.locator("#quota-info")).to_have_text("已用 2 / 2 个设备名额，其中 1 个待领取")
        expect(stale.locator("#add")).to_be_enabled()
        expect(stale.locator("#sessions .until")).to_have_count(2)
        expect(stale.locator("#verify-window")).to_contain_text("有效至")
        expect(card).to_contain_text("已登录")
        context.clock.run_for(1850)
        expect(card).to_contain_text("已退出")
        expect(stale.locator("#pending")).to_be_hidden()
        expect(stale.locator("#quota-info")).to_have_text("已用 1 / 2 个设备名额")
        expect(stale.locator("#device-help")).to_contain_text("只有主动加入的电脑")
        expect(stale.locator("#sessions .until")).to_have_count(1)
        expect(stale.locator("#verify-window")).to_contain_text("敏感操作需要重新验证")
        assert len(sent) == 2 and client_api("client/me",token=third)["deviceLabel"] == label
        stale.reload()
        expect(stale.locator("#dashboard")).to_be_visible()
        show_exit()
        submit.click()
        expect(stale.locator("#toast")).to_contain_text("已退出登录会话")
        expect(card).to_contain_text("已退出")
        assert len(sent) == 3 and len(call("me")["devices"]) == 1
        client_api("client/me", token=third, status=401)

        # 设备端在网页失去连接期间完成首次读取。网页不能把未经复核的状态直接显示为已退出。
        stale.bring_to_front()
        stale.set_viewport_size({"width":320,"height":760})
        pending = client_api("client/start", {"platform":"android","label":label,"installation":installation})
        call("devices/approve", {"code":pending["code"]})
        received = client_api("client/poll", {"ticket":pending["ticket"]})["token"]
        refresh_button = stale.locator("#profile-refresh")
        warning = stale.locator("#profile-warning")
        stamp = stale.locator("#profile-at")
        def short_receipt(route):
            result = route.fetch(max_redirects=0)
            value = result.json()
            row = next(s for s in value["sessions"] if s["pendingReceipt"])
            row["expiresAt"] = value["serverTime"] + 1600
            route.fulfill(response=result, json=value)

        stale.route(base + "me", short_receipt, times=1)
        refresh_button.click()
        expect(card).to_contain_text("待客户端确认")
        expect(warning).to_be_hidden()
        last_stamp = stamp.get_attribute("datetime")
        assert last_stamp and last_stamp.endswith("Z")
        assert client_api("client/me", token=received)["deviceLabel"] == label
        stale.evaluate("window.dispatchEvent(new Event('offline'))")
        expect(warning).to_be_visible()
        context.clock.run_for(1600)
        expect(card).to_contain_text("状态待刷新")
        expect(card).not_to_contain_text("已退出")
        assert stale.locator("#profile-status").evaluate("e => e.scrollWidth<=e.clientWidth")
        requests = []
        def remember(req):
            if req.url.startswith(base):
                requests.append((req.method, req.url == base + "me"))
        stale.on("request", remember)
        # 自动恢复只执行一次只读请求。断网和截断响应都保留上次核对时间。
        blocked, valid = held_request(stale, "me", lambda: stale.evaluate("""() => {
            window.dispatchEvent(new Event('online'));
            window.dispatchEvent(new Event('online'));
        }"""))
        expect(refresh_button).to_be_disabled()
        # 保持恢复请求未完成，跨过设备确认的第一个 3.6 秒轮询周期，旧定时器不得插队。
        context.clock.run_for(3900)
        assert requests == [("GET", True)], requests
        blocked.abort()
        expect(refresh_button).to_be_enabled()
        expect(warning).to_be_visible()
        assert stamp.get_attribute("datetime") == last_stamp
        stale.route(base + "me", lambda r: r.fulfill(status=200, content_type="application/json", body="{}"), times=1)
        refresh_button.click()
        expect(refresh_button).to_be_enabled()
        expect(warning).to_be_visible()
        assert stamp.get_attribute("datetime") == last_stamp
        refresh_button.click()
        expect(warning).to_be_hidden()
        expect(card).to_contain_text("已登录")
        assert stamp.get_attribute("datetime") != last_stamp
        assert all(method == "GET" and valid_path for method,valid_path in requests)
        stale.remove_listener("request",remember)
        assert len(sent) == 3
        # 用户仍在编辑昵称时，不因网络变化打断输入或提交表单。
        stale.locator("[data-section=overview]").click()
        stale.locator("#rename").click()
        stale.locator("#new-name").fill("编辑内容应保留")
        stale.evaluate("""() => {
            window.dispatchEvent(new Event('offline'));
            window.dispatchEvent(new Event('online'));
        }""")
        expect(stale.locator("#new-name")).to_have_value("编辑内容应保留")
        stale.keyboard.press("Escape")
        stale.get_by_role("button",name="放弃修改").click()
        refresh_button.click()
        expect(warning).to_be_hidden()
        assert call("me")["nickname"] == other["nickname"]
        stale.locator("[data-section=devices]").click()
        print("通过  确认过期后重新核对，资料刷新只读、合并重试、断网及截断响应保留原核对时间")

        # 拒绝只有部分字段可用的资料，避免先替换标题后渲染失败，或把悬空的会话看作退出。
        before = stamp.get_attribute("datetime")
        def broken_profile(route):
            response = route.fetch(max_redirects=0)
            body = response.json()
            body["nickname"] = "残缺响应不能展示"
            body["devices"] = []
            route.fulfill(response=response, json=body)

        stale.route(base + "me", broken_profile, times=1)
        refresh_button.click()
        expect(warning).to_be_visible()
        expect(card).to_contain_text("已登录")
        expect(stale.locator("#nickname")).to_have_text(other["nickname"])
        assert stamp.get_attribute("datetime") == before
        refresh_button.click()
        expect(warning).to_be_hidden()

        # 丢失写请求回包后，只允许使用当前账号重新读取一次。重命名、移除和撤销都不能自动重发。
        writes = []
        def record_write(req):
            if req.method == "POST" and req.url.startswith(base):
                writes.append(req.url[len(base):])
        stale.on("request", record_write)
        toast = stale.locator("#toast")
        stale.locator("[data-section=overview]").click()
        stale.locator("#rename").click()
        stale.locator("#new-name").fill("新昵称 · 等待复核")
        lost, _ = held_request(stale, "me/rename", submit.click)
        lost.abort("connectionreset")
        expect(toast).to_contain_text("当前昵称与提交的内容一致")
        expect(stale.locator("#nickname")).to_have_text("新昵称 · 等待复核")
        stale.locator("[data-section=devices]").click()
        assert writes == ["me/rename"]

        card.get_by_text("重命名", exact=True).click()
        stale.locator("#new-name").fill("修改未送达")
        stale.route(base + "devices/rename", lambda r: r.abort("internetdisconnected"), times=1)
        submit.click()
        expect(toast).to_contain_text("设备名与提交的内容不同")
        expect(card).to_be_visible()
        card.get_by_text("重命名", exact=True).click()
        stale.locator("#new-name").fill("同名设备")
        lost, _ = held_request(stale, "devices/rename", submit.click)
        stale.route(base + "me", lambda r: r.abort("internetdisconnected"), times=1)
        lost.abort("connectionreset")
        expect(toast).to_contain_text("暂时无法确认操作结果")
        expect(warning).to_be_visible()
        expect(card).to_be_visible()
        refresh_button.click()
        expect(warning).to_be_hidden()
        card = stale.locator(".device").filter(has_text="同名设备")
        expect(card).to_be_visible()
        assert writes == ["me/rename","devices/rename","devices/rename"]

        # 原设备被移除后又用相同名称登记。新记录不能被迟到的结果误删。
        card.get_by_text("移除设备", exact=True).click()
        old_device = call("me")["devices"][0]["id"]
        lost, _ = held_request(stale, "devices/remove", submit.click)
        label = "同名设备"
        new_token = register(label)
        lost.abort("connectionreset")
        expect(toast).to_contain_text("另有同名设备")
        expect(card).to_contain_text("已登录")
        assert call("me")["devices"][0]["id"] != old_device and writes.count("devices/remove") == 1
        client_api("client/me", token=received, status=401)

        pending = client_api("client/start", {"platform":"windows","label":"发起新授权",
                                               "installation":secrets.token_hex(24)})
        call("devices/approve", {"code":pending["code"]})
        refresh_button.click()
        stale.locator("#pending-list").get_by_text("撤销授权", exact=True).click()
        lost, _ = held_request(stale, "devices/cancel-approval", submit.click)
        lost.abort("connectionreset")
        expect(toast).to_contain_text("不在待领取列表中")
        expect(stale.locator("#pending")).to_be_hidden()
        assert writes.count("devices/cancel-approval") == 1
        stale.locator("[data-section=security]").click()
        stale.locator("#revoke-others").click()
        lost, _ = held_request(stale, "sessions/revoke", submit.click)
        newest_token = register(label)
        lost.abort("connectionreset")
        expect(toast).to_contain_text("还有其他会话或待领取授权")
        expect(stale.locator("#sessions .record")).to_have_count(2)
        assert writes == ["me/rename","devices/rename","devices/rename","devices/remove",
                          "devices/cancel-approval","sessions/revoke"]
        client_api("client/me", token=new_token, status=401)
        assert client_api("client/me", token=newest_token)["deviceLabel"] == label
        stale.remove_listener("request",record_write)
        stale.locator("[data-section=devices]").click()
        expect(card).to_be_visible()
        print("通过  修改资料、同名设备重新登记、撤销授权及退出其他会话丢包后只读核对，保留新登录")
        # 确认期间其他页面改名、设备重登时，旧表单不能覆盖资料或移除新会话。
        stale.locator("[data-section=overview]").click()
        stale.locator("#rename").click()
        stale.locator("#new-name").fill("旧页面提交")
        call("me/rename", {"nickname":"另一个页面的新昵称"})
        with stale.expect_response(base + "me/rename") as conflict:
            submit.click()
        assert conflict.value.status == 409 and conflict.value.json()["error"] == "profile_changed"
        expect(toast).to_contain_text("本次未修改")
        expect(stale.locator("#nickname")).to_have_text("另一个页面的新昵称")
        stale.locator("[data-section=devices]").click()
        card.get_by_text("重命名", exact=True).click()
        stale.locator("#new-name").fill("不应覆盖新名称")
        current_device = call("me")["devices"][0]["id"]
        call("devices/rename", {"id":current_device,"label":"平板新名称"})
        with stale.expect_response(base + "devices/rename") as conflict:
            submit.click()
        assert conflict.value.status == 409
        expect(toast).to_contain_text("本次未修改")
        label = "平板新名称"
        card = stale.locator(".device").filter(has_text=label)
        expect(card).to_be_visible()
        card.get_by_text("移除设备",exact=True).click()
        expect(stale.locator("#dialog-inner")).to_contain_text("Android · 平板新名称")
        expect(stale.locator("#dialog-inner")).to_contain_text("登录于")
        after_prompt = register(label)
        with stale.expect_response(base + "devices/remove") as conflict:
            submit.click()
        assert conflict.value.status == 409
        expect(toast).to_contain_text("本次未修改")
        expect(card).to_contain_text("已登录")
        assert client_api("client/me",token=after_prompt)["deviceLabel"] == label
        client_api("client/me",token=newest_token,status=401)
        print("通过  另一个页面改名、确认移除期间设备重登均被识别，原表单未覆盖新状态")

        # 服务端返回即将到期的会话时，即便页面停留在弹窗中，也需及时清空资料。
        def almost_closed(route):
            response = route.fetch(max_redirects=0)
            assert response.ok
            body = response.json()
            body["expiresAt"] = body["serverTime"] + 1500
            route.fulfill(response=response, json=body)

        def expect_locked(page):
            expect(page.locator("#loading")).to_contain_text("登录时间已到")
            expect(page.locator("#login")).to_be_hidden()
            expect(page.locator("#dashboard")).to_be_hidden()
            expect(page.locator("#dialog")).not_to_be_visible()
            expect(page.locator("#new-name")).to_have_count(0)
            expect(page.locator("#verify-window")).to_be_empty()
            expect(page.locator("#identity-help")).to_be_empty()
            expect(page.locator("#profile-at")).to_be_empty()
            expect(page.locator("#profile-warning")).to_be_hidden()
            expect(page.locator("#sessions .until")).to_have_count(0)
            assert other["userId"] not in page.content()
            assert other["nickname"] not in page.content()

        expect(anonymous.locator("#overview")).to_be_visible()
        anonymous.route(base + "me", almost_closed, times=1)
        with anonymous.expect_response(base + "me"):
            anonymous.locator("#profile-refresh").click()
        expect(anonymous.locator("#profile-refresh")).to_be_enabled()
        anonymous.locator("#rename").click()
        anonymous.locator("#new-name").fill("即将到期的资料")
        context.clock.run_for(1499)
        expect(anonymous.locator("#new-name")).to_have_value("即将到期的资料")
        context.clock.run_for(1)
        expect_locked(anonymous)
        assert call("me")["userId"] == other["userId"]
        anonymous.locator("#retry").click()
        expect(anonymous.locator("#user-no")).to_have_text("ID  " + other["userId"])

        # 保留刷新响应，模拟浏览器休眠跨过到期时间。旧响应不能让已被隐藏的资料重新出现。
        pending, old = held_request(stale, "me", stale.locator("#profile-refresh").click)
        stale.evaluate("""() => {
            const before = Date.now();
            Date.now = () => before + 13 * 3600000;
            document.dispatchEvent(new Event("visibilitychange"));
        }""")
        expect_locked(stale)
        pending.fulfill(response=old)
        expect(stale.locator("[data-section=devices]")).to_be_enabled()
        expect_locked(stale)
        assert call("me")["userId"] == other["userId"]
        call("logout", {})
        print("通过：停用广播后，旧页面不能改写新账号或从旧登录表单发送邮件。到期和模拟休眠都会隐藏旧资料，未影响其他标签页。")
    finally:
        context.close()
    assert not external and not errors, (external, errors)
