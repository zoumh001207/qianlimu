set_xmakever("3.1.1")
set_license("GPL-3.0-only")

local source_dir = os.getenv("CROSSDESK_SOURCE_DIR") or os.scriptdir()
local desktop_platform = is_plat("windows", "macosx", "linux") or
    (not is_plat("iphoneos", "android", "harmony") and is_host("windows", "macosx", "linux"))

add_rules("mode.release", "mode.debug")
set_languages("c++17")
set_encodings("utf-8")
if is_plat("windows") then
    -- Shared wire targets and third-party packages must use the same CRT as
    -- the native applications; a setting inside apps/cli does not reach them.
    set_runtimes("MT")
end
add_requires("nlohmann_json 3.11.3")

option("CROSSDESK_BUILD_DESKTOP")
    set_default(desktop_platform)
    set_showmenu(true)
    set_description("Build the desktop client")
option_end()

option("CROSSDESK_BUILD_CLI")
    set_default(false)
    set_showmenu(true)
    set_description("Build the terminal controller")
option_end()

local build_desktop = desktop_platform and not is_config("CROSSDESK_BUILD_DESKTOP", false)
local build_cli = has_config("CROSSDESK_BUILD_CLI")
if is_host("linux") or is_plat("linux") then
    option("QIANLIMU_BUILD_LAN_TEST")
        set_default(false)
        set_showmenu(true)
        set_description("Build the isolated two-peer LAN integration test")
    option_end()
end
local build_lan_test = is_plat("linux") and has_config("QIANLIMU_BUILD_LAN_TEST")
if build_cli and not desktop_platform then
    raise("QianLiMu CLI supports Windows, macOS and Linux")
end

if desktop_platform then
    includes(path.join(source_dir, "apps/desktop/xmake/options.lua"))
    setup_options_and_dependencies(build_desktop)
end

if build_desktop then
    includes(path.join(source_dir, "apps/desktop/xmake/platform.lua"))
    includes(path.join(source_dir, "apps/desktop/xmake/rules/slint.lua"))
    includes(path.join(source_dir, "apps/desktop/xmake/rules/about_resources.lua"))
    includes(path.join(source_dir, "apps/desktop/xmake/rules/build_identity.lua"))
    includes(path.join(source_dir, "apps/desktop/xmake/targets.lua"))

    setup_platform_settings()
end

local wire_dir = path.join(source_dir, "libs/wire")

target("crossdesk_wire")
    set_kind("static")
    add_packages("nlohmann_json", {public = true})
    add_files(path.join(wire_dir, "src/*.cpp"))
    add_headerfiles(path.join(wire_dir,
        "include/(*.h)"))
    add_includedirs(path.join(wire_dir, "include"), {public = true})
target_end()

-- iOS packages this controller helper alongside the wire and MiniRTC archives.
-- Keep crypto headers out of the Objective-C++ bridge's public include paths.
if is_plat("iphoneos") then
    includes(path.join(source_dir, "deps/submodules/minirtc/thirdparty/openssl"))
    add_requires("openssl3 3.3.2", {system = false, configs = {shared = false}})
    -- MiniRTC patches the TLS socket layout. Both static archives must use its recipe.
    includes(path.join(source_dir, "deps/submodules/minirtc/thirdparty/websocketpp"))
    includes(path.join(source_dir, "libs/controller/mobile_direct.lua"))
    add_requires("asio 1.32.0", "websocketpp 0.8.2", {system = false})
    target("crossdesk_mobile_trust")
        add_mobile_direct_connection(source_dir)
        set_kind("static")
        add_packages("nlohmann_json", "openssl3")
        add_includedirs(path.join(source_dir, "libs/controller/include"), path.join(wire_dir, "include"))
        add_files(path.join(source_dir, "libs/controller/src/mobile_device_trust.cpp"))
        add_files(path.join(source_dir, "libs/controller/src/mobile_game_layout.cpp"))
        add_files(path.join(source_dir, "apps/desktop/src/gui/runtime/cursor_image_decode.cpp"), {defines = "CROSSDESK_MOBILE_CURSOR_DECODER"})
    target_end()
end

target("crossdesk_file_browser")
    set_kind("static")
    set_languages("c++20")
    add_deps("crossdesk_wire")
    add_includedirs(path.join(source_dir, "libs/controller/include"), {public = true})
    add_files(path.join(source_dir, "libs/controller/src/file_browser.cpp"))
