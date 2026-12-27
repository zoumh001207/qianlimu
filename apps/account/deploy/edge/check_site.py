"""只读核验千里目官网和账号入口。不登录、不发信、不访问个人资料。"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from gzip import GzipFile
from http.client import HTTPConnection, HTTPSConnection, HTTPException
from io import BytesIO
import json
from pathlib import Path
import re
import sys
import zlib

EDGE = Path(__file__).resolve().parent
ACCOUNT = EDGE.parents[1]
sys.path.insert(0, str(ACCOUNT.parent / "site"))
import build_site

TYPES = {"html": "text/html", "css": "text/css", "js": "application/javascript",
         "svg": "image/svg+xml", "webp": "image/webp", "png": "image/png",
         "txt": "text/plain", "xml": "application/xml", "woff2": "font/woff2"}
SHELL_FILES = ("index.html", "site.css", "site.js", "orbit.css", "orbit.js")
LIMIT = 1024 * 1024


def require(condition, message):
    if not condition:
        raise ValueError(message)


def site():
    # 从同一份入口配置读取唯一的具体主机名，不接受 URL、通配符或任意重定向。
    text = (EDGE / "nginx.conf").read_text("utf-8")
    names = re.findall(r"^\s*server_name\s+([^;]+);", text, re.MULTILINE)
    require(len(names) == 1 and re.fullmatch(r"(?:[a-z0-9][a-z0-9-]*\.)+[a-z]{2,63}", names[0]),
            "请核对独立站点的域名")
    return names[0]


def request(host, path, *, secure=True, mime=None, compressed=False):
    # 不加载本地 Cookie、凭据和代理配置。HTTPSConnection 按系统信任链检查证书及主机名。
    client = (HTTPSConnection if secure else HTTPConnection)(host, timeout=12)
    try:
        encoding = "gzip" if compressed else "identity"
        client.request("GET", path, headers={"Accept-Encoding": encoding, "Connection": "close"})
        reply = client.getresponse()
        if not secure:
            require(reply.status in (301, 308) and reply.getheader("Location") == "https://" + host + path,
                    "HTTP 未跳转到本站相同路径，或查询参数发生变化")
            return
        require(reply.status == 200, f"{path} 返回 HTTP {reply.status}")
        if mime:
            actual = reply.getheader("Content-Type", "").split(";")[0].lower()
            require(actual == mime, f"{path} 的响应类型不正确")
        directives = {v.strip().lower() for v in reply.getheader("Cache-Control", "").split(",")}
        require("no-store" in directives, f"{path} 缺少禁止缓存指令")
        require(reply.getheader("X-Content-Type-Options", "").lower() == "nosniff",
                f"{path} 缺少内容类型保护")
        require(reply.getheader("Content-Encoding", "identity") == encoding, f"{path} 未按要求返回 {encoding} 编码")
        if not path.startswith("/api/v1/"):
            require("no-transform" in directives, f"{path} 缺少禁止代理改写的指令")
            policy = reply.getheader("Content-Security-Policy", "")
            require("frame-ancestors 'none'" in policy and "script-src 'self'" in policy,
                    f"{path} 的脚本或嵌入限制缺失")
        body = reply.read(LIMIT + 1)
        require(len(body) <= LIMIT, f"{path} 响应超过检查限额")
        if compressed:
            vary = {v.strip().lower() for v in reply.getheader("Vary", "").split(",")}
            require("accept-encoding" in vary, f"{path} 缺少 Vary 响应头中的 Accept-Encoding")
            # 同时限制传输和解压后的大小，避免代理误返回大文件。
            try:
                with GzipFile(fileobj=BytesIO(body)) as stream:
                    body = stream.read(LIMIT + 1)
            except (OSError, EOFError, zlib.error) as error:
                raise ValueError(f"{path} 返回了损坏的 gzip 内容") from error
            require(len(body) <= LIMIT, f"{path} 解压后超过检查限额")
        return body
    finally:
        client.close()


def check(recipients=None):
    host = site()
    require("https://" + host == build_site.ORIGIN, "官网链接与网关主机不同")
    request(host, "/", secure=False)
    request(host, "/account/", secure=False)
    request(host, "/api/v1/health?probe=redirect&version=1", secure=False)
    print("通过 HTTP 跳转和查询参数保留", host)
    status = json.loads(request(host, "/api/v1/health"))
    require(status.get("service") == "qianlimu-account" and status.get("status") == "UP",
            "账号服务未就绪或域名指向了其他应用")
    cfg = json.loads(request(host, "/api/v1/config"))
    flags = {"email": True, "testMailbox": False, "wechat": False, "signedIn": False}
    require(type(cfg.get("qqOnly")) is bool and (recipients is None or
            recipients in ("all", "qq") and cfg["qqOnly"] is (recipients == "qq")), "收件范围与预期不符")
    require(all(cfg.get(k) is v for k, v in flags.items()) and not cfg.get("localQq"),
            "公网登录方式或匿名会话状态异常")
    require((cfg.get("operator"), cfg.get("contact"), cfg.get("agreement")) ==
            (build_site.OPERATOR, build_site.CONTACT, build_site.ACCOUNT_AGREEMENT),
            "官网与账号中心的运营资料或协议版本不一致")
    print("通过 HTTPS、数据库健康和公开资料检查，收件范围", "仅 QQ 邮箱" if cfg["qqOnly"] else "通用邮箱")
    def compare(name, compressed=False):
        path = "/" + name.removesuffix("index.html")
        body = request(host, path, mime=TYPES[name.rsplit(".", 1)[-1]], compressed=compressed)
        require(body == files[name], f"{path} 与工作树不同，请核对发布版本和代理改写")

    files = build_site.render()
    with ThreadPoolExecutor(max_workers=3) as pool:
        list(pool.map(compare, files))
        # 分别核验首页体验与其他栏目使用的两套样式和脚本。
        list(pool.map(lambda name: compare(name, compressed=True), SHELL_FILES))
    print("通过官网首页、样式及脚本的 gzip 协商和解压核对")
    print(f"通过官网、账号中心与素材的逐字节核对，共 {len(files)} 项，未提交表单或发送邮件")


if __name__ == "__main__":
    try:
        parser = argparse.ArgumentParser(description=__doc__)
        parser.add_argument("--recipients", choices=("qq", "all"), help="核对线上实际收件范围")
        check(parser.parse_args().recipients)
    except (OSError, HTTPException, ValueError, AttributeError) as error:
        # 不打印响应正文。只输出已定义的检查结果或异常类型。
        sys.exit("检查未通过，" + (str(error) if type(error) is ValueError else type(error).__name__))
