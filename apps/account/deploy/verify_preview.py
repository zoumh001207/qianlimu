"""只读核对千里目私有预览的运行包、回环入口和网页，不注册账号或收发验证码。"""
import argparse
import hashlib
from http.client import HTTPConnection, HTTPException
import json
import subprocess
import sys
from zipfile import BadZipFile, ZipFile

import upgrade as project
from upgrade import Refused, require


# 地址和检查清单均由项目固定，不跟随重定向，不采纳代理环境变量。
ASSETS = {
    "index.html": ("text/html",),
    "portal.js": ("text/javascript", "application/javascript"),
    "portal.css": ("text/css",),
    "landscape.webp": ("image/webp",),
    "panorama.webp": ("image/webp",),
    "qianlimu.svg": ("image/svg+xml",),
}
HEADERS = {
    "Cache-Control": "no-store",
    "Referrer-Policy": "no-referrer",
    "X-Content-Type-Options": "nosniff",
    "X-Frame-Options": "deny",
    "Cross-Origin-Resource-Policy": "same-origin",
}
POLICY = {"default-src 'self'", "connect-src 'self'", "script-src 'self'", "frame-ancestors 'none'",
          "object-src 'none'", "base-uri 'none'", "form-action 'self'"}
CONFIG_KEYS = {"signedIn", "email", "qqOnly", "testMailbox", "wechat", "agreement", "operator",
               "contact", "serverTime"}


def read_response(reply, media, limit):
    require(reply.status == 200, "预览入口状态码不符")
    for name, value in HEADERS.items():
        require(reply.getheader(name, "").lower() == value, "响应头不符合要求，" + name)
    policy = [s.strip() for s in reply.getheader("Content-Security-Policy", "").split(";") if s.strip()]
    require(len(policy) == len(POLICY) and set(policy) == POLICY, "网页资源访问策略不符合要求")
    require(reply.getheader("Content-Type", "").split(";", 1)[0].strip().lower() in media,
            "资源类型与发布包不符")
    require(all(reply.getheader(h) is None for h in ("Set-Cookie", "Location", "Content-Encoding",
                                                      "Access-Control-Allow-Origin")),
            "预览中出现额外的凭据、跳转、编码或跨域配置")
    data = reply.read(limit + 1)
    require(0 < len(data) <= limit, "响应内容为空或超出上限")
    return data


def get(path, media, limit):
    connection = HTTPConnection("127.0.0.1", 18581, timeout=5)
    try:
        connection.request("GET", path, headers={"Connection": "close", "Accept-Encoding": "identity"})
        with connection.getresponse() as response:
            return read_response(response, media, limit)
    finally:
        connection.close()


def unique_pairs(pairs):
    obj = dict(pairs)
    require(len(obj) == len(pairs), "发现重复的接口字段")
    return obj


def inspect_endpoints(bundle):
    def api(name):
        raw = get("/api/v1/" + name, ("application/json",), 4096)
        result = json.loads(raw.decode("utf-8"), object_pairs_hook=unique_pairs)
        require(isinstance(result, dict), "接口未返回对象")
        return result

    require(api("health") == {"service": "qianlimu-account", "status": "UP"}, "账号服务尚未就绪")
    cfg = api("config")
    # 兼容先前的演示包，只接受已知的新增登录开关及实际布尔值。
    fields = set(cfg)
    require(fields in (CONFIG_KEYS, CONFIG_KEYS | {"password"}, CONFIG_KEYS | {"password", "passwordRecovery"})
            and all(cfg[name] is True for name in fields - CONFIG_KEYS)
            and cfg["testMailbox"] is True and cfg["email"] is True
            and cfg["wechat"] is False and cfg["signedIn"] is False and type(cfg["qqOnly"]) is bool
            and type(cfg["serverTime"]) is int and cfg["serverTime"] > 0 and isinstance(cfg["agreement"], str)
            and cfg["agreement"].strip() and all(isinstance(cfg[k], str) for k in ("operator", "contact")),
            "服务不是预期的匿名测试信箱，或公开配置字段不符")
    for name, media in ASSETS.items():
        item = bundle.getinfo("BOOT-INF/classes/static/" + name)
        require(0 < item.file_size <= 1024 * 1024, "发布包资源大小不符合要求")
        expected = hashlib.sha256(bundle.read(item)).digest()
        paths = ("/", "/index.html") if name == "index.html" else ("/" + name,)
        for path in paths:
            actual = get(path, media, item.file_size)
            require(hashlib.sha256(actual).digest() == expected, "网页与发布包内容不同，" + name)


def check(expected):
    # 先确认这两个容器属于当前千里目目录，再与受信任的构建校验值比对。
    require(project.HASH.fullmatch(expected), "必须提供构建机上的 SHA-256")
    project.local_project()
    project.settings_check()
    project.inspect_jar(project.ACTIVE, expected)
    before = project.check_running(expected)
    with ZipFile(project.ACTIVE) as bundle:
        inspect_endpoints(bundle)
    require(project.check_running(expected) == before and project.digest(project.ACTIVE) == expected,
            "检查期间容器或发布包发生变化，请稍后重试")


def main():
    parser = argparse.ArgumentParser(description="只读验证千里目回环预览，限测试信箱部署")
    parser.add_argument("--sha256", required=True, help="来自可信构建机的服务包校验值")
    try:
        check(parser.parse_args().sha256.lower())
    except Refused as error:
        sys.exit("预览检查未通过，" + str(error))
    except (OSError, BadZipFile, ValueError, TypeError, KeyError, HTTPException, RecursionError,
            subprocess.TimeoutExpired):
        # 不打印接口原文、配置、外部命令输出或异常中的用户数据。
        sys.exit("预览检查未通过，请核对千里目部署目录、运行包和回环服务")
    print("千里目预览验证通过，两个容器健康，仅监听回环入口。匿名配置、主页、六份静态文件及响应头一致。")


if __name__ == "__main__":
    main()
