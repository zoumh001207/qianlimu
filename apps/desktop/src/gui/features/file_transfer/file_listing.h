#pragma once

#include <algorithm>
#include <cstdint>
#include <optional>
#include <set>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include "crossdesk_ui.h"
#include "ui/ui_search.h"

namespace crossdesk::file_listing {

enum class SortColumn { Name, Modified, Size };

struct Entry {
  ui::BrowserEntry row;
  std::string modified;
  uint64_t bytes = 0;
  std::optional<int64_t> modified_ms;
  // 目录数据到达时计算一次。显示、选择与传输始终使用原始名称和路径。
  std::string name_key = ui_localization::SearchWords(row.name);
};

inline void Sort(std::vector<Entry>& entries, SortColumn column, bool descending) {
  // 旧版可能只返回日期文本。同一批数据统一比较依据，避免混用两种时间精度破坏传递性。
  const bool timestamps = column == SortColumn::Modified &&
      std::none_of(entries.begin(), entries.end(), [](const Entry& e) {
        return !e.modified_ms && !e.modified.empty();
      });
  std::sort(entries.begin(), entries.end(), [&](const Entry& a, const Entry& b) {
    // 升降序都把目录放在前面，未知时间放在同类的最后。
    if (a.row.directory != b.row.directory) return a.row.directory;
    int order = 0;
    if (column == SortColumn::Modified) {
      const bool a_known = a.modified_ms.has_value() || !a.modified.empty();
      const bool b_known = b.modified_ms.has_value() || !b.modified.empty();
      if (a_known != b_known) return a_known;
      if (timestamps)
        order = a.modified_ms < b.modified_ms ? -1 : a.modified_ms > b.modified_ms ? 1 : 0;
      else order = a.modified.compare(b.modified);
    } else if (column == SortColumn::Size && !a.row.directory) {
      order = a.bytes < b.bytes ? -1 : a.bytes > b.bytes ? 1 : 0;
    }
    if (!order) order = search::CompareNames(a.name_key, b.name_key);
    if (!order) order = std::string_view(a.row.name).compare(std::string_view(b.row.name));
    if (!order) order = std::string_view(a.row.path).compare(std::string_view(b.row.path));
    return descending ? order > 0 : order < 0;
  });
}

struct VisibleFiles {
  std::vector<ui::BrowserEntry> rows;
  std::size_t selectable = 0;
  std::size_t total = 0;
};

inline VisibleFiles Filter(const std::vector<Entry>& entries, bool show_hidden,
                           std::string_view filter, std::set<std::string>& selected) {
  VisibleFiles result;
  result.rows.reserve(entries.size());
  const auto key = ui_localization::SearchWords(filter);
  std::set<std::string> retained;
  for (const auto& item : entries) {
    if (!show_hidden && std::string_view(item.row.name).starts_with('.')) continue;
    ++result.total;
    if (item.name_key.find(key) == std::string::npos) continue;
    auto& row = result.rows.emplace_back(item.row);
    row.selected = false;
    if (row.link) continue;
    ++result.selectable;
    if (selected.empty()) continue;
    auto path = std::string(row.path);
    if (selected.count(path)) {
      retained.insert(std::move(path));
      row.selected = true;
    }
  }
  // 清空筛选时不能复活已隐藏的勾选，避免将当前看不见的文件加入发送队列。
  selected.swap(retained);
  return result;
}

}
