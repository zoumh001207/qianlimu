#!/usr/bin/env python3
"""千里目正式账号配置。凭据只在受信任的交互终端中输入。"""
import argparse
from contextlib import contextmanager
import getpass
import json
import os
from pathlib import Path
import re
import secrets
import socket
import subprocess
import sys
import tempfile
import warnings

import check_config
import upgrade
from upgrade import require

ROOT = upgrade.ROOT
ENV = ROOT / ".env"
MODES = ("qq", "wechat", "both", *check_config.RESEND_MODES)
FIELDS = ("QLM_ORIGIN", "QLM_AUTHORITY", "QLM_OPERATOR", "QLM_CONTACT", "QLM_TRUSTED_PROXY",
          "QLM_SECRET", "QLM_DB_PASSWORD", "QLM_DB_ROOT", "QLM_DELIVERY", "QLM_QQ_ONLY",
          "QLM_SMTP_HOST", "QLM_SMTP_PORT", "QLM_SMTP_USER", "QLM_SMTP_FROM", "QLM_SMTP_PASSWORD",
          "QLM_WECHAT_ID", "QLM_WECHAT_SECRET")
CHANGES = ({"QLM_DELIVERY", *check_config.SMTP, "QLM_SMTP_PORT"}, set(check_config.WX), {"QLM_QQ_ONLY"})
TAG = "qianlimu-live-v1"
ADMIN = "QLM_ADMIN_EMAILS"


def render_compose(template):
    # 共用基础镜像和权限设置。模板变化时必须人工核对差异。
    edits = (
        ("name: qianlimu\n", "name: qianlimu-live\n"),
        ("127.0.0.1:18581:18581", "127.0.0.1:18582:18581"),
        ("${QLM_ORIGIN:-http://127.0.0.1:18581}", "${QLM_ORIGIN:?请先配置正式站点}"),
        ("${QLM_AUTHORITY:-127.0.0.1:18581}", "${QLM_AUTHORITY:?请先配置站点主机}"),
        ("${QLM_DELIVERY:-disabled}", "${QLM_DELIVERY:?请先配置登录方式}"),
        ("      QLM_OUTBOX: /run/qlm/outbox\n", "      QLM_RTC_INDEX: /run/qlm-rtc/online\n"),
        ("      - ./qianlimu-account.jar:/app/qianlimu.jar:ro\n",
         "      - ./qianlimu-account.jar:/app/qianlimu.jar:ro\n"
         "      - type: bind\n"
         "        source: ./rtc-presence\n"
         "        target: /run/qlm-rtc\n"
         "        read_only: true\n"
         "        bind:\n"
         "          create_host_path: false\n")
    )
    for old, new in edits:
        require(template.count(old) == 1, "请重新核对部署模板")
        template = template.replace(old, new, 1)
    return template


def directory():
    require(sys.platform.startswith("linux") and upgrade.LIVE and Path.cwd() == ROOT and ROOT.name == "account-live",
            "请在千里目专属 account-live 目录使用正式配置工具")
    upgrade.owned(ROOT, directory=True, private=True)
    upgrade.owned(ROOT / "stage", directory=True, private=True)
    for name in (".owner", "compose.yaml", "production.py", "upgrade.py", "check_config.py", "backup.py", "qianlimu-account.jar"):
        require(upgrade.owned(ROOT / name).st_nlink == 1, "不允许复用其他目录的安装文件")
    require((ROOT / ".owner").read_text("ascii").strip() == TAG and
            (ROOT / "compose.yaml").read_text("utf8").startswith("name: qianlimu-live\n")
            and not any(ROOT.glob("compose.override.*")), "正式包标记或项目类型错误")
    require(not ENV.is_symlink(), "正式配置不能使用链接")


def safe_value(value):
    return (isinstance(value, str) and len(value) <= 320 and value == value.strip()
            and all(ch.isprintable() and ch not in "'\\$" for ch in value))


