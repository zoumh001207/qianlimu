"""在千里目私有 Linux 部署目录离线核对配置。只返回固定提示，不展示任何配置值。"""
import argparse
import base64
import binascii
import ipaddress
import re
import subprocess
import sys
from urllib.parse import urlsplit

import upgrade


RESEND_MODES = ("resend", "resend-wechat")
RESEND_HOST = "smtp.resend.com"
# 本站出口限制标准邮件端口，2587 使用强制 STARTTLS，仍校验证书与主机名。
RESEND_PORT = "2587"
RESEND_KEY = re.compile(r"re_[A-Za-z0-9_-]{20,128}")
TARGETS = ("current", "preview", "disabled", "smtp", "qq", "wechat", "both", *RESEND_MODES)
LOCAL = "http://127.0.0.1:18581"
SMTP = ("QLM_SMTP_HOST", "QLM_SMTP_USER", "QLM_SMTP_PASSWORD", "QLM_SMTP_FROM")
WX = ("QLM_WECHAT_ID", "QLM_WECHAT_SECRET")
LABEL = re.compile(r"[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")


def literal(value):
    try:
        return len(value) <= 45 and "%" not in value and ipaddress.ip_address(value) is not None
    except ValueError:
        return False


def host(value):
    if not value or len(value) > 253:
        return False
    if literal(value):
        return True
    # 拒绝会被浏览器解释成数字 IP 的缩写、整数字面量和十六进制主机名。
    labels = value.split(".")
    return (not re.fullmatch(r"\d+|0[xX][0-9a-fA-F]*", labels[-1])
            and all(LABEL.fullmatch(item) for item in labels))


def origin_host(value):
    if value == LOCAL:
        return "127.0.0.1:18581"
    try:
        url = urlsplit(value)
        port = url.port
        if not url.hostname or not host(url.hostname) or port in (0, 443):
            return None
        name = "[" + url.hostname + "]" if ":" in url.hostname else url.hostname
        authority = name + (":" + str(port) if port else "")
        return authority if value == "https://" + authority else None
    except ValueError:
        return None


def valid_key(value):
    if not re.fullmatch(r"[A-Za-z0-9_+/=-]{43,256}", value):
        return False
    try:
        raw = base64.b64decode(value + "=" * (-len(value) % 4), altchars=b"-_", validate=True)
        # 这只能发现明显的占位值，不能证明密钥生成过程具备足够熵。
        return len(raw) >= 32 and len(set(raw)) > 1 and len(set(value.rstrip("="))) > 1
    except (ValueError, binascii.Error):
        return False


