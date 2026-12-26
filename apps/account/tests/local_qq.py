"""从已编译的类联测本机 QQ 邮箱模式。只用模拟收件端、临时数据库和隔离浏览器。"""
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
from http.client import HTTPConnection
import json
import os
from pathlib import Path
import re
import secrets
import socket
import subprocess
import sys
import tempfile
import time
from unittest.mock import patch

from playwright.sync_api import expect, sync_playwright
from desktop_portal import native_flow
from rehearse_mail import LOOP, PORT, check, check_quiet, fixture, receive

WEB = 18581
ORIGIN = f"http://{LOOP}:{WEB}"
SENDER = "qlm-fixture-" + secrets.token_hex(10) + "@qq.com"
RECIPIENT = "8" + "".join(secrets.choice("0123456789") for _ in range(9)) + "@qq.com"
PASSWORD = secrets.token_hex(16)
SECRET = secrets.token_hex(32)
DB_KEY = secrets.token_hex(32)


def api(path, data=None, *, status=200, headers=None):
    with_body = data is not None
    req = {"Content-Type": "application/json", "X-Qlm-Request": "1"}
    req.update(headers or {})
    conn = HTTPConnection(LOOP, WEB, timeout=12)
    try:
        conn.request("POST" if with_body else "GET", "/api/v1/" + path,
                     json.dumps(data).encode() if with_body else None, req)
        response = conn.getresponse()
        raw = response.read(65537)
        check(response.status == status and len(raw) <= 65536, f"{path} 返回 {response.status}")
        check(all(part.encode() not in raw for part in (RECIPIENT, SENDER, PASSWORD, SECRET, DB_KEY)),
              "接口响应含完整邮箱或配置字段")
        return json.loads(raw or b"{}")
    finally:
        conn.close()


def launch_args(java, cp, work):
    (work / "hosts").write_text("127.0.0.1 localhost smtp.qq.com\n", encoding="ascii")
    # 故意放置冲突配置，确保本机模式不会加载外部文件、环境变量和 Spring 参数。
    (work / "application.properties").write_text("server.port=0\nqlm.delivery=outbox\n", encoding="ascii")
    env = {k: v for k, v in os.environ.items() if k.upper() in {"SYSTEMROOT", "WINDIR", "COMSPEC", "LANG"}}
    env.update(TMP=str(work), TEMP=str(work), TMPDIR=str(work), QLM_ORIGIN="https://wrong.invalid",
               QLM_LISTEN="0.0.0.0", QLM_QQ_ONLY="false", QLM_WECHAT_ID="invalid", QLM_PORT="0",
               SPRING_DATASOURCE_URL="jdbc:invalid://wrong.invalid", QLM_SMTP_HOST="invalid.localhost")
    args = [java, "-Dfile.encoding=UTF-8", "-XX:ActiveProcessorCount=2", "-Xms48m", "-Xmx256m",
            "-Djava.io.tmpdir=.", "-Djdk.net.hosts.file=hosts", "@tls.args", "-cp", cp]
    checked = subprocess.run(args + ["cn.qianlimu.account.LocalQqTest$CheckHosts"], cwd=work, env=env,
                             stdin=subprocess.DEVNULL, capture_output=True, timeout=12)
    check(checked.returncode == 0, "专用 hosts 未生效，未启动任何发信测试")
    return args + ["cn.qianlimu.account.QianlimuAccount", "--local-qq"], env


def check_sender(work, command, server, smtp):
    args, env = command
    secrets_in = f"{SENDER}\n{PASSWORD}\n".encode("ascii")
    with ThreadPoolExecutor(max_workers=1) as pool:
        for outcome, expected in (("check", b"QLM_QQ_VERIFIED"), ("bad-auth", b"QLM_QQ_AUTH_FAILED")):
            server.settimeout(10)
            pending = pool.submit(receive, server, smtp, PASSWORD, None, outcome, SENDER)
            result = subprocess.run(args[:-1] + ["--local-qq-check"], input=secrets_in, cwd=work, env=env,
                                    capture_output=True, timeout=16)
            check(expected in result.stdout and (result.returncode == 0) == (outcome == "check"),
                  "核验发信配置结果不符")
            check(not any(p in result.stdout + result.stderr for p in secrets_in.splitlines()), "核验输出含配置明文")
            pending.result(timeout=12)
            check_quiet(server)
    check(not (work / "account.mv.db").exists(), "核验发信设置不应创建数据库")
    print("PASS 首次配置只核对加密登录、认证失败不重复提交、不建账号库", flush=True)


