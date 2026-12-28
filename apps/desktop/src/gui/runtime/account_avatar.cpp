#include "account_avatar.h"

#include "thumbnail/stb_image.h"
#include "thumbnail/stb_image_write.h"
#include <libyuv.h>
#include <openssl/evp.h>

#include <algorithm>
#include <array>
#include <cstring>
#include <fstream>
#include <memory>
#include <span>
#include <vector>

namespace crossdesk {
namespace {
constexpr int kSize = 96;
constexpr int kMaxEncoded = 16000;
using Bitmap = std::unique_ptr<stbi_uc, decltype(&stbi_image_free)>;
using Bytes = std::span<const unsigned char>;
using Square = std::array<unsigned char, kSize * kSize * 4>;

// 只读主图目录内联的方向值，不跟随缩略图或其他元数据指针。
int TiffOrientation(Bytes data) {
  if (data.size() < 8 || data[0] != data[1] || (data[0] != 'I' && data[0] != 'M')) return 1;
  const bool little = data[0] == 'I';
  const auto word = [&](size_t pos) -> unsigned {
    return little ? (data[pos + 1] << 8) | data[pos] : (data[pos] << 8) | data[pos + 1];
  };
  const auto number = [&](size_t pos) {
    return (word(pos + (little ? 2 : 0)) << 16) | word(pos + (little ? 0 : 2));
  };
  const size_t offset = number(4);
  if (word(2) != 42 || offset < 8 || offset > data.size() - 2) return 1;
  const size_t count = word(offset);
  if (count > (data.size() - offset - 2) / 12) return 1;
  for (size_t i = 0; i < count; ++i) {
    const size_t entry = offset + 2 + 12 * i;
    if (word(entry) != 0x0112) continue;
    if (word(entry + 2) != 3 || number(entry + 4) != 1) return 1;
    const auto orientation = word(entry + 8);
    return orientation >= 1 && orientation <= 8 ? static_cast<int>(orientation) : 1;
  }
  return 1;
}

int JpegOrientation(Bytes bytes) {
  if (bytes.size() < 2 || bytes[0] != 0xff || bytes[1] != 0xd8) return 1;
  // 只检查扫描数据之前的 JPEG 段，损坏或缺失的 EXIF 按原方向显示。
  size_t pos = 2;
  while (pos < bytes.size() && bytes[pos] == 0xff) {
    while (pos < bytes.size() && bytes[pos] == 0xff) ++pos;
    if (pos == bytes.size()) break;
    const auto marker = bytes[pos++];
    if (marker == 0xda || marker == 0xd9 || bytes.size() - pos < 2) break;
    const size_t size = (bytes[pos] << 8) | bytes[pos + 1];
    if (size < 2 || size > bytes.size() - pos) break;
    if (marker == 0xe1 && size >= 8 && std::memcmp(bytes.data() + pos + 2, "Exif\0\0", 6) == 0)
      return TiffOrientation(bytes.subspan(pos + 8, size - 8));
    pos += size;
  }
  return 1;
}

void OrientSquare(Square& pixels, int orientation) {
  if (orientation == 1) return;
  // 在小尺寸正方形上执行转置和镜像，避免复制整张原图。导出的 JPEG 不携带 EXIF。
  const auto source = pixels;
  for (int y = 0; y < kSize; ++y) {
    for (int x = 0; x < kSize; ++x) {
      int dx = orientation >= 5 ? y : x;
      int dy = orientation >= 5 ? x : y;
      if (orientation == 2 || orientation == 3 || orientation == 6 || orientation == 7) dx = kSize - 1 - dx;
      if (orientation == 3 || orientation == 4 || orientation == 7 || orientation == 8) dy = kSize - 1 - dy;
      std::memcpy(&pixels[4 * (dy * kSize + dx)], &source[4 * (y * kSize + x)], 4);
    }
  }
}

Bitmap ReadBitmap(const std::vector<unsigned char>& bytes, int& width, int& height, bool thumbnail) {
  int channels = 0;
  const auto n = static_cast<int>(bytes.size());
  if (!stbi_info_from_memory(bytes.data(), n, &width, &height, &channels) ||
      width < 1 || height < 1 || width > 8192 || height > 8192 || width * height > 24000000 ||
      (thumbnail && (width != kSize || height != kSize))) return {nullptr, stbi_image_free};
  return {stbi_load_from_memory(bytes.data(), n, &width, &height, &channels, 4), stbi_image_free};
}
}

std::string EncodeAccountAvatar(const std::filesystem::path& path) {
  std::ifstream file(path, std::ios::binary | std::ios::ate);
  const auto size = file.tellg();
  if (size < 8 || size > 12 * 1024 * 1024) return {};
  std::vector<unsigned char> input(static_cast<size_t>(size));
  if (!file.seekg(0).read(reinterpret_cast<char*>(input.data()), size)) return {};
  if (!(input[0] == 0xff && input[1] == 0xd8) &&
      !(input[0] == 0x89 && input[1] == 'P' && input[2] == 'N' && input[3] == 'G')) return {};
  int width, height;
  const auto image = ReadBitmap(input, width, height, false);
  if (!image) return {};
  const int side = std::min(width, height);
  const auto* center = image.get() + 4 * (((height - side) / 2) * width + (width - side) / 2);
  Square square{};
  if (libyuv::ARGBScale(center, width * 4, side, side, square.data(), kSize * 4,
                        kSize, kSize, libyuv::kFilterBox) != 0) return {};
  OrientSquare(square, JpegOrientation(input));
  // 透明像素用白底合成，避免转成 JPEG 后出现黑色边缘。
  for (size_t i = 0; i < square.size(); i += 4) {
    auto alpha = square[i + 3];
    for (int j = 0; j < 3; ++j) square[i + j] = 255 - (255 - square[i + j]) * alpha / 255;
  }
  std::vector<unsigned char> jpeg;
  auto append = [](void* dest, void* ptr, int count) {
    auto& data = *static_cast<std::vector<unsigned char>*>(dest);
    auto* first = static_cast<unsigned char*>(ptr);
    data.insert(data.end(), first, first + count);
  };
  if (!stbi_write_jpg_to_func(append, &jpeg, kSize, kSize, 4, square.data(), 84) ||
      jpeg.empty() || jpeg.size() > kMaxEncoded / 4 * 3) return {};
  std::string encoded(kMaxEncoded + 1, 0);
  const int bytes = EVP_EncodeBlock(reinterpret_cast<unsigned char*>(encoded.data()),
                                    jpeg.data(), static_cast<int>(jpeg.size()));
  if (bytes < 1 || bytes > kMaxEncoded) return {};
  encoded.resize(bytes);
  return encoded;
}

slint::Image DecodeAccountAvatar(const std::string& avatar) {
  if (!avatar.starts_with("/9j/") || avatar.size() > kMaxEncoded || avatar.size() % 4) return {};
  std::vector<unsigned char> data(avatar.size() / 4 * 3);
  const int length = EVP_DecodeBlock(data.data(), reinterpret_cast<const unsigned char*>(avatar.data()),
                                     static_cast<int>(avatar.size()));
  if (length <= 2) return {};
  data.resize(length);
  int width, height;
  const auto image = ReadBitmap(data, width, height, true);
  if (!image || width != kSize || height != kSize) return {};
  slint::SharedPixelBuffer<slint::Rgba8Pixel> pixels(kSize, kSize);
  std::memcpy(pixels.begin(), image.get(), kSize * kSize * 4);
  return slint::Image(std::move(pixels));
}
}
