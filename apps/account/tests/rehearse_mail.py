#!/usr/bin/env python3
"""在 127.0.0.1 上用实际发布 JAR 联测 HTTPS、SMTP TLS 和邮箱登录。不会连接真实邮箱。"""
import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
from email import policy
from email.parser import BytesParser
import hashlib
from http.client import HTTPSConnection
from ipaddress import IPv4Address
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import ssl
import subprocess
import sys
import tempfile
import time

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization as keys
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.hazmat.primitives.serialization import pkcs12
from cryptography.x509.oid import ExtendedKeyUsageOID, NameOID

ROOT = Path(__file__).resolve().parents[3]
JAR = ROOT / "apps/account/target/qianlimu-account.jar"
LOOP = "127.0.0.1"
SENDER = "test-sender@example.invalid"
PORT = 465
RESEND_PORT = 2587


class CheckFailed(Exception):
    pass


def check(ok, message):
    if not ok:
        raise CheckFailed(message)


def leaf(address, *, qq_loopback=False):
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    now = datetime.now(timezone.utc)
    subject = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "local-test.invalid")])
    # 仅供单机联测子进程使用。测试时 smtp.qq.com 在该进程的独立 hosts 文件中指向回环地址。
    names = [x509.IPAddress(IPv4Address(address))]
    if qq_loopback:
        names.append(x509.DNSName("smtp.qq.com"))
    cert = (x509.CertificateBuilder().subject_name(subject).issuer_name(subject)
            .public_key(key.public_key()).serial_number(x509.random_serial_number())
            .not_valid_before(now - timedelta(minutes=2)).not_valid_after(now + timedelta(minutes=30))
            .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
            .add_extension(x509.SubjectAlternativeName(names), critical=False)
            .add_extension(x509.ExtendedKeyUsage([ExtendedKeyUsageOID.SERVER_AUTH]), critical=False)
            .sign(key, hashes.SHA256()))
    return key, cert


def fixture(work, *, qq_loopback=False):
    # 证书只在随机测试目录和当前子进程内有效，不导入操作系统及 JDK 的受信任根目录。
    secret = secrets.token_hex(20)
    pin = keys.BestAvailableEncryption(secret.encode())
    key, cert = leaf(LOOP, qq_loopback=qq_loopback)
    # 第二张证书也受临时信任库信任，但地址不同。整个测试仍只连接 127.0.0.1。
    wrong_key, wrong_cert = leaf("127.0.0.2")
    server = work / "endpoint.p12"
    server.write_bytes(pkcs12.serialize_key_and_certificates(b"local", key, cert, None, pin))
    store = pkcs12.serialize_java_truststore([
        pkcs12.PKCS12Certificate(cert, b"local"), pkcs12.PKCS12Certificate(wrong_cert, b"mismatch")
    ], pin)
    trust = work / "trust.p12"
    trust.write_bytes(store)
    # Tomcat 和邮件库解析相对路径的基准不同。使用绝对路径锁定当前临时信任库。
    options = (f'"-Djavax.net.ssl.trustStore={trust.as_posix()}"\n'
               "-Djavax.net.ssl.trustStoreType=PKCS12\n"
               f"-Djavax.net.ssl.trustStorePassword={secret}\n")
    (work / "tls.args").write_text(options, encoding="utf-8")

    def listener(name, certificate, private_key):
        combined = work / name
        combined.write_bytes(certificate.public_bytes(keys.Encoding.PEM)
                             + private_key.private_bytes(keys.Encoding.PEM, keys.PrivateFormat.PKCS8, pin))
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.minimum_version = ssl.TLSVersion.TLSv1_2
        context.load_cert_chain(str(combined), password=secret)
        return context

    client = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    client.minimum_version = ssl.TLSVersion.TLSv1_2
    client.load_verify_locations(cadata=cert.public_bytes(keys.Encoding.PEM).decode("ascii"))
    return secret, listener("endpoint.pem", cert, key), listener("mismatch.pem", wrong_cert, wrong_key), client


