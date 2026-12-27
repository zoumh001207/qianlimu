-- 只在指定设备码服务的 iOS 构建中使用与桌面版一致的证书校验。
set_xmakever("3.1.1")
set_languages("c++17")
set_policy("package.precompiled", false)
includes("../../../deps/submodules/minirtc")
-- 重新配置 ws 目标后，Asio 的 TLS 头文件需要直接依赖与 MiniRTC 同版本的静态 OpenSSL。
add_requires("openssl3 3.3.2", {system = false, configs = {shared = false}})
includes("../../rtc/profile.lua")
qianlimu_rtc_profile(path.absolute("../../..", os.scriptdir()))
