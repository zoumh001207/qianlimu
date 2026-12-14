#!/usr/bin/env python3
"""独立核验千里目 QQ 发信。默认只检查加密连接，授权码仅由交互终端临时读取。"""
import argparse
from email.headerregistry import Address
from email.message import EmailMessage
from email.policy import SMTP
from email.utils import format_datetime, make_msgid
from datetime import datetime, timezone, timedelta
import getpass
import os
import re
import smtplib
import ssl
import sys
import warnings

HOST = "smtp.qq.com"
PORT = 465
SUBJECT = "千里目远程桌面 · 发信测试"
BODY = """你好！

这是一封千里目远程桌面发信测试邮件，用于确认 QQ 邮箱收发是否正常。

本次测试没有注册账号，也没有发起远程连接。你无需回复或提供任何验证码。

千里目远程桌面
"""


def mailbox(value):
    address = value.strip().lower()
    if not re.fullmatch(r"[a-z0-9][a-z0-9._+-]{0,62}@qq\.com", address):
        raise ValueError("无效的 QQ 邮箱地址")
    if ".." in address or ".@" in address:
        raise ValueError("邮箱地址包含空段")
    return address


def message(sender, recipient):
    mail = EmailMessage(policy=SMTP)
    mail["From"] = Address("千里目远程桌面", addr_spec=mailbox(sender))
    mail["To"] = mailbox(recipient)
    mail["Subject"] = SUBJECT
    mail["Date"] = format_datetime(datetime.now(timezone(timedelta(hours=8))))
    # 禁用默认的本机主机名，测试消息不包含机器名、链接、附件或真实验证码。
    mail["Message-ID"] = make_msgid(domain="qq.com")
    mail.set_content(BODY, charset="utf-8", cte="base64")
    return mail.as_bytes()


def hidden(prompt):
    # 拒绝管道和无法隐藏输入的终端，不从参数、环境变量或项目文件读取个人信息。
    if not sys.stdin.isatty() or not sys.stderr.isatty():
        raise ValueError("请使用本机交互终端")
    with warnings.catch_warnings():
        warnings.simplefilter("error", getpass.GetPassWarning)
        return getpass.getpass(prompt + "（输入不显示）> ")


def run(mode, prompt=hidden):
    stage = "准备"
    client = None
    try:
        if mode not in ("tls", "login", "send"):
            raise ValueError("操作类型不受支持")
        # 部分 Python 环境会按此变量将 TLS 会话密钥写入文件。启用记录时不要读取或提交凭据。
        if os.environ.get("SSLKEYLOGFILE"):
            print("检测到 TLS 密钥记录设置，已停止。请使用不记录会话密钥的独立终端。")
            return 1
        if mode != "tls":
            sender = mailbox(prompt("发信 QQ 邮箱"))
            if mode == "send":
                recipient = mailbox(prompt("唯一获准收信的 QQ 邮箱"))
                payload = message(sender, recipient)
                if prompt("已确认收件人同意接收一封千里目发信测试邮件，请输入 SEND") != "SEND":
                    print("取消，未连接邮箱服务。")
                    return 2
            authorization = prompt("QQ 邮箱独立 SMTP 授权码")
            if not re.fullmatch(r"[A-Za-z0-9_-]{12,128}", authorization):
                raise ValueError("授权码格式不支持")
        stage = "证书或连接"
        context = ssl.create_default_context()
        context.minimum_version = ssl.TLSVersion.TLSv1_2
        client = smtplib.SMTP_SSL(HOST, PORT, local_hostname="[127.0.0.1]", timeout=10, context=context)
        stage = "服务握手"
        if client.ehlo()[0] != 250 or "LOGIN" not in client.esmtp_features.get("auth", "").upper().split():
            print("服务握手未通过，未尝试登录。")
            return 1
        print("PASS QQ SMTP 加密连接、证书和主机名核对通过。", flush=True)
        if mode == "tls":
            return 0

        # 只选一种服务器已声明支持的认证方式，不在失败后换协议重复提交。
        stage = "授权码登录"
        client.user, client.password = sender, authorization
        try:
            if client.auth("LOGIN", client.auth_login, initial_response_ok=False)[0] != 235:
                print("未取得本次登录成功回执，未提交邮件。")
                return 1
        finally:
            client.user = client.password = authorization = None
        print("PASS QQ SMTP 登录成功。", flush=True)
        if mode == "login":
            return 0
        stage = "发件人"
        if client.mail(sender)[0] != 250:
            print("发件人未通过，未提交邮件正文。")
            return 1
        stage = "收件人"
        if client.rcpt(recipient)[0] != 250:
            print("收件人未通过，未提交邮件正文。")
            return 1
        # 只调用一次 DATA。提交后若连接中断，保持未知状态，不以重发代替确认。
        stage = "提交"
        code, _ = client.data(payload)
        if code == 250:
            print("PASS QQ SMTP 已接受 1 封测试邮件，最终回执 250。尚未核实收件箱。", flush=True)
            return 0
        if 400 <= code <= 599:
            print("服务未接受邮件，状态码", code, "本次没有自动重发。")
            return 1
        print("提交结果未知，不自动重发。")
        return 3
    except smtplib.SMTPAuthenticationError:
        print("邮件服务未接受本次授权，未发送邮件。请在 QQ 邮箱核对 SMTP 服务及授权码状态。")
        return 1
    except (Exception, KeyboardInterrupt):
        # 不将底层异常、服务器回显或任何邮件字段输出到日志。
        if stage == "提交":
            print("未收到完整的提交回执。请核实收件箱，不自动重发。")
            return 3
        print("检测未完成，阶段为", stage, "未提交邮件正文。")
        return 1
    finally:
        if client is not None:
            # SMTP 已接受后，关连接的异常不应触发重复发送。
            try:
                client.quit()
            except (Exception, KeyboardInterrupt):
                pass
            finally:
                try:
                    client.close()
                except (Exception, KeyboardInterrupt):
                    pass


class PrivateParser(argparse.ArgumentParser):
    def error(self, message):
        # 默认解析器会把误填到命令行的邮箱和授权码复述到错误日志。
        self.exit(2, "仅支持 --login 或 --send-one。邮箱和授权码请在交互提示中输入。\n")


def main():
    parser = PrivateParser(description=__doc__, allow_abbrev=False)
    actions = parser.add_mutually_exclusive_group()
    actions.add_argument("--login", action="store_true", help="只核对账号与独立 SMTP 授权码，不发送邮件")
    actions.add_argument("--send-one", action="store_true", help="只向一个经许可的 QQ 邮箱发一封固定测试邮件")
    flags = parser.parse_args()
    return run("send" if flags.send_one else "login" if flags.login else "tls")


if __name__ == "__main__":
    sys.exit(main())