def launch(work, jar, java, port, tls_key, fake_auth, *, resend=False):
    # 只带上运行时所需的变量。站点、发信、数据库均不继承本机已有配置。
    env = {k: v for k, v in os.environ.items()
           if k.upper() in {"SYSTEMROOT", "WINDIR", "COMSPEC", "LANG", "LC_ALL"}}
    env.update(TMP=str(work), TEMP=str(work), TMPDIR=str(work),
               QLM_SECRET=secrets.token_urlsafe(48), QLM_ORIGIN=f"https://{LOOP}:{port}",
               QLM_LISTEN=LOOP, QLM_PORT=str(port), QLM_QQ_ONLY="false" if resend else "true",
               QLM_OPERATOR="千里目本机验收", QLM_CONTACT="test@example.invalid",
               QLM_DB_URL="jdbc:h2:mem:mailtest;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
               QLM_DELIVERY="smtp", QLM_SMTP_HOST=LOOP, QLM_SMTP_PORT=str(RESEND_PORT if resend else PORT),
               QLM_SMTP_USER="resend" if resend else SENDER, QLM_SMTP_FROM=SENDER, QLM_SMTP_PASSWORD=fake_auth,
               SPRING_CONFIG_LOCATION="classpath:/application.properties",
               SERVER_SSL_ENABLED="true", SERVER_SSL_KEY_STORE=(work / "endpoint.p12").as_uri(),
               SERVER_SSL_KEY_STORE_TYPE="PKCS12", SERVER_SSL_KEY_STORE_PASSWORD=tls_key,
               LOGGING_LEVEL_ROOT="WARN")
    command = [java, "-Dfile.encoding=UTF-8", "-XX:ActiveProcessorCount=2", "-Xms48m", "-Xmx256m",
               "-Djava.io.tmpdir=.", "@tls.args", "-jar", str(jar)]
    return subprocess.Popen(command, cwd=work, env=env, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                            stderr=subprocess.DEVNULL)


def upgrade_mail_connection(con):
    # 明文阶段只允许声明功能和升级 TLS，身份信息和邮件内容只能出现在加密通道内。
    with con.makefile("rb") as source:
        con.sendall(b"220 localhost ESMTP\r\n")
        check(source.readline(4097).startswith(b"EHLO "), "没有协商 STARTTLS")
        con.sendall(b"250-localhost\r\n250-STARTTLS\r\n250 AUTH LOGIN\r\n")
        check(source.readline(4097) == b"STARTTLS\r\n", "在开启 TLS 前收到了其他命令")
        con.sendall(b"220 ready\r\n")


