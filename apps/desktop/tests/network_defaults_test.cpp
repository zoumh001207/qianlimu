#include "config_center.h"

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

bool IsDirectOnly(const ConfigCenter& config) {
  return config.IsIpDirectOnly() && config.IsIpDirectEnabled() &&
         config.GetConnectionMode() == Mode::DIRECT_IP && config.GetDefaultServerHost().empty();
}

bool Check(bool ok, const char* message) {
  if (!ok) std::cerr << message << '\n';
  return ok;
}

bool Run(const std::filesystem::path& directory) {
  // 仅使用独立临时配置和保留测试域名，全程不发起网络连接。
  const auto path = directory / "config.ini";
  ConfigCenter config(path);
  bool ok = Check(IsDirectOnly(config) && !config.IsSelfHosted() && config.GetSignalServerHost().empty(),
                  "首次启动应仅允许 IP 直连");
  ok &= Check(config.SetNetworkAccess(true, false) != 0 && config.SetNetworkAccess(false, false) != 0 &&
              config.SetConnectionMode(Mode::DEVICE_ID) != 0 && config.SetSelfHosted(true) != 0,
              "没有自建地址时不得启用 ID");
  ok &= Check(config.MirrorHostIpPolicy(false, false) == 0 && IsDirectOnly(config),
              "服务端策略不得绕过本地地址校验");
  ok &= Check(config.SetServerEndpoint("wss://signal.example.test:9443/ws", 9099) == 0 &&
              config.GetSignalServerPort() == 9443 && config.SetSelfHosted(true) == 0 && IsDirectOnly(config),
              "保存自建地址不应自动启用 ID");
  ok &= Check(config.SetNetworkAccess(true, false) == 0 && config.SetConnectionMode(Mode::DEVICE_ID) == 0 &&
              config.SetSelfHosted(false) != 0, "显式切换后才允许 ID，清除设置前需先返回直连");
  ConfigCenter saved(path);
  ok &= Check(saved.IsSelfHosted() && !saved.IsIpDirectOnly() && saved.GetConnectionMode() == Mode::DEVICE_ID,
              "重新启动后应保留显式自建设置");
  ok &= Check(saved.SetNetworkAccess(true, true) == 0 && saved.SetSelfHosted(false) == 0 &&
              IsDirectOnly(ConfigCenter(path)), "关闭自建服务后需保持 IP 直连");
  auto snapshot = saved.ExportSharedHostConfig(false, false);
  ok &= Check(config.ApplySharedHostConfig(snapshot, nullptr, true) == 0 && IsDirectOnly(config),
              "导入未配置服务器的共享策略时应保持 IP 直连");
  // 内测包仅预填自建端点，首次启动、明确启用 ID、再切回直连要能完整往返。
  std::ofstream(path) << "[Settings]\nenable_ip_direct=true\nip_direct_only=true\nconnection_mode=ip\n"
                         "enable_self_hosted=true\nsignal_server_host=192.0.2.10\nsignal_server_port=19099\n";
  ConfigCenter preset(path);
  ok &= Check(preset.IsSelfHosted() && IsDirectOnly(preset) &&
              preset.GetSignalServerHost() == "192.0.2.10" && preset.GetSignalServerPort() == 19099,
              "预填内测地址时不得自动打开公网 ID 连接");
  ok &= Check(preset.SetNetworkAccess(true, false) == 0 && preset.SetConnectionMode(Mode::DEVICE_ID) == 0 &&
              !ConfigCenter(path).IsIpDirectOnly(), "用户选择 ID 后应可使用预填地址");
  ok &= Check(preset.SetNetworkAccess(true, true) == 0 && IsDirectOnly(ConfigCenter(path)) &&
              ConfigCenter(path).IsSelfHosted(), "切回局域网后应停用 ID，保留用户选择的服务器");
  using Relay = ConfigCenter::TURN_MODE;
  ok &= Check(preset.SetTurnMode(Relay::DISABLED) == 0 && preset.SetRelayChoice(false, 1) == 0 &&
              ConfigCenter(path).GetTurnMode() == Relay::DISABLED, "保存其他设置时应保留原有禁用策略");
  const Relay transports[] = {Relay::FORCE_UDP_TCP, Relay::FORCE_TCP, Relay::FORCE_UDP};
  for (int index = 0; index < 3; ++index) {
    ok &= Check(preset.SetRelayChoice(true, index) == 0, "选择中继传输失败");
    ConfigCenter reloaded(path);
    ok &= Check(reloaded.IsForceRelay() && reloaded.GetRelayTransportIndex() == index &&
                reloaded.GetTurnMode() == transports[index] && IsDirectOnly(reloaded),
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
    ok &= Check(IsDirectOnly(broken) && !broken.IsSelfHosted() && broken.SetSelfHosted(true) != 0,
                "空白或格式错误的服务器设置不得启用 ID");
  }
  return ok;
}
}

int main() {
  const auto directory = std::filesystem::temp_directory_path() /
      ("qianlimu-network-" + std::to_string(std::chrono::steady_clock::now().time_since_epoch().count()));
  if (!std::filesystem::create_directory(directory)) return 1;
  const bool ok = Run(directory);
  std::filesystem::remove_all(directory);
  return ok ? 0 : 1;
}
