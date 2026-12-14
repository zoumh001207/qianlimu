#!/usr/bin/env python3
"""千里目信令设备库的在线加密备份。恢复演练不打开线上文件进行写入。"""
import argparse
from contextlib import closing
from datetime import datetime, timezone
import fcntl
import hashlib
import hmac
import os
from pathlib import Path
import re
import secrets
import sqlite3
import stat
import sys
import time

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

import manage

DEVICES = Path("state/devices")
KEY = Path("private/device-backup.key")
BACKUPS = Path("backups")
DEVICE_UID = 65532
LIMIT = 64 * 1024 * 1024
MAGIC = b"QianLiMu-RTC-DB-AES256GCM-v1\n"
SQL = b"SQLite format 3\0"
TABLES = {"devices", "device_id_seq", "device_reconnect_credentials", "user_devices", "remote_control_sessions"}
NAME = re.compile(r"devices-[0-9]{8}T[0-9]{6}Z-[a-f0-9]{12}\.qlmbak")


def require(ok, reason):
    if not ok:
        raise RuntimeError(reason)


def database():
    found = []
    for file in DEVICES.iterdir():
        st = file.lstat()
        require(stat.S_ISREG(st.st_mode) and st.st_nlink == 1 and st.st_uid == DEVICE_UID
                and not st.st_mode & 0o022, "设备库目录存在非预期文件")
        if file.name.endswith(("-wal", "-shm", "-journal")):
            continue
        with file.open("rb") as stream:
            if stream.read(16) == SQL:
                found.append(file)
    require(len(found) == 1, "信令实例应当具有唯一的设备数据库")
    return found[0]


def private_data(path, limit):
    with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as stream:
        st = os.fstat(stream.fileno())
        require(stat.S_ISREG(st.st_mode) and st.st_nlink == 1 and st.st_uid == 0
                and stat.S_IMODE(st.st_mode) == 0o600 and 0 < st.st_size <= limit,
                "备份文件归属、权限或大小异常")
        raw = stream.read(limit + 1)
        require(len(raw) == st.st_size, "备份文件在读取期间发生变化")
        return raw


def write_private(path, data):
    # 创建时拒绝覆盖已有文件。写满并同步后再发布文件名。
    temp = path.with_name(".new-" + secrets.token_hex(12))
    with os.fdopen(os.open(temp, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600), "wb") as stream:
        try:
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
            os.link(temp, path)
        finally:
            temp.unlink(missing_ok=True)
    directory = os.open(path.parent, os.O_DIRECTORY | os.O_NOFOLLOW | os.O_RDONLY)
    try:
        os.fsync(directory)
    finally:
        os.close(directory)


def prepare(create):
    if create:
        BACKUPS.mkdir(mode=0o700, exist_ok=True)
    st = BACKUPS.lstat()
    require(stat.S_ISDIR(st.st_mode) and st.st_uid == 0 and stat.S_IMODE(st.st_mode) == 0o700,
            "备份目录权限异常")
    if create and not KEY.exists():
        require(not KEY.is_symlink() and not any(BACKUPS.iterdir()),
                "已有备份但缺少密钥，请先找回原密钥")
        write_private(KEY, AESGCM.generate_key(bit_length=256))
    key = private_data(KEY, 32)
    require(len(key) == 32, "设备库备份密钥长度异常")
    return key