def receive(server, context, fake_auth, dest, outcome, sender=SENDER, *, resend=False):
    # 只接收一个本地连接和一个指定信封。这个接收器不转发邮件，也不会保存报文、凭据和验证码。
    con, peer = server.accept()
    with con:
        con.settimeout(9)
        check(peer[0] == LOOP, "拒绝非本机连接")
        if resend:
            upgrade_mail_connection(con)
        with context.wrap_socket(con, server_side=True) as tls, tls.makefile("rb") as source:
            def read():
                data = source.readline(4097)
                check(0 < len(data) <= 4096 and data.endswith(b"\r\n"), "模拟 SMTP 行格式错误")
                return data[:-2]

            def reply(data):
                tls.sendall(data + b"\r\n")

            if not resend:
                reply(b"220 localhost ESMTP")
            check(read().startswith(b"EHLO "), "没有协商 SMTP 功能")
            reply(b"250-localhost\r\n250 AUTH LOGIN")
            check(read() == b"AUTH LOGIN", "没有请求加密通道内的登录")
            reply(b"334 VXNlcm5hbWU6")
            check(read() == base64.b64encode(b"resend" if resend else sender.encode()), "模拟发件身份不符")
            reply(b"334 UGFzc3dvcmQ6")
            check(secrets.compare_digest(read(), base64.b64encode(fake_auth.encode())), "模拟发件认证不符")
            if outcome == "bad-auth":
                reply(b"535 5.7.8 rejected")
                return
            reply(b"235 2.7.0 authenticated")
            if outcome == "check":
                check(read() == b"QUIT", "核验发信配置时出现邮件提交")
                reply(b"221 bye")
                return
            check(read() == f"MAIL FROM:<{sender}>".encode(), "发件信封不符")
            reply(b"250 ok")
            check(read() == f"RCPT TO:<{dest}>".encode(), "收件信封不符")
            reply(b"250 ok")
            check(read() == b"DATA", "邮件信封多出收件人或未发送正文")
            reply(b"354 continue")
            body = bytearray()
            while True:
                line = read()
                if line == b".":
                    break
                body.extend((line[1:] if line.startswith(b"..") else line) + b"\r\n")
                check(len(body) <= 32768, "验证码邮件过大")
            # 收完正文立即断开可模拟最终回执丢失。即使已有邮件抵达，未确认的验证码也应作废。
            if outcome != "disconnect":
                reply(b"250 accepted" if outcome == "accept" else b"550 5.7.1 rejected")
                command = read()
                if command == b"RSET":
                    reply(b"250 ok")
                    command = read()
                check(command == b"QUIT", "收到不应出现的二次邮件提交")
                reply(b"221 bye")
    mail = BytesParser(policy=policy.default).parsebytes(body)
    check(mail["Subject"] == "千里目远程桌面 · 注册或登录千里目" and mail["To"] == dest
          and not mail["Bcc"] and not mail["Cc"], "验证码邮件的用途或收件人不正确")
    if resend:
        check(len(mail["From"].addresses) == 1 and mail["From"].addresses[0].addr_spec == sender
              and mail["From"].addresses[0].display_name == "千里目远程桌面", "品牌发件人不正确")
        parts = list(mail.iter_parts())
        check(mail.get_content_type() == "multipart/alternative"
              and [item.get_content_type() for item in parts] == ["text/plain", "text/html"],
              "应同时提供纯文本与 HTML 正文")
        content, html = (part.get_content() for part in parts)
    else:
        check(mail.get_content_type() == "text/plain" and mail["From"] == sender, "发件人或格式不正确")
        content = mail.get_content()
    values = re.findall(r"验证码为 ([0-9]{6})\b", content)
    check(len(values) == 1 and "5 分钟" in content and "仅可使用一次" in content
          and "不会向您索取验证码" in content and fake_auth not in content, "正文核对失败")
    if resend:
        check(html.count(values[0]) == 1 and "5 分钟" in html and "注册或登录千里目" in html
              and all(term not in html for term in (fake_auth, dest, "{{", "http:", "https:", "<script", "<img")),
              "HTML 正文与纯文本不一致或夹带外部资源")
    return values[0]


def expect_mismatch(server, context, *, resend=False):
    # 客户端应在证书协商或核对地址时断开，不发送任何认证命令。
    con, peer = server.accept()
    with con:
        con.settimeout(9)
        check(peer[0] == LOOP, "拒绝非本机连接")
        if resend:
            upgrade_mail_connection(con)
        try:
            with context.wrap_socket(con, server_side=True) as tls:
                if not resend:
                    tls.sendall(b"220 localhost ESMTP\r\n")
                check(not tls.recv(512), "地址错误的服务器收到了 SMTP 命令")
        except ssl.SSLError as error:
            check(error.reason in {"SSLV3_ALERT_CERTIFICATE_UNKNOWN", "SSLV3_ALERT_BAD_CERTIFICATE",
                                   "TLSV1_ALERT_BAD_CERTIFICATE", "UNEXPECTED_EOF_WHILE_READING"},
                  "证书不匹配时遇到其他 TLS 错误")
        except (ConnectionResetError, BrokenPipeError):
            pass