def serialize(values):
    require(set(values) - {ADMIN} == set(FIELDS) and all(safe_value(v) for v in values.values()),
            "配置字段不完整或包含不支持的控制字符、引号及插值符号")
    data = "".join(f"{key}='{values[key]}'\n" for key in FIELDS)
    # 保留旧站点附加的管理员名单及原有无引号格式，登录方式更新不得改动该字段。
    if ADMIN in values:
        require(all(re.fullmatch(r"[a-zA-Z0-9._+-]+@[a-zA-Z0-9.-]+", email.strip())
                    for email in values[ADMIN].split(",")), "请核对现有管理员邮箱名单")
        data += f"{ADMIN}={values[ADMIN]}\n"
    return data.encode("utf8")


def parse(data):
    require(len(data) < 16384, "环境文件过大")
    result = {}
    for line in data.decode("utf8").splitlines():
        if line.startswith(ADMIN + "="):
            require(ADMIN not in result, "管理员邮箱名单不能重复")
            result[ADMIN] = line.split("=", 1)[1]
            continue
        match = re.fullmatch(r"(QLM_[A-Z_]+)='([^']*)'", line)
        require(match and match[1] in FIELDS and match[1] not in result, "环境文件格式不受支持")
        result[match[1]] = match[2]
    require(serialize(result) == data, "禁止改写非本工具生成的配置格式")
    return result


def read_env():
    info = upgrade.owned(ENV, private=True)
    require(info.st_nlink == 1 and info.st_size < 16384, "已有配置文件异常")
    return parse(ENV.read_bytes())


def origin(domain, rehearsal=False):
    domain = domain.strip().lower()
    require("." in domain and check_config.host(domain) and not check_config.literal(domain)
            and domain.isascii() and len(domain.split(".")[-1]) >= 2,
            "只填写网站域名，不要带协议、路径、端口或纯 IP")
    if not rehearsal:
        require(domain.rsplit(".", 1)[-1] not in {"test", "invalid", "local", "localhost", "example", "internal"}
                and not any(domain == x or domain.endswith("." + x) for x in ("example.com", "example.net", "example.org")),
                "请填写实际使用的公开域名")
    return "https://" + domain


def gateway(domain, *, rehearsal=False):
    # 仅使用校验后的正式域名，禁止把密码、Cookie 或代理 IP 写入配置模板。
    site = origin(domain, rehearsal)[8:]
    template = (ROOT / "gateway.nginx.in").read_text(encoding="utf8")
    require(template.count("@ACCOUNT_HOST@") == 3 and template.count("@HOST_PATTERN@") == 1,
            "请检查账号反向代理模板")
    return template.replace("@ACCOUNT_HOST@", site).replace("@HOST_PATTERN@", site.replace(".", "[.]"))


def initial(domain, operator, contact, proxy="", *, rehearsal=False):
    url = origin(domain, rehearsal)
    require(all(safe_value(v) and 1 <= len(v) <= 160 for v in (operator, contact)),
            "请填写可对外展示的运营主体和联系方式")
    require(not proxy or check_config.literal(proxy), "可信代理仅允许一个 IP，未核实时请留空")
    result = dict.fromkeys(FIELDS, "")
    result.update(QLM_ORIGIN=url, QLM_AUTHORITY=url[8:], QLM_OPERATOR=operator, QLM_CONTACT=contact,
                  QLM_TRUSTED_PROXY=proxy, QLM_SECRET=secrets.token_urlsafe(48),
                  QLM_DB_PASSWORD=secrets.token_hex(32), QLM_DB_ROOT=secrets.token_hex(32),
                  QLM_DELIVERY="disabled", QLM_QQ_ONLY="true", QLM_SMTP_PORT="465")
    return result