target_end()

-- CLI source packages omit tests; full checkouts retain these existing targets.
if os.isdir(path.join(wire_dir, "tests")) then
    target("crossdesk_wire_test")
        set_kind("binary")
        set_default(false)
        add_deps("crossdesk_wire")
        add_files(path.join(wire_dir, "tests/wire_test.cpp"))
    target_end()

    target("keyboard_state_wire_test")
        set_kind("binary")
        set_default(false)
        add_deps("crossdesk_wire")
        add_files(path.join(wire_dir,
            "tests/keyboard_state_wire_test.cpp"))
    target_end()
end

if build_desktop then
    includes(path.join(source_dir, "deps/submodules"),
        path.join(source_dir, "deps/thirdparty"))
elseif build_cli or build_lan_test then
    -- 单独构建终端或局域网测试时，无需下载和编译桌面图形库。
    add_requireconfs("**.openssl", "**.openssl3",
        {version = "3.3.2", system = false, override = true})
    includes(path.join(source_dir, "deps/thirdparty/openssl"))
    includes(path.join(source_dir, "deps/submodules/minirtc"))
end

-- MiniRTC 也会设置工程名，加载依赖后再声明本工程名称。
set_project("qianlimu")
if build_desktop then
    setup_targets()
end

local rtc_profile = os.getenv("QIANLIMU_RTC_PROFILE")
if rtc_profile and rtc_profile ~= "" and (build_desktop or build_cli or build_lan_test) then
    includes(path.join(source_dir, "apps/rtc/profile.lua"))
    qianlimu_rtc_profile(source_dir)
    if build_desktop or build_lan_test then
        target("qianlimu_rtc_pin_test")
            set_default(false)
            set_kind("binary")
            set_languages("c++20")
            add_packages("openssl3")
            add_includedirs(rtc_profile, path.join(source_dir, "apps/rtc"))
            add_files(path.join(source_dir, "apps/rtc/tests/preset_test.cpp"))
            if is_plat("linux") then add_syslinks("pthread", "dl") end
        target_end()
        target("qianlimu_rtc_pair_test")
            set_default(false)
            set_kind("binary")
            set_languages("c++20")
            add_deps("minirtc")
            add_packages("openssl3", "nlohmann_json")
            add_includedirs(rtc_profile, path.join(source_dir, "apps/rtc"), path.join(wire_dir, "include"),
                path.join(source_dir, "deps/submodules/minirtc/src/api"))
            local gui = path.join(source_dir, "apps/desktop/src/gui")
            add_includedirs(gui, path.join(source_dir, "apps/desktop/src/common"))
            add_files(path.join(source_dir, "apps/rtc/tests/native_pair.cpp"),
                      path.join(gui, "runtime/device_login.cpp"), path.join(gui, "runtime/trusted_devices.cpp"),
                      path.join(gui, "runtime/device_identity_store.cpp"))
            if build_desktop then
                add_deps("private_file")
            else
                add_files(path.join(source_dir, "apps/desktop/src/common/private_file.cpp"))
            end
            if is_plat("linux") then add_syslinks("pthread", "dl") end
        target_end()
    end
end
if build_cli then
    includes(path.join(source_dir, "apps/cli/xmake.lua"))
end
if build_lan_test then
    local desktop = path.join(source_dir, "apps/desktop")
    add_requires("openssl3 3.3.2", {system = false, configs = {shared = false}})
    target("lan_pair_test")
        set_default(false)
        set_kind("binary")
        add_deps("minirtc", "crossdesk_wire")
        add_defines("ASIO_STANDALONE")
        add_packages("asio", "websocketpp", "openssl3", "nlohmann_json")
        add_includedirs(path.join(desktop, "src/network/lan"), path.join(desktop, "src/common"),
            path.join(desktop, "src/gui/features/clipboard"), path.join(source_dir, "deps/submodules/minirtc/src/api"))
        add_files(path.join(desktop, "src/network/lan/*.cpp"),
            path.join(desktop, "src/common/private_file.cpp"), path.join(desktop, "tests/lan_pair_test.cpp"))
        add_syslinks("pthread", "dl")
    target_end()
end
