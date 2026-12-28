"""在无外网的临时 MySQL 上实际启动千里目新旧服务包，验证升级、应用回退和再次升级。"""
import argparse
from contextlib import contextmanager
import json
import os
from pathlib import Path
import re
import secrets
import sys
import tempfile
import time

ORIGIN = "http://127.0.0.1:18581"
LABEL = "cn.qianlimu.task=upgrade-check"
ID = re.compile("[a-f0-9]{64}")
CREDENTIAL = re.compile("[A-Za-z0-9_-]{43}")
MIGRATIONS = (
    "V1__account.sql", "V2__identity_environment.sql", "V3__session_verification.sql",
    "V4__device_receipt.sql", "V5__personal_computers.sql", "V6__user_status.sql",
    "V7__client_profile.sql",
)


def require(value, message):
    if not value:
        raise RuntimeError(message)


def candidate(root, name):
    require(re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9_-]{0,96}[.]jar", name), "只允许使用 stage 内的简单文件名")
    return root / "stage" / name


def compatible(before, after):
    require(all(after.get(key) == value for key, value in before.items()), "旧迁移已变化")
    # 旧包必须是已知迁移的连续前缀，避免把漏装中间版本当作正常升级。
    require(set(after) == set(MIGRATIONS), "候选包须包含完整的 V1 至 V7 迁移")
    require(len(before) >= 3 and set(before) == set(MIGRATIONS[:len(before)]),
            "基线服务包须至少包含 V1 至 V3，后续迁移不得跳号")


def same_client_login(legacy, current):
    # 临时账号未设密码或头像。仅补齐旧服务不返回的已知新增字段，其余资料和原截止时间必须完全一致。
    revision = current.get("avatarRevision")
    if not isinstance(revision, str) or not ID.fullmatch(revision):
        return False
    expected = {"avatar":"", "avatarRevision":revision, "passwordSet":False, **legacy}
    return current == expected


def baseline(upgrade, root, current, previous):
    # 已升级的环境可使用按可信摘要定位的旧版回退包，不改动实际在用的应用。
    require(ID.fullmatch(current), "在用服务包摘要无效")
    upgrade.inspect_jar(upgrade.ACTIVE, current)
    if previous is None:
        return upgrade.ACTIVE, current
    require(ID.fullmatch(previous), "回退包必须使用完整摘要")
    archived = candidate(root, "rollback-" + previous + ".jar")
    upgrade.owned(archived, private=True)
    require(upgrade.digest(archived) == previous, "旧应用回退包与指定摘要不符")
    return archived, previous


def verify_waiting(snapshot, waiting):
    live = [s for s in snapshot["sessions"] if s["id"] == waiting["id"]]
    left = waiting["expiresAt"] - snapshot["serverTime"]
    require(left <= 120000, "确认截止时间发生了延长")
    if live:
        require(len(live) == 1 and live[0]["expiresAt"] == waiting["expiresAt"]
                and live[0].get("pendingReceipt", True) is True, "新旧应用切换期间凭据意外转正或被续期")
    elif left > 1000:
        raise RuntimeError("应用切换期间未到期的会话意外丢失")
    return max(0, left)


