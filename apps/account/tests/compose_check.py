"""仅在千里目隔离的 Compose 测试信箱环境运行。创建一次性账号并通过公开注销接口清理。"""
from concurrent.futures import ThreadPoolExecutor
from http.cookiejar import CookieJar
import json
from pathlib import Path
from threading import Barrier
import re
import secrets
import subprocess
import time
import urllib.error
import urllib.request

ORIGIN = "http://127.0.0.1:18581"
ENDPOINT = ORIGIN + "/api/v1/"


class LocalOnly(urllib.request.HTTPRedirectHandler):
    # 此部署只应直接回复。禁止在站点配置错误时把请求和登录凭据转发到其他地址。
    def redirect_request(self, *args, **kwargs):
        return None


class Client:
    def __init__(self):
        self.jar = CookieJar()
        self.opener = urllib.request.build_opener(LocalOnly(), urllib.request.ProxyHandler({}),
                                                 urllib.request.HTTPCookieProcessor(self.jar))

    def call(self, path, params=None, bearer=None, expected=(200,), page_session=None):
        headers = {"X-Qlm-Request":"1", "Content-Type":"application/json", "Origin":ORIGIN}
        if page_session is not None:
            headers["X-Qlm-Session"] = page_session
        if bearer:
            headers["Authorization"] = "Bearer " + bearer
        req = urllib.request.Request(ENDPOINT + path, headers=headers,
                                     data=None if params is None else json.dumps(params).encode())
        try:
            res = self.opener.open(req, timeout=12)
        except urllib.error.HTTPError as e:
            res = e
        with res:
            if res.code not in expected:
                raise RuntimeError(path, res.code)
            data = res.read(1024 * 1024 + 1)
            assert len(data) <= 1024 * 1024
            result = json.loads(data or "{}")
            return res.code, result


def read_code(address, title):
    # 只读取本次测试生成的随机地址，始终不把验证码或会话写进输出。
    assert re.fullmatch(r"qa-[0-9a-f]{18}@qianlimu\.test", address)
    cmd = ["docker", "compose", "-p", "qianlimu", "exec", "-T", "account", "sh", "-ec",
           'for f in /run/qlm/outbox/qlm-*.mail; do if grep -Fxq "收件人 $1" "$f" && grep -Fq "$2" "$f"; then cat "$f"; fi; done',
           "check", address, title]
    result = subprocess.run(cmd, capture_output=True, check=True, timeout=10).stdout.decode("utf-8")
    return re.search(r"验证码为 (\d{6})", result)[1]


