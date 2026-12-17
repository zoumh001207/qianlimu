"""仅在本机预览公开站点和匿名账号外观。没有代理、真实登录、文件列表或邮件发送功能。"""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import sys
from time import time
from urllib.parse import urlsplit

sys.path.insert(0, str(Path(__file__).resolve().parent))
import build_site as site

TYPES = {"html": "text/html", "css": "text/css", "js": "application/javascript",
         "svg": "image/svg+xml", "webp": "image/webp", "png": "image/png",
         "txt": "text/plain", "xml": "application/xml", "woff2": "font/woff2"}


class Preview(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        if self.headers.get("Host") != f"127.0.0.1:{self.server.server_port}":
            return self.send_error(400)
        path = urlsplit(self.path).path
        if path == "/api/v1/config":
            body = json.dumps(dict(operator=site.OPERATOR, contact=site.CONTACT, email=True,
                                   qqOnly=True, wechat=False, signedIn=False, testMailbox=False,
                                   localQq=False, agreement=site.ACCOUNT_AGREEMENT,
                                   serverTime=int(time() * 1000))).encode()
            mime = "application/json"
        else:
            key = path[1:] + ("index.html" if path.endswith("/") else "")
            body = site.render().get(key)
            if body is None:
                return self.send_error(404)
            mime = TYPES[key.rsplit(".", 1)[1]]
        self.send_response(200)
        self.send_header("Cache-Control", "no-store, no-transform")
        self.send_header("Content-Security-Policy", "default-src 'self'; connect-src 'self'; script-src 'self'; "
                         "frame-ancestors 'none'; object-src 'none'; base-uri 'none'; form-action 'self'")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("Content-Type", mime + ("" if mime.startswith(("image/", "font/")) else "; charset=utf-8"))
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        try:
            self.wfile.write(body)
        except (ConnectionResetError, ConnectionAbortedError, BrokenPipeError):
            # 切换演示页或关闭本地预览时，浏览器可能会主动取消尚未下载完的图片。
            return


if __name__ == "__main__":
    site.render()
    with ThreadingHTTPServer(("127.0.0.1", 0), Preview) as http:
        print(f"预览地址 http://127.0.0.1:{http.server_port}/ ，账号页不能提交或发信", flush=True)
        try:
            http.serve_forever()
        except KeyboardInterrupt:
            pass
