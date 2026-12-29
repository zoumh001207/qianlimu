#pragma once

#include <string>
#include <string_view>

namespace crossdesk::gallery {

// 设备码输入与实际拨号只消除空白、转换全角数字，其他字符交给连接校验处理。
inline std::string NormalizeDeviceCode(std::string_view input) {
  std::string result;
  result.reserve(input.size());
  for (std::size_t i = 0; i < input.size();) {
    const auto ch = static_cast<unsigned char>(input[i]);
    if (ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n') {
      ++i;
      continue;
    }
    if (i + 2 < input.size() && ch == 0xEF &&
        static_cast<unsigned char>(input[i + 1]) == 0xBC &&
        static_cast<unsigned char>(input[i + 2]) >= 0x90 &&
        static_cast<unsigned char>(input[i + 2]) <= 0x99) {
      result += char('0' + static_cast<unsigned char>(input[i + 2]) - 0x90);
      i += 3;
    } else if (input.compare(i, 3, "\xe3\x80\x80") == 0)
      i += 3;
    else
      result += input[i++];
  }
  return result;
}

inline std::string FormatDeviceCodeInput(std::string_view input) {
  // 格式化只处理分组。含点号、域名或多余数字的文本保留原样，不能截成另一台电脑的设备码。
  std::string digits = NormalizeDeviceCode(input);
  if (digits.size() > 9 || digits.find_first_not_of("0123456789") != std::string::npos)
    return std::string(input);
  if (digits.size() > 3) {
    digits.insert(3, " ");
  }
  if (digits.size() > 7) {
    digits.insert(7, " ");
  }
  return digits;
}

}