def main():
    if not __debug__:
        raise RuntimeError("请启用测试断言")
    assert Path("compose.yaml").is_file()
    first = Client()
    config = first.call("config")[1]
    assert config["testMailbox"] is True and config["email"] is True and config["wechat"] is False
    assert config["signedIn"] is False and "emailRetryAfter" not in config
    assert first.call("health")[1]["status"] == "UP"
    address = "qa-" + secrets.token_hex(9) + "@qianlimu.test"
    start = time.monotonic()
    # 同一地址并发申请时，只有一份投递，其余调用仅收到等待时间。
    with ThreadPoolExecutor(max_workers=4) as pool:
        sends = list(pool.map(lambda c: c.call("email/request", {"email":address,"purpose":"login"},
                                                expected=(200,429)), [Client() for _ in range(4)]))
    assert sorted(status for status,_ in sends) == [200,429,429,429]
    assert all(0 < data["retryAfter"] <= 60 for _,data in sends)
    assert all(data.get("error") == "slow_down" for status,data in sends if status == 429)
    print("PASS recipient send windows 1/4, rejected requests preserve the deadline")
    proof = read_code(address, "注册或登录")
    first.call("email/request", {"email":address,"purpose":"login"}, expected=(429,))
    login = {"email":address, "code":proof, "agreement":config["agreement"]}
    clients = [Client() for _ in range(5)]
    with ThreadPoolExecutor(max_workers=5) as pool:
        results = list(pool.map(lambda c: c.call("email/login",login,expected=(200,400))[0], clients))
    assert results.count(200) == 1
    print("PASS email single-use 1/5; request cooldown")
    owner = clients[results.index(200)]
    try:
        owner.call("me/rename", {"nickname":"自动联测"})
        first_profile = owner.call("me")[1]
        assert first_profile["nickname"] == "自动联测" and 0 < first_profile["emailRetryAfter"] <= 60
        # 每次成功的改名应恰好产生一条事件，冲突被拒绝的两个请求不能留下改名记录。
        def check_name_events(total):
            page = owner.call("account/activity", {"category":"account"})[1]
            assert not page.get("cursor")
            assert [e["type"] for e in page["items"]] == ["nickname"] * total
        check_name_events(1)
        # 同一个浏览器会话从三个页面提交不同的新昵称。只允许第一个请求使用原昵称成功。
        copy_clients = [Client() for _ in range(3)]
        for copy in copy_clients:
            for cookie in owner.jar:
                copy.jar.set_cookie(cookie)
        edits = Barrier(3, timeout=8)

        def edit_name(case):
            index, browser = case
            edits.wait()
            return browser.call("me/rename", {"nickname":"并发编辑" + str(index),
                                "expectedNickname":first_profile["nickname"]}, expected=(200,409))

        with ThreadPoolExecutor(max_workers=3) as pool:
            changes = list(pool.map(edit_name, enumerate(copy_clients)))
        assert [status for status,_ in changes].count(200) == 1
        assert all(body["error"] == "profile_changed" for status,body in changes if status == 409)
        winner = next(i for i,(status,_) in enumerate(changes) if status == 200)
        current_name = owner.call("me")[1]["nickname"]
        assert current_name == "并发编辑" + str(winner)
        check_name_events(2)
        owner.call("me/rename", {"nickname":"自动联测", "expectedNickname":current_name})
        print("PASS concurrent original-value nickname guards 1/3 and refresh")
        client = Client()
        installation = {"label": "虚拟客户端", "platform": "windows", "installation": secrets.token_urlsafe(24)}
        # 在领取之前逐项撤销，确认网页撤销编号不含用于领取的凭据。
        cancelled = client.call("client/start", installation)[1]
        assert 1 <= cancelled["interval"] <= 60
        owner.call("devices/approve", {"code":cancelled["code"]})
        me = owner.call("me")[1]
        listed = me["approvals"]
        assert me["reservedUntil"] == [listed[0]["expiresAt"]]
        assert len(listed) == 1 and listed[0]["label"] == installation["label"]
        assert set(listed[0]) == {"id", "label", "platform", "approvedAt", "expiresAt"}
        assert listed[0]["expiresAt"] > listed[0]["approvedAt"]
        assert re.fullmatch(r"[0-9a-f]{32}", listed[0]["id"])
        owner.call("devices/cancel-approval", {"id":listed[0]["id"]})
        owner.call("devices/cancel-approval", {"id":listed[0]["id"]}, expected=(404,))
        client.call("client/poll", {"ticket":cancelled["ticket"]}, expected=(404,))
        assert owner.call("me")[1]["approvals"] == []
        assert owner.call("me")[1]["reservedUntil"] == []
        print("PASS pending approval slot reserved, withdrawn, replay blocked")

        pending = client.call("client/start", installation)[1]
        args = {"ticket":pending["ticket"]}
        assert client.call("client/poll",args)[1]["status"] == "waiting"
        confirm = {"code":pending["code"]}
        review = owner.call("devices/review", confirm)[1]
        assert review["label"] == "虚拟客户端"
        assert 0 < review["expiresAt"] - review["serverTime"] <= 300000
        owner.call("devices/approve",confirm)
        with ThreadPoolExecutor(max_workers=3) as pool:
            # 设备端有独立的会话空间，不能复用刚才完成浏览器登录的 Cookie。
            polled = list(pool.map(lambda c: c.call("client/poll",args,expected=(200,404)), [Client() for _ in range(3)]))
        accepted = [v for s,v in polled if s == 200]
        assert len(accepted) == 1
        token = accepted[0]["token"]
        assert accepted[0]["confirmWithin"] == 120 and accepted[0]["expiresIn"] == 604800
        issued = next(s for s in owner.call("me")[1]["sessions"] if s["deviceId"])
        assert issued["pendingReceipt"] and issued["expiresAt"] - issued["startedAt"] == 120000
        with ThreadPoolExecutor(max_workers=4) as pool:
            profiles = list(pool.map(lambda c: c.call("client/me",bearer=token)[1], [Client() for _ in range(4)]))
        brief = profiles[0]
        assert all(p == brief for p in profiles) and "pendingReceipt" not in brief
        verified = owner.call("me")[1]
        session = next(s for s in verified["sessions"] if s["deviceId"])
        assert not session["pendingReceipt"] and issued["id"] == session["id"]
        assert brief["expiresAt"] == session["expiresAt"] == issued["startedAt"] + 604800000
        assert sum(e["type"] == "login_device" for e in verified["events"]) == 1
        print("PASS one pending receipt, four simultaneous client reads, one 7-day login")
        assert brief["nickname"] == "自动联测" and "emailRetryAfter" not in brief
        assert brief["deviceLabel"] == "虚拟客户端" and "devices" not in brief
        listing = client.call("client/sessions", bearer=token)[1]
        assert len(listing["sessions"]) == 1
        current = listing["sessions"][0]
        assert set(current) == {"id", "label", "platform", "current", "seenAt"}
        assert current["current"] and current["id"] == session["id"] and current["label"] == brief["deviceLabel"]
        assert 0 < current["seenAt"] <= listing["serverTime"]
        client.call("client/sessions/revoke", {"id": current["id"], "expectedLabel": current["label"]},
                    bearer=token, expected=(400,))
        device = owner.call("me")[1]["devices"][0]
        owner.call("devices/rename",{"id":device["id"], "label":"已改名", "expectedLabel":device["label"]})
        refused = owner.call("devices/rename", {"id":device["id"], "label":"旧页面", "expectedLabel":device["label"]},
                             expected=(409,))[1]
        assert refused["error"] == "profile_changed"
        for old_label,old_session in ((device["label"],session["id"]),("已改名","")):
            refused = owner.call("devices/remove", {"id":device["id"], "expectedLabel":old_label,
                                 "expectedSessionId":old_session}, expected=(409,))[1]
            assert refused["error"] == "profile_changed"
        print("PASS stale labels and session selection cannot rename or remove a device")
        assert owner.call("me")[1]["devices"][0]["label"] == "已改名"
        assert client.call("client/me", bearer=token)[1]["deviceLabel"] == "已改名"
        reentry = client.call("client/start", installation)[1]
        same = owner.call("devices/review", {"code":reentry["code"]})[1]
        assert same["registeredLabel"] == "已改名" and same["label"] == installation["label"]
        print("PASS account-scoped remembered label and fresh client name")
        owner.call("devices/approve", {"code":reentry["code"]})
        owner.call("devices/remove", {"id":device["id"], "expectedLabel":"已改名", "expectedSessionId":session["id"]})
        client.call("client/poll", {"ticket":reentry["ticket"]}, expected=(404,))
        client.call("client/me",bearer=token,expected=(401,))
        print("PASS device ticket 1/3, review, approve, rename, remove, reentry refused")

        # 让两个操作同时到达，验证无论数据库先执行哪一个，撤销结束后都不能继续访问。
        for _ in range(3):
            pending = client.call("client/start", installation)[1]
            ticket = {"ticket":pending["ticket"]}
            owner.call("devices/approve", {"code":pending["code"]})
            sync = Barrier(2, timeout=8)

            def redeem():
                sync.wait()
                return client.call("client/poll", ticket, expected=(200, 404))

            def revoke():
                sync.wait()
                return owner.call("sessions/revoke", {"id":"others"})

            with ThreadPoolExecutor(max_workers=2) as pool:
                polled = pool.submit(redeem)
                revoked = pool.submit(revoke)
                status, info = polled.result(timeout=18)
                assert revoked.result(timeout=18)[0] == 200
            if status == 200:
                client.call("client/me", bearer=info["token"], expected=(401,))
            client.call("client/poll", ticket, expected=(404,))
            assert len(owner.call("me")[1]["sessions"]) == 1
        print("PASS concurrent device redemption and session revocation (3 rounds)")

        # 审计分页和导出白名单使用实际数据库验证，保持终端输出中不含账号或验证码。
        profile = owner.call("me")[1]
        assert len(profile["events"]) == 12 and profile["eventCursor"]
        more = owner.call("account/activity", {"cursor":profile["eventCursor"]})[1]
        assert 0 < len(more["items"]) <= 12
        # 直接在 MySQL 上核对分类边界，既有的全量分页和资料导出不改变范围。
        assert owner.call("account/activity", {"category":"all"})[1]["items"] == profile["events"]
        login_events = owner.call("account/activity", {"category":"login"})[1]
        assert any(e["type"] == "login_email" for e in login_events["items"])
        assert all(e["type"] not in ("approved","nickname","rename_device") for e in login_events["items"])
        device_events = owner.call("account/activity", {"category":"devices"})[1]
        assert any(e["type"] == "cancel_approval" for e in device_events["items"])
        check_name_events(3)
        print("PASS MySQL activity scopes, login and device events separated")
        exported = owner.call("account/export", {"confirmed":True})[1]
        assert exported["userId"] == profile["userId"] and exported["nickname"] == profile["nickname"]
        assert len(exported["events"]) > 12 and not exported["eventsTruncated"]
        assert exported["emailHint"] and not exported["wechatLinked"]
        display = json.dumps(exported)
        assert all(secret not in display for secret in
                   (address, token, cancelled["ticket"], installation["installation"], profile["sessions"][0]["id"]))
        print("PASS activity pagination and redacted export")

        time.sleep(max(0, 62 - (time.monotonic()-start)))
        start = time.monotonic()
        assert owner.call("me")[1]["emailRetryAfter"] == 0
        owner.call("email/request", {"purpose":"verify"})
        verification = {"code":read_code(address, "重新验证千里目账号")}
        previous = Client()
        for cookie in owner.jar:
            previous.jar.set_cookie(cookie)
        assert len(previous.jar) > 0
        owner.call("email/verify-session", verification)
        previous.call("me", expected=(401,))
        refreshed = owner.call("me")[1]
        assert refreshed["userId"] == profile["userId"] and len(refreshed["sessions"]) == 1
        assert refreshed["freshUntil"] > refreshed["serverTime"]
        assert 0 < refreshed["emailRetryAfter"] <= 60
        owner.call("email/verify-session", verification, expected=(400,))
        print("PASS email re-verification, session rotated, previous cookie and proof refused")
        old_page = profile["sessions"][0]["id"]
        assert refreshed["sessions"][0]["id"] != old_page
        for action, data, expected_session in (
                ("me/rename", {"nickname":"过期页面"}, old_page), ("logout", {}, old_page),
                ("email/request", {"email":address, "purpose":"login"}, "anonymous")):
            response = owner.call(action, data, expected=(409,), page_session=expected_session)[1]
            assert response["error"] == "session_changed"
        assert owner.call("me")[1]["nickname"] == "自动联测"
        print("PASS stale page edits, signout and email requests refused without changing the new session")

        # 换绑使用两个不同的本次测试地址。等待真实限流窗口后，同时提交同一对验证码。
        time.sleep(max(0, 62 - (time.monotonic()-start)))
        target = "qa-" + secrets.token_hex(9) + "@qianlimu.test"
        approved = client.call("client/start", installation)[1]
        owner.call("devices/approve", {"code":approved["code"]})
        for purpose in ("change_old", "change_new"):
            owner.call("email/request", {"email":target, "purpose":purpose})
        start = time.monotonic()
        change = {"email":target, "oldCode":read_code(address, "验证原邮箱"),
                  "newCode":read_code(target, "验证新邮箱")}
        copies = [Client() for _ in range(3)]
        for copy in copies:
            for cookie in owner.jar:
                copy.jar.set_cookie(cookie)
        arrival = Barrier(3)

        def replace(copy):
            arrival.wait(timeout=8)
            return copy.call("email/change", change, expected=(200, 400, 401))[0]

        with ThreadPoolExecutor(max_workers=3) as pool:
            statuses = list(pool.map(replace, copies))
        if 200 in statuses:
            previous, owner = owner, copies[statuses.index(200)]
            address = target
        assert statuses.count(200) == 1
        previous.call("me", expected=(401,))
        client.call("client/poll", {"ticket":approved["ticket"]}, expected=(404,))
        changed = owner.call("me")[1]
        assert changed["userId"] == profile["userId"] and changed["nickname"] == profile["nickname"]
        assert len(changed["sessions"]) == 1 and not changed["approvals"]
        assert any(event["type"] == "change_email" for event in changed["events"])
        assert changed["sessions"][0]["id"] != refreshed["sessions"][0]["id"]
        assert target not in json.dumps(changed)
        assert 0 < changed["emailRetryAfter"] <= 60
        print("PASS recipient cooldown at login, after waiting, verification and address change")
        print("PASS email change 1/3, two proofs, same account, old session and pending approval revoked")
    finally:
        # 让真实的发送间隔走完，测试环境也不绕过限流。
        time.sleep(max(0, 62 - (time.monotonic()-start)))
        owner.call("email/request",{"purpose":"close"})
        code = read_code(address, "永久注销")
        owner.call("account/close", {"confirmation":"注销账号","code":code})
        owner.call("me",expected=(401,))
        print("PASS account closed; old session rejected")


if __name__ == "__main__":
    main()
