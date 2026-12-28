"""只在两个先后启动的无网络临时容器中演练。仅读取指定的本项目 JAR 和当次创建的测试备份。"""
import argparse
from contextlib import redirect_stdout
import hashlib
import io
import os
from pathlib import Path
import secrets
import sys
import tempfile
from unittest.mock import patch
from zipfile import ZipFile


def require(condition, problem):
    if not condition:
        raise RuntimeError(problem)


def sample_schema(jar, sha256):
    import upgrade
    scripts = upgrade.inspect_jar(jar, sha256)
    previous = ("V1__account.sql", "V2__identity_environment.sql", "V3__session_verification.sql")
    receipt = "V4__device_receipt.sql"
    computers = "V5__personal_computers.sql"
    status = "V6__user_status.sql"
    profile = "V7__client_profile.sql"
    require(set(scripts) == {*previous, receipt, computers, status, profile}, "迁移清单已变化，请先更新演练用数据")
    upgrade.compatible({k: scripts[k] for k in previous}, scripts)
    with ZipFile(jar) as package:
        return (b"\n".join(package.read(upgrade.SCHEMA + path) for path in previous),
                package.read(upgrade.SCHEMA + receipt), package.read(upgrade.SCHEMA + computers),
                package.read(upgrade.SCHEMA + status), package.read(upgrade.SCHEMA + profile))


def sample_data():
    # 业务表结构直接来自发行包。演练只为迁移状态表构造本次核对所需的字段。
    return """
CREATE TABLE flyway_schema_history (installed_rank INT PRIMARY KEY, success BOOLEAN NOT NULL);
INSERT INTO flyway_schema_history VALUES (1, TRUE),(2, TRUE),(3, TRUE);
INSERT INTO qlm_environment VALUES (1, 'preview', REPEAT('c',64), NULL);
INSERT INTO qlm_user VALUES ('u1', 'ABCD2345EF', '测试昵称 🌟', 101), ('u2', 'ABCD2345GH', '重名''测试', 102);
INSERT INTO qlm_user_agreement VALUES ('u1','1',101),('u2','1',102);
INSERT INTO qlm_identity VALUES ('u1','email','sample@qianlimu.test',101),('u2','wechat',REPEAT('h',64),102);
INSERT INTO qlm_device VALUES ('d1','u1',REPEAT('a',64),'演练平板 🧩','android',102,104);
INSERT INTO qlm_event VALUES ('e1','u1','registered',101),('e2','u2','registered',102);
INSERT INTO qlm_session(id,user_id,token_hash,login_method,device_id,started_at,seen_at,expires_at)
    VALUES ('s1','u1',REPEAT('b',64),'device','d1',104,105,990);
INSERT INTO qlm_email_code VALUES (REPEAT('d',64),REPEAT('e',64),1,991);
INSERT INTO qlm_limit VALUES (REPEAT('f',64),2,992);
INSERT INTO qlm_wechat_flow VALUES (REPEAT('g',64),REPEAT('i',64),'s1',993,TRUE);
INSERT INTO qlm_pairing VALUES (REPEAT('j',64),REPEAT('k',64),REPEAT('l',64),'windows','演练电脑',994,'s1',105);
""".encode("utf-8")


def fingerprint(backup, mysql):
    result = {}
    for table in sorted(backup.DURABLE | backup.OPTIONAL | {"qlm_computer"}):
        rows = backup.command(mysql, input=f"SELECT * FROM {table} ORDER BY 1, 2;\n".encode("ascii"))
        require(rows, "长期记录缺失")
        result[table] = hashlib.sha256(rows).digest()
    return result


