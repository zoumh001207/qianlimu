"""千里目账号库的小型加密备份。演练只能把数据导入新建的无网络临时容器。"""
import argparse
from contextlib import contextmanager
from datetime import datetime, timezone
import gzip
import io
import os
from pathlib import Path
import re
import secrets
import selectors
import stat
import subprocess
import sys
import time

from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.exceptions import InvalidTag

import upgrade


MAGIC = b"QianLiMu-MySQL-v1\n"
LIMIT = 64 * 1024 * 1024
DURABLE = {"flyway_schema_history", "qlm_user", "qlm_user_agreement", "qlm_identity", "qlm_device", "qlm_event"}
EPHEMERAL = {"qlm_email_code", "qlm_limit", "qlm_pairing", "qlm_session", "qlm_wechat_flow"}
OPTIONAL = {"qlm_environment"}
# 旧版没有电脑目录，V5 的两张表必须同时存在。连接状态只导出表结构。
COMPUTERS = {"qlm_computer", "qlm_computer_status"}
TRANSIENT = EPHEMERAL | {"qlm_computer_status"}
COMPOSE = upgrade.COMPOSE + ["exec", "-T", "db", "sh", "-ec"]


def seal(payload, key):
    if not payload or len(payload) > LIMIT:
        raise ValueError("备份内容为空或超过 64 MiB，请改用大库备份方案")
    nonce = secrets.token_bytes(12)
    clear = gzip.compress(payload, compresslevel=6, mtime=0)
    return MAGIC + nonce + AESGCM(key).encrypt(nonce, clear, MAGIC)


def unseal(blob, key):
    if not blob.startswith(MAGIC) or len(blob) > LIMIT + 1024 * 1024 or len(blob) < len(MAGIC) + 29:
        raise ValueError("备份文件格式不符")
    n = len(MAGIC)
    try:
        clear = AESGCM(key).decrypt(blob[n:n + 12], blob[n + 12:], MAGIC)
    except InvalidTag:
        raise ValueError("备份校验失败，密钥不匹配或文件已损坏") from None
    with gzip.GzipFile(fileobj=io.BytesIO(clear)) as stream:
        data = stream.read(LIMIT + 1)
    if not data or len(data) > LIMIT:
        raise ValueError("解压后的数据大小超出允许范围")
    return data


def safe_file(path, limit):
    # 先打开普通文件再按同一文件描述符检查属性和读取，拒绝链接、特殊文件和共享权限。
    try:
        descriptor = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    except OSError as error:
        raise ValueError("请选择本项目的常规备份或密钥文件") from error
    try:
        info = os.fstat(descriptor)
        if (not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or info.st_uid != os.geteuid()
                or stat.S_IMODE(info.st_mode) & 0o077 or info.st_size > limit):
            raise ValueError("文件类型、权限、属主或大小不符合要求")
        with os.fdopen(descriptor, "rb", closefd=False) as stream:
            data = stream.read(limit + 1)
        if len(data) != info.st_size:
            raise ValueError("备份文件在读取期间发生变化")
        return data
    finally:
        os.close(descriptor)


def private_write(path, data):
    descriptor = os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    info = os.fstat(descriptor)
    try:
        with os.fdopen(descriptor, "wb") as output:
            output.write(data)
            output.flush()
            os.fsync(output.fileno())
        upgrade.sync_dir(path.parent)
    except OSError:
        # 写入失败时仅清除本次新建的不完整文件。
        if path.exists() and os.path.samestat(path.lstat(), info):
            path.unlink()
        raise


def read_key(create):
    key = Path(".backup-key")
    if create and not key.exists():
        if any(Path("backups").glob("*.qlmbak")):
            raise ValueError("已有备份但密钥遗失，请先恢复原密钥")
        private_write(key, secrets.token_bytes(32))
    raw = safe_file(key, 32)
    if len(raw) != 32:
        raise ValueError("备份密钥长度无效")
    return raw


def command(args, *, timeout=20, **kwargs):
    # 错误输出可能包含数据库内容，公开消息只显示步骤和退出码。
    if "env" not in kwargs:
        kwargs["env"] = upgrade.docker_environment()
    result = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout, **kwargs)
    if result.returncode:
        raise RuntimeError(f"备份子步骤失败，退出码 {result.returncode}")
    return result.stdout


def db_script(command_text, *args):
    return COMPOSE + [
        'test "$MYSQL_DATABASE" = "qianlimu"; test "$MYSQL_USER" = "qianlimu"; '
        'export MYSQL_PWD="$MYSQL_PASSWORD"; ' + command_text,
        "qlm-backup", *args]


