#!/usr/bin/env python3
"""生成仅用于公网内测的 MiniRTC 构建文件。保持共享子模块和默认局域网构建不变。"""
import argparse
import hashlib
from pathlib import Path

from rtc_profile import check, load_leaf, PORT

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "deps/submodules/minirtc/src/ws/ws_client.cpp"
ORIGINAL = "30932f2390a3eebc087c2e27e091fe06a361b73724332af2335dfea02ba3f882"


def adapt(text):
    check(hashlib.sha256(text.encode("utf8")).hexdigest() == ORIGINAL,
          "MiniRTC 信令实现已变化。请审阅初始化、地址和校验回调后再生成内测版本。")
    # 每处替换必须唯一。任何不符合预期的上游更新都应中止构建。
    changes = [
        ('#include "ws_client.h"', '#include "ws_client.h"\n#include "pinned_signal.h"'),
        ("    LoadTlsSystemRootCertificates(ctx->native_handle());", """    const bool qlm_pinned = qianlimu::rtc::Matches(websocketpp::uri(uri_));
    if (qlm_pinned) {
      qianlimu::rtc::Configure(ctx->native_handle());
    } else {
      LoadTlsSystemRootCertificates(ctx->native_handle());
    }"""),
        ("[weak_self](bool preverified, asio::ssl::verify_context& ctx) {",
         """[weak_self, qlm_pinned](bool preverified, asio::ssl::verify_context& ctx) {
          if (qlm_pinned) {
            auto self = weak_self.lock();
            if (!self) return false;
            if (qianlimu::rtc::Verify(preverified, ctx.native_handle())) {
              self->tls_failure_count_ = 0;
              return true;
            }
            self->SetStatus(WsTlsCertError);
            ++self->tls_failure_count_;
            return false;
          }"""),
        ('    LOG_ERROR("TLS init error: {}", e.what());',
         """    ctx->set_verify_callback([](bool, asio::ssl::verify_context&) { return false; });
    LOG_ERROR("TLS init error: {}", e.what());""")]
    for old, new in changes:
        check(text.count(old) == 1, "MiniRTC 信令适配位置不唯一")
        text = text.replace(old, new)
    return text


def save(directory, name, text):
    path = directory / name
    data = text.encode("utf8")
    check(not path.is_symlink(), "构建文件不能是链接")
    if not path.exists() or path.read_bytes() != data:
        path.write_bytes(data)


def portable_config(host):
    # 只预填可选服务，用户在设置里选择设备 ID 模式后才联网。
    return f"""[Settings]
enable_ip_direct=true
ip_direct_only=true
connection_mode=ip
enable_self_hosted=true
signal_server_host={host}
signal_server_port={PORT}
"""


def generate(cert, pin, output):
    host, der, expiry = load_leaf(cert, pin)
    target = output.resolve()
    check(target.is_relative_to((ROOT / "build").resolve()), "输出必须在当前项目的 build 内")
    target.mkdir(parents=True, exist_ok=True)
    adapted = adapt(SOURCE.read_text(encoding="utf8"))
    body = "\n".join("  " + ", ".join(f"0x{b:02x}" for b in der[i:i+14]) + ","
                     for i in range(0, len(der), 14))
    save(target, "qianlimu_rtc_profile.h", f"""#pragma once
// 自动生成的公开信令地址和服务器叶证书。没有任何客户端或服务器私钥。
namespace qianlimu::rtc {{
inline constexpr char kHost[] = "{host}";
inline constexpr int kSignalPort = {PORT};
inline constexpr unsigned char kServerCertificate[] = {{
{body}
}};
}}
""")
    save(target, "qlm_ws_client.cpp", adapted)
    save(target, "config.ini", portable_config(host))
    print("内测证书有效至", expiry.isoformat())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cert", required=True, type=Path)
    parser.add_argument("--sha256", required=True)
    parser.add_argument("--output", type=Path, default=ROOT / "build/rtc-profile")
    args = parser.parse_args()
    generate(args.cert, args.sha256, args.output)
