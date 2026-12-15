"""仅供首次部署生成千里目私有配置，已有配置绝不覆盖。"""
import argparse
import os
from pathlib import Path
import secrets


def main():
    parser = argparse.ArgumentParser(description="初始化当前目录下的千里目环境文件")
    parser.add_argument("--test-mailbox", action="store_true", help="仅接受 @qianlimu.test 测试地址")
    args = parser.parse_args()
    file = Path.cwd() / ".env"
    mode = "outbox" if args.test_mailbox else "disabled"
    config = "\n".join([
        "QLM_ORIGIN=http://127.0.0.1:18581",
        "QLM_AUTHORITY=127.0.0.1:18581",
        "QLM_DELIVERY=" + mode,
        "QLM_SECRET=" + secrets.token_urlsafe(48),
        "QLM_DB_PASSWORD=" + secrets.token_hex(32),
        "QLM_DB_ROOT=" + secrets.token_hex(32),
        "",
    ])
    with os.fdopen(os.open(file, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "w", encoding="utf-8") as stream:
        stream.write(config)
    print("已创建千里目专用环境文件，请妥善备份。")


if __name__ == "__main__":
    main()