def with_qq(values, sender, authorization):
    sender = sender.strip().lower()
    require(re.fullmatch(r"[a-z0-9][a-z0-9._+-]{0,62}@qq\.com", sender), "请输入专用的 QQ 发件邮箱")
    require(re.fullmatch(r"[A-Za-z0-9_-]{12,128}", authorization) and not authorization.startswith("re_"),
            "请使用邮箱单独生成的 SMTP 授权码，不要输入邮箱登录密码")
    require(values["QLM_SMTP_USER"] in ("", "resend", sender), "请先核对原发件账号")
    return dict(values, QLM_SMTP_HOST="smtp.qq.com", QLM_SMTP_PORT="465", QLM_SMTP_USER=sender,
                QLM_SMTP_FROM=sender, QLM_SMTP_PASSWORD=authorization, QLM_DELIVERY="smtp")


def with_resend(values, sender, api_key, *, rehearsal=False):
    # Resend 用固定用户名认证，信封和邮件头均使用已验证域名下的独立发件地址。
    sender = sender.strip().lower()
    name, _, domain = sender.partition("@")
    require(len(sender) <= 254 and re.fullmatch(r"[a-z0-9][a-z0-9._+-]{0,63}", name)
            and ".." not in name and not name.endswith(".") and origin(domain, rehearsal) == "https://" + domain
            and domain not in {"qq.com", "resend.dev"},
            "请输入 Resend 已验证域名下的发件邮箱")
    require(check_config.RESEND_KEY.fullmatch(api_key), "请核对 Resend 发信专用 API 密钥")
    require(values["QLM_SMTP_USER"] != "resend" or values["QLM_SMTP_FROM"] == sender,
            "请核对原 Resend 发件地址")
    return dict(values, QLM_SMTP_HOST=check_config.RESEND_HOST, QLM_SMTP_PORT=check_config.RESEND_PORT, QLM_SMTP_USER="resend",
                QLM_SMTP_FROM=sender, QLM_SMTP_PASSWORD=api_key, QLM_DELIVERY="smtp")


def with_recipients(values, scope):
    # 收件范围与发件服务分开修改，避免轮换密钥时误切换已有用户的登录权限。
    require(scope in ("all", "qq") and mode(values) in check_config.RESEND_MODES,
            "仅 Resend 的正式配置支持切换收件范围")
    return dict(values, QLM_QQ_ONLY="true" if scope == "qq" else "false")



def with_wechat(values, app_id, secret):
    require(re.fullmatch(r"wx[a-zA-Z0-9]{16}", app_id)
            and re.fullmatch(r"[a-zA-Z0-9_-]{16,128}", secret), "请核对微信网站应用的 AppID 和 AppSecret")
    require(not values["QLM_WECHAT_ID"] or values["QLM_WECHAT_ID"] == app_id,
            "禁止替换已绑定的微信网站应用")
    return dict(values, QLM_WECHAT_ID=app_id, QLM_WECHAT_SECRET=secret)


def mode(values):
    mail = values["QLM_DELIVERY"] == "smtp"
    wx = bool(values["QLM_WECHAT_ID"])
    require(mail or wx, "至少需要一个正式登录方式")
    if mail and values["QLM_SMTP_HOST"] == check_config.RESEND_HOST:
        return "resend-wechat" if wx else "resend"
    return "both" if mail and wx else ("qq" if mail else "wechat")


def verify(values, candidate, *, rehearsal=False, prepare_index=False):
    serialize(values)
    expected = mode(values)
    require(values["QLM_ORIGIN"] == origin(values["QLM_AUTHORITY"], rehearsal)
            and values["QLM_DELIVERY"] in {"smtp", "disabled"}
            and (values["QLM_QQ_ONLY"] == "true"
                 or (expected in check_config.RESEND_MODES and values["QLM_QQ_ONLY"] == "false")),
            "请核对正式域名、投递服务和收件范围，通用邮箱仅适用于 Resend")
    if expected in check_config.RESEND_MODES:
        require(with_resend(values, values["QLM_SMTP_FROM"], values["QLM_SMTP_PASSWORD"],
                            rehearsal=rehearsal) == values, "请核对 Resend 发件设置")
    elif values["QLM_DELIVERY"] == "smtp":
        require(with_qq(values, values["QLM_SMTP_FROM"], values["QLM_SMTP_PASSWORD"]) == values,
                "请核对 QQ 发件设置")
    else:
        require(not any(values[key] for key in check_config.SMTP), "未启用邮箱时禁止保留发件凭据")
    cfg = upgrade.settings_check(candidate=candidate)
    app, db = cfg["services"]["account"], cfg["services"]["db"]
    env, database = app["environment"], db["environment"]
    require(all(env.get(key) == value for key, value in values.items() if key not in {"QLM_AUTHORITY", "QLM_DB_ROOT"})
            and database["MYSQL_ROOT_PASSWORD"] == values["QLM_DB_ROOT"],
            "Compose 展开与原始输入不一致")
    issues = check_config.check_values(env, database, app["healthcheck"]["test"], expected)
    require(not issues, "请核对运营信息、私有凭据及数据库隔离设置")
    if prepare_index and env.get("QLM_RTC_INDEX"):
        upgrade.check_index_directory(create=True)
    return expected


