#pragma once

#include <algorithm>
#include <initializer_list>
#include <string>
#include <string_view>
#include <vector>

namespace crossdesk::search {

// 仅用于本地查找。不能用搜索结果替换设备码、口令或提交给服务端的原始值。
inline std::string NormalizeWords(std::string_view input) {
  std::string result;
  result.reserve(input.size());
  bool space = false;
  while (!input.empty()) {
    unsigned char c = input.front();
    std::size_t size = 1;
    const auto third = input.size() >= 3 ? static_cast<unsigned char>(input[2]) : 0;
    if (input.starts_with("\xc2\xa0")) {
      c = ' ';
      size = 2;
    } else if (input.starts_with("\xe3\x80\x80") ||
               (input.starts_with("\xe2\x80") &&
                ((third >= 0x80 && third <= 0x8a) || third == 0xaf))) {
      c = ' ';
      size = 3;
    } else if (input.starts_with("\xe2\x80") && third >= 0x90 && third <= 0x94) {
      // 从网页或聊天软件粘贴时，分隔符可能是不换行连字符或短横线。
      c = '-';
      size = 3;
    } else if (input.starts_with("\xef\xbc") && third >= 0x81 && third <= 0xbf) {
      // 全角 ASCII 的范围为 U+FF01 至 U+FF5E，跨越两个不同的 UTF-8 前缀。
      c = static_cast<unsigned char>(third - 0x81 + '!');
      size = 3;
    } else if (input.starts_with("\xef\xbd") && third >= 0x80 && third <= 0x9e) {
      c = static_cast<unsigned char>(third - 0x80 + 0x60);
      size = 3;
    }
    input.remove_prefix(size);
    if (c == ' ' || (c >= '\t' && c <= '\r')) {
      space = !result.empty();
      continue;
    }
    if (space) result.push_back(' ');
    space = false;
    result.push_back(static_cast<char>(c >= 'A' && c <= 'Z' ? c + 'a' - 'A' : c));
  }
  return result;
}

// 名称已折叠大小写和全角字符。数字段按数值比较，不转换成可能溢出的整数。
inline int CompareNames(std::string_view a, std::string_view b) {
  const auto number = [](std::string_view& text) {
    auto digits = text.substr(0, text.find_first_not_of("0123456789"));
    text.remove_prefix(digits.size());
    while (!digits.empty() && digits.front() == '0') digits.remove_prefix(1);
    return digits;
  };
  while (!a.empty() && !b.empty()) {
    if (a.front() >= '0' && a.front() <= '9' && b.front() >= '0' && b.front() <= '9') {
      const auto left = number(a);
      const auto right = number(b);
      if (left.size() != right.size()) return left.size() < right.size() ? -1 : 1;
      if (left != right) return left.compare(right);
    } else {
      if (a.front() != b.front()) return static_cast<unsigned char>(a.front()) - static_cast<unsigned char>(b.front());
      a.remove_prefix(1);
      b.remove_prefix(1);
    }
  }
  return a.size() == b.size() ? 0 : a.empty() ? -1 : 1;
}

// 已登录设备只传展示名和平台，连接记录另外传设备码、备注和分组。
class DeviceQuery {
 public:
  using Normalize = std::string (*)(std::string_view);

  explicit DeviceQuery(std::string_view query, Normalize normalize = search::NormalizeWords)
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

  bool MatchesTransfer(std::string_view file, std::string_view peer, std::string_view device_id) const {
    // 只有九位设备码可作数字检索。传输层的临时标识、文件路径和凭据均不参与匹配。
    if (device_id.size() != 9 || device_id.find_first_not_of("0123456789") != std::string_view::npos)
      device_id = {};
    return MatchesFields(device_id, {file, peer});
  }

  bool MatchesComputer(std::string_view label, std::string_view platform) const {
    return MatchesFields({}, {label, platform});
  }

 protected:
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

 private:
  struct Term {
    std::string text;
    std::string code;
  };

  Normalize normalize_;
  std::vector<Term> terms_;
};

}
