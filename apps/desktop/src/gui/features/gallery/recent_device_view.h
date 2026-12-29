#pragma once

#include <algorithm>
#include <initializer_list>
#include <optional>
#include <string>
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
  using Normalize = std::string (*)(std::string_view);

  explicit DeviceSearch(std::string_view query, Normalize normalize = search::NormalizeWords)
      : normalize_(normalize) {
    const auto normalized = normalize_(query);
    std::string_view pending = normalized;
    bool in_code = false;
    while (!pending.empty()) {
      const auto space = pending.find(' ');
      const auto word = pending.substr(0, space);
      const bool number = word.find_first_not_of("0123456789-") == std::string_view::npos;
      // 相邻的数字段属于同一个设备码，不能把 123 789 当成两个独立片段。
      if (!number || !in_code) terms_.emplace_back();
      auto& term = terms_.back();
      term.text.append(word);
      if (number) {
        for (char c : word) if (c != '-') term.code.push_back(c);
      }
      in_code = number;
      if (space == std::string_view::npos) break;
      pending.remove_prefix(space + 1);
    }
  }

  bool Matches(const Thumbnail::RecentConnection& device, const std::string& display_name,
               const std::string& groups) const {
    if (terms_.empty()) return true;
    // 被控记录只允许用对方的设备码查找，不索引内部记录键、凭据或主控分组。
    const bool incoming = !device.controller_id.empty();
    const auto& id = incoming ? device.controller_id : device.remote_id;
    const std::string_view host = device.remote_host_name;
    return MatchesFields(id, {display_name, host == "unknown" ? "" : host,
                              device.platform == HostPlatform::Unknown ? "" : HostPlatformName(device.platform),
                              incoming ? std::string_view{} : std::string_view(groups)});
  }

  bool MatchesComputer(std::string_view label, std::string_view platform) const {
    return MatchesFields({}, {label, platform});
  }

 private:
  struct Term {
    std::string text;
    std::string code;
  };

  bool MatchesFields(std::string_view id, std::initializer_list<std::string_view> fields) const {
    if (terms_.empty()) return true;
    // 一个关键词必须完整命中同一字段，不同词可以分布在名称、系统、分组和设备码中。
    std::string text;
    for (const auto field : fields) {
      if (field.empty()) continue;
      auto value = normalize_(field);
      std::erase(value, ' ');
      text.append(value).push_back('\n');
    }
    return std::all_of(terms_.begin(), terms_.end(), [&](const auto& term) {
      return (!term.code.empty() && id.find(term.code) != std::string_view::npos) ||
             text.find(term.text) != std::string::npos;
    });
  }

  Normalize normalize_;
  std::vector<Term> terms_;
};

}
