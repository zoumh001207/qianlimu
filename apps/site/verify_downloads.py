"""对照官网发布清单核验下载服务，不落地、不安装或运行下载内容。"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from hashlib import sha256
from http.client import HTTPSConnection, HTTPException
from pathlib import Path
import sys
from time import sleep
from urllib.parse import urlsplit

sys.path.insert(0, str(Path(__file__).resolve().parent))
import build_site as site


def verify_file(item, *, full):
    name, expected = item["name"], item["bytes"]
    if name not in site.DOWNLOADS or not 0 < expected <= 256 * 1024**2:
        raise ValueError("下载文件不在公开清单内，或超出检查限额")
    for attempt in range(3):
        client = HTTPSConnection(urlsplit(site.ORIGIN).hostname, timeout=45)
        try:
            client.request("GET" if full else "HEAD", "/dl/" + name,
                           headers={"Accept-Encoding": "identity", "Connection": "close"})
            response = client.getresponse()
            if response.status in {502, 503, 504} and attempt < 2:
                sleep(attempt + 1)
                continue
            if response.status != 200:
                raise ValueError(f"{name} 返回 HTTP {response.status}")
            if (response.getheader("Content-Type", "").split(";")[0].lower() == "text/html" or
                    not response.getheader("Content-Disposition", "").lower().startswith("attachment") or
                    response.getheader("X-Content-Type-Options", "").lower() != "nosniff" or
                    response.getheader("Content-Encoding", "identity") != "identity" or
                    response.getheader("Content-Length") != str(expected)):
                raise ValueError(f"{name} 的响应头或文件大小与预期不符")
            if full:
                digest = sha256()
                remaining = expected
                while remaining > 0:
                    chunk = response.read(min(1024 * 1024, remaining))
                    if not chunk:
                        raise ValueError(f"{name} 下载中断")
                    remaining -= len(chunk)
                    digest.update(chunk)
                if response.read(1) or digest.hexdigest() != item["sha256"]:
                    raise ValueError(f"{name} 的 SHA-256 不符")
            return name
        except (OSError, HTTPException):
            if attempt == 2:
                raise
            sleep(attempt + 1)
        finally:
            client.close()


def check(full=False):
    # 先按官网构建规则验证清单和同源文件名，拒绝重定向与清单外的请求。
    site.download_parts()
    packages = list(site.PACKAGES.values())
    size = sum(len(f'{item["sha256"]}  {item["name"]}\n'.encode("ascii")) for item in packages)
    for name in (site.RELEASE["manifest"], "SHA256SUMS.txt"):
        verify_file({"name": name, "bytes": size, "sha256": site.RELEASE["manifestSha256"]}, full=True)
    with ThreadPoolExecutor(max_workers=3) as pool:
        for name in pool.map(lambda item: verify_file(item, full=full), packages):
            print("通过", name, flush=True)
    print("核验了两份校验清单和", len(packages), "个下载文件的" + ("完整内容" if full else "响应头"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--full", action="store_true", help="读取所有公开安装包和源码包，逐个核对 SHA-256")
    try:
        check(parser.parse_args().full)
    except (OSError, HTTPException, ValueError) as exc:
        sys.exit("下载核对失败，" + (str(exc) if isinstance(exc, ValueError) else type(exc).__name__))
