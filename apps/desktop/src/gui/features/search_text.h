#pragma once

#include <string>
#include <string_view>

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

}
