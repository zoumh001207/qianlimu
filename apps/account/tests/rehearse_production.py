"""在无网络的临时数据库上启动正式模式，验证账号站点、微信取消回调及身份隔离。"""
import argparse
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
from urllib.parse import parse_qs, urlsplit

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "deploy" if (ROOT / "deploy").is_dir() else ROOT))
import backup
import production as prod
import rehearse_upgrade as rehearsal
import upgrade
from upgrade import require

HOST = "id.qianlimu.invalid"
ORIGIN = "https://" + HOST


class Client(rehearsal.Client):
    def request(self, path, body=None, *, cookie=None, expected=200, host=HOST):
        require(path in {"health", "config", "wechat/start"} or
                re.fullmatch(r"wechat/callback\?state=[a-zA-Z0-9_-]{43}", path), "演练接口范围错误")
        require(host in {HOST, "other.qianlimu.invalid"}, "演练主机名错误")
        require(not cookie or rehearsal.CREDENTIAL.fullmatch(cookie), "演练回调关联凭据无效")
        headers = ["Host: " + host, "Origin: " + ORIGIN, "X-Qlm-Request: 1", "Content-Type: application/json"]
        if cookie:
            headers.append("Cookie: __Host-qlm_wx=" + cookie)
        # 固定指向临时容器本机，不跟随重定向。状态与凭据不出现于命令行或终端。
        args = ["header = " + json.dumps(v) for v in headers]
        if body is not None:
            args.append("data = " + json.dumps(json.dumps(body)))
        args.append("url = " + json.dumps("http://127.0.0.1:18581/api/v1/" + path))
        raw = self.command(["docker", "exec", "-i", self.application, "curl", "-q", "--silent", "--include",
                            "--max-time", "5", "--noproxy", "*", "--config", "-"],
                           input=("\n".join(args) + "\n").encode("ascii"), timeout=9)
        head, sep, content = raw.partition(b"\r\n\r\n")
        require(sep and head.startswith(f"HTTP/1.1 {expected} ".encode()) and len(content) < 65536,
                "回环 HTTP 演练状态异常")
        return json.loads(content or b"{}") if expected == 200 else {}, head

    def cancel(self, agreement, app_id):
        result, headers = self.request("wechat/start", {"purpose": "login", "agreement": agreement})
        match = re.search(rb"\r\nSet-Cookie: __Host-qlm_wx=([A-Za-z0-9_-]{43});([^\r\n]*)", headers, re.I)
        require(match and all(k in match[2] for k in (b"Secure", b"HttpOnly", b"SameSite=Lax", b"Path=/")),
                "回调关联凭据缺少安全属性")
        cookie = match[1].decode("ascii")
        url = urlsplit(result["url"])
        query = parse_qs(url.query)
        require((url.scheme, url.netloc, url.path, url.fragment) ==
                ("https", "open.weixin.qq.com", "/connect/qrconnect", "wechat_redirect")
                and query.get("redirect_uri") == [ORIGIN + "/api/v1/wechat/callback"]
                and query.get("appid") == [app_id] and query.get("scope") == ["snsapi_login"]
                and query.get("response_type") == ["code"] and len(query.get("state", [])) == 1,
                "微信授权地址或回调参数异常")
        path = "wechat/callback?state=" + query["state"][0]
        for expected in (b"wechat-login-cancelled", b"wechat-error"):
            _, head = self.request(path, cookie=cookie, expected=303)
            require(b"\r\nLocation: /#" + expected in head and b"__Host-qlm=" not in head,
                    "取消或重复回调未得到预期结果")


