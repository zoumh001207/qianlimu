#include "config_center.h"

#ifdef QIANLIMU_RTC_PRESET
#include "qianlimu_rtc_profile.h"
#endif

#include <chrono>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <stdexcept>

#ifdef _WIN32
#include "platform/windows/service/autostart_control.h"

// 网络设置测试不能查询或修改真实系统服务。意外触发自启动逻辑时直接让测试失败。
namespace crossdesk {
bool SupportsServiceAutostart() { throw std::logic_error("Unexpected service query"); }
bool IsServiceAutostartEnabled() { throw std::logic_error("Unexpected service query"); }
bool ServiceAutostartMatches(bool) { throw std::logic_error("Unexpected service query"); }
bool SetServiceAutostart(bool, std::string&, const std::function<bool(std::string&)>&) {
  throw std::logic_error("Unexpected service change");
}
}
#endif

namespace {
using crossdesk::ConfigCenter;
using Mode = ConfigCenter::CONNECTION_MODE;

bool IsPaused(const ConfigCenter& config) {
  return config.IsIpDirectOnly() && !config.IsIpDirectEnabled() &&
         config.GetConnectionMode() == Mode::DEVICE_ID && config.GetDefaultServerHost().empty();
}

bool Check(bool ok, const char* message) {
  if (!ok) std::cerr << message << '\n';
  return ok;
}

bool CheckProxyDrafts() {
  using crossdesk::PrepareProxyDraft;
  using crossdesk::ProxyDraftIssue;
  using crossdesk::ProxyMode;
  using crossdesk::ProxySettings;
  // 仅用示例地址和虚拟凭据引用，不访问系统代理、密码库或网络。
  const ProxySettings saved{ProxyMode::Manual, "socks5://proxy.example:1080", "test", std::string(32, 'a')};
  auto manual = [&](const std::string& address, const std::string& username, const std::string& password) {
    return PrepareProxyDraft(ProxyMode::Manual, address, username, password, saved);
  };
  const auto direct = PrepareProxyDraft(ProxyMode::Off, "未完成", "test", "example", saved);
  bool ok = Check(direct && direct->settings == ProxySettings{} && !direct->password,
                  "关闭代理不沿用隐藏输入框的内容");
  const auto http = manual(" Proxy.Example:8080 ", "", "");
  ok &= Check(http && http->settings.url == "http://proxy.example:8080" &&
              crossdesk::ValidProxySettings(http->settings) && !http->password,
              "手动代理允许直接输入主机和端口");
  const auto auth = manual("proxy.example:8080", "test", "");
  ok &= Check(auth && auth->password && auth->password->empty() && auth->settings.credential.empty(),
              "HTTP 的空密码与复用已保存凭据要区分");
  const auto reuse = manual("SOCKS5://proxy.example", "test", "");
  ok &= Check(reuse && reuse->settings == saved && !reuse->password,
              "同一个代理和账号允许复用已保存凭据");
  const auto replace = manual(saved.url, saved.username, "new");
  ok &= Check(replace && replace->settings.credential.empty() && replace->password == "new",
              "输入新密码时不再附带旧凭据");
  ok &= Check(!manual("socks5://new.example", "test", "") &&
              !manual(saved.url, "other", "") && !manual(saved.url, "", "example"),
              "更换代理或账号不能沿用旧密码，密码不能脱离用户名");
  ok &= Check(!manual("", "", "") && !manual("http://user@proxy.example", "", "") &&
              !manual("host:8080", "bad:name", "example") &&
              !manual("host:8080", "ab\ncd", "example") &&
              !manual("host:8080", std::string(256, 'a'), "example") &&
              !manual("host:8080", "test", std::string(256, 'a')) &&
              !manual("host:8080", "test", std::string("a\0b", 3)),
              "代理检测和保存都应拒绝无效地址、账号和密码");
  ProxyDraftIssue issue = ProxyDraftIssue::NoIssue;
  const auto report = [&](const std::string& host, const std::string& user, const std::string& password) {
    return PrepareProxyDraft(ProxyMode::Manual, host, user, password, saved, &issue);
  };
  ok &= Check(!report("", "test", "example") && issue == ProxyDraftIssue::Address &&
              !report("host:8080", "bad:name", "example") && issue == ProxyDraftIssue::Username &&
              !report(saved.url, "", "example") && issue == ProxyDraftIssue::Username &&
              !report(saved.url, "other", "") && issue == ProxyDraftIssue::Password &&
              !report("host:8080", "test", std::string(256, 'a')) && issue == ProxyDraftIssue::Password &&
              report(saved.url, "test", "") && issue == ProxyDraftIssue::NoIssue,
              "预检精确定位出错的输入框，修复后不保留旧错误");
  const auto legacy = PrepareProxyDraft(ProxyMode::SignalingOnly, "proxy.example:80", "test", "example", saved);
  ok &= Check(legacy && !legacy->password && legacy->settings.username.empty() &&
              crossdesk::ValidProxySettings(legacy->settings) &&
              !PrepareProxyDraft(ProxyMode::SignalingOnly, saved.url, "", "", saved) &&
              !PrepareProxyDraft(static_cast<ProxyMode>(99), "host:8080", "", "", saved),
              "旧的信令代理只允许 HTTP，未定义的模式不得发起连接");
  return ok;
}

bool Run(const std::filesystem::path& directory) {
  // 仅使用独立临时配置，全程不发起网络连接。
  const auto path = directory / "config.ini";
  ConfigCenter config(path);
  bool ok = Check(IsPaused(config), "首次启动暂停设备码联网，且没有 IP 监听");
  // 与设置预检共用字节限制，非法路径不能把已生效的位置改成截断后的目录。
  const std::string limit(511, 'x');
  ok &= Check(ConfigCenter::ValidFileTransferSavePath(limit) && config.SetFileTransferSavePath(limit) == 0 &&
              !ConfigCenter::ValidFileTransferSavePath(limit + "x") &&
              config.SetFileTransferSavePath(limit + "x") != 0 &&
              !ConfigCenter::ValidFileTransferSavePath("name\nfile") &&
              config.GetFileTransferSavePath() == limit && ConfigCenter(path).GetFileTransferSavePath() == limit,
              "接收文件夹超长或含控制字符时保留原值");
  ok &= Check(config.SetFileTransferSavePath("") == 0, "允许恢复默认文件接收位置");
  ok &= Check(config.IsRequireFullSrtp(), "首次启动应默认要求全 SRTP");
  ok &= Check(config.SetRequireFullSrtp(false) == 0 && !config.IsRequireFullSrtp() &&
              !ConfigCenter(path).IsRequireFullSrtp(), "关闭全 SRTP 要求后重新读取仍关闭");
  ok &= Check(config.SetRequireFullSrtp(true) == 0 && ConfigCenter(path).IsRequireFullSrtp(),
              "恢复全 SRTP 要求后重新读取仍开启");
  const auto legacy_srtp = directory / "legacy_srtp.ini";
  std::ofstream(legacy_srtp) << "[Settings]\nenable_srtp=false\n";
  ok &= Check(ConfigCenter(legacy_srtp).IsRequireFullSrtp(),
              "旧配置缺少 require_full_srtp 时应默认要求全 SRTP");
#ifdef QIANLIMU_RTC_PRESET
  const auto has_preset = [](const ConfigCenter& current) {
    return current.IsSelfHosted() && current.GetSignalServerHost() == qianlimu::rtc::kHost &&
           current.GetSignalServerPort() == qianlimu::rtc::kSignalPort;
  };
  ok &= Check(has_preset(config) && has_preset(ConfigCenter(path)),
              "新安装应预填与发行包证书配套的地址，并允许直接选择 ID 模式");
  const auto legacy = directory / "legacy.ini";
  const std::string empty_host =
      "[Settings]\nshared_identity_config_version=1\nshared_lan_policy=true\nenable_ip_direct=true\n"
      "ip_direct_only=true\nenable_self_hosted=false\nsignal_server_host=\nsignal_server_port=0\n";
  std::ofstream(legacy) << empty_host;
  ConfigCenter old(legacy);
  ok &= Check(has_preset(old) && IsPaused(old) && old.SetNetworkAccess(false, false) == 0 &&
              !ConfigCenter(legacy).IsIpDirectOnly() && !ConfigCenter(legacy).IsIpDirectEnabled() &&
              ConfigCenter(legacy).GetConnectionMode() == Mode::DEVICE_ID,
              "升级旧安装后可一次保存并启用设备码，重新读取时仍生效");
  ok &= Check(old.ApplySharedHostConfig(empty_host, nullptr, true) == 0 && IsPaused(old) &&
              has_preset(old), "空白的旧版机器配置不能清除预设或自动打开 ID");
  ConfigCenter frontend(directory / "frontend.ini");
  ok &= Check(frontend.ApplySharedHostConfig(old.ExportSharedHostConfig(false, false), nullptr, true) == 0 &&
              has_preset(frontend) && !frontend.IsIpDirectOnly() && !frontend.IsIpDirectEnabled() &&
              frontend.GetConnectionMode() == Mode::DEVICE_ID, "机器配置支持仅 ID 模式");
  ok &= Check(frontend.ApplySharedHostConfig(empty_host) == 0 && IsPaused(frontend) &&
              has_preset(frontend), "异步收到旧空配置后必须暂停设备码联网");
  ok &= Check(frontend.MirrorHostIpPolicy(false, true) == 0 &&
              frontend.GetConnectionMode() == Mode::DEVICE_ID &&
              ConfigCenter(directory / "frontend.ini").GetConnectionMode() == Mode::DEVICE_ID,
              "安装版收到旧版确认后只展示设备码");
  ok &= Check(frontend.SetConnectionMode(Mode::DIRECT_IP) != 0 &&
              frontend.SetNetworkAccess(true, true) != 0 && frontend.SetNetworkAccess(true, false) != 0 &&
              frontend.MirrorHostIpPolicy(false, true) == 0 && !frontend.IsIpDirectEnabled() &&
              ConfigCenter(directory / "frontend.ini").GetConnectionMode() == Mode::DEVICE_ID,
              "旧版界面、服务心跳和重启不能恢复 IP 连接");
  ok &= Check(old.SetSelfHosted(false) == 0 && !ConfigCenter(legacy).IsSelfHosted() &&
              ConfigCenter(legacy).GetSignalServerHost() == qianlimu::rtc::kHost &&
              frontend.ApplySharedHostConfig(old.ExportSharedHostConfig(), nullptr, true) == 0 &&
              !frontend.IsSelfHosted(), "手动关闭后重启和同步均应保留关闭状态");
  for (const auto& partial : {"signal_server_port=9999", "signal_server_port=invalid",
                              "signal_server_host=signal.example.test", "ip_direct_only=false"}) {
    std::ofstream(legacy) << "[Settings]\n" << partial << '\n';
    ConfigCenter incomplete(legacy);
    ok &= Check(!incomplete.IsSelfHosted() && IsPaused(incomplete),
                "残缺地址和过时的联网授权不得替换为公网预设");
  }
  // 已保存旧香港机预设地址的用户自动迁移到域名，启用状态保持；其他端口不迁移。
  std::ofstream(legacy) << "[Settings]\nenable_ip_direct=true\nip_direct_only=false\n"
                           "connection_mode=id\nenable_self_hosted=true\n"
                           "signal_server_host=189.24.71.159\nsignal_server_port=19099\n";
  ConfigCenter migrated(legacy);
  ok &= Check(migrated.IsSelfHosted() && migrated.GetSignalServerHost() == qianlimu::rtc::kHost &&
              migrated.GetSignalServerPort() == qianlimu::rtc::kSignalPort,
              "旧香港机预设地址应迁移到域名预设");
  std::ofstream(legacy) << "[Settings]\nenable_self_hosted=true\n"
                           "signal_server_host=189.24.71.159\nsignal_server_port=9443\n";
  ok &= Check(ConfigCenter(legacy).GetSignalServerHost() == "189.24.71.159",
              "非预设端口的自建地址不得被迁移改写");
  ok &= Check(config.SetSelfHosted(false) == 0, "预设允许在暂停联网时关闭");
#else
  ok &= Check(!config.IsSelfHosted() && config.GetSignalServerHost().empty(),
              "离线构建不能提供公网预设");
#endif
  ok &= Check(config.DefaultVideoQuality() == -1 && config.PlayRemoteAudio(), "默认使用自动画质并播放远程声音");
  ok &= Check(config.SetDefaultVideoQuality(1) == 0 && config.SetPlayRemoteAudio(false) == 0 &&
              ConfigCenter(path).DefaultVideoQuality() == 1 && !ConfigCenter(path).PlayRemoteAudio() &&
              !config.IsMuteLocalAudio(), "控制端画质与声音可独立保存，不改变本机扬声器");
  ok &= Check(config.SetDefaultVideoQuality(3) != 0 && config.SetDefaultVideoQuality(-2) != 0 &&
              ConfigCenter(path).DefaultVideoQuality() == 1, "拒绝未知的画质档位");
  ok &= Check(config.SetDefaultVideoQuality(-1) == 0 && config.SetPlayRemoteAudio(true) == 0 &&
              ConfigCenter(path).DefaultVideoQuality() == -1 && ConfigCenter(path).PlayRemoteAudio(),
              "可以恢复应用默认值");
  // 全局开关关闭后再打开，不能恢复用户已单独关闭剪贴板同步的设备。
  const std::string office = "office", home = "home";
  ok &= Check(config.SetDeviceClipboardSyncEnabled(office, false) == 0 &&
              config.SetClipboardSyncEnabled(false) == 0 && config.SetClipboardSyncEnabled(true) == 0 &&
              !ConfigCenter(path).IsDeviceClipboardSyncEnabled(office) &&
              ConfigCenter(path).IsDeviceClipboardSyncEnabled(home), "全局开关不能覆盖单台设备的剪贴板选择");
  ok &= Check(config.SetInputSensitivity(office, 110, 120) == 0 &&
              config.SetInputSensitivity(home, 130, 140) == 0 && ConfigCenter(path).GetMouseSensitivityPercent() == 130 &&
              ConfigCenter(path).GetWheelSensitivityPercent(office) == 120 &&
              ConfigCenter(path).GetWheelSensitivityPercent(home) == 140, "鼠标速度全局通用，滚轮速度按设备独立保存");
  ConfigCenter host(directory / "access-host.ini");
  for (const bool lock : {true, false}) {
    ok &= Check(config.SetLockOnDisconnect(lock) == 0 &&
                host.ApplySharedHostConfig(config.ExportSharedHostConfig()) == 0 &&
                ConfigCenter(directory / "access-host.ini").IsLockOnDisconnect() == lock &&
                !ConfigCenter(path).IsDeviceClipboardSyncEnabled(office) &&
                ConfigCenter(path).GetWheelSensitivityPercent(home) == 140,
                "同步断开后锁屏到托管主机时，保留本地设备专属设置");
  }
  ok &= Check(config.SetNetworkAccess(true, false) != 0 && config.SetNetworkAccess(false, false) != 0 &&
              config.SetConnectionMode(Mode::DEVICE_ID) != 0,
              "没有启用自建地址时不得使用 ID");
#ifndef QIANLIMU_RTC_PRESET
  ok &= Check(config.SetSelfHosted(true) != 0, "空白地址不能打开自托管开关");
#endif
  ok &= Check(config.MirrorHostIpPolicy(false, false) == 0 && IsPaused(config),
              "服务端策略不得绕过本地地址校验");
  ok &= Check(config.SetServerEndpoint("wss://signal.example.test:9443/ws", 9099) == 0 &&
              config.GetSignalServerPort() == 9443 && config.SetSelfHosted(true) == 0 && IsPaused(config),
              "保存自建地址不应自动启用 ID");
  ok &= Check(config.SetNetworkAccess(false, false) == 0 && config.SetConnectionMode(Mode::DEVICE_ID) == 0 &&
              config.SetSelfHosted(false) != 0, "显式切换后才允许 ID，清除设置前需先暂停");
  ConfigCenter saved(path);
  ok &= Check(saved.IsSelfHosted() && !saved.IsIpDirectOnly() && saved.GetConnectionMode() == Mode::DEVICE_ID &&
              saved.GetSignalServerHost() == config.GetSignalServerHost() && saved.GetSignalServerPort() == 9443,
              "重新启动后应保留显式自建设置");
  ok &= Check(saved.SetNetworkAccess(false, true) == 0 && saved.SetSelfHosted(false) == 0 &&
              IsPaused(ConfigCenter(path)), "关闭自建服务后需保持离线");
  auto snapshot = saved.ExportSharedHostConfig(false, false);
  ok &= Check(config.ApplySharedHostConfig(snapshot, nullptr, true) == 0 && IsPaused(config),
              "导入未配置服务器的共享策略时应保持离线");
  // 内测包只预填端点，联网授权可以启用和撤回。
  std::ofstream(path) << "[Settings]\nenable_ip_direct=true\nip_direct_only=true\nconnection_mode=ip\n"
                         "enable_self_hosted=true\nsignal_server_host=192.0.2.10\nsignal_server_port=19099\n";
  ConfigCenter preset(path);
  auto matches = [&] {
    return preset.MatchesSignalPreset("192.0.2.10", 19099, "192.0.2.10", 19099);
  };
  ok &= Check(preset.HasSignalPreset("192.0.2.10", 19099) &&
              !preset.HasSignalPreset("192.0.2.11", 19099) &&
              !preset.HasSignalPreset("192.0.2.10", 19100) && !matches(),
              "只有保存的服务完全匹配时才可显示启用按钮，授权前仍不得解析账号设备");
  ok &= Check(preset.IsSelfHosted() && IsPaused(preset) &&
              preset.GetSignalServerHost() == "192.0.2.10" && preset.GetSignalServerPort() == 19099,
              "预填内测地址时不得自动打开公网 ID 连接");
  ok &= Check(preset.SetNetworkAccess(false, false) == 0 && preset.SetConnectionMode(Mode::DEVICE_ID) == 0 &&
              !ConfigCenter(path).IsIpDirectOnly() && matches(), "用户选择 ID 后应可使用预填地址");
  ok &= Check(!preset.MatchesSignalPreset("192.0.2.10", 19099, "192.0.2.11", 19099) &&
              !preset.MatchesSignalPreset("192.0.2.10", 19099, "192.0.2.10", 19100) &&
              !preset.MatchesSignalPreset("192.0.2.11", 19099, "192.0.2.11", 19099) &&
              !preset.MatchesSignalPreset("192.0.2.10", 19100, "192.0.2.10", 19100),
              "预填、配置和当前信令的主机或端口不同，不能跨服务器连接同一识别码");
  ok &= Check(preset.SetNetworkAccess(false, true) == 0 && IsPaused(ConfigCenter(path)) &&
              ConfigCenter(path).IsSelfHosted() && !matches(), "暂停联网后应停用 ID，保留用户选择的服务器");
  // 即使旧版用户最后选了 IP 页签，仍保留其 ID 授权，禁止从机器快照恢复监听。
  const auto dual_path = directory / "dual.ini";
  std::ofstream(dual_path) << "[Settings]\nenable_ip_direct=true\nip_direct_only=false\nconnection_mode=ip\n"
                              "enable_self_hosted=true\nsignal_server_host=example.test\nsignal_server_port=9443\n";
  ConfigCenter dual(dual_path);
  ok &= Check(!dual.IsIpDirectOnly() && !dual.IsIpDirectEnabled() && dual.GetConnectionMode() == Mode::DEVICE_ID &&
              ConfigCenter(dual_path).GetSignalServerHost() == "example.test", "升级后保留自建服务和已有联网授权");
  ConfigCenter mirror(directory / "mirror.ini");
  ok &= Check(mirror.ApplySharedHostConfig(dual.ExportSharedHostConfig(false, true), nullptr, true, true) == 0 &&
              !mirror.IsIpDirectEnabled() && !mirror.IsIpDirectOnly() &&
              mirror.SetNetworkAccess(false, true) == 0 && IsPaused(mirror),
              "请求导出旧双模式时仍不开放 IP，撤销后两个入口均关闭");
  using Relay = ConfigCenter::TURN_MODE;
  ok &= Check(preset.SetTurnMode(Relay::DISABLED) == 0 && preset.SetRelayChoice(false, 1) == 0 &&
              ConfigCenter(path).GetTurnMode() == Relay::DISABLED, "保存其他设置时应保留原有禁用策略");
  const Relay transports[] = {Relay::FORCE_UDP_TCP, Relay::FORCE_TCP, Relay::FORCE_UDP};
  for (int index = 0; index < 3; ++index) {
    ok &= Check(preset.SetRelayChoice(true, index) == 0, "选择中继传输失败");
    ConfigCenter reloaded(path);
    ok &= Check(reloaded.IsForceRelay() && reloaded.GetRelayTransportIndex() == index &&
                reloaded.GetTurnMode() == transports[index] && IsPaused(reloaded),
                "中继传输设置须保留，不能隐式打开 ID");
  }
  ok &= Check(preset.SetRelayChoice(true, -1) != 0 && preset.SetRelayChoice(true, 3) != 0 &&
              ConfigCenter(path).GetTurnMode() == Relay::FORCE_UDP, "无效选项不可覆盖当前配置");
  ok &= Check(preset.SetRelayChoice(false, 2) == 0 &&
              ConfigCenter(path).GetTurnMode() == Relay::AUTO_UDP_TCP && !preset.IsForceRelay(),
              "关闭强制中继后应恢复自动选路");
  for (const auto* invalid : {"", "bad server host"}) {
    std::ofstream(path) << "[Settings]\nconnection_mode=id\nenable_ip_direct=false\nip_direct_only=false\n"
                           "enable_self_hosted=true\nsignal_server_port=9099\nsignal_server_host=" << invalid << '\n';
    ConfigCenter broken(path);
    ok &= Check(IsPaused(broken) && !broken.IsSelfHosted() && broken.SetSelfHosted(true) != 0,
                "空白或格式错误的服务器设置不得启用 ID");
  }
  return ok;
}
}

int main() {
  const auto directory = std::filesystem::temp_directory_path() /
      ("qianlimu-network-" + std::to_string(std::chrono::steady_clock::now().time_since_epoch().count()));
  if (!std::filesystem::create_directory(directory)) return 1;
  const bool ok = CheckProxyDrafts() && Run(directory);
  std::filesystem::remove_all(directory);
  return ok ? 0 : 1;
}