def exercise(backup, folder, schema):
    # 同一时间只运行一个隔离容器。备份密钥仅留在此进程内，结束即删除演练文件。
    key = secrets.token_bytes(32)
    with backup.isolated_mysql() as (first, mysql):
        previous, receipt, computers, status, profile = schema
        backup.command(mysql, input=previous + b"\n" + sample_data())
        # 在已有会话的库上升级，然后分别模拟旧客户端服务和新服务的会话写入。
        backup.command(mysql, input=receipt + b"""
INSERT INTO flyway_schema_history VALUES (4, TRUE);
INSERT INTO qlm_session(id,user_id,token_hash,login_method,device_id,started_at,seen_at,expires_at)
    VALUES ('s2','u1',REPEAT('r',64),'email',NULL,111,112,991);
INSERT INTO qlm_session(id,user_id,token_hash,login_method,device_id,started_at,seen_at,expires_at,receipt_pending)
    VALUES ('s3','u1',REPEAT('w',64),'device','d1',113,114,992,TRUE);
""")
        rows = backup.command(mysql, input=b"SELECT receipt_pending,expires_at FROM qlm_session ORDER BY id;\n")
        require(rows.split() == [b"0", b"990", b"0", b"991", b"1", b"992"], "存量或新增会话的确认状态有误")
        print("通过  旧会话截止时间保留，旧字段清单仍能写入，待确认会话可正确区分", flush=True)
        backup.command(mysql, input=computers + b"""
INSERT INTO flyway_schema_history VALUES (5, TRUE);
INSERT INTO qlm_device(id,user_id,install_hash,label,platform,paired_at,seen_at)
    VALUES ('d2','u1',REPEAT('9',64),'desktop','windows',108,112);
INSERT INTO qlm_computer VALUES ('c1','d2','desktop',REPEAT('c',64),111,112);
INSERT INTO qlm_session(id,user_id,token_hash,login_method,device_id,started_at,seen_at,expires_at)
    VALUES ('s4','u1',REPEAT('t',64),'device','d2',112,113,994);
INSERT INTO qlm_computer_status VALUES ('c1','s4','online','123456789',REPEAT('e',64));
""")
        # 验证历史用户默认启用，另将一条合成记录停用，恢复后必须保留两种状态。
        backup.command(mysql, input=status + b"""
INSERT INTO flyway_schema_history VALUES (6, TRUE);
UPDATE qlm_user SET status='disabled' WHERE id='u2';
""")
        states = b"SELECT status FROM qlm_user ORDER BY id;\n"
        require(backup.command(mysql, input=states).split() == [b"active", b"disabled"], "账号状态迁移异常")
        backup.command(mysql, input=profile + b"""
INSERT INTO flyway_schema_history VALUES (7, TRUE);
UPDATE qlm_user SET avatar='avatar-2' WHERE id='u1';
UPDATE qlm_identity SET password_hash='test-only' WHERE user_id='u1';
""")
        untouched = b"SELECT COUNT(*) FROM qlm_identity i JOIN qlm_user u ON u.id=i.user_id WHERE u.avatar IS NULL AND i.password_hash IS NULL;\n"
        require(backup.command(mysql, input=untouched).strip() == b"1", "存量账号不应自动获得密码或头像")
        source = fingerprint(backup, mysql)
        sample = backup.command(mysql, input=b"SELECT HEX(nickname) FROM qlm_user WHERE id='u1';\n")
        require(sample.decode("ascii").strip() == "测试昵称 🌟".encode().hex().upper(), "测试字符集不符")
        for table in sorted(backup.TRANSIENT):
            count = backup.command(mysql, input=f"SELECT COUNT(*) FROM {table};\n".encode("ascii")).strip()
            require(count == (b"4" if table == "qlm_session" else b"1"), "未写入待排除的临时测试记录")
        # 备份必须从刚才创建的临时容器导出，不能调用任何 Compose 服务。
        isolated = ["docker", "exec", "-i", first, "sh", "-ec"]
        with patch.object(backup, "COMPOSE", isolated), redirect_stdout(io.StringIO()):
            backup.create(folder, key)
    require(not backup.temporary_exists(first), "源容器未释放")
    print("通过  临时源库已释放，八张长期数据表和六张临时表均已写入合成数据", flush=True)
    sealed, = folder.glob("*.qlmbak")
    sql = backup.unseal(backup.safe_file(sealed, backup.LIMIT + 1024 * 1024), key)
    with backup.isolated_mysql() as (second, mysql):
        require(first != second, "恢复环境不独立")
        backup.command(mysql, input=sql, timeout=90)
        require(backup.check_restored(mysql) == 14, "恢复表数量异常")
        backup.command(mysql, input=b"SELECT receipt_pending FROM qlm_session LIMIT 0;\n")
        require(backup.command(mysql, input=states).split() == [b"active", b"disabled"], "恢复后账号状态异常")
        require(fingerprint(backup, mysql) == source, "长期记录校验值不一致")
    require(not backup.temporary_exists(second), "恢复容器未释放")
    print("通过  逐表摘要一致，含中文、引号和表情，临时表均为空，两个隔离容器均已释放")


def main():
    parser = argparse.ArgumentParser(description="从千里目发行包加载迁移脚本，演练加密备份与隔离恢复")
    parser.add_argument("--sha256", required=True, help="受信任构建机提供的当前 JAR 摘要")
    parser.add_argument("--candidate", help="可选，使用 stage 目录内尚未部署的候选 JAR 文件名")
    options = parser.parse_args()
    os.umask(0o077)
    root = Path.cwd()
    require((root / "backup.py").is_file() and (root / "upgrade.py").is_file(), "缺少项目部署工具")
    sys.path.insert(0, str(root))
    import backup
    import upgrade
    upgrade.owned(root, directory=True, private=True)
    jar = root / "qianlimu-account.jar"
    if options.candidate is not None:
        import re
        require(re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9_-]{0,96}[.]jar", options.candidate), "无效的候选文件名")
        upgrade.owned(root / "stage", directory=True, private=True)
        jar = root / "stage" / options.candidate
    schema = sample_schema(jar, options.sha256.lower())
    with tempfile.TemporaryDirectory(dir=root, prefix=".qlm-backup-dry-run-") as tmp:
        exercise(backup, Path(tmp), schema)


if __name__ == "__main__":
    main()
