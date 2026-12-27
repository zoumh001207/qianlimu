-- 只在指定设备码服务的 iOS 构建中使用与桌面版一致的证书校验。
set_xmakever("3.1.1")
set_languages("c++17")
set_policy("package.precompiled", false)
includes("../../../deps/submodules/minirtc")
includes("../../rtc/profile.lua")
qianlimu_rtc_profile(path.absolute("../../..", os.scriptdir()))