def known_tables(tables):
    return ((DURABLE | EPHEMERAL) <= tables
            and not tables - DURABLE - EPHEMERAL - OPTIONAL - COMPUTERS
            and (not tables & COMPUTERS or COMPUTERS <= tables))


def tables_in_project():
    listed = command(db_script('mysql --protocol=socket -u"$MYSQL_USER" -N "$MYSQL_DATABASE" -e "SHOW TABLES"'))
    tables = set(listed.decode("ascii").splitlines())
    if not known_tables(tables):
        raise ValueError("账号库表结构不在已审查范围，请先更新备份清单")
    return tables


def dump(args, timeout=90):
    # 超时限制同时覆盖等待首字节、持续读取和结束进程，不能在管道读操作中无限等待。
    deadline = time.monotonic() + timeout
    proc = subprocess.Popen(args, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL, env=upgrade.docker_environment())
    try:
        data = bytearray()
        with selectors.DefaultSelector() as reader:
            reader.register(proc.stdout, selectors.EVENT_READ)
            while True:
                remaining = deadline - time.monotonic()
                if remaining <= 0 or not reader.select(remaining):
                    raise RuntimeError("数据库导出超时")
                chunk = os.read(proc.stdout.fileno(), min(65536, LIMIT + 1 - len(data)))
                if not chunk:
                    break
                data.extend(chunk)
                if len(data) > LIMIT:
                    raise ValueError("备份数据量超出范围")
        if not data or proc.wait(timeout=max(0.01, deadline - time.monotonic())):
            raise RuntimeError("数据库导出失败")
        return bytes(data)
    finally:
        if proc.poll() is None:
            proc.kill()
            proc.wait()
        proc.stdout.close()


def create(directory, key):
    tables = tables_in_project()
    common = ('mysqldump --protocol=socket -u"$MYSQL_USER" --no-tablespaces --set-gtid-purged=OFF '
              '--skip-add-locks --skip-lock-tables --skip-comments --hex-blob --default-character-set=utf8mb4 ')
    schema = dump(db_script(common + '--no-data "$MYSQL_DATABASE" "$@"', *sorted(tables)))
    # 只保存长期业务数据。恢复之后每个终端都必须重新认证，旧验证码和票据也无效。
    data = dump(db_script(common + '--single-transaction --no-create-info "$MYSQL_DATABASE" "$@"',
                          *sorted(tables - TRANSIENT)))
    sql = schema + b"\n" + data
    blob = seal(sql, key)
    name = datetime.now(timezone.utc).strftime("qianlimu-%Y%m%dT%H%M%SZ-") + secrets.token_hex(4) + ".qlmbak"
    path = directory / name
    private_write(path, blob)
    if unseal(safe_file(path, LIMIT + 1024 * 1024), key) != sql:
        raise RuntimeError("备份回读不一致")
    print("已加密备份并回读校验", name)


def temporary_exists(ident):
    matches = command(["docker", "ps", "-a", "--no-trunc", "--filter", "id=" + ident,
                       "--filter", "label=cn.qianlimu.task=restore-check", "--format", "{{.ID}}"])
    return matches.decode("ascii").strip() == ident


@contextmanager
def isolated_mysql():
    name = "qianlimu-restore-check-" + secrets.token_hex(8)
    env = dict(upgrade.docker_environment(), MYSQL_ROOT_PASSWORD=secrets.token_hex(32),
               MYSQL_PASSWORD=secrets.token_hex(32))
    # 无外部网络、无端口映射、无宿主机目录挂载。只按本次创建成功返回的容器 ID 清理。
    ident = command(["docker", "run", "--detach", "--rm", "--pull=never", "--network=none",
                     "--name", name, "--label", "cn.qianlimu.task=restore-check", "--memory=1152m",
                     "--cpus=0.75", "--pids-limit=160", "--tmpfs", "/var/lib/mysql:rw,nosuid,size=512m",
                     "-e", "MYSQL_ROOT_PASSWORD", "-e", "MYSQL_DATABASE=qianlimu",
                     "-e", "MYSQL_USER=qianlimu", "-e", "MYSQL_PASSWORD",
                     # 和正式库保持一致，避免还原的外键列与后续新表使用不同排序规则。
                     "mysql:8.4", "--character-set-server=utf8mb4", "--collation-server=utf8mb4_bin",
                     "--innodb-buffer-pool-size=64M", "--max-connections=12",
                     "--innodb-redo-log-capacity=32M", "--performance-schema=OFF", "--skip-log-bin"],
                    timeout=45, env=env).decode("ascii").strip()
    if not re.fullmatch("[a-f0-9]{64}", ident):
        raise RuntimeError("临时数据库未返回有效容器编号")
    try:
        args = ["docker", "exec", "-i", ident, "sh", "-ec",
                'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysql -N --binary-mode --local-infile=0 --default-character-set=utf8mb4 --protocol=tcp -h127.0.0.1 -uroot qianlimu']
        # 初始化程序的临时进程仅开放本地套接字。等待正式进程就绪再恢复。
        for _ in range(60):
            try:
                if command(args, input=b"SELECT 1;\n", timeout=6).strip() == b"1":
                    break
            except RuntimeError:
                if not temporary_exists(ident):
                    raise RuntimeError("临时数据库已退出，请核查演练容器内存限制") from None
            time.sleep(1)
        else:
            raise RuntimeError("临时数据库启动超时")
        yield ident, args
    finally:
        if temporary_exists(ident):
            command(["docker", "rm", "-f", ident], timeout=25)


