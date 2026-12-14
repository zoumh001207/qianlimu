"""Windows 本机 QQ 邮箱账号中心。运行当前工作树的 Java 源码，无需打包。"""
import argparse
from contextlib import contextmanager
import ctypes
from ctypes import wintypes
import getpass
from http.client import HTTPConnection
import json
import os
from pathlib import Path
from queue import Empty, Queue
import re
import secrets
import shutil
import socket
import stat
import subprocess
import sys
import tempfile
import threading
import warnings

ROOT = Path(__file__).resolve().parents[3]
PROFILE = "sender.dpapi"
ORIGIN = "http://127.0.0.1:18581/"
ENTROPY = b"QianLiMu.QQAccount/v1"


class LocalError(Exception):
    """只向终端报告预先定义的错误提示。"""


class Blob(ctypes.Structure):
    _fields_ = [("size", wintypes.DWORD), ("data", ctypes.c_void_p)]


def protect(value, *, decrypt=False):
    # Windows DPAPI 默认为当前用户作用域。禁止系统弹窗，不设置计算机范围标记。
    crypt = ctypes.WinDLL("crypt32", use_last_error=True)
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    operation = crypt.CryptUnprotectData if decrypt else crypt.CryptProtectData
    reference = ctypes.POINTER(Blob)
    operation.argtypes = [reference, ctypes.c_void_p, reference, ctypes.c_void_p, ctypes.c_void_p,
                          wintypes.DWORD, reference]
    operation.restype = wintypes.BOOL
    kernel.LocalFree.argtypes = [ctypes.c_void_p]
    kernel.LocalFree.restype = ctypes.c_void_p
    source, label = ctypes.create_string_buffer(value), ctypes.create_string_buffer(ENTROPY)
    data, extra, result = Blob(len(value), ctypes.addressof(source)), Blob(len(ENTROPY), ctypes.addressof(label)), Blob()
    try:
        if not operation(ctypes.byref(data), None, ctypes.byref(extra), None, None, 1, ctypes.byref(result)):
            raise LocalError("Windows 无法保护或读取本机设置。请用原来的 Windows 用户和原始配置。")
        return ctypes.string_at(result.data, result.size)
    finally:
        ctypes.memset(ctypes.addressof(source), 0, len(value))
        if result.data:
            ctypes.memset(result.data, 0, result.size)
            kernel.LocalFree(result.data)


def safe_entry(path):
    try:
        attrs = path.lstat()
    except FileNotFoundError:
        return
    if (attrs.st_file_attributes & stat.FILE_ATTRIBUTE_REPARSE_POINT
            or (stat.S_ISREG(attrs.st_mode) and attrs.st_nlink != 1)):
        raise LocalError("账号目录或数据文件是链接，请核对本机设置。")


def private_directory(root):
    # 仅调整千里目自己的账号目录，避免继承开发机上其他本地用户的读写权限。
    if root.name != "QQAccount" or root.parent.name != "QianLiMu":
        raise LocalError("账号目录不匹配，未更改文件权限。")
    safe_entry(root.parent)
    safe_entry(root)
    for child in root.iterdir():
        safe_entry(child)
        if child.is_dir():
            raise LocalError("本机账号目录包含未知子目录，未更改文件权限。")
    system = ctypes.create_unicode_buffer(32768)
    if not 0 < ctypes.windll.kernel32.GetSystemDirectoryW(system, len(system)) < len(system):
        raise LocalError("无法获取 Windows 系统目录。")
    def windows_tool(name, *args):
        return subprocess.run([str(Path(system.value) / name), *args], cwd=root, stdin=subprocess.DEVNULL,
                              capture_output=True, creationflags=subprocess.CREATE_NO_WINDOW, timeout=10, check=True)
    sid = re.search(rb'"(S-1-(?:[0-9]+-){1,14}[0-9]+)"', windows_tool("whoami.exe", "/user", "/fo", "csv", "/nh").stdout)
    if not sid:
        raise LocalError("无法核对 Windows 用户。")
    windows_tool("icacls.exe", str(root), "/inheritance:r", "/grant:r",
                 "*" + sid.group(1).decode("ascii") + ":(OI)(CI)F", "*S-1-5-18:(OI)(CI)F")


def profile_root():
    if os.name != "nt":
        raise LocalError("本机授权设置需要 Windows。")
    # 使用系统给出的当前用户本地目录，不从启动参数或环境变量选择凭据位置。
    location = ctypes.create_unicode_buffer(32768)
    if ctypes.windll.shell32.SHGetFolderPathW(None, 0x1c, None, 0, location) != 0 or not location.value:
        raise LocalError("无法定位当前 Windows 用户的本地目录。")
    root = Path(location.value)
    for name in ("QianLiMu", "QQAccount"):
        root = root / name
        safe_entry(root)
        root.mkdir(exist_ok=True)
    private_directory(root)
    return root


