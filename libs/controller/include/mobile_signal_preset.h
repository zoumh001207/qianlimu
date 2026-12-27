#pragma once

#include <string>

namespace crossdesk::mobile_controller {

// 只有同步启用了正式信令校验的构建才可以展示内置服务入口。
std::string SignalServicePreset();

}
