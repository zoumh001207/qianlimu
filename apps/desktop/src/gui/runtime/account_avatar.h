#pragma once

#include <slint.h>
#include <filesystem>
#include <string>

namespace crossdesk {
// 只发送裁剪后的头像，不上传原图、路径或相机信息。
std::string EncodeAccountAvatar(const std::filesystem::path& path);
slint::Image DecodeAccountAvatar(const std::string& avatar);
}