@contextmanager
def account(work, command, *, secret=SECRET, db_key=DB_KEY, success=True):
    args, env = command
    child = subprocess.Popen(args, cwd=work, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                             stderr=subprocess.STDOUT)
    stream = f"{SENDER}\n{PASSWORD}\n{secret}\n{db_key}\n".encode("ascii")
    with ThreadPoolExecutor(max_workers=1) as jobs:
        try:
            def ready():
                for line in child.stdout:
                    check(not any(value in line for value in stream.splitlines()), "启动日志出现配置明文")
                    if line.startswith(b"QLM_QQ_"):
                        return line.strip()
            check(jobs.submit(ready).result(timeout=18) == b"QLM_QQ_INPUT", "启动前握手失败")
            child.stdin.write(stream)
            child.stdin.flush()
            result = jobs.submit(ready).result(timeout=32)
            if success:
                check(result == b"QLM_QQ_READY" and child.poll() is None, "本机服务未能就绪")
                check(api("health").get("status") == "UP", "数据库健康检查未通过")
            else:
                check(result == b"QLM_QQ_UNAVAILABLE" and child.wait(timeout=8) != 0, "错误密钥未阻止启动")
            yield
        finally:
            try:
                child.stdin.close()
                child.wait(timeout=12)
            except (BrokenPipeError, subprocess.TimeoutExpired):
                if child.poll() is None:
                    child.kill()
                    child.wait(timeout=6)
                    raise
            finally:
                child.stdout.close()
        if success:
            check(child.returncode == 0, "关闭父进程管道后服务没有正常退出")


def request_code(page, pool, server, smtp, recipient, *, number=False, accept=True):
    server.settimeout(12)
    box = pool.submit(receive, server, smtp, PASSWORD, recipient, "accept" if accept else "reject", SENDER)
    email = page.locator("#email")
    email.fill(recipient.split("@")[0] if number else recipient)
    with page.expect_response(ORIGIN + "/api/v1/email/request") as response:
        page.locator("#send-code").click()
    check(response.value.status == (200 if accept else 503), "模拟邮箱回执不符")
    expect(email).to_have_value(recipient)
    value = box.result(timeout=15)
    check(value not in response.value.text() and recipient not in response.value.text(), "发信响应带回验证码或收件人")
    expect(page.locator("#send-code")).to_be_disabled()
    return value


def login(page, value, *, accepted=True):
    page.locator("#code").fill(value)
    check(not page.locator("#agreed").is_checked(), "协议不应默认勾选")
    page.locator("#agreed").check()
    with page.expect_response(ORIGIN + "/api/v1/email/login") as result:
        page.locator("#login-go").click()
    check(result.value.status == (200 if accepted else 400), "登录结果错误")
    if accepted:
        expect(page.locator("#overview")).to_be_visible()
        return page.locator("#user-no").inner_text()
    expect(page.locator("#toast")).to_contain_text("验证码不正确或已过期")
    page.locator("#agreed").uncheck()


def check_login_ui(page, output):
    page.goto(ORIGIN + "/", wait_until="networkidle")
    expect(page.locator("#email")).to_be_visible()
    expect(page.locator("#wx-go")).to_be_hidden()
    expect(page.locator("#other-methods")).to_be_hidden()
    expect(page.locator("#login-note")).to_contain_text("这台电脑")
    for link in ("#help", "#login [data-doc=terms]", "#login [data-doc=privacy]"):
        page.locator(link).click()
        expect(page.locator("dialog")).to_be_visible()
        check("微信" not in page.locator("dialog").inner_text(), "单一邮箱模式仍在引导微信登录")
        page.keyboard.press("Escape")
    page.locator("#email").focus()
    for width, height in ((320, 680), (390, 844), (1280, 800)):
        page.set_viewport_size({"width": width, "height": height})
        check(page.evaluate("document.documentElement.scrollWidth <= innerWidth"), "表单横向溢出")
        if width > 320:
            # 截图限空白表单。
            check(not page.locator("#email").input_value() and not page.locator("#code").input_value(), "截图前已有输入")
            page.screenshot(path=output / f"local-qq-{width}.png", full_page=True, animations="disabled")