def exercise(expected):
    prod.directory()
    require(not prod.ENV.exists(), "只在未录入真实资料的独立演练目录执行")
    migrations = upgrade.inspect_jar(upgrade.ACTIVE, expected)
    rehearsal.compatible(migrations, migrations)
    common = prod.initial(HOST, "千里目隔离测试", "operator@qianlimu.invalid", rehearsal=True)
    mail = prod.with_qq(common, "qlm-test@qq.com", secrets.token_hex(12))
    both = prod.with_wechat(mail, "wx" + secrets.token_hex(8), secrets.token_hex(16))
    wechat = prod.with_wechat(common, both["QLM_WECHAT_ID"], both["QLM_WECHAT_SECRET"])
    resend = prod.with_resend(common, "no-reply@" + HOST, "re_" + secrets.token_urlsafe(25), rehearsal=True)
    resend_all = prod.with_recipients(resend, "all")
    resend_wechat = prod.with_wechat(resend_all, both["QLM_WECHAT_ID"], both["QLM_WECHAT_SECRET"])
    with backup.isolated_mysql() as (database, mysql):
        require(backup.temporary_exists(database), "临时数据库未就绪")
        rehearsal.isolated(backup.command, database)
        def sql(text):
            return backup.command(mysql, input=(text + ";\n").encode("ascii")).strip()
        # 锁定本次新建的无网络实例，使用独立的临时普通账号。
        sql("CREATE USER 'qlm_check'@'%' IDENTIFIED BY '" + common["QLM_DB_PASSWORD"] + "'")
        sql("GRANT ALL ON qianlimu.* TO 'qlm_check'@'%'")
        for values in (mail, both, wechat, resend, resend_all, resend_wechat):
            with prod.proposed(values) as path:
                selected = prod.verify(values, path, rehearsal=True)
                env = upgrade.settings_check(candidate=path)["services"]["account"]["environment"].copy()
            env["QLM_DB_USER"] = "qlm_check"
            env["QLM_DB_URL"] = env["QLM_DB_URL"].replace("//db:3306/", "//127.0.0.1:3306/")
            require(env["QLM_DB_URL"].startswith("jdbc:mysql://127.0.0.1:3306/qianlimu?"),
                    "未限定临时数据库目标")
            with rehearsal.serve(backup, upgrade, database, upgrade.ACTIVE, env, client_type=Client) as client:
                cfg = client.request("config")[0]
                require(not cfg["testMailbox"] and cfg["qqOnly"] is (values["QLM_QQ_ONLY"] == "true") and not cfg["signedIn"] and
                        cfg["email"] == (values["QLM_DELIVERY"] == "smtp") and
                        cfg["wechat"] == bool(values["QLM_WECHAT_ID"]) and
                        cfg["operator"] == common["QLM_OPERATOR"] and cfg["contact"] == common["QLM_CONTACT"],
                        "正式服务功能开关或运营资料错误")
                client.request("config", host="other.qianlimu.invalid", expected=400)
                if cfg["wechat"]:
                    client.cancel(cfg["agreement"], values["QLM_WECHAT_ID"])
            require(sql("SELECT mode_name FROM qlm_environment WHERE id=1") == b"live",
                    "演练未隔离正式账号模式")
            require(sql("SELECT COUNT(*) FROM qlm_user") == b"0" and
                    sql("SELECT COUNT(*) FROM qlm_session") == b"0", "授权取消后不应产生身份或会话")
            print("启动校验通过", selected, "已验证主机名、服务开关及空用户状态", flush=True)
        versions = sql("SELECT script FROM flyway_schema_history WHERE success=1 AND type='SQL' ORDER BY installed_rank")
        require(versions.decode("ascii").splitlines() == list(rehearsal.MIGRATIONS), "演练迁移顺序或次数异常")
    require(not backup.temporary_exists(database), "临时数据库未退出")
    print("正式模式演练完成，微信取消、重复回调和数据库迁移通过。临时服务和数据库已退出。")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sha256", required=True)
    args = parser.parse_args()
    os.umask(0o077)
    try:
        prod.directory()
        with upgrade.exclusive():
            exercise(args.sha256)
    except RuntimeError as e:
        sys.exit("演练中止，" + str(e))
    except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError):
        sys.exit("演练遇到环境或协议错误，未输出配置及接口正文")