@contextmanager
def proposed(values):
    # 在同一私有目录独占创建，检查失败立即清理。数据库和凭据不能进入命令参数。
    data = serialize(values)
    fd, name = tempfile.mkstemp(prefix=".candidate-", dir=ROOT)
    path = Path(name)
    try:
        with os.fdopen(fd, "wb") as writer:
            writer.write(data)
            writer.flush()
            os.fsync(writer.fileno())
        yield path
    finally:
        path.unlink(missing_ok=True)


def save(values, previous=None):
    if previous is not None:
        modified = {k for k in values.keys() | previous.keys() if values.get(k) != previous.get(k)}
        require(any(modified <= keys for keys in CHANGES), "更新登录方式不得修改站点、数据库或摘要密钥")
        require(not previous["QLM_WECHAT_ID"] or previous["QLM_WECHAT_ID"] == values["QLM_WECHAT_ID"],
                "禁止更换已绑定的微信网站应用")
        if "QLM_QQ_ONLY" in modified:
            require(with_recipients(previous, "qq" if values["QLM_QQ_ONLY"] == "true" else "all") == values,
                    "调整收件范围时不得修改其他配置")
        # 轮换凭据不能更换发件人或收件范围。
        if previous["QLM_DELIVERY"] == "smtp" and previous["QLM_SMTP_HOST"] == values["QLM_SMTP_HOST"]:
            require(previous["QLM_SMTP_FROM"] == values["QLM_SMTP_FROM"], "更新凭据不得更换发件邮箱")
        require(previous["QLM_DELIVERY"] != "smtp" or values["QLM_DELIVERY"] == "smtp",
                "禁止意外关闭已有登录方式")
    with proposed(values) as path:
        result = verify(values, path)
        if previous is None:
            os.link(path, ENV)
        else:
            require(read_env() == previous, "环境文件在操作期间发生变化")
            os.replace(path, ENV)
        upgrade.sync_dir(ROOT)
    return result


def ask_secret(title):
    require(sys.stdin.isatty() and sys.stderr.isatty(), "必须使用交互终端录入私有凭据")
    # 终端不能关闭回显时立即退出，不退回有回显的输入。
    with warnings.catch_warnings():
        warnings.simplefilter("error", getpass.GetPassWarning)
        return getpass.getpass(title + "（输入不显示） ")


def provider(values, choice):
    if choice in ("qq", "both"):
        values = with_qq(values, input("QQ 专用发信邮箱 ").strip(), ask_secret("SMTP 授权码"))
    if choice in check_config.RESEND_MODES:
        values = with_resend(values, input("Resend 已验证域名下的发件邮箱 "), ask_secret("Resend 发信专用 API 密钥"))
    if choice in ("wechat", "both", "resend-wechat"):
        print("微信网站应用授权回调域名", values["QLM_AUTHORITY"])
        print("程序回调地址", values["QLM_ORIGIN"] + "/api/v1/wechat/callback")
        values = with_wechat(values, input("网站应用 AppID ").strip(), ask_secret("网站应用 AppSecret"))
    return values