def exercise(proc, port, client, server, smtp, mismatch, fake_auth, *, resend=False):
    def api(path, payload=None, expected=200, cookie=None, forbidden=None):
        headers = {"Accept": "application/json"}
        if cookie:
            headers["Cookie"] = cookie
        body = None
        if payload is not None:
            headers.update({"Content-Type": "application/json", "Origin": f"https://{LOOP}:{port}",
                            "X-Qlm-Request": "1", "X-Qlm-Session": "anonymous"})
            body = json.dumps(payload).encode("utf-8")
        transport = HTTPSConnection(LOOP, port, context=client, timeout=12)
        try:
            transport.request("GET" if body is None else "POST", "/api/v1/" + path, body, headers)
            response = transport.getresponse()
            raw = response.read(65537)
            check(len(raw) <= 65536 and response.status == expected, f"{path} 响应状态异常 {response.status}")
            check(not forbidden or forbidden.encode() not in raw, "响应包含敏感字段")
            check(response.getheader("Cache-Control") == "no-store", "登录响应允许缓存")
            result = json.loads(raw) if raw else {}
            if response.status in (429, 503):
                cooldown = result.get("retryAfter")
                check(type(cooldown) is int and 0 < cooldown <= 60
                      and response.getheader("Retry-After") == str(cooldown), "重试间隔或响应头不一致")
                check(not response.getheader("Set-Cookie"), "发信失败时不应建立登录会话")
            return result, response.getheader("Set-Cookie", "")
        finally:
            transport.close()

    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        check(proc.poll() is None, "本机验收实例提前退出")
        try:
            if api("health")[0] == {"service": "qianlimu-account", "status": "UP"}:
                break
        except (ConnectionRefusedError, ConnectionResetError):
            pass
        time.sleep(0.25)
    else:
        raise CheckFailed("启动本机 HTTPS 验收超时")
    config = api("config")[0]
    check(config["email"] is True and config["qqOnly"] is (not resend) and not config["testMailbox"]
          and not config["signedIn"] and not config["wechat"], "登录方式与本次演练不符")
    blocked = {"email": "test@blocked.test" if resend else "qlm-unsupported@example.com", "purpose": "login"}
    check(api("email/request", blocked, 400, forbidden=blocked["email"])[0].get("error")
          == ("invalid_email" if resend else "qq_only"), "未正确执行收件策略")
    suffix = "@sub.example.org" if resend else "@qq.com"
    print("PASS 独立 HTTPS、内存数据库和收件范围", "通用邮箱" if resend else "QQ 邮箱", flush=True)

    def login(address, code, expected):
        data = {"email": address, "code": code, "agreement": config["agreement"]}
        result, cookie = api("email/login", data, expected, forbidden=code)
        if expected == 400:
            check(result.get("error") == "invalid_code" and not cookie, "过期或无效验证码未被拒绝")
        return cookie

    with ThreadPoolExecutor(max_workers=1) as workers:
        for outcome in ("accept", "reject", "disconnect"):
            accepted = outcome == "accept"
            recipient = "qlm-mail-" + secrets.token_hex(12) + suffix
            request = {"email": recipient, "purpose": "login"}
            future = workers.submit(receive, server, smtp, fake_auth, recipient, outcome, resend=resend)
            try:
                result, _ = api("email/request", request, 200 if accepted else 503, forbidden=recipient)
            except Exception:
                if future.done():
                    future.result()
                raise
            code = future.result(timeout=14)
            check(code not in json.dumps(result), "验证码出现在接口响应")
            limited, _ = api("email/request", request, 429)
            check("error" in limited and 0 < limited["retryAfter"] <= result["retryAfter"] <= 60,
                  "未正确限制重复发送")
            if accepted:
                check(result["expiresIn"] == 300, "验证码有效期不符")
                wrong = str((int(code[0]) + 1) % 10) + code[1:]
                login(recipient, wrong, 400)
                cookie = login(recipient, code, 200)
                check(cookie.startswith("__Host-qlm=") and all(
                    marker in cookie for marker in ("HttpOnly", "SameSite=Lax", "Secure", "Path=/")),
                    "登录会话属性错误")
                profile, _ = api("me", cookie=cookie.split(";")[0], forbidden=recipient)
                check(profile["email"] == "ql***" + suffix and not profile["devices"], "资料未脱敏或设备不为空")
                login(recipient, code, 400)
                print("PASS 真实发信组件、" + ("STARTTLS 2587、双格式邮件" if resend else "TLS 465、纯文本邮件")
                      + "、限频、登录、脱敏与重复使用拒绝", flush=True)
            else:
                check(result.get("error") == "mail_failed", "提交被拒后没有明确提示")
                login(recipient, code, 400)
                cause = "模拟邮箱拒收" if outcome == "reject" else "模拟邮件正文已接收但最终回执丢失"
                print(f"PASS {cause}后返回 503、原验证码失效且仍保留发信限频", flush=True)
        recipient = "qlm-mismatch-" + secrets.token_hex(12) + "@qq.com"
        future = workers.submit(expect_mismatch, server, mismatch, resend=resend)
        result, _ = api("email/request", {"email": recipient, "purpose": "login"}, 503, forbidden=recipient)
        future.result(timeout=14)
        check(result.get("error") == "mail_failed", "证书地址不匹配时应拒绝发信")
        print("PASS 同样受信但地址错误的 SMTP 证书被拒绝，未提交账号或授权码", flush=True)


