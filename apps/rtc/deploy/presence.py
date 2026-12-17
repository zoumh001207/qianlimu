#!/usr/bin/env python3
"""为同机的千里目账号服务导出短时在线摘要，读取失败时停止发布。"""
import argparse
from contextlib import closing
import hashlib
import os
from pathlib import Path
import re
import sqlite3
import stat
import sys
import tempfile
import time

# 只允许跨服务传递经核对的在线摘要。临时文件和目标文件必须在同一个私有目录。
ROOT = Path("/opt/qianlimu/rtc")
OUTPUT = Path("/opt/qianlimu/account-live/rtc-presence")
MAX_ROWS = 15000
MAX_AGE = 30


def snapshot(database: Path, now_ms: int) -> bytes:
    deadline = time.monotonic() + 2
    with closing(sqlite3.connect(database.absolute().as_uri() + "?mode=ro", uri=True, timeout=1)) as db:
        db.execute("PRAGMA trusted_schema=OFF")
        db.execute("PRAGMA query_only=ON")
        db.execute("PRAGMA temp_store=MEMORY")
        db.set_progress_handler(lambda: int(time.monotonic() >= deadline), 1000)
        db.execute("BEGIN")
        beat = db.execute("SELECT last_seen_at FROM server_runtime WHERE id=1").fetchone()
        if not beat or type(beat[0]) is not int or not -2 <= now_ms // 1000 - beat[0] < MAX_AGE:
            raise ValueError("信令心跳已过期")
        # 不选择密码、令牌、IP、账号、离线记录或正在使用的远程会话。
        rows = db.execute("""
            SELECT d.device_id,d.login_public_key
            FROM device_presence p JOIN devices d ON d.device_id=p.device_id
            WHERE p.online=1 AND length(d.device_id)=9 AND length(d.login_public_key)=64
            LIMIT ?
        """, (MAX_ROWS + 1,))
        result = set()
        for index, (peer, key) in enumerate(rows):
            if index >= MAX_ROWS:
                raise ValueError("超出允许的在线记录数")
            if (isinstance(peer, str) and re.fullmatch("[1-9][0-9]{8}", peer)
                    and isinstance(key, str) and re.fullmatch("[0-9a-f]{64}", key)):
                result.add(hashlib.sha256(f"qianlimu-rtc-1:{peer}:{key}".encode("ascii")).hexdigest())
        if time.monotonic() >= deadline:
            raise ValueError("读取在线摘要超时")
        return (str(now_ms) + "\n" + "".join(x + "\n" for x in sorted(result))).encode("ascii")


def publish(data: bytes):
    folder = OUTPUT.lstat()
    if (OUTPUT.resolve(strict=True) != OUTPUT or not stat.S_ISDIR(folder.st_mode)
            or folder.st_uid != 0 or folder.st_gid != 10001 or stat.S_IMODE(folder.st_mode) != 0o750):
        raise ValueError("请核对账号服务只读目录的权限")
    temp = None
    try:
        with tempfile.NamedTemporaryFile(dir=OUTPUT, prefix=".publishing-", delete=False) as f:
            temp = Path(f.name)
            f.write(data)
            f.flush()
            os.fchown(f.fileno(), 0, 10001)
            os.fchmod(f.fileno(), 0o640)
        os.replace(temp, OUTPUT / "online")
    finally:
        if temp is not None:
            temp.unlink(missing_ok=True)


def check_installation():
    # 在导入同目录脚本前校验账号、信令两个项目的归属，拒绝跟随软链接或复用其他实例的文件。
    parent = OUTPUT.parent
    if (sys.platform != "linux" or os.geteuid() != 0 or Path.cwd() != ROOT
            or Path(__file__).resolve() != ROOT / "presence.py" or parent.parent != ROOT.parent):
        raise ValueError("请在千里目信令专属目录执行")
    for path in (ROOT.parent, ROOT, parent, ROOT / "state", ROOT / "state/devices"):
        info = path.lstat()
        devices = path == ROOT / "state/devices"
        if (not stat.S_ISDIR(info.st_mode) or path.resolve(strict=True) != path
                or info.st_uid != (65532 if devices else 0)
                or info.st_mode & (0o022 if path == ROOT.parent else 0o077)):
            raise ValueError("请核对千里目部署目录的归属和权限")
    for path in (ROOT / "presence.py", ROOT / "snapshot.py", ROOT / "manage.py",
                 ROOT / ".owner", parent / ".owner"):
        info = path.lstat()
        if (not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or info.st_uid != 0 or info.st_mode & 0o022):
            raise ValueError("千里目本地文件的归属或权限异常")
    if ((ROOT / ".owner").read_text("ascii").strip() != "qianlimu-rtc-v1"
            or (parent / ".owner").read_text("ascii").strip() != "qianlimu-live-v1"):
        raise ValueError("部署目录标记不匹配")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--once", action="store_true", help="只生成一次摘要，用于检查部署")
    args = parser.parse_args()
    try:
        check_installation()
    except (ValueError, OSError) as error:
        raise SystemExit("请核对千里目信令和账号服务的部署目录") from error
    sys.path.insert(0, str(ROOT))
    from snapshot import database
    # 复用项目备份工具的权限核验，仅查找设备库，不访问备份密钥。
    failed = False
    while True:
        try:
            publish(snapshot(database(), time.time_ns() // 1000000))
            if failed:
                print("千里目设备状态恢复", flush=True)
            failed = False
        except (RuntimeError, OSError, sqlite3.Error, ValueError):
            if not failed:
                print("不能更新千里目在线摘要，旧摘要将自动过期", file=sys.stderr, flush=True)
            failed = True
        if args.once:
            return 1 if failed else 0
        time.sleep(5)


if __name__ == "__main__":
    raise SystemExit(main())