def rehearse():
    # 不写入 .env、不创建容器，不发邮件或向微信和 DNS 发请求。
    common = initial("id.qianlimu.invalid", "千里目离线演练", "operator@qianlimu.invalid", rehearsal=True)
    for selected in MODES:
        values = common
        if selected in ("qq", "both"):
            values = with_qq(values, "qlm-dry-run@qq.com", secrets.token_hex(12))
        if selected in check_config.RESEND_MODES:
            values = with_resend(values, "no-reply@qianlimu.invalid", "re_" + secrets.token_urlsafe(25), rehearsal=True)
            values = with_recipients(values, "all")
        if selected in ("wechat", "both", "resend-wechat"):
            values = with_wechat(values, "wx" + secrets.token_hex(8), secrets.token_hex(16))
        with proposed(values) as path:
            require(verify(values, path, rehearsal=True) == selected, "演练模式异常")
            require(parse(path.read_bytes()) == values, "演练回读不一致")
        print("离线配置演练通过", selected)
    print("仅检查了配置格式与隔离，未联系登录服务商或启动容器。")


def fresh_project():
    # 首次初始化前拒绝接管重名项目或卷，防止用随机新密钥覆盖既有账号环境。
    selector = "label=com.docker.compose.project=" + upgrade.PROJECT
    checks = (["docker", "ps", "-aq", "--filter", selector],
              ["docker", "volume", "ls", "-q", "--filter", "name=^qianlimu-live_account-data$"],
              ["docker", "network", "ls", "-q", "--filter", "name=^qianlimu-live_(front|data)$"])
    require(not any(upgrade.run(cmd) for cmd in checks), "存在同名正式容器、卷或网络，请先核对归属")
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", int(upgrade.PUBLISHED)))


def containers():
    # 已停止的容器也要核实项目目录、端口及挂载。只因名称相同不得接管其他实例。
    ids = upgrade.run(["docker", "ps", "--no-trunc", "-aq", "--filter",
                       "label=com.docker.compose.project=" + upgrade.PROJECT]).split()
    if not ids:
        return {}
    require(len(ids) == 2 and all(upgrade.HASH.fullmatch(item) for item in ids),
            "正式环境容器数量异常，请先核对上次启动状态")
    query = ('{{index .Config.Labels "com.docker.compose.project.working_dir"}}' + "\n" +
             '{{index .Config.Labels "com.docker.compose.service"}}' + "\n" +
             '{{json .HostConfig.PortBindings}}' + "\n" + '{{json .Mounts}}')
    result = {}
    for ident in ids:
        info = upgrade.run(["docker", "inspect", "--format", query, ident]).splitlines()
        require(len(info) == 4 and info[0] == str(ROOT) and info[1] in {"db", "account"} and info[1] not in result,
                "容器目录或服务不属于本次正式部署")
        name = info[1]
        bindings, mounts = json.loads(info[2]) or {}, json.loads(info[3])
        if name == "db":
            require(not bindings and len(mounts) == 1 and mounts[0].get("Type") == "volume" and
                    mounts[0].get("Name") == "qianlimu-live_account-data" and
                    mounts[0].get("Destination") == "/var/lib/mysql", "现有数据库挂载或端口与正式环境不符")
        else:
            expect = {"18581/tcp": [{"HostIp": "127.0.0.1", "HostPort": upgrade.PUBLISHED}]}
            files = [{"type": m.get("Type"), "source": m.get("Source"), "target": m.get("Destination"),
                      "read_only": m.get("RW") is False} for m in mounts if m.get("Type") != "tmpfs"]
            require(bindings == expect, "正式服务端口与预期不符")
            index = upgrade.INDEX_MOUNT + "/online" if len(files) == 2 else None
            upgrade.verify_app_mounts(files, index)
            if index:
                upgrade.check_index_directory()
        result[name] = ident
    return result