def check_quiet(server):
    server.settimeout(0.35)
    try:
        duplicate, _ = server.accept()
    except TimeoutError:
        return
    duplicate.close()
    raise CheckFailed("出现额外的邮件连接")


def exercise_browser(work, port, server, smtp, fake_auth, *, resend=False):
    # 浏览器只运行交付包内的网页。固定本次 HTTPS 公钥，所有第三方请求一律拦截。
    from playwright.sync_api import expect, sync_playwright
    from unittest.mock import patch

    origin = f"https://{LOOP}:{port}"
    leaf_cert = x509.load_pem_x509_certificate((work / "endpoint.pem").read_bytes())
    spki = leaf_cert.public_key().public_bytes(keys.Encoding.DER, keys.PublicFormat.SubjectPublicKeyInfo)
    pin = base64.b64encode(hashlib.sha256(spki).digest()).decode("ascii")
    output = ROOT / "build/qianlimu-checks/mail-flow"
    check(output.resolve() == output, "截图目录不能指向项目外部")
    output.mkdir(parents=True, exist_ok=True)
    # 每次验收独立保存截图，避免其他进程占用或覆盖上一版留存的文件。
    output = Path(tempfile.mkdtemp(prefix="run-", dir=output))
    server.settimeout(12)
    errors, requests = [], []

    def route_local(route):
        if not route.request.url.startswith(origin + "/"):
            errors.append("external")
            route.abort()
            return
        if route.request.method == "POST":
            requests.append(route.request.url[len(origin):])
        route.continue_()

    def visit(context):
        page = context.new_page()
        page.set_default_timeout(8500)
        page.on("pageerror", lambda _: errors.append("script"))
        page.goto(origin + "/", wait_until="networkidle")
        field = page.locator("#email")
        code = page.locator("#code")
        agreement = page.locator("#agreed")
        button = page.locator("#send-code")
        submit = page.locator("#login-go")
        expect(page.locator("#mail-label")).to_have_text("邮箱地址" if resend else "QQ 邮箱")
        expect(page.locator("#intro")).to_contain_text("自动注册")
        expect(page.locator("#demo")).to_be_hidden()
        expect(page.locator("#wx-go")).to_be_hidden()
        expect(page.locator("#other-methods")).to_be_hidden()
        expect(agreement).not_to_be_checked()
        # 仅截取空白的注册表单。测试邮箱、验证码和登录后的资料均不进入截图。
        for w, h in ((1280, 800), (320, 680), (390, 844)):
            page.set_viewport_size({"width": w, "height": h})
            page.evaluate("document.fonts.ready")
            check(page.evaluate("document.documentElement.scrollWidth <= innerWidth"), "登录页横向溢出")
            check(not field.input_value() and not code.input_value(), "截图前登录表单应为空")
            if w > 320:
                name = output / (("resend" if resend else "qq") + f"-login-{w}.png")
                check(name.resolve() == name and not name.is_symlink(), "截图目标不允许使用链接")
                image = page.screenshot(full_page=True, animations="disabled")
                # 先写到新文件再替换，避免改动已有文件可能存在的其他硬链接。
                temp = work / name.name
                temp.write_bytes(image)
                os.replace(temp, name)
        check(not requests, "登录页自动发起了写请求")
        print("PASS 邮箱单独开启时的电脑和手机登录页、协议初始状态与未开启的微信入口", flush=True)

        with ThreadPoolExecutor(max_workers=1) as workers:
            for outcome in ("reject", "disconnect", "accept"):
                recipient = "qlm-ui-" + secrets.token_hex(8) + ("+web@sub.example.org" if resend else "@qq.com")
                if resend:
                    field.fill("１２３４５６７８")
                    field.press("Enter")
                    expect(field).to_have_value("12345678@qq.com")
                    field.fill(recipient)
                    expect(page.locator("#login-form .mail-suffix")).to_be_hidden()
                else:
                    field.fill(recipient.split("@")[0])
                    page.locator("#login-form .mail-suffix").click()
                expect(field).to_have_value(recipient)
                expect(button).to_be_enabled()
                expected = 200 if outcome == "accept" else 503
                pending = workers.submit(receive, server, smtp, fake_auth, recipient, outcome, resend=resend)
                with page.expect_response(origin + "/api/v1/email/request") as reply:
                    button.click()
                check(reply.value.status == expected, "网页发信结果与模拟邮箱不符")
                value = pending.result(timeout=14)
                expect(button).to_be_disabled()
                expect(button).to_contain_text("秒后重发")
                check(page.evaluate("document.documentElement.scrollWidth <= innerWidth"), "倒计时横向溢出")
                if expected == 503:
                    expect(page.locator("#toast")).to_contain_text("未能投递")
                    expect(page.locator("#code-hint")).to_be_hidden()
                    check(not context.cookies(origin), "发信失败不应写入登录会话")
                    continue
                expect(page.locator("#code-hint")).to_contain_text("后到期")
                code.fill(value)
                submit.click()
                expect(agreement).not_to_be_checked()
                check(requests == ["/api/v1/email/request"] * 3, "缺少协议确认或存在额外的发信请求")
                agreement.check()
                with page.expect_response(origin + "/api/v1/email/login") as entered:
                    submit.click()
                check(entered.value.status == 200, "网页登录失败")
                expect(page.locator("#overview")).to_be_visible()
                check(recipient not in page.locator("body").inner_text(), "登录后暴露完整邮箱")
                cookies = context.cookies(origin)
                check(len(cookies) == 1 and cookies[0]["name"] == "__Host-qlm"
                      and cookies[0]["secure"] and cookies[0]["httpOnly"], "浏览器会话属性错误")
                page.reload(wait_until="networkidle")
                expect(page.locator("#overview")).to_be_visible()
                page.locator("#signout").click()
                expect(field).to_be_visible()
                expect(field).to_have_value("")
                expect(code).to_have_value("")
                expect(agreement).not_to_be_checked()
                check(not context.cookies(origin), "退出登录后会话残留")
                field.fill(recipient)
                code.fill(value)
                agreement.check()
                with page.expect_response(origin + "/api/v1/email/login") as replayed:
                    submit.click()
                check(replayed.value.status == 400, "已消费的验证码再次登录成功")
                expect(page.locator("#toast")).to_contain_text("验证码不正确或已过期")
                check(not context.cookies(origin), "无效验证码建立了浏览器会话")
        check(requests == ["/api/v1/email/request"] * 3 + ["/api/v1/email/login", "/api/v1/logout",
                                                          "/api/v1/email/login"], "存在额外写入或自动重发")
        check(not errors, "页面脚本错误或尝试访问外部地址")
        print("PASS 真实表单补全、失败提示与倒计时、同意协议、邮箱注册登录、刷新、退出和旧码拒绝", flush=True)

    args = ["--no-proxy-server", "--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1",
            "--ignore-certificate-errors-spki-list=" + pin, "--disable-background-networking",
            "--disable-sync", "--disable-component-update", "--disable-extensions", "--no-first-run"]
    settings = {"TEMP": str(work), "TMP": str(work), "TMPDIR": str(work), "PWDEBUG": "0", "DEBUG": ""}
    with patch.dict(os.environ, settings), sync_playwright() as pw:
        browser = pw.chromium.launch(headless=True, channel="chrome", args=args)
        try:
            context = browser.new_context(locale="zh-CN", timezone_id="Asia/Shanghai",
                                          accept_downloads=False, service_workers="block")
            try:
                context.route("**/*", route_local)
                visit(context)
            finally:
                context.close()
        finally:
            browser.close()
    print("PASS 无界面浏览器和隔离配置已关闭，未发起站外页面请求", flush=True)
    print("本次空白表单截图", output.relative_to(ROOT), flush=True)


