"""在已验证的 SSH 交互终端中显示本次访问期间产生的演示邮件。"""
import json
import re
import subprocess
import sys
import time
import urllib.request

import upgrade

ORIGIN = "http://127.0.0.1:18581"
COMPOSE = upgrade.COMPOSE + ["exec", "-T", "account", "sh", "-ec"]
PATTERN = re.compile(r"qlm-[a-f0-9-]{36}\.mail")


def account(script, *params):
    args = COMPOSE + ['test "$QLM_DELIVERY" = outbox; ' + script, "demo", *params]
    data = subprocess.run(args, env=upgrade.docker_environment(), stdout=subprocess.PIPE,
                          stderr=subprocess.DEVNULL, timeout=6, check=True)
    return data.stdout.decode("utf-8")


def list_files():
    lines = account('for f in /run/qlm/outbox/qlm-*.mail; do '
                    'if test -f "$f" && ! test -L "$f"; then basename "$f"; fi; done')
    return {line for line in lines.splitlines() if PATTERN.fullmatch(line)}


def read_message(name):
    if not PATTERN.fullmatch(name):
        return None
    text = account('f="/run/qlm/outbox/$1"; if test -f "$f" && ! test -L "$f"; then head -c 2048 "$f"; fi', name)
    # 仅解析本程序固定的测试邮件格式，不回显其他正文或未列明的用途。
    lines = text.splitlines()
    if len(lines) < 5 or lines[3]:
        return None
    address = re.fullmatch(r"收件人 ([a-z0-9._+%-]{1,64}@qianlimu\.test)", lines[0])
    action = re.fullmatch(r"千里目远程桌面 · (注册或登录千里目|为当前账号绑定邮箱|永久注销千里目账号|"
                          r"重新验证千里目账号|设置或重置千里目账号登录密码|找回千里目账号密码|更换千里目登录邮箱并验证[原新]邮箱)", lines[1])
    code = re.fullmatch(r"验证码为 ([0-9]{6})", lines[4])
    if address and action and code and lines[2] == "您正在" + action[1] + "。":
        return address[1], action[1], code[1]
    return None


def validate():
    upgrade.local_project()
    upgrade.settings_check()
    if upgrade.container("account")[1] != "healthy":
        raise ValueError()
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    with opener.open(ORIGIN + "/api/v1/config", timeout=4) as response:
        config = json.load(response)
    if config.get("testMailbox") is not True or config.get("wechat"):
        raise ValueError()


def main():
    validate()
    seen = list_files()
    if sys.argv[1:] == ["--check"]:
        print("已确认千里目测试信箱可用，未读取邮件内容")
        return
    if len(sys.argv) != 1 or not sys.stdout.isatty():
        raise ValueError()
    print("\n  千里目远程桌面  ·  服务器演示")
    print("  浏览器打开  " + ORIGIN + "/")
    print("  测试邮箱    demo@qianlimu.test")
    print("  请在启动本窗口后获取验证码，按 Ctrl+C 关闭预览隧道。")
    print("  仅在当前交互终端显示新测试邮件，15 分钟后自动断开。\n", flush=True)
    end = time.monotonic() + 900
    while time.monotonic() < end:
        time.sleep(3)
        latest = list_files()
        seen.intersection_update(latest)
        for filename in sorted(latest - seen):
            message = read_message(filename)
            if message is not None:
                address, action, code = message
                print(f"  {address}  ·  {action}\n  验证码  {code}    5 分钟内有效\n", flush=True)
                seen.add(filename)


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
    except (ValueError, KeyError, TypeError, OSError, upgrade.Refused, subprocess.SubprocessError):
        sys.exit("演示信箱未就绪。请检查当前部署和服务状态。")
