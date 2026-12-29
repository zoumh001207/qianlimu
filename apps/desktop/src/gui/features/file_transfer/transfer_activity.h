#ifndef CROSSDESK_GUI_TRANSFER_ACTIVITY_H_
#define CROSSDESK_GUI_TRANSFER_ACTIVITY_H_

#include <set>
#include <string>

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