def exercise(browser, output, work, command, server, smtp):
    ctx = browser.new_context(locale="zh-CN", timezone_id="Asia/Shanghai", service_workers="block",
                              accept_downloads=False)
    errors, writes = [], []
    def isolate(route):
        if not route.request.url.startswith(ORIGIN + "/"):
            errors.append("站外请求")
            route.abort()
        else:
            if route.request.method == "POST":
                writes.append(route.request.url)
            route.continue_()

    ctx.route("**/*", isolate)
    page = ctx.new_page()
    page.on("pageerror", lambda _: errors.append("脚本异常"))
    page.set_default_timeout(8500)
    with ThreadPoolExecutor(max_workers=1) as pool:
        with account(work, command):
            config = api("config")
            check(config["email"] and config["localQq"] and config["qqOnly"] and not config["wechat"]
                  and not config["testMailbox"] and not config["signedIn"], "本机邮箱功能声明不正确")
            check_login_ui(page, output)
            check(not writes, "访问空白表单触发写请求")
            marker = {"X-Qlm-Local-Browser": secrets.token_hex(32)}
            headers = {**marker, "Origin": ORIGIN}
            request = {"purpose": "login", "email": RECIPIENT}
            for bad in (marker, {"Origin": ORIGIN}, {**marker, "Origin": "http://127.0.0.1:18580"}):
                api("email/request", request, status=403, headers=bad)
            api("config", status=400, headers={"Host": "localhost:18581"})
            api("wechat/start", {}, status=403, headers=headers)
            rejected = api("email/request", {**request, "email": "test@example.com"}, status=400, headers=headers)
            check(rejected.get("error") == "qq_only", "没有拒绝非 QQ 邮箱")
            check_quiet(server)
            print("PASS 仅限回环、拒绝跨站和非 QQ 邮箱、无自动发信、登录页与帮助内容", flush=True)
            first = request_code(page, pool, server, smtp, RECIPIENT, number=True)
            sent_at = time.monotonic()
            outdated = api("email/login", {"email": RECIPIENT, "code": first, "agreement": "outdated"},
                           status=400, headers=headers)
            check(outdated["error"] == "agreement", "未拒绝旧版协议")
            identity = login(page, first)
            check(re.fullmatch(r"ID\s+[A-HJ-NP-Z2-9]{10}", identity), "账号公开编号格式错误")
            limited = api("email/request", request, status=429, headers=headers)
            check(0 < limited["retryAfter"] <= 60, "重发间隔不正确")
            expect(page.locator("#nickname")).to_be_visible()
            page.locator("#rename").click()
            page.locator("#new-name").fill("一川")
            page.locator("#dialog-inner button[type=submit]").click()
            expect(page.locator("#nickname")).to_have_text("一川")
            page.locator("[data-section=security]").click()
            expect(page.locator("#identities .record")).to_have_count(1)
            check("微信" not in page.locator("body").inner_text(), "未启用方式仍在账号页面显示")
            cookies = ctx.cookies(ORIGIN)
            check(len(cookies) == 1 and cookies[0]["name"] == "qlm_qq_local" and cookies[0]["httpOnly"]
                  and cookies[0]["sameSite"] == "Strict", "本机账号会话 Cookie 设置错误")
            cookie = {"Cookie": cookies[0]["name"] + "=" + cookies[0]["value"]}
            api("me", status=401, headers=cookie)
            api("me", status=401, headers={**cookie, **marker})
            storage = page.evaluate("Object.assign({},localStorage)")
            check(list(storage) == ["qlm-qq-browser-v1"] and re.fullmatch("[a-f0-9]{64}", next(iter(storage.values()))),
                  "网页存储中存在额外数据")
            authenticated = {**cookie, "X-Qlm-Local-Browser": storage["qlm-qq-browser-v1"]}
            check(api("me", headers=authenticated)["nickname"] == "一川", "会话与页面绑定无效")
            snapshot = api("account/export", {"confirmed": True}, headers={**authenticated, "Origin": ORIGIN})
            versions = [item["revision"] for item in snapshot["agreements"]]
            check(versions == [config["agreement"]] and ".qq-local." in versions[0], "本机协议记录不匹配")
            print("PASS QQ 号补全、注册、本机协议版本、重发限流、浏览器会话按端口绑定、修改昵称", flush=True)

        data = (work / "account.mv.db").read_bytes()
        check(data.startswith(b"H2encrypt") and all(value.encode() not in data
              for value in (RECIPIENT, SENDER, PASSWORD, DB_KEY, SECRET)), "文件库没有加密")
        check(not list(work.glob("*.trace.db")), "生成了意外的错误跟踪文件")
        with account(work, command, db_key=secrets.token_hex(32), success=False):
            pass
        with account(work, command, secret=secrets.token_hex(32), success=False):
            pass
        with account(work, command):
            page.goto(ORIGIN + "/", wait_until="networkidle")
            expect(page.locator("#nickname")).to_have_text("一川")
            check(page.locator("#user-no").inner_text() == identity, "重启后账号变化")
            print("PASS 加密文件库、拒绝错误密钥、重启后恢复账号和浏览器会话", flush=True)
            if os.getenv("QLM_TEST_NATIVE") == "1":
                # 重启后从首页恢复会话，先按用户路径进入登录设备，再核对并输入设备码。
                page.locator("[data-section=devices]").click()
                expect(page.locator("#empty")).to_be_visible()
                native_flow(page, ORIGIN, work, local_qq=True)
            page.locator("#signout").click()
            expect(page.locator("#login")).to_be_visible()
            check(not ctx.cookies(ORIGIN), "退出未清除 Cookie")
            api("me", status=401, headers=authenticated)
            page.locator("#email").fill(RECIPIENT)
            login(page, first, accepted=False)
            other = "qlm-" + secrets.token_hex(8) + "@qq.com"
            dropped = request_code(page, pool, server, smtp, other, accept=False)
            expect(page.locator("#toast")).to_contain_text("未能投递")
            login(page, dropped, accepted=False)
            check_quiet(server)
            print("PASS 退出即失效、验证码不能重放、发信失败的验证码不可用", flush=True)
            # 使用真实的 60 秒发送间隔，不修改系统时间或在业务代码中缩短限流时长。
            page.set_viewport_size({"width": 390, "height": 844})
            page.reload(wait_until="networkidle")
            page.wait_for_timeout(max(0, 61_000 - int((time.monotonic() - sent_at) * 1000)))
            second = request_code(page, pool, server, smtp, RECIPIENT)
            check(login(page, second) == identity, "再次登录重复注册")
            expect(page.locator("#nickname")).to_have_text("一川")
            page.locator("#signout").click()
            expect(page.locator("#login")).to_be_visible()
            check_quiet(server)
            check(not errors and writes.count(ORIGIN + "/api/v1/email/request") == 3, "出现意外请求或页面错误")
            print("PASS 同一 QQ 邮箱再次登录保留账号和昵称，全程仅访问本机", flush=True)
    ctx.close()


def run(java, cp, directory):
    output = Path(directory)
    check(output.resolve() == output and output.parent == Path(__file__).resolve().parents[1] / "target",
          "只允许写入本项目测试目录")
    with tempfile.TemporaryDirectory(dir=output, prefix="isolated-") as tmp, socket.socket() as server:
        work = Path(tmp)
        if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
            server.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        server.bind((LOOP, PORT))
        server.listen(2)
        with socket.socket() as probe:
            probe.bind((LOOP, WEB))
        _, smtp, _, _ = fixture(work, qq_loopback=True)
        command = launch_args(java, cp, work)
        check_sender(work, command, server, smtp)
        options = ["--no-proxy-server", "--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1",
                   "--disable-background-networking", "--disable-sync", "--disable-component-update",
                   "--disable-extensions", "--no-first-run"]
        with patch.dict(os.environ, {"TMP": tmp, "TEMP": tmp, "PWDEBUG": "0", "DEBUG": ""}), sync_playwright() as pw:
            browser = pw.chromium.launch(headless=True, channel="chrome", args=options)
            try:
                exercise(browser, output, work, command, server, smtp)
            finally:
                browser.close()


if __name__ == "__main__":
    run(*sys.argv[1:])
