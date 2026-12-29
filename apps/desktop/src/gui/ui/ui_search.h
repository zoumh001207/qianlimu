#pragma once

#include <slint.h>
#include <string>
#include <string_view>

#include "../features/search_text.h"

namespace crossdesk::ui_localization {

// 设备、设置、传输和目录共用大小写及全角规则。折叠结果只用于比对。
inline std::string SearchWords(std::string_view value) {
  return search::NormalizeWords(slint::SharedString(value).to_lowercase());
}

}