def run(expected, browser=False, *, resend=False):
    java = shutil.which("java")
    check(java and re.fullmatch(r"[a-fA-F0-9]{64}", expected), "请准备 Java 21 和完整的发布包摘要")
    check(JAR.is_file() and JAR.resolve() == JAR and JAR.stat().st_size <= 128 * 1024 * 1024,
          "请先在当前工作树构建账号服务")
    directory = ROOT / "build/tests"
    check(directory.resolve() == directory, "临时目录不能通过链接指向其他位置")
    directory.mkdir(parents=True, exist_ok=True)
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as server:
        if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
            server.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        try:
            server.bind((LOOP, RESEND_PORT if resend else PORT))
        except OSError:
            raise CheckFailed("本机 测试 SMTP 端口 不可用，已停止，不占用或关闭已有服务") from None
        server.listen(2)
        server.settimeout(12)
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as web:
            web.bind((LOOP, 0))
            port = web.getsockname()[1]
        with tempfile.TemporaryDirectory(dir=directory, prefix="qlm-mail-tls-") as tmp:
            work = Path(tmp)
            local_jar = work / "app.jar"
            shutil.copyfile(JAR, local_jar)
            check(hashlib.sha256(local_jar.read_bytes()).hexdigest() == expected.lower(), "JAR 摘要不符")
            key, smtp, mismatch, client = fixture(work)
            simulated = secrets.token_urlsafe(24)
            proc = launch(work, local_jar, java, port, key, simulated, resend=resend)
            try:
                exercise(proc, port, client, server, smtp, mismatch, simulated, resend=resend)
                check_quiet(server)
                if browser:
                    exercise_browser(work, port, server, smtp, simulated, resend=resend)
                    check_quiet(server)
            finally:
                if proc.poll() is None:
                    proc.terminate()
                    try:
                        proc.wait(timeout=10)
                    except subprocess.TimeoutExpired:
                        proc.kill()
                        proc.wait(timeout=5)
    print("PASS 回环端口、临时 JAR、测试证书与数据库已释放。外部投递 0 封。")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sha256", required=True, help="预先确认的账号服务 JAR SHA-256")
    parser.add_argument("--browser", action="store_true", help="另用本地 Chrome 和 Playwright 联测登录表单")
    parser.add_argument("--resend", action="store_true", help="模拟 Resend STARTTLS 2587 和通用邮箱，不使用真实凭据")
    args = parser.parse_args()
    try:
        run(args.sha256, args.browser, resend=args.resend)
    except CheckFailed as e:
        print("未通过", e, file=sys.stderr)
        sys.exit(1)
    except Exception as e:
        print("验收异常", type(e).__name__, file=sys.stderr)
        sys.exit(1)
