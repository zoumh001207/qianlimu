/*
 * @Author: DI JUNKUN
 * @Date: 2026-11-05
 * Copyright (c) 2026 by DI JUNKUN, All Rights Reserved.
 */

#ifndef _TRANSFER_NOTIFICATION_STATE_H_
#define _TRANSFER_NOTIFICATION_STATE_H_

#include <cstddef>
#include <set>
#include <string>

namespace crossdesk::transfer_notification {

// 多个文件可以属于同一台设备。跨设备汇总时只能打开任务总览。
class Destinations {
 public:
  void Add(const std::string& peer) { peers_.insert(peer); }
  size_t Count() const { return peers_.size(); }
  bool Multiple() const { return Count() > 1; }
  std::string SinglePeer() const {
    return Count() == 1 ? *peers_.begin() : std::string{};
  }

 private:
  std::set<std::string> peers_;
};

struct Presentation {
  bool dismissed = false;
  bool result_seen = false;

  bool ShowNotification(bool browser_visible, bool result_presented) {
    // Hiding an active transfer is temporary. A result already presented in
    // the browser must not pop up again when that window closes.
    result_seen = result_seen || result_presented;
    return !dismissed && !result_seen && !browser_visible;
  }
};

}  // namespace crossdesk::transfer_notification

#endif
