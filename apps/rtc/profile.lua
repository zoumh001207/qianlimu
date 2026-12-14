-- 内测使用本项目生成的 TLS 适配文件。未指定时完整保留原生 MiniRTC 构建。
function qianlimu_rtc_profile(root)
    local profile = os.getenv("QIANLIMU_RTC_PROFILE")
    if not profile or profile == "" then return end
    local override = path.join(profile, "qlm_ws_client.cpp")
    if not path.is_absolute(profile) or not os.isfile(override) or
       not os.isfile(path.join(profile, "qianlimu_rtc_profile.h")) then
        raise("请先生成千里目公网内测配置")
    end
    target("ws")
        remove_files(path.join(root, "deps/submodules/minirtc/src/ws/ws_client.cpp"))
        add_files(override)
        -- 重新打开子模块的目标时，Xmake 只继承当前脚本的包和编译设置。
        local src = path.join(root, "deps/submodules/minirtc/src")
        set_languages("c++17")
        add_packages("asio", "websocketpp", "openssl3", "nlohmann_json", "spdlog")
        add_includedirs(profile, path.join(root, "apps/rtc"), path.join(src, "log"),
                        path.join(src, "ws"), path.join(src, "api"))
        add_defines("ASIO_STANDALONE", "ASIO_HAS_STD_TYPE_TRAITS", "ASIO_HAS_STD_SHARED_PTR",
            "ASIO_HAS_STD_ADDRESSOF", "ASIO_HAS_STD_ATOMIC", "ASIO_HAS_STD_CHRONO",
            "ASIO_HAS_CSTDINT", "ASIO_HAS_STD_ARRAY", "ASIO_HAS_STD_SYSTEM_ERROR",
            "NOMINMAX", "WIN32_LEAN_AND_MEAN")
        if is_plat("windows") then add_defines("_WEBSOCKETPP_CPP11_INTERNAL_") end
        if is_plat("android", "linux") then add_cxflags("-fPIC", "-Wno-unused-variable") end
    target_end()
end
