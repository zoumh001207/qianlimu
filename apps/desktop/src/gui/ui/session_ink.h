#pragma once

#include "crossdesk_ui.h"

#include <algorithm>
#include <cmath>
#include <memory>
#include <string_view>
#include <vector>

namespace crossdesk::ui {

// 设备端没有标注协议。保留画笔、撤销和清除操作的全部状态在本机窗口内。
class SessionInk {
 public:
  std::shared_ptr<slint::VectorModel<SessionLine>> lines =
      std::make_shared<slint::VectorModel<SessionLine>>();

  void Plot(std::string_view command, float x, float y) {
    if (command == "clear") {
      strokes_.clear();
      lines->clear();
      return;
    }
    if (command == "undo") {
      if (strokes_.empty()) return;
      const auto offset = strokes_.back();
      strokes_.pop_back();
      while (lines->row_count() > offset) lines->erase(lines->row_count() - 1);
      return;
    }
    // 限制一次标注的绘制量，避免长时间拖动导致窗口占用持续增长。
    if (lines->row_count() >= 2048 || !std::isfinite(x) || !std::isfinite(y)) return;
    x = std::clamp(x, 0.0f, 1.0f);
    y = std::clamp(y, 0.0f, 1.0f);
    if (command == "begin") {
      strokes_.push_back(lines->row_count());
      last_x_ = x > .999f ? x - .001f : x + .001f;
      last_y_ = y;
    } else if (command != "line" || strokes_.empty() ||
               (std::abs(x - last_x_) < .0015f && std::abs(y - last_y_) < .002f)) {
      return;
    }
    SessionLine segment;
    segment.ax = last_x_;
    segment.ay = last_y_;
    segment.bx = x;
    segment.by = y;
    lines->push_back(segment);
    last_x_ = x;
    last_y_ = y;
  }

 private:
  std::vector<size_t> strokes_;
  float last_x_ = 0;
  float last_y_ = 0;
};
}