def start():
    upgrade.local_project()
    values = read_env()
    current = upgrade.digest(upgrade.ACTIVE)
    upgrade.inspect_jar(upgrade.ACTIVE, current)
    existing = containers()
    selected = verify(values, None, prepare_index=True)
    if not existing:
        fresh_project()
        upgrade.run(upgrade.COMPOSE + ["up", "-d", "--pull", "never", "--no-build", "--wait",
                                       "--wait-timeout", "225"], timeout=255)
    else:
        # 重读登录配置只替换账号进程。数据库即使停止也不重建。
        upgrade.run(upgrade.COMPOSE + ["up", "-d", "--pull", "never", "--no-build", "--no-recreate",
                                       "--wait", "--wait-timeout", "185", "db"], timeout=210)
        require(upgrade.container("db") == (existing["db"], "healthy"), "数据库未就绪或实例发生变化")
        upgrade.recreate(current, existing["db"])
    app, db = upgrade.check_running(current)
    require(containers() == {"db": db, "account": app}, "启动后容器清单异常")
    print("正式服务已通过本机健康检查", selected, "127.0.0.1:" + upgrade.PUBLISHED)
    print("请另行验收外部 HTTPS、真实送达与授权。")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(required=True, dest="action")
    sub.add_parser("rehearse", help="无凭据离线演练")
    sub.add_parser("start", help="首次启动或使已更新的正式配置生效")
    sub.add_parser("check", help="只读检查已有正式配置")
    sub.add_parser("gateway", help="按已核对的正式域名输出 Nginx 模板，不修改或重载代理")
    sub.add_parser("init", help="首次录入正式资料").add_argument("provider", choices=MODES)
    sub.add_parser("update", help="追加登录方式、切换发信服务或更新凭据").add_argument(
        "provider", choices=("qq", "resend", "wechat"))
    sub.add_parser("recipients", help="仅修改 Resend 收件范围，不更改凭据或重启").add_argument(
        "scope", choices=("all", "qq"))
    args = parser.parse_args()
    os.umask(0o077)
    directory()
    with upgrade.exclusive():
        if args.action == "start":
            start()
            return
        if args.action == "rehearse":
            rehearse()
            return
        if args.action in ("check", "gateway"):
            upgrade.local_project()
            values = read_env()
            active = verify(values, None)
            if args.action == "gateway":
                upgrade.owned(ROOT / "gateway.nginx.in")
                print(gateway(values["QLM_AUTHORITY"]), end="")
            else:
                print("正式配置静态检查通过", active)
                if active in check_config.RESEND_MODES:
                    print("收件范围", "仅 QQ 邮箱" if values["QLM_QQ_ONLY"] == "true" else "通用邮箱")
            return
        if args.action == "recipients":
            upgrade.local_project()
            previous = read_env()
            verify(previous, None)
            values = with_recipients(previous, args.scope)
            if values == previous:
                print("收件范围已符合要求，配置未修改。")
                return
            save(values, previous)
            print("已保存收件范围", args.scope, "。执行 start 并核对公开配置后生效。")
            return
        require(sys.stdin.isatty() and sys.stderr.isatty(), "仅允许在受信任的交互终端执行")
        previous = None
        if args.action == "init":
            require(not ENV.exists(), "配置已存在，请使用 update，不允许重新初始化")
            fresh_project()
            values = initial(input("账号子域名 ").strip(), input("公开运营主体 ").strip(),
                             input("公开联系方式 ").strip(), input("可信代理 IP（未核实时按回车） ").strip())
        else:
            previous = read_env()
            verify(previous, None)
            values = previous.copy()
        enabled = save(provider(values, args.provider), previous)
        print("私有配置已校验保存，模式", enabled)
        print("没有启动或重启服务。请按正式部署说明完成 HTTPS、送达与回调核验。")


if __name__ == "__main__":
    try:
        main()
    except upgrade.Refused as error:
        sys.exit("未完成操作，" + str(error))
    except (OSError, ValueError, KeyError, TypeError, EOFError, KeyboardInterrupt,
            getpass.GetPassWarning, subprocess.SubprocessError):
        sys.exit("未完成操作，请检查专属目录、交互终端和本机 Compose。不会显示配置内容。")
