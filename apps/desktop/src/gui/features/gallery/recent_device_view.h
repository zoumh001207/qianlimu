#pragma once

#include <algorithm>
#include <optional>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include "../search_text.h"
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
  void Order(std::vector<Row>& rows, int order = 0,
             search::DeviceQuery::Normalize normalize = search::NormalizeWords) const {
    if (history || rows.size() < 2) return;
    if (library && order == 1) {
      // 原记录按连接时间倒序排列，只有手动添加、从未连接过的设备应排到最后。
      std::stable_partition(rows.begin(), rows.end(), [](const auto& row) { return !row.saved_only; });
    } else if (library && order == 2) {
      // 每次刷新只对可见设备的名称做一次规范化，同名时保留原始顺序。
      struct NamedDevice { std::string key; Row row; };
      std::vector<NamedDevice> named;
      named.reserve(rows.size());
      for (auto& row : rows) named.push_back({normalize(row.display_name), std::move(row)});
      std::stable_sort(named.begin(), named.end(), [](const auto& a, const auto& b) {
        return search::CompareNames(a.key, b.key) < 0;
      });
      for (std::size_t i = 0; i < rows.size(); ++i) rows[i] = std::move(named[i].row);
    } else {
      // 首页和设备页默认将可用设备提前，保留各组内部的顺序。
      std::stable_partition(rows.begin(), rows.end(),
                            [](const auto& row) { return row.online || row.connected; });
    }
  }
};

class DeviceSearch final : public search::DeviceQuery {
 public:
  using search::DeviceQuery::DeviceQuery;

  bool Matches(const Thumbnail::RecentConnection& device, const std::string& display_name,
               const std::string& groups) const {
    // 被控记录只允许用对方的设备码查找，不索引内部记录键、凭据或主控分组。
    const bool incoming = !device.controller_id.empty();
    const auto& id = incoming ? device.controller_id : device.remote_id;
    const std::string_view host = device.remote_host_name;
    return MatchesFields(id, {display_name, host == "unknown" ? "" : host,
                              device.platform == HostPlatform::Unknown ? "" : HostPlatformName(device.platform),
                              incoming ? std::string_view{} : std::string_view(groups)});
  }
};

}