@contextmanager
def exclusive(root):
    import msvcrt
    lock = root / "owner.lock"
    safe_entry(lock)
    with lock.open("a+b") as file:
        file.seek(0)
        try:
            msvcrt.locking(file.fileno(), msvcrt.LK_NBLCK, 1)
        except OSError:
            raise LocalError("本机账号中心已打开。请切回原窗口，或先关闭后再试。") from None
        try:
            for name in (PROFILE, "account.mv.db", "account.lock.db", "account.trace.db",
                         "account.mv.db.tempFile", "account.mv.db.newFile"):
                safe_entry(root / name)
            yield
        finally:
            msvcrt.locking(file.fileno(), msvcrt.LK_UNLCK, 1)


def valid_sender(sender, authorization):
    return (re.fullmatch(r"[a-z0-9][a-z0-9._+-]{0,62}@qq\.com", sender)
            and re.fullmatch(r"[a-zA-Z0-9_-]{12,128}", authorization))


def load(root):
    file = root / PROFILE
    if not file.exists():
        if any(root.glob("account*.db*")):
            raise LocalError("已有账号库缺少配套设置。请恢复原配置，未创建新密钥。")
        return None
    if not file.is_file() or not 0 < file.stat().st_size <= 16384:
        raise LocalError("本机设置无法识别，未覆盖原文件。")
    raw = protect(file.read_bytes(), decrypt=True)
    items = raw.decode("ascii").split("\n")
    if (len(items) != 5 or items[-1] or not valid_sender(*items[:2]) or items[2] == items[3]
            or not all(re.fullmatch("[0-9a-f]{64}", value) for value in items[2:4])):
        raise LocalError("本机设置格式不符，未覆盖原文件。")
    return items[:4]


def save(root, profile):
    data = ("\n".join(profile) + "\n").encode("ascii")
    ciphertext = protect(data)
    if not secrets.compare_digest(protect(ciphertext, decrypt=True), data):
        raise LocalError("无法核对加密后的设置，未更新原文件。")
    # 先写同目录临时文件并落盘，再原子替换。临时文件也只有密文。
    with tempfile.NamedTemporaryFile(dir=root, prefix=".qq-", delete=False) as out:
        temp = Path(out.name)
        try:
            out.write(ciphertext)
            out.flush()
            os.fsync(out.fileno())
        except Exception:
            out.close()
            temp.unlink(missing_ok=True)
            raise
    try:
        os.replace(temp, root / PROFILE)
    finally:
        temp.unlink(missing_ok=True)


def command(root, check):
    tool = shutil.which("mvn.cmd")
    if not tool or not shutil.which("java.exe"):
        raise LocalError("源码启动需要 JDK 21 和 Maven。请先检查本机开发环境。")
    # 路径将由 Maven 的 Windows 批处理入口解释。命令参数不接收用户输入和发信凭据。
    if any(re.search(r'[%!^&|<>"\r\n]', str(path)) for path in (root, ROOT, tool)):
        raise LocalError("本机路径包含 Windows 批处理特殊字符，已停止启动。")
    args = [tool, "-o", "-B", "-ntp", "-q", "-f", "apps/account/pom.xml"]
    local_repo = ROOT / "build/account-m2"
    settings = ROOT / "build/qianlimu-checks/maven.settings.xml"
    if local_repo.is_dir() and settings.is_file():
        args.extend(["-s", str(settings), "-Dmaven.repo.local=" + str(local_repo)])
    args += ["-Dspring-boot.run.workingDirectory=" + str(root),
             "-Dspring-boot.run.arguments=" + ("--local-qq-check" if check else "--local-qq"),
             "org.springframework.boot:spring-boot-maven-plugin:run"]
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith(
        ("QLM_", "SPRING_", "SERVER_", "JDK_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS",
         "MAVEN_OPTS", "MAVEN_ARGS", "JAVA_OPTS", "SSLKEYLOGFILE", "CLASSPATH"))}
    env["MAVEN_SKIP_RC"] = "1"
    return args, env