def check_values(values, database, health, expect="current"):
    problems = []
    if expect not in TARGETS:
        raise ValueError("未知检查模式")
    if not isinstance(values, dict) or not isinstance(database, dict):
        raise ValueError("环境配置结构错误")
    if not all(isinstance(v, str) for v in (*values.values(), *database.values())):
        raise ValueError("环境变量必须为字符串")

    def issue(ok, text):
        if not ok:
            problems.append(text)

    def present(key):
        value = values.get(key, "")
        return bool(value.strip()) and all(c.isprintable() for c in value)

    delivery = values.get("QLM_DELIVERY", "disabled")
    actual_mail = delivery == "smtp"
    actual_wx = any(values.get(key) for key in WX)
    need_mail = actual_mail or expect in ("smtp", "qq", "both", *RESEND_MODES)
    need_wx = actual_wx or expect in ("wechat", "both", "resend-wechat")
    real = need_mail or need_wx
    origin = values.get("QLM_ORIGIN", "")
    authority = origin_host(origin)
    issue(delivery in ("outbox", "smtp", "disabled"), "QLM_DELIVERY 仅支持 disabled、outbox、smtp")
    issue(authority is not None, "QLM_ORIGIN 应为本机预览地址或规范的 HTTPS 站点")
    issue(bool(authority and isinstance(health, list) and "Host: " + authority in health),
          "QLM_AUTHORITY 必须与账号站点及健康检查的 Host 一致")
    issue(values.get("QLM_QQ_ONLY", "true") in ("true", "false"), "QLM_QQ_ONLY 需要明确为 true 或 false")
    issue(valid_key(values.get("QLM_SECRET", "")), "QLM_SECRET 需由至少 32 个随机字节编码生成")
    issue(database.get("MYSQL_DATABASE") == "qianlimu" and database.get("MYSQL_USER") == "qianlimu"
          and values.get("QLM_DB_USER") == "qianlimu"
          and values.get("QLM_DB_URL", "").startswith("jdbc:mysql://db:3306/qianlimu?")
          and "sslMode=REQUIRED" in values.get("QLM_DB_URL", "").split("?")[-1].split("&"),
          "请核对千里目专用数据库、普通用户名和加密连接配置")
    access = values.get("QLM_DB_PASSWORD", "")
    root = database.get("MYSQL_ROOT_PASSWORD", "")
    issue("QLM_DB_ROOT" not in values and "MYSQL_ROOT_PASSWORD" not in values,
          "账号容器不应接收数据库管理员凭据")
    issue(bool(access and root and access == database.get("MYSQL_PASSWORD")),
          "请检查 QLM_DB_PASSWORD、QLM_DB_ROOT 和数据库连接配置")
    private = [access, root, values.get("QLM_SECRET"), values.get("QLM_SMTP_PASSWORD"), values.get("QLM_WECHAT_SECRET")]
    private = [value for value in private if value]
    issue(len(set(private)) == len(private), "数据库、摘要、发信与微信的凭据必须分别设置")
    issue(all(value not in (values.get("QLM_OPERATOR"), values.get("QLM_CONTACT")) for value in private),
          "运营主体或公开联系方式与私有配置重复，请更换")
    proxy = values.get("QLM_TRUSTED_PROXY", "")
    issue(not proxy or (origin.startswith("https://") and literal(proxy)),
          "QLM_TRUSTED_PROXY 只接受 HTTPS 站点的一个可信代理 IP")
    if delivery == "outbox" or expect == "preview":
        issue(origin == LOCAL and not actual_wx and delivery == "outbox",
              "私有演示需要回环地址、测试信箱并关闭微信")
        issue(not any(values.get(key) for key in SMTP + WX), "测试信箱环境应移除正式发信和微信凭据")
    if expect == "disabled":
        issue(delivery == "disabled" and not actual_wx, "预期全部关闭，发现已配置的登录方式")
    if real:
        issue(authority and origin.startswith("https://") and delivery != "outbox",
              "正式身份需要独立的 HTTPS 站点和全新的正式数据环境，不能切换演示库")
        if authority and origin.startswith("https://"):
            domain = urlsplit(origin).hostname
            loopback = literal(domain) and ipaddress.ip_address(domain).is_loopback
            issue(not loopback and domain != "localhost" and not domain.endswith(".localhost"),
                  "正式账号站点不能使用本机回环主机")
        for key in ("QLM_OPERATOR", "QLM_CONTACT"):
            issue(present(key), "需要提供公开运营资料 " + key)
    if need_mail:
        issue(actual_mail, "正式发信需要设置 QLM_DELIVERY=smtp")
        for key in SMTP:
            issue(present(key), "需要提供发信配置 " + key)
        port = values.get("QLM_SMTP_PORT", "465")
        issue(bool(re.fullmatch("[0-9]{1,5}", port)) and 0 < int(port) < 65536, "QLM_SMTP_PORT 端口无效")
        if present("QLM_SMTP_HOST"):
            issue(host(values["QLM_SMTP_HOST"]), "QLM_SMTP_HOST 应只包含主机名或 IP")
        if present("QLM_SMTP_FROM"):
            sender, _, domain = values["QLM_SMTP_FROM"].rpartition("@")
            issue(bool(re.fullmatch(r"[^<>\s@,;]{1,64}",sender) and host(domain)), "QLM_SMTP_FROM 发件地址格式无效")
        # 只允许向 Resend 的官方 SMTP 端点提交该服务的密钥。
        password = values.get("QLM_SMTP_PASSWORD", "")
        if expect in RESEND_MODES or values.get("QLM_SMTP_HOST") == RESEND_HOST or RESEND_KEY.fullmatch(password):
            issue(values.get("QLM_SMTP_HOST") == RESEND_HOST and port == RESEND_PORT
                  and values.get("QLM_SMTP_USER") == "resend" and RESEND_KEY.fullmatch(password),
                  "请核对 Resend 的 SMTP 地址、端口、用户名和专用密钥")
    if expect in ("qq", "both"):
        issue(values.get("QLM_QQ_ONLY", "true") == "true", "限定 QQ 邮箱时应设置 QLM_QQ_ONLY=true")
    if need_wx:
        issue(bool(re.fullmatch(r"wx[a-zA-Z0-9]{16}", values.get("QLM_WECHAT_ID", ""))),
              "需要配置网站应用的 QLM_WECHAT_ID")
        issue(bool(re.fullmatch(r"[a-zA-Z0-9_-]{16,128}", values.get("QLM_WECHAT_SECRET", ""))),
              "需要配置对应的 QLM_WECHAT_SECRET")
    return problems


def audit(expect):
    # 使用与升级工具相同的项目、权限和 Compose 范围检查，不读取其他容器或联网测试。
    upgrade.local_project()
    cfg = upgrade.settings_check()
    app = cfg["services"]["account"]
    db = cfg["services"]["db"]
    issues = check_values(app["environment"], db["environment"], app["healthcheck"]["test"], expect)
    if issues:
        for text in issues:
            print("需核对", text)
        print("本次只读检查发现", len(issues), "项需要核对，未修改配置或服务。")
        return 2
    print("通过千里目部署配置检查，未连接数据库、SMTP 或微信，也未启动或停止服务。")
    print("正式上线前仍需验证域名和证书、授权回调、邮件送达、身份数据归属及恢复方案。")
    return 0


def main():
    parser = argparse.ArgumentParser(description="只读核对千里目 Compose 配置，不显示配置值")
    parser.add_argument("--expect", choices=TARGETS, default="current", help="检查当前配置或指定拟启用的登录方式")
    args = parser.parse_args()
    try:
        return audit(args.expect)
    except upgrade.Refused as e:
        print("部署范围检查未通过，" + str(e), file=sys.stderr)
    except (ValueError, TypeError, KeyError, OSError, subprocess.SubprocessError):
        print("无法读取本项目的部署配置，请检查私有目录、文件权限和 Compose 版本", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main())
