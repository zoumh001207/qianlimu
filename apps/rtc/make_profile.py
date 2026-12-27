#!/usr/bin/env python3
"""生成千里目设备码服务预设。不更改共享子模块或自建服务构建。"""
import argparse
import hashlib
from pathlib import Path

from rtc_profile import check, preset, HOST, PORT

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "deps/submodules/minirtc/src/ws/ws_client.cpp"
# 已审阅的两种信令实现：子模块固定版，以及 SRTP 强化 fork
# zoumh001207/minirtc@070aeed（CI 的 minirtc-fork 步骤在生成预设前
# 先切换子模块）。fork 版已用 ConfigureServerIdentity 对全部 WSS 做
# 主机名/IP 校验，下面的预设校验保留为第二层；其校验回调多捕获了
# clock/available 两个变量，锚点与固定版不同。
ORIGINAL = "30932f2390a3eebc087c2e27e091fe06a361b73724332af2335dfea02ba3f882"
FORK = "449f96ee9ef27018f3c53037df31e490d07cf217a44fef83381c0b20bb838597"


def adapt(text):
    check(hashlib.sha256(text.encode("utf8")).hexdigest() in (ORIGINAL, FORK),
          "MiniRTC 信令实现已变化。请审阅初始化、地址和校验回调后再生成内测版本。")
    # 每处替换必须唯一。任何不符合预期的上游更新都应中止构建。
    # 预设地址走系统信任链，只额外强制主机名校验；自建站点保持原行为。
    preset_check = """
          if (qlm_preset &&
#if defined(__APPLE__) && TARGET_OS_IPHONE
              // iOS 不将系统根证书导入 OpenSSL。未建链时须继续交给下方的
              // OnTlsVerify，用系统 SecTrust 同时验证完整证书链和原始主机名。
              preverified &&
#endif
              !qianlimu::rtc::VerifyHostname(preverified, ctx.native_handle())) {
            if (auto self = weak_self.lock()) {
              self->SetStatus(WsTlsCertError);
              ++self->tls_failure_count_;
            }
            return false;
          }"""
    callback = "[weak_self](bool preverified, asio::ssl::verify_context& ctx) {"
    if text.count(callback) != 1:
        callback = ("[weak_self, clock, available]"
                    "(bool preverified, asio::ssl::verify_context& ctx) {")
    check(text.count(callback) == 1, "MiniRTC 信令适配位置不唯一")
    captured = callback.replace("[weak_self", "[weak_self, qlm_preset", 1)
    changes = [
        ('#include "ws_client.h"', '''#include "ws_client.h"
#ifdef __APPLE__
#include <TargetConditionals.h>
#endif
#include "preset_signal.h"'''),
        ("    LoadTlsSystemRootCertificates(ctx->native_handle());", """    LoadTlsSystemRootCertificates(ctx->native_handle());
    const bool qlm_preset = qianlimu::rtc::Matches(websocketpp::uri(uri_));"""),
        (callback, captured + preset_check),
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


def portable_config(host=HOST):
    # 仅预填信令地址，用户从首页明确启用后才联网。旧策略位为真表示暂停联网。
    check(host == HOST, "预填信令地址只能是预设域名")
    return f"""[Settings]
enable_ip_direct=false
ip_direct_only=true
connection_mode=id
enable_self_hosted=true
signal_server_host={host}
signal_server_port={PORT}
"""


def generate(output):
    host, port = preset()
    target = output.resolve()
    try:
        target.relative_to((ROOT / "build").resolve())
    except ValueError:
        check(False, "输出必须在当前项目的 build 内")
    target.mkdir(parents=True, exist_ok=True)
    adapted = adapt(SOURCE.read_text(encoding="utf8"))
    save(target, "qianlimu_rtc_profile.h", f"""#pragma once
// 自动生成的公开信令预设。证书由系统信任链校验，这里不嵌入任何证书或私钥。
namespace qianlimu::rtc {{
inline constexpr char kHost[] = "{host}";
inline constexpr int kSignalPort = {port};
}}
""")
    save(target, "qlm_ws_client.cpp", adapted)
    save(target, "config.ini", portable_config(host))
    print("RTC preset", f"wss://{host}:{port}/")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=ROOT / "build/rtc-profile")
    args = parser.parse_args()
    generate(args.output)
