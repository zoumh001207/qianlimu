#pragma once

#include <algorithm>
#include <optional>
#include <string>
#include <vector>

#include "gallery_workspace.h"

namespace crossdesk::gallery {

// 三个页面共用同一个模型，只有连接记录页可以使用方向、平台、收藏和分组筛选。
struct RecentDeviceView {
  RecentDeviceView(int page, bool controlled, int platform_filter, bool favorites)
      : library(page == 1),
        history(page == 2),
        incoming(history && controlled),
        platform(history ? platform_filter : 0),
        favorites_only(history && !incoming && favorites) {}

  const bool library;
  const bool history;
  const bool incoming;
  const int platform;
  const bool favorites_only;

  bool Includes(const Thumbnail::RecentConnection& device, const Workspace& workspace,
                const std::optional<std::string>& group) const {
    // 手动保存的设备要成功连接后才进入历史。旧直连记录留在原存储中。
    if ((device.saved_only && !library) || device.incoming_lan || !device.lan.address.empty() ||
        Thumbnail::IsLanRecordId(device.remote_id) || incoming != !device.controller_id.empty())
      return false;
    if (!history) return true;
    const auto system = device.platform;
    if (platform == 1 && system != HostPlatform::Windows && system != HostPlatform::Linux &&
        system != HostPlatform::MacOS) return false;
    if (platform == 2 && system != HostPlatform::Android && system != HostPlatform::IOS &&
        system != HostPlatform::HarmonyOS) return false;
    return incoming || ((!favorites_only || device.favorite) &&
                        workspace.MatchesGroup(device.remote_id, group));
  }

  template <typename Row>
  void Order(std::vector<Row>& rows) const {
    // 存储层已按连接时间倒序排列。只在首页和设备页将可用设备提前，保留组内顺序。
    if (!history) {
      std::stable_partition(rows.begin(), rows.end(),
                            [](const auto& row) { return row.online || row.connected; });
    }
  }
};

class DeviceSearch {
 public:
  explicit DeviceSearch(const std::string& query) : text_(Fold(query)), code_(text_) {
    // 仅搜索允许设备码带分隔符，不修改实际发起连接时使用的标识。
    if (code_.find_first_not_of("0123456789-") == std::string::npos)
      std::erase(code_, '-');
  }

  bool Matches(const Thumbnail::RecentConnection& device, const std::string& display_name,
               const std::string& groups) const {
    if (text_.empty()) return true;
    // 被控记录使用对方的设备码，不能用本地生成的记录键或主控设备分组匹配。
    const bool incoming = !device.controller_id.empty();
    const auto& id = incoming ? device.controller_id : device.remote_id;
    return (!code_.empty() && Fold(id).find(code_) != std::string::npos) ||
           Contains(display_name) ||
           (device.remote_host_name != "unknown" && Contains(device.remote_host_name)) ||
           (!incoming && Contains(groups));
  }

 private:
  static std::string Fold(const std::string& value) {
    auto folded = Workspace::NormalizeId(value);
    for (auto& c : folded)
      if (c >= 'A' && c <= 'Z') c += 'a' - 'A';
    return folded;
  }

  bool Contains(const std::string& value) const {
    return !value.empty() && Fold(value).find(text_) != std::string::npos;
  }

  std::string text_;
  std::string code_;
};

}