def check_restored(args):
    restored = set(command(args, input=b"SHOW TABLES;\n").decode("ascii").splitlines())
    if not known_tables(restored):
        raise RuntimeError("恢复后的表结构不在已审查范围")
    queries = ["SELECT COUNT(*) FROM " + table for table in sorted(TRANSIENT & restored)]
    queries.extend([
        "SELECT COUNT(*) FROM flyway_schema_history WHERE success=0",
        "SELECT IF(COUNT(*)=0,1,0) FROM flyway_schema_history",
        # 导出和导入可能临时关闭外键检查。显式检查账号归属和缺失的身份、协议记录。
        "SELECT COUNT(*) FROM qlm_user u LEFT JOIN qlm_identity i ON u.id=i.user_id WHERE i.user_id IS NULL",
        "SELECT COUNT(*) FROM qlm_user u LEFT JOIN qlm_user_agreement a ON u.id=a.user_id WHERE a.user_id IS NULL",
    ])
    for table in ("qlm_user_agreement", "qlm_identity", "qlm_device", "qlm_event"):
        queries.append("SELECT COUNT(*) FROM " + table + " r LEFT JOIN qlm_user u ON u.id=r.user_id WHERE u.id IS NULL")
    if "qlm_computer" in restored:
        queries.append("SELECT COUNT(*) FROM qlm_computer c LEFT JOIN qlm_device d ON d.id=c.device_id "
                       "WHERE d.id IS NULL")
    text = ";\n".join(queries) + ";\n"
    if command(args, input=text.encode("ascii")).split() != [b"0"] * len(queries):
        raise RuntimeError("恢复后存在临时记录、迁移状态或账号归属异常")
    return len(restored)


def restore_test(sql):
    with isolated_mysql() as (_, args):
        command(args, input=sql, timeout=90)
        count = check_restored(args)
        print(f"隔离恢复演练通过，共 {count} 张表，账号归属正常，没有恢复会话或临时凭据")


def main():
    parser = argparse.ArgumentParser(description="千里目账号库备份与隔离演练")
    parser.add_argument("action", choices=["create", "verify", "restore-test", "export"])
    parser.add_argument("name", nargs="?", help="仅填写 backups 内的备份文件名")
    args = parser.parse_args()
    os.umask(0o077)
    if not Path("compose.yaml").is_file() or not Path(".env").is_file():
        raise ValueError("请在千里目账号服务部署目录中操作")
    directory = Path("backups")
    directory.mkdir(mode=0o700, exist_ok=True)
    info = directory.stat()
    if directory.is_symlink() or info.st_mode & 0o077 or info.st_uid != os.geteuid():
        raise ValueError("备份目录必须私有并由当前用户持有")
    if args.action == "create":
        if args.name:
            raise ValueError("创建备份不接受自定义文件名")
        upgrade.local_project()
        upgrade.settings_check()
        if upgrade.container("db")[1] != "healthy":
            raise RuntimeError("专用数据库容器未就绪")
        return create(directory, read_key(True))
    if not re.fullmatch(r"qianlimu-\d{8}T\d{6}Z-[0-9a-f]{8}\.qlmbak", args.name or ""):
        raise ValueError("备份文件名无效")
    sql = unseal(safe_file(directory / args.name, LIMIT + 1024 * 1024), read_key(False))
    if args.action == "restore-test":
        restore_test(sql)
    elif args.action == "export":
        if sys.stdout.isatty():
            raise ValueError("请将解密数据通过管道送入独立的新库，禁止向终端输出")
        sys.stdout.buffer.write(sql)
    else:
        print("备份完整性验证成功")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, RuntimeError, OSError, subprocess.TimeoutExpired) as error:
        sys.exit("千里目备份未完成，" + str(error))
