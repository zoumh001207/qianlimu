"""在千里目 Linux Compose 目录内校验并替换账号应用，不改动数据库容器和其他项目。"""
import argparse
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import time
from zipfile import BadZipFile, ZipFile


ROOT = Path(__file__).resolve().parent
STAGE = ROOT / "stage"
ACTIVE = ROOT / "qianlimu-account.jar"
# 正式包使用固定目录、独立项目及回环端口，禁止从调用者环境中切换部署目标。
LIVE = ROOT.name == "account-live"
PROJECT = "qianlimu-live" if LIVE else "qianlimu"
PUBLISHED = "18582" if LIVE else "18581"
COMPOSE = ["docker", "compose", "-p", PROJECT, "--project-directory", str(ROOT),
           "--env-file", str(ROOT / ".env"), "-f", str(ROOT / "compose.yaml")]
HASH = re.compile(r"[0-9a-f]{64}")
APP = "BOOT-INF/classes/cn/qianlimu/account/QianlimuAccount.class"
SCHEMA = "BOOT-INF/classes/db/migration/"
# 只自动升级已复核过、旧应用仍然能读写的新增字段。其他迁移需先制定自己的数据恢复方案。
ADDITIVE = {
    "V3__session_verification.sql": "700b532be4f219f30a270cd6cd81f268f61bd7b1da7f7eb5632292ad3d6a5e08",
    "V4__device_receipt.sql": "79e639f373d4f9d01ab5eb8c8def026b73dd23efd833634f532fb780bac72a9b",
    "V5__personal_computers.sql": "ac6bcd9cbaa33fe3c99f4cd004c6d5365d8897e6e0436d497b62d359b15f84f1",
    "V6__user_status.sql": "738ea14dd0d6b8f41952c8beff4e6ac97666247cecc94fbed49332742177d2bf",
    "V7__client_profile.sql": "92056a3e3a232f294dcd72d36f4ac782e7df0396b95c0167a2df0e065743e41f",
}


class Refused(RuntimeError):
    pass


def require(test, message):
    if not test:
        raise Refused(message)


def owned(path, *, directory=False, private=False):
    info = path.lstat()
    kind = stat.S_ISDIR(info.st_mode) if directory else stat.S_ISREG(info.st_mode)
    require(kind and info.st_uid == os.geteuid() and not (info.st_mode & (0o077 if private else 0o022)),
            "项目文件的类型、归属或权限不符合要求")
    return info


