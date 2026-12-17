/*
 * @Author: DI JUNKUN
 * @Date: 2026-09-04
 * Copyright (c) 2026 by DI JUNKUN, All Rights Reserved.
 */

#ifndef _WINDOW_GEOMETRY_H_
#define _WINDOW_GEOMETRY_H_

#include <algorithm>
#include <cmath>
#include <cstdlib>

namespace crossdesk::window_geometry {

struct PhysicalRect {
  int x = 0;
  int y = 0;
  int width = 0;
  int height = 0;
};

struct PhysicalSize {
  int width = 0;
  int height = 0;
};

struct PhysicalPosition {
  int x = 0;
  int y = 0;
};

// 原生窗口创建前 Slint 还没有收到系统 DPI。先用目标屏幕的倍率，并尊重显式缩放设置。
inline float InitialDisplayScale(float system_scale, const char* override_value) {
  if (override_value && *override_value) {
    char* end = nullptr;
    const float value = std::strtof(override_value, &end);
    if (end != override_value && *end == '\0' && std::isfinite(value) && value >= 1.0f) return value;
  }
  return std::isfinite(system_scale) ? std::max(1.0f, system_scale) : 1.0f;
}

struct WorkspaceDisplay {
  float width, height, usable_width, usable_height;
};

// 首屏按完整屏幕选布局，最终窗口不能超出扣除任务栏后的工作区。
inline WorkspaceDisplay LogicalDisplay(PhysicalSize display, PhysicalSize usable, float scale) {
  scale = std::max(1.0f, scale);
  return {std::round(display.width / scale), std::round(display.height / scale),
          std::floor(usable.width / scale), std::floor(usable.height / scale)};
}

// 预览里的远程画面用 16:10 窗口，实际视频仍按被控端的比例等比缩放。
struct LogicalSessionSize {
  int width, height;
};

constexpr LogicalSessionSize InitialSessionSize(int width, int height,
                                                int usable_width, int usable_height) {
  const int padding = std::clamp(width, 480, 1440);
  const int target = (width * 10 - padding + 5) / 10;
  const int client_width = std::clamp(target, 640, std::clamp(usable_width - 24, 640, 1250));
  const int client_height = std::clamp(
      std::max(475, std::min((client_width * 5 + 4) / 8, height - (height <= 805 ? 127 : 136))),
      360, std::max(360, usable_height - 42));
  return {client_width, client_height};
}

constexpr PhysicalPosition CenteredPosition(const PhysicalRect& bounds,
                                            const PhysicalSize& size) {
  return {
      bounds.x + (bounds.width - std::min(bounds.width, size.width)) / 2,
      bounds.y + (bounds.height - std::min(bounds.height, size.height)) / 2,
  };
}

constexpr PhysicalPosition BottomRightPosition(const PhysicalRect& bounds,
                                               const PhysicalSize& size) {
  return {
      bounds.x + std::max(0, bounds.width - size.width),
      bounds.y + std::max(0, bounds.height - size.height),
  };
}

}  // namespace crossdesk::window_geometry

#endif