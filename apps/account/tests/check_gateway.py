"""在一次性回环端口上验证账号 HTTPS 入口模板，只用临时证书和模拟上游。"""
import argparse
import http.server
import os
from pathlib import Path
import secrets
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "deploy"))
import production
from upgrade import require

SITE = "id.qianlimu.invalid"


class Upstream(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.server.requests.append((self.path, {k.lower(): v for k, v in self.headers.items()}))
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", "2")
        self.send_header("Set-Cookie", "__Host-qlm_wx=demo; Secure; HttpOnly; Path=/; SameSite=Lax")
        self.end_headers()
        self.wfile.write(b"{}")

    def log_message(self, *args):
        pass


def request(tls, port, authority, uri):
    with socket.create_connection(("127.0.0.1", port), timeout=3) as sock:
        with tls.wrap_socket(sock, server_hostname=SITE) as conn:
            conn.sendall((f"GET {uri} HTTP/1.1\r\nHost: {authority}\r\nOrigin: https://{SITE}\r\n"
                          "X-Real-IP: 192.0.2.2\r\nX-Forwarded-For: 192.0.2.1\r\n"
                          "X-Forwarded-Host: other.invalid\r\nForwarded: for=192.0.2.1\r\n"
                          "X-Forwarded-Proto: http\r\nConnection: close\r\n\r\n").encode("ascii"))
            return conn.makefile("rb").read(16384)


def test(nginx, root, upstream):
    cert, key = root / "server.pem", root / "key.pem"
    subprocess.run(["openssl", "req", "-new", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:P-256",
                    "-nodes", "-x509", "-days", "1", "-subj", "/CN=" + SITE, "-addext", "subjectAltName=DNS:" + SITE,
                    "-out", str(cert), "-keyout", str(key)], timeout=12, check=True, capture_output=True)
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    tls.load_verify_locations(cafile=str(cert))
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        port = probe.getsockname()[1]
    server = production.gateway(SITE, rehearsal=True)
    changes = (("listen 443 ssl;", f"listen 127.0.0.1:{port} ssl;"),
               ("http://127.0.0.1:18582;", f"http://127.0.0.1:{upstream.server_port};"),
               ("/opt/qianlimu/account-live/tls/fullchain.pem", "server.pem"),
               ("/opt/qianlimu/account-live/tls/privkey.pem", "key.pem"))
    for old, new in changes:
        require(server.count(old) == 1, "模板变化，演练必须限定回环端口")
        server = server.replace(old, new)
    require(server.count("listen ") == 1 and server.count("proxy_pass ") == 1 and "include " not in server,
            "演练模板不能导入其他站点")
    config = """daemon off;
master_process off;
pid test.pid;
error_log stderr warn;
events { worker_connections 64; }
http {
  access_log off;
  client_body_temp_path client;
  proxy_temp_path proxy;
  fastcgi_temp_path fastcgi;
  uwsgi_temp_path uwsgi;
  scgi_temp_path scgi;
""" + server + "\n}\n"
    (root / "nginx.conf").write_text(config, encoding="utf8")
    cmd = [str(nginx), "-p", str(root) + "/", "-c", "nginx.conf", "-e", "stderr"]
    subprocess.run(cmd + ["-t"], cwd=root, check=True, capture_output=True, timeout=10)
    proc = subprocess.Popen(cmd, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    marker = secrets.token_hex(16)
    path = "/api/v1/wechat/callback?state=" + marker
    try:
        for _ in range(40):
            require(proc.poll() is None, "临时入口启动失败")
            try:
                output = request(tls, port, SITE, path)
                break
            except ConnectionRefusedError:
                time.sleep(0.1)
        else:
            raise RuntimeError("临时入口超时")
        require(output.startswith(b"HTTP/1.1 200 ") and b"Secure; HttpOnly; Path=/; SameSite=Lax" in output,
                "TLS 入口未透传安全 Cookie")
        require(request(tls, port, SITE + ":443", "/api/v1/config").startswith(b"HTTP/1.1 200 "),
                "默认端口的主机名不应被拒绝")
        for name in ("other.invalid", SITE + ":12345", SITE.replace(".", "x")):
            require(request(tls, port, name, "/api/v1/config").startswith(b"HTTP/1.1 421 "), "非本站请求未被拒绝")
        require(len(upstream.requests) == 2 and upstream.requests[0][0] == path, "回调路径、参数或请求数不符")
        headers = upstream.requests[0][1]
        require(headers.get("host") == SITE and headers.get("origin") == "https://" + SITE and
                headers.get("x-real-ip") == "127.0.0.1" and "forwarded" not in headers and
                not any(k.startswith("x-forwarded-") for k in headers), "代理未重建可信客户端地址")
    finally:
        proc.terminate()
        try:
            out, err = proc.communicate(timeout=6)
        except subprocess.TimeoutExpired:
            proc.kill()
            out, err = proc.communicate()
    require(marker.encode() not in out + err and not any(root.rglob("*.log")), "模拟回调进入日志")
    print("通过  TLS 证书和主机、回调路径、来源头、Cookie、日志和非本站请求处理")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--nginx", required=True, type=Path, help="本地可信 Nginx 二进制")
    args = parser.parse_args()
    os.umask(0o077)
    with tempfile.TemporaryDirectory(prefix="qlm-account-proxy-") as temp:
        with http.server.HTTPServer(("127.0.0.1", 0), Upstream) as upstream:
            upstream.requests = []
            worker = threading.Thread(target=upstream.serve_forever, daemon=True)
            worker.start()
            try:
                test(args.nginx.resolve(strict=True), Path(temp), upstream)
            finally:
                upstream.shutdown()
                worker.join(timeout=3)