def safety(connection, end):
    connection.execute("PRAGMA trusted_schema=OFF")
    connection.execute("PRAGMA query_only=ON")
    connection.execute("PRAGMA temp_store=MEMORY")
    connection.set_progress_handler(lambda: int(time.monotonic() >= end), 1000)
    tables = {name for name, in connection.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    require(TABLES.issubset(tables), "设备库表结构不匹配")


def capture():
    # 由 SQLite 处理 WAL 和并发提交。限制重试时间，生产库只读打开并尽快释放。
    end = time.monotonic() + 24
    file = database().absolute()
    with closing(sqlite3.connect(":memory:")) as copy:
        def progress(status, remaining, pages):
            require(time.monotonic() < end and pages * size <= LIMIT, "在线快照超出时间或体积限制")
        with closing(sqlite3.connect(file.as_uri() + "?mode=ro", uri=True, timeout=2)) as source:
            safety(source, end)
            size = source.execute("PRAGMA page_size").fetchone()[0]
            pages = source.execute("PRAGMA page_count").fetchone()[0]
            require(0 < size * pages <= LIMIT, "设备库体积超出本工具范围")
            source.backup(copy, pages=256, progress=progress, sleep=0.1)
        result = copy.serialize()
        require(result.startswith(SQL) and len(result) <= LIMIT and result[18:20] in (b"\x01\x01", b"\x02\x02"),
                "设备库序列化失败")
        # 在线备份已包含提交的 WAL 页。按 SQLite 反序列化要求只调整内存副本的日志模式。
        return result[:18] + b"\x01\x01" + result[20:]


def seal(data, key):
    nonce = secrets.token_bytes(12)
    return MAGIC + nonce + AESGCM(key).encrypt(nonce, data, MAGIC)


def validate(blob, key):
    n = len(MAGIC)
    require(blob.startswith(MAGIC) and n + 28 < len(blob) <= LIMIT + n + 28, "备份格式或体积异常")
    try:
        data = AESGCM(key).decrypt(blob[n:n + 12], blob[n + 12:], MAGIC)
    except InvalidTag:
        raise RuntimeError("备份认证失败，密钥不符或文件已损坏") from None
    require(data.startswith(SQL) and data[18:20] == b"\x01\x01", "数据库格式不支持内存恢复")
    with closing(sqlite3.connect(":memory:")) as restored:
        restored.deserialize(data)
        safety(restored, time.monotonic() + 24)
        require(restored.execute("PRAGMA integrity_check(1)").fetchone() == ("ok",), "设备库完整性校验失败")
        require(restored.execute("PRAGMA foreign_key_check").fetchone() is None, "设备库外键校验失败")
    return data


def create(save):
    original = capture()
    key = prepare(True) if save else AESGCM.generate_key(bit_length=256)
    encrypted = seal(original, key)
    require(hmac.compare_digest(original, validate(encrypted, key)), "恢复内容不一致")
    if not save:
        print("在线只读快照、加密、内存恢复、表结构、完整性和外键校验通过，未留存快照")
        return
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    dst = BACKUPS / f"devices-{stamp}-{secrets.token_hex(6)}.qlmbak"
    write_private(dst, encrypted)
    verified = private_data(dst, LIMIT + 128)
    require(hmac.compare_digest(original, validate(verified, key)), "备份写入后回读失败")
    print(dst.name, hashlib.sha256(verified).hexdigest())


def restore(name, export):
    require(name and NAME.fullmatch(name), "请指定本项目生成的备份文件名")
    key = prepare(False)
    data = validate(private_data(BACKUPS / name, LIMIT + 128), key)
    if export:
        # 只允许输出到一个全新的私有目录。禁止自动替换在线数据库、重放会话或重启容器。
        directory = BACKUPS / ("recovery-" + secrets.token_hex(8))
        directory.mkdir(mode=0o700)
        target = directory / "devices.sqlite"
        write_private(target, data)
        require(hmac.compare_digest(data, private_data(target, LIMIT)), "恢复文件回读失败")
        print("已导出到隔离目录", target, "请在维护窗口核对授权、会话及实例版本")
    else:
        print("加密备份已在独立内存库恢复，表结构、完整性和外键检查通过")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["rehearse", "save", "verify", "export-staging"])
    parser.add_argument("--file")
    args = parser.parse_args()
    os.umask(0o077)
    manage.check_root()
    check = Path(__file__).absolute().lstat()
    require(Path(__file__).resolve() == manage.BASE / "snapshot.py" and stat.S_ISREG(check.st_mode)
            and check.st_uid == 0 and check.st_nlink == 1 and not check.st_mode & 0o077,
            "必须从受保护的项目目录运行")
    with open(".owner", "r") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        manage.check_storage()
        if args.command in ("rehearse", "save"):
            require(not args.file, "新备份不接受外部文件名")
            create(args.command == "save")
        else:
            restore(args.file, args.command == "export-staging")


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, OSError, sqlite3.Error, ValueError, AttributeError) as exc:
        print("千里目设备库备份操作失败", str(exc) if type(exc) is RuntimeError else type(exc).__name__, file=sys.stderr)
        sys.exit(1)
