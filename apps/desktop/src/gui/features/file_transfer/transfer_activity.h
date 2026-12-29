#ifndef CROSSDESK_GUI_TRANSFER_ACTIVITY_H_
#define CROSSDESK_GUI_TRANSFER_ACTIVITY_H_

#include <set>
#include <string>

namespace crossdesk::file_transfer {

enum class TransferStatus { Queued, Sending, Completed, Failed, Receiving, Cancelling, Cancelled };

// 普通任务属于一条会话。设备批量发送在建立会话前即可入队，断开时也会按设备记录取消。
class PendingTransfers {
 public:
  void Observe(const std::string& remote, TransferStatus status) {
    if (remote.empty()) return;
    if (status == TransferStatus::Queued || status == TransferStatus::Sending ||
        status == TransferStatus::Receiving || status == TransferStatus::Cancelling)
      sessions_.insert(remote);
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