def digest(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def inspect_jar(path, expected):
    info = owned(path)
    require(0 < info.st_size <= 128 * 1024 * 1024, "服务包大小超出限制")
    require(HASH.fullmatch(expected) and digest(path) == expected, "服务包与预期 SHA-256 不符")
    with ZipFile(path) as bundle:
        names = bundle.namelist()
        require(len(names) == len(set(names)) and APP in names, "服务包结构不符")
        require(sum(entry.file_size for entry in bundle.infolist()) <= 256 * 1024 * 1024,
                "解压内容超过限额")
        require(bundle.testzip() is None, "服务包损坏")
        changes = {name[len(SCHEMA):]: hashlib.sha256(bundle.read(name)).hexdigest()
                   for name in names if name.startswith(SCHEMA) and name.endswith(".sql")}
        require(changes and all(re.fullmatch(r"V\d+__[A-Za-z0-9_]+\.sql", name) for name in changes),
                "服务包迁移清单不完整")
        return changes


INDEX_MOUNT = "/run/qlm-rtc"
INDEX_SOURCE = "rtc-presence"


def check_index_directory(*, create=False):
    # 只会建立本服务下单独的摘要目录。已存在的目录权限不符时拒绝接管。
    require(LIVE and os.geteuid() == 0 and ROOT.name == "account-live", "仅正式服务允许读取信令摘要")
    path = ROOT / INDEX_SOURCE
    if create and not path.exists() and not path.is_symlink():
        path.mkdir(mode=0o700)
        os.chown(path, 0, 10001, follow_symlinks=False)
        path.chmod(0o750)
    info = owned(path, directory=True)
    require(path.resolve(strict=True) == path and info.st_gid == 10001 and stat.S_IMODE(info.st_mode) == 0o750,
            "信令摘要目录必须由 root:10001 持有且权限为 0750")


def verify_app_mounts(mounts, index):
    # 兼容没有摘要的旧配置，但不得将其他挂载或自定义文件路径带入服务。
    expected = {"/app/qianlimu.jar": str(ACTIVE)}
    if index is not None:
        require(LIVE and index == INDEX_MOUNT + "/online", "信令摘要只能使用正式环境的固定路径")
        expected[INDEX_MOUNT] = str(ROOT / INDEX_SOURCE)
    require(len(mounts) == len(expected) and
            all(m.get("type") == "bind" and m.get("read_only") is True for m in mounts) and
            {m.get("target"): m.get("source") for m in mounts} == expected,
            "账号服务挂载范围不符合要求")


def compatible(old, new):
    require(all(new.get(name) == value for name, value in old.items()), "已执行的数据库迁移被删除或更改")
    additions = set(new) - set(old)
    require(all(ADDITIVE.get(name) == new[name] for name in additions), "新增迁移尚未验证可回退性")
    return sorted(additions)


def docker_environment():
    # 只操作本机 Docker。忽略调用者的项目、连接目标与部署凭据覆盖。
    env = {k: v for k, v in os.environ.items() if not k.startswith(("QLM_", "COMPOSE_", "DOCKER_", "MYSQL_"))}
    env["DOCKER_HOST"] = "unix:///var/run/docker.sock"
    return env


def run(args, timeout=18):
    # 命令输出可能含配置，不能直接转发。
    process = subprocess.run(args, cwd=ROOT, env=docker_environment(), stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                             stderr=subprocess.PIPE, timeout=timeout, check=False)
    require(process.returncode == 0, "项目子命令执行失败，请检查千里目服务状态")
    return process.stdout.decode("utf-8").strip()


def local_project():
    require(Path.cwd() == ROOT and sys.platform.startswith("linux"), "请在千里目 Linux 部署目录使用")
    owned(ROOT, directory=True, private=True)
    owned(STAGE, directory=True, private=True)
    owned(ROOT / ".env", private=True)
    for path in (ROOT / "compose.yaml", ROOT / "backup.py", ACTIVE):
        owned(path)
    require((ROOT / "compose.yaml").read_text(encoding="utf-8").splitlines()[:1] == ["name: " + PROJECT],
            "部署目录与 Compose 类型不一致，禁止混用正式和预览环境")
    require(not any(ROOT.glob("compose.override.*")), "发现额外的 Compose 覆盖文件")
    require(set(run(COMPOSE + ["config", "--services"]).splitlines()) == {"account", "db"},
            "Compose 中出现其他服务")


def container(name):
    require(name in ("account", "db"), "不属于本项目的容器")
    ident = run(COMPOSE + ["ps", "-aq", name])
    require(HASH.fullmatch(ident), "目标容器不存在或不唯一")
    template = ('{{index .Config.Labels "com.docker.compose.project"}}' + "\n"
                + '{{index .Config.Labels "com.docker.compose.service"}}' + "\n"
                + '{{index .Config.Labels "com.docker.compose.project.working_dir"}}' + "\n"
                + '{{.State.Health.Status}}' + "\n" + '{{json .NetworkSettings.Ports}}')
    data = run(["docker", "inspect", "--format", template, ident]).splitlines()
    require(len(data) == 5 and data[:3] == [PROJECT, name, str(ROOT)], "容器归属或工作目录不符")
    ports = {key: value for key, value in (json.loads(data[4]) or {}).items() if value}
    allowed = {"18581/tcp": [{"HostIp": "127.0.0.1", "HostPort": PUBLISHED}]} if name == "account" else {}
    require(ports == allowed, "现有端口映射不符合本机隔离要求")
    return ident, data[3]


def settings_check(*, candidate=None):
    # Compose 可能展开密钥，只使用筛选后的结果，绝不把展开的配置写到终端或任何文件。
    command = COMPOSE.copy()
    if candidate is not None:
        require(LIVE and candidate.parent == ROOT and candidate.name.startswith(".candidate-"),
                "仅允许在当前正式目录预检新配置")
        owned(candidate, private=True)
        command[command.index("--env-file") + 1] = str(candidate)
    cfg = json.loads(run(command + ["config", "--format", "json"]))
    require(cfg.get("name") == PROJECT and set(cfg["services"]) == {"account", "db"}, "项目标识或服务不匹配")
    app = cfg["services"]["account"]
    require(not cfg["services"]["db"].get("ports"), "数据库不能映射到宿主机")
    ports = app.get("ports", [])
    require(len(ports) == 1 and ports[0].get("host_ip") == "127.0.0.1"
            and str(ports[0].get("published")) == PUBLISHED and str(ports[0].get("target")) == "18581"
            and ports[0].get("protocol", "tcp") == "tcp", "应用必须只映射到本项目指定的回环端口")
    index = app.get("environment", {}).get("QLM_RTC_INDEX")
    verify_app_mounts(app.get("volumes", []), index)
    if index is not None:
        path = ROOT / INDEX_SOURCE
        if path.exists() or path.is_symlink():
            check_index_directory()
    require(app.get("read_only") and app.get("user") == "10001:10001" and not app.get("privileged")
            and app.get("image") == "eclipse-temurin:21-jre-jammy", "应用运行用户、镜像或权限不符")
    if LIVE:
        verify_live_scope(cfg)
    return cfg


def verify_live_scope(cfg):
    # 不允许在正式目录复用演示数据、宿主机路径或其他项目网络。
    db, app = cfg["services"]["db"], cfg["services"]["account"]
    mounts = db.get("volumes", [])
    volume = cfg.get("volumes", {}).get("account-data", {})
    require(len(mounts) == 1 and mounts[0].get("type") == "volume" and
            mounts[0].get("source") == "account-data" and mounts[0].get("target") == "/var/lib/mysql"
            and volume.get("name") == PROJECT + "_account-data" and not volume.get("external")
            and not volume.get("driver_opts") and db.get("image") == "mysql:8.4", "正式数据库卷或镜像不符合要求")
    networks = cfg.get("networks", {})
    require(set(networks) == {"data", "front"} and networks["data"].get("internal") and
            all(v.get("name") == PROJECT + "_" + k and not v.get("external") for k, v in networks.items()) and
            set(db.get("networks", {})) == {"data"} and set(app.get("networks", {})) == {"data", "front"},
            "正式网络与演示网络必须隔离")
    require(all(not item.get("privileged") and not item.get("network_mode") and not item.get("volumes_from")
                and not item.get("cap_add") for item in (app, db)), "正式容器权限不符合要求")
    values = app.get("environment", {})
    require(values.get("QLM_ORIGIN", "").startswith("https://") and
            values.get("QLM_DELIVERY") in {"disabled", "smtp"}, "正式服务禁止使用测试信箱或回环来源")


@contextmanager
def exclusive():
    import fcntl
    fd = os.open(ROOT / "upgrade.lock", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    try:
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise Refused("已有千里目更新正在进行") from None
        yield
    finally:
        os.close(fd)


def sync_dir(directory):
    fd = os.open(directory, os.O_RDONLY | os.O_DIRECTORY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def copy_checked(source, dest, expected, *, overwrite):
    # 临时文件和目标在同一目录，确保应用切换为同一文件系统内的原子替换。
    fd, name = tempfile.mkstemp(prefix=".qlm-jar-", dir=dest.parent)
    temporary = Path(name)
    try:
        with os.fdopen(fd, "wb") as output, source.open("rb") as stream:
            shutil.copyfileobj(stream, output, length=1048576)
            os.fchmod(output.fileno(), 0o644 if overwrite else 0o600)
            output.flush()
            os.fsync(output.fileno())
        require(digest(temporary) == expected, "复制服务包时校验失败")
        if overwrite:
            os.replace(temporary, dest)
        else:
            os.link(temporary, dest)
        sync_dir(dest.parent)
    finally:
        temporary.unlink(missing_ok=True)


def check_running(expected):
    app_id, app_status = container("account")
    db_id, db_status = container("db")
    require((app_status, db_status) == ("healthy", "healthy"), "千里目应用或数据库未就绪")
    actual = run(COMPOSE + ["exec", "-T", "account", "sha256sum", "/app/qianlimu.jar"]).split()
    require(actual and actual[0] == expected, "容器中的服务包与本地包不一致")
    return app_id, db_id


def recreate(expected, database):
    run(COMPOSE + ["up", "--pull", "never", "--no-build", "-d", "--force-recreate",
                   "--no-deps", "account"], timeout=90)
    deadline = time.monotonic() + 95
    while time.monotonic() < deadline:
        _, status = container("account")
        if status == "healthy":
            _, current_db = check_running(expected)
            require(current_db == database, "数据库容器编号发生变化")
            return
        if status == "unhealthy":
            break
        time.sleep(2)
    raise Refused("新应用未通过健康检查")


def upgrade(source, before, after, db_id):
    result = run([sys.executable, "-B", "backup.py", "create"], timeout=240)
    match = re.search(r"qianlimu-\d{8}T\d{6}Z-[0-9a-f]{8}\.qlmbak$", result)
    require(match, "未取得经过校验的升级前备份")
    print("已生成加密备份", match.group(), flush=True)
    previous = STAGE / ("rollback-" + before + ".jar")
    if not previous.exists():
        copy_checked(ACTIVE, previous, before, overwrite=False)
    inspect_jar(previous, before)
    require(digest(ACTIVE) == before, "当前服务包已被其他更新替换")
    copy_checked(source, ACTIVE, after, overwrite=True)
    try:
        recreate(after, db_id)
    except (Refused, OSError, ValueError, subprocess.TimeoutExpired, KeyboardInterrupt, KeyError):
        # 仅恢复有确切校验值的应用包，不对数据库执行清空、导入或逆向迁移。
        require(digest(ACTIVE) == after, "发现并发变更，保留备份并停止自动回退")
        copy_checked(previous, ACTIVE, before, overwrite=True)
        try:
            recreate(before, db_id)
        except (Refused, OSError, ValueError, subprocess.TimeoutExpired, KeyError):
            raise Refused("已还原旧应用文件，服务尚未恢复，请核对健康检查和迁移状态") from None
        raise Refused("新版健康检查失败，已恢复原应用并重新确认健康状态") from None
    print("账号应用更新成功，数据库容器未替换，当前校验值", after)


def main():
    parser = argparse.ArgumentParser(description="千里目账号服务升级工具")
    sub = parser.add_subparsers(dest="action", required=True)
    sub.add_parser("status")
    for action in ("check", "apply"):
        step = sub.add_parser(action)
        step.add_argument("file", help="stage 内的独立 JAR 文件名")
        step.add_argument("--sha256", required=True, help="可信构建端计算的 SHA-256")
        step.add_argument("--current", help="限定升级前的校验值")
    args = parser.parse_args()
    os.umask(0o077)
    local_project()
    with exclusive():
        if settings_check()["services"]["account"]["environment"].get("QLM_RTC_INDEX"):
            check_index_directory()
        before = digest(ACTIVE)
        _, database = check_running(before)
        print("仅回环端口，账号与数据库均健康，当前应用", before, flush=True)
        if args.action == "status":
            return
        require(re.fullmatch("[a-zA-Z0-9][a-zA-Z0-9_-]{0,96}[.]jar", args.file),
                "仅接受 stage 中的简单 JAR 文件名")
        require(not args.current or before == args.current.lower(), "当前服务包与预期版本不符")
        after = args.sha256.lower()
        source = STAGE / args.file
        changes = compatible(inspect_jar(ACTIVE, before), inspect_jar(source, after))
        print("新包已验证，新增迁移", ", ".join(changes) or "无", flush=True)
        if before == after:
            print("已是同一服务包，跳过重启")
        elif args.action == "apply":
            upgrade(source, before, after, database)


if __name__ == "__main__":
    try:
        main()
    except Refused as error:
        sys.exit("千里目更新未完成，" + str(error))
    except (OSError, BadZipFile, ValueError, KeyError, subprocess.TimeoutExpired):
        sys.exit("千里目更新未完成，请核对项目目录、服务包和运行环境")