@contextmanager
def service(root, fields, *, check=False):
    args, env = command(root, check)
    process = subprocess.Popen(args, cwd=ROOT, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                               stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW)
    events = Queue()
    def reader():
        # 不记录底层异常和 Java 的调试输出，只收取固定状态字。
        try:
            for line in process.stdout:
                if re.fullmatch(rb"QLM_QQ_[A-Z_]{1,24}", line.strip()):
                    events.put(line.strip())
        finally:
            events.put(None)
    thread = threading.Thread(target=reader, daemon=True)
    thread.start()
    try:
        if events.get(timeout=90) != b"QLM_QQ_INPUT":
            raise LocalError("账号服务未能启动。请检查 JDK 21、Maven 离线依赖及源码编译结果。")
        values = fields[:2] if check else fields
        process.stdin.write(("\n".join(values) + "\n").encode("ascii"))
        process.stdin.flush()
        status = events.get(timeout=60)
        if status == b"QLM_QQ_AUTH_FAILED":
            raise LocalError("QQ 邮箱未接受授权。请核对发信服务和授权码，原设置未变。")
        if check:
            if status != b"QLM_QQ_VERIFIED" or process.wait(timeout=18) != 0:
                raise LocalError("未能完成 QQ 邮箱加密登录，请检查网络和 SMTP 设置。原设置未变。")
        elif status == b"QLM_QQ_PORT_BUSY":
            raise LocalError("本机端口 18581 正在使用，未关闭其他程序。")
        elif status != b"QLM_QQ_READY" or process.poll() is not None:
            raise LocalError("账号服务未就绪。请核对本机端口和账号库配套设置。")
        yield
    except (Empty, subprocess.TimeoutExpired):
        raise LocalError("账号中心启动超时，请检查本机开发环境。") from None
    finally:
        try:
            process.stdin.close()
        except BrokenPipeError:
            pass
        try:
            process.wait(timeout=25)
        except subprocess.TimeoutExpired:
            process.terminate()
            process.wait(timeout=8)
        thread.join(timeout=3)
        process.stdout.close()


def configure(root, old):
    if not sys.stdin.isatty() or not sys.stderr.isatty():
        raise LocalError("发信设置需要当前 Windows 用户的交互式终端。")
    with warnings.catch_warnings():
        warnings.simplefilter("error", getpass.GetPassWarning)
        address = getpass.getpass("发信 QQ 邮箱（输入不显示）> ").strip().lower()
        password = getpass.getpass("SMTP 授权码（输入不显示）> ")
    if not valid_sender(address, password):
        raise LocalError("发信邮箱或授权码格式不正确，原设置未变。")
    keys = old[2:] if old else [secrets.token_hex(32), secrets.token_hex(32)]
    profile = [address, password, *keys]
    with service(root, profile, check=True):
        save(root, profile)
    print("已通过 QQ 邮箱加密登录并保存本机设置，没有发送邮件。", flush=True)


def start(root, profile, verify=False, open_page=False):
    # 在初始化文件库前发现正在运行的预览或其他服务，避免仅因端口冲突就创建空账号库。
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as probe:
        probe.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        try:
            probe.bind(("127.0.0.1", 18581))
        except OSError:
            raise LocalError("本机端口 18581 无法使用，未关闭其他程序。") from None
    with service(root, profile):
        http = HTTPConnection("127.0.0.1", 18581, timeout=5)
        try:
            http.request("GET", "/api/v1/config")
            response = http.getresponse()
            config = json.loads(response.read(4096))
            if (response.status != 200 or not config.get("localQq") or not config["qqOnly"]
                    or not config["email"] or config["wechat"] or config["testMailbox"]):
                raise LocalError("本机账号服务模式不符，未打开页面。")
        finally:
            http.close()
        if verify:
            print("本机服务、加密账号库和 QQ 邮箱登录入口已就绪，未申请验证码。")
            return
        print("账号中心已启动  " + ORIGIN, flush=True)
        if open_page:
            try:
                os.startfile(ORIGIN)
            except OSError:
                print("未能打开默认浏览器，请手动访问上方本机地址。")
        input("请保持此窗口打开。按回车停止本机账号中心。")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    options = parser.add_mutually_exclusive_group()
    options.add_argument("--setup", action="store_true", help="设置或更新发信凭据，先核验登录，不发送邮件")
    options.add_argument("--verify", action="store_true", help="从源码启动并检查本机服务，完成即退出")
    options.add_argument("--open", action="store_true", help="启动后在默认浏览器打开本机账号中心")
    args = parser.parse_args()
    root = profile_root()
    with exclusive(root):
        previous = load(root)
        if args.setup:
            configure(root, previous)
        elif previous:
            print("正在从源码启动千里目本机账号中心，请保持此窗口打开…", flush=True)
            start(root, previous, args.verify, args.open)
        else:
            raise LocalError("尚未配置本机发信邮箱。请运行 qq_account.py --setup。")


if __name__ == "__main__":
    try:
        main()
    except LocalError as problem:
        print(str(problem), file=sys.stderr)
        sys.exit(1)
    except (EOFError, KeyboardInterrupt):
        print("本次操作已结束。")
        sys.exit(2)
    except Exception:
        print("未能完成操作。请检查当前用户的本机设置和开发环境。", file=sys.stderr)
        sys.exit(1)