def verify_real_expiry(client, waiting, token, cookie):
    snapshot, _ = client.request("me", cookie=cookie)
    left = verify_waiting(snapshot, waiting)
    # 等服务自身的时钟自然经过实际确认期限，不修改服务器时间、数据库或限流记录。
    print("正在核对未确认凭据的真实截止时间，剩余秒数", (left + 999) // 1000, flush=True)
    if left:
        time.sleep(left / 1000 + 0.25)
    client.request("client/me", token=token, expected=401)
    final, _ = client.request("me", cookie=cookie)
    require(final["serverTime"] >= waiting["expiresAt"] and
            all(s["id"] != waiting["id"] for s in final["sessions"]), "未确认的会话到期后仍可使用")
    require(sum(e["type"] == "login_device" for e in final["events"]) == 3, "未确认的凭据产生了登录记录")
    print("通过  真实两分钟期限已过，首次读取返回 401，未生成额外登录记录", flush=True)
    return final


def running(command, ident):
    require(ID.fullmatch(ident), "临时服务编号不正确")
    found = command(["docker", "ps", "--no-trunc", "--filter", "id=" + ident, "--filter", "label=" + LABEL,
                     "--format", "{{.ID}}"])
    return found.decode("ascii").strip() == ident


def isolated(command, database):
    require(ID.fullmatch(database), "临时数据库编号不正确")
    actual = command(["docker", "inspect", "-f",
                      '{{index .Config.Labels "cn.qianlimu.task"}} {{.HostConfig.NetworkMode}}', database])
    require(actual.strip() == b"restore-check none", "数据库必须是本次无网络演练容器")


class Client:
    def __init__(self, command, application):
        require(ID.fullmatch(application), "临时服务编号不正确")
        self.command = command
        self.application = application

    def request(self, path, body=None, cookie=None, token=None, expected=200):
        require(expected in (200, 401), "不支持的演练响应状态")
        require(re.fullmatch("[a-z/]+", path), "演练路径无效")
        require(not cookie or not token, "不混用两种登录凭据")
        # 临时凭据只走标准输入，禁止出现在进程参数、日志和浏览器历史中。
        headers = ["Origin: " + ORIGIN, "X-Qlm-Request: 1", "Content-Type: application/json"]
        if cookie is not None:
            require(CREDENTIAL.fullmatch(cookie), "临时网页凭据格式不符")
            headers.append("Cookie: qlm_local=" + cookie)
        if token is not None:
            require(CREDENTIAL.fullmatch(token), "临时客户端凭据格式不符")
            headers.append("Authorization: Bearer " + token)
        lines = ["header = " + json.dumps(header) for header in headers]
        if body is not None:
            lines.append("data = " + json.dumps(json.dumps(body, ensure_ascii=True)))
        raw = self.command(["docker", "exec", "-i", self.application, "curl", "-q", "--silent",
                            "--include", "--max-time", "5", "--noproxy", "*", "--config", "-",
                            ORIGIN + "/api/v1/" + path], input=("\n".join(lines) + "\n").encode("ascii"), timeout=9)
        head, sep, response = raw.partition(b"\r\n\r\n")
        require(sep and head.split(b"\r\n", 1)[0].split(b" ")[:2] == [b"HTTP/1.1",str(expected).encode("ascii")]
                and len(response) <= 1024 * 1024,
                "临时服务未正常返回 " + path)
        match = re.search(rb"\r\nSet-Cookie: qlm_local=([A-Za-z0-9_-]{43});", head, re.I)
        return json.loads(response or b"{}"), match[1].decode("ascii") if match else None

    def register(self):
        config, _ = self.request("config")
        require(config["testMailbox"] and config["email"] and not config["wechat"], "只允许测试信箱")
        name = "check-" + secrets.token_hex(8) + "@qianlimu.test"
        self.request("email/request", {"email": name, "purpose": "login"})
        mail = self.command(["docker", "exec", self.application, "sh", "-ec", "cat /run/qlm/outbox/qlm-*.mail"])
        data = mail.decode("utf-8")
        codes = re.findall(r"验证码为 ([0-9]{6})\n", data)
        require(data.startswith("收件人 " + name + "\n") and len(codes) == 1, "临时信箱未收到本次验证码")
        _, cookie = self.request("email/login", {"email": name, "code": codes[0], "agreement": config["agreement"]})
        require(cookie, "登录未生成会话")
        return cookie

    def grant(self, cookie):
        draft, _ = self.request("client/start", {"installation": secrets.token_urlsafe(24),
                                                  "platform": "windows", "label": "升级演练"})
        self.request("devices/approve", {"code": draft["code"]}, cookie=cookie)
        response, _ = self.request("client/poll", {"ticket": draft["ticket"]})
        require(response["status"] == "accepted", "未取得测试登录")
        return response["token"]


@contextmanager
def serve(backup, upgrade, database, jar, env, *, client_type=Client):
    isolated(backup.command, database)
    # 仅复用本次无外网数据库的回环地址，不创建主机端口，不挂载运行中的项目或任何密钥文件。
    args = ["docker", "run", "--detach", "--rm", "--init", "--pull=never", "--read-only", "--log-driver=none",
            "--label", LABEL, "--network=container:" + database, "--name", "qianlimu-upgrade-" + secrets.token_hex(8),
            "--user=10001:10001", "--cap-drop=ALL", "--security-opt=no-new-privileges", "--cpus=0.75",
            "--pids-limit=128", "--memory=512m", "--tmpfs", "/tmp:rw,noexec,nosuid,size=48m,uid=10001,gid=10001,mode=0700",
            "--tmpfs", "/run/qlm:rw,noexec,nosuid,size=2m,uid=10001,gid=10001,mode=0700",
            "--mount", f"type=bind,source={jar},target=/app/qianlimu.jar,readonly", "--workdir=/app",
            "--entrypoint=timeout"]
    for name in env:
        args.extend(["-e", name])
    args.extend(["eclipse-temurin:21-jre-jammy", "-k", "10", "160", "java", "-Xms64m", "-Xmx256m",
                 "-XX:ActiveProcessorCount=2", "-Dfile.encoding=UTF-8", "-jar", "/app/qianlimu.jar"])
    app = backup.command(args, env=dict(upgrade.docker_environment(), **env), timeout=35).decode("ascii").strip()
    require(ID.fullmatch(app), "临时服务未返回有效编号")
    try:
        client = client_type(backup.command, app)
        for _ in range(54):
            require(running(backup.command, app), "临时服务提前退出，请复核版本兼容性")
            try:
                if client.request("health")[0].get("status") == "UP":
                    break
            except RuntimeError:
                pass
            time.sleep(1)
        else:
            raise RuntimeError("临时服务没有及时就绪")
        yield client
    finally:
        if running(backup.command, app):
            backup.command(["docker", "stop", "--time", "10", app], timeout=25)
        require(not running(backup.command, app), "临时应用尚未释放")


def exercise(backup, upgrade, previous, newer, check_expiry=False):
    with backup.isolated_mysql() as (database, mysql):
        require(backup.temporary_exists(database), "演练未创建自己的临时库")
        isolated(backup.command, database)
        secret = secrets.token_hex(32)
        backup.command(mysql, input=(f"CREATE USER 'qlm_check'@'%' IDENTIFIED BY '{secret}';\n"
                                     "GRANT ALL ON qianlimu.* TO 'qlm_check'@'%';\n").encode("ascii"))
        env = {"QLM_SECRET": secrets.token_urlsafe(40), "QLM_DELIVERY": "outbox", "QLM_OUTBOX": "/run/qlm/outbox",
               "QLM_DB_USER": "qlm_check", "QLM_DB_PASSWORD": secret, "QLM_ORIGIN": ORIGIN,
               "QLM_DB_URL": "jdbc:mysql://127.0.0.1:3306/qianlimu?sslMode=REQUIRED&connectionTimeZone=UTC"
                             "&characterEncoding=UTF-8&connectTimeout=5000&socketTimeout=15000"}
        with serve(backup, upgrade, database, previous, env) as old:
            cookie = old.register()
            first = old.grant(cookie)
            original, _ = old.request("client/me", token=first)
            require(original["deviceLabel"] == "升级演练", "旧应用未写入登记名称")
            print("通过  旧应用全新建库，测试信箱注册和设备登录", flush=True)
        with serve(backup, upgrade, database, newer, env) as new:
            require(same_client_login(original, new.request("client/me", token=first)[0]), "升级改变了原登录")
            fresh = new.grant(cookie)
            issued, _ = new.request("me", cookie=cookie)
            pending = [s for s in issued["sessions"] if s.get("pendingReceipt")]
            require(len(pending) == 1 and pending[0]["expiresAt"] - pending[0]["startedAt"] == 120000,
                    "待确认凭据的截止时间不符合约定")
            second, _ = new.request("client/me", token=fresh)
            require(second["expiresAt"] == pending[0]["startedAt"] + 604800000, "未转为七天会话")
            if check_expiry:
                unclaimed = new.grant(cookie)
                snapshot, _ = new.request("me", cookie=cookie)
                holds = [s for s in snapshot["sessions"] if s.get("pendingReceipt")]
                require(len(holds) == 1, "未找到唯一待确认的凭据")
                waiting = holds[0]
                require(waiting["expiresAt"] - waiting["startedAt"] == 120000, "凭据期限不是两分钟")
            print("通过  新应用完成迁移，旧登录期限不变，新设备两分钟确认", flush=True)
        with serve(backup, upgrade, database, previous, env) as old:
            require(same_client_login(old.request("client/me", token=fresh)[0], second), "应用回退影响了新登录")
            if check_expiry:
                verify_waiting(old.request("me", cookie=cookie)[0], waiting)
            third = old.grant(cookie)
            item, _ = old.request("client/me", token=third)
            require(item["userId"] == original["userId"], "旧应用回退后不能正常登录")
            print("通过  不逆向迁移，旧应用能启动并读写新结构", flush=True)
        with serve(backup, upgrade, database, newer, env) as new:
            require(same_client_login(item, new.request("client/me", token=third)[0]), "再升级影响了回退期间写入的记录")
            if check_expiry:
                final = verify_real_expiry(new, waiting, unclaimed, cookie)
            else:
                final, _ = new.request("me", cookie=cookie)
            require(len(final["devices"]) == (4 if check_expiry else 3) and len(final["sessions"]) == 4
                    and not any(s["pendingReceipt"] for s in final["sessions"]), "再升级后会话不完整")
            listing, _ = new.request("client/sessions", token=third)
            rows = listing["sessions"]
            require(len(rows) == 3 and [s["current"] for s in rows] == [True, False, False]
                    and {s["id"] for s in rows} == {s["id"] for s in final["sessions"] if s["deviceId"]},
                    "新旧版本签发的已确认登录与客户端设备列表不一致")
            versions = backup.command(mysql, input=(
                b"SELECT script FROM flyway_schema_history WHERE success=1 AND type='SQL' ORDER BY installed_rank;\n"))
            require(versions.decode("ascii").splitlines() == list(MIGRATIONS), "数据库迁移顺序或次数异常")
            print("通过  再升级后原浏览器与三台设备仍可用，V1 至 V7 迁移完整且无重复", flush=True)
    require(not backup.temporary_exists(database), "未释放演练数据库")
    print("通过  演练容器已释放，无外部网络或端口映射", flush=True)


def main():
    parser = argparse.ArgumentParser(description="千里目升级和应用回退隔离演练")
    parser.add_argument("file")
    parser.add_argument("--current", required=True)
    parser.add_argument("--sha256", required=True)
    parser.add_argument("--from-rollback", help="选用指定 SHA-256 的回退包作为演练起点")
    parser.add_argument("--check-expiry", action="store_true", help="跨越应用切换，等待凭据真实到期")
    options = parser.parse_args()
    os.umask(0o077)
    root = Path.cwd()
    sys.path.insert(0, str(root))
    import backup
    import upgrade
    upgrade.local_project()
    newer = candidate(root, options.file)
    with upgrade.exclusive(), tempfile.TemporaryDirectory(dir=root, prefix=".qlm-check-") as tmp:
        source, before = baseline(upgrade, root, options.current.lower(),
                                  options.from_rollback.lower() if options.from_rollback is not None else None)
        after = options.sha256.lower()
        previous_schema = upgrade.inspect_jar(source, before)
        target_schema = upgrade.inspect_jar(newer, after)
        compatible(previous_schema, target_schema)
        upgrade.compatible(previous_schema, target_schema)
        old, new = Path(tmp) / "previous.jar", Path(tmp) / "candidate.jar"
        upgrade.copy_checked(source, old, before, overwrite=True)
        upgrade.copy_checked(newer, new, after, overwrite=True)
        exercise(backup, upgrade, old, new, check_expiry=options.check_expiry)


if __name__ == "__main__":
    main()
