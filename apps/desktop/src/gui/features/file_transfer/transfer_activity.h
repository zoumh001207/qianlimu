#ifndef CROSSDESK_GUI_TRANSFER_ACTIVITY_H_
#define CROSSDESK_GUI_TRANSFER_ACTIVITY_H_

#include <set>
#include <string>
#include <string_view>

#include "../gallery/device_code.h"

namespace crossdesk::file_transfer {

enum class TransferStatus { Queued, Sending, Completed, Failed, Receiving, Cancelling, Cancelled };

// 待取消仍然占用会话。只有收到终态，才允许将它归入完成或需关注。
constexpr bool TransferNeedsReview(TransferStatus status) {
  return status == TransferStatus::Failed || status == TransferStatus::Cancelled;
}

constexpr bool TransferActive(TransferStatus status) {
  return status == TransferStatus::Queued || status == TransferStatus::Sending ||
         status == TransferStatus::Receiving || status == TransferStatus::Cancelling;
}

constexpr bool MatchesTransferFilter(TransferStatus status, int filter) {
  switch (filter) {
    case 0: return true;
    case 1: return TransferActive(status);
    case 2: return status == TransferStatus::Completed;
    case 3: return TransferNeedsReview(status);
    default: return false;
  }
}

// 同名电脑可以同时收发同名文件。把设备码放在长名称前面，窄窗口下仍能核对目标。
// 只有公开的九位设备码允许展示。内部会话键既不能作为名称，也不能拆取其中的数字。
inline std::string TransferPeerLabel(std::string_view remote, std::string_view name,
                                     std::string_view fallback) {
  if (remote.size() != 9 || remote.find_first_not_of("0123456789") != std::string_view::npos)
    return std::string(name.empty() || name == remote ? fallback : name);
  const auto code = gallery::FormatDeviceCodeInput(remote);
  if (name.empty() || name == remote || name == code) return code;
  return code + " · " + std::string(name);
}

// 普通任务属于一条会话。设备批量发送在建立会话前即可入队，断开时也会按设备记录取消。
class PendingTransfers {
 public:
  void Observe(const std::string& remote, TransferStatus status) {
    if (remote.empty()) return;
    if (TransferActive(status)) sessions_.insert(remote);
  }

  void QueueBatch(const std::string& device) {
    if (!device.empty()) batches_.insert(device);
  }

  bool Affects(const std::string& remote, const std::string& device) const {
    return sessions_.count(remote) || batches_.count(remote) || batches_.count(device);
  }

 private:
  std::set<std::string> sessions_;
  std::set<std::string> batches_;
};

}  // namespace crossdesk::file_transfer

#endif
