"""仅为千里目账号服务登记同一项目网络内已验证的 HTTPS 入口。"""
import ipaddress
import json
import os
from pathlib import Path
import re
import subprocess
import sys


def gateway_ip(info, directory, expected):
    """核对入口的归属、只读模式和唯一网络，防止误信任同名容器或转发地址。"""
    config = info["Config"]
    labels = config["Labels"]
    host = info["HostConfig"]
    networks = info["NetworkSettings"]["Networks"]
    if not (info["State"]["Running"] and config["User"] == "101:101"
            and labels["com.docker.compose.project"] == "qianlimu-edge"
            and labels["com.docker.compose.service"] == "gateway"
            and labels["com.docker.compose.project.working_dir"] == str(directory)
            and host["ReadonlyRootfs"] and not host["Privileged"]
            and host["PortBindings"] == {"8443/tcp": [{"HostIp": "0.0.0.0", "HostPort": "8443"}]}
            and set(networks) == {"qianlimu-live_front"}):
        raise ValueError("网关容器与千里目入口不匹配")
    addr = ipaddress.IPv4Address(networks["qianlimu-live_front"]["IPAddress"])
    if not (addr.is_private and not addr.is_loopback and not addr.is_link_local
            and not addr.is_unspecified and expected == f"QLM_EDGE_IP={addr}"):
        raise ValueError("网关的内网地址与入口配置不符")
    return str(addr)


def main():
    edge = Path(__file__).resolve().parent
    live = edge.parent / "account-live"
    if (edge != Path("/opt/qianlimu/account-edge") or Path.cwd() != edge or live.is_symlink()
            or (edge / ".owner").read_text("ascii").strip() != "qianlimu-edge-v1"):
        raise ValueError("请在已核对的千里目入口目录执行")
    os.umask(0o077)
    os.chdir(live)
    sys.path.insert(0, str(live))
    import production as prod
    import upgrade

    prod.directory()
    upgrade.owned(edge, directory=True, private=True)
    upgrade.owned(edge / ".env", private=True)
    with upgrade.exclusive():
        upgrade.local_project()
        values = prod.read_env()
        upgrade.require(prod.verify(values, None) in ("qq", "resend"), "预期只提供邮箱登录")
        account = prod.containers()
        upgrade.require(set(account) == {"account", "db"}, "正式服务未就绪")
        ident = upgrade.run(["docker", "ps", "-q", "--no-trunc", "--filter",
                             "label=com.docker.compose.project=qianlimu-edge", "--filter",
                             "label=com.docker.compose.service=gateway"])
        upgrade.require(re.fullmatch("[0-9a-f]{64}", ident), "要求唯一的千里目网关")
        info = json.loads(upgrade.run(["docker", "inspect", ident]))[0]
        proxy = gateway_ip(info, edge, (edge / ".env").read_text("ascii").strip())
        config = (edge / "nginx.conf").read_text("utf8")
        upgrade.require(config.count("server_name ") == 1 and
                        "server_name " + values["QLM_AUTHORITY"] + ";" in config,
                        "入口配置与账号域名不一致")
        digest = upgrade.digest(edge / "nginx.conf")
        upgrade.require(upgrade.run(["docker", "exec", ident, "sha256sum",
                                     "/etc/nginx/nginx.conf"]).split()[0] == digest, "容器挂载的配置不一致")
        upgrade.require(values["QLM_TRUSTED_PROXY"] in ("", proxy), "请先核对已登记的代理地址")
        if values["QLM_TRUSTED_PROXY"] == proxy:
            print("已登记该入口，未修改配置")
            return
        # 不记录环境变量内容。首次登记前完成线上校验，失败时恢复原配置和账号进程。
        current = upgrade.digest(upgrade.ACTIVE)
        upgrade.check_running(current)
        candidate = dict(values, QLM_TRUSTED_PROXY=proxy)
        with prod.proposed(candidate) as path, prod.proposed(values) as rollback:
            prod.verify(candidate, path)
            upgrade.require(prod.read_env() == values, "正式配置已被其他进程修改")
            os.replace(path, prod.ENV)
            try:
                upgrade.sync_dir(live)
                upgrade.recreate(current, account["db"])
            except (RuntimeError, OSError, ValueError, KeyError, subprocess.SubprocessError, KeyboardInterrupt):
                upgrade.require(prod.read_env() == candidate, "并发修改，保留当前配置")
                os.replace(rollback, prod.ENV)
                upgrade.sync_dir(live)
                upgrade.recreate(current, account["db"])
                raise
        print("已登记专属代理，账号服务和原数据库均健康")


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, OSError, ValueError, KeyError, IndexError, subprocess.SubprocessError):
        sys.exit("登记未完成，请核对正式账号环境与入口配置，不输出业务数据")
