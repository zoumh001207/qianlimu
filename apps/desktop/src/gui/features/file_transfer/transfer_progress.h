#ifndef CROSSDESK_GUI_TRANSFER_PROGRESS_H_
#define CROSSDESK_GUI_TRANSFER_PROGRESS_H_

#include <algorithm>
#include <cstddef>
#include <cstdint>

#include "transfer_activity.h"

namespace crossdesk::file_transfer {

// 只有已知大小的单个文件可以从精确字节数判断。整组任务的总大小可能仍是预估值。
inline bool WaitingForResult(TransferStatus status, uint64_t sent, uint64_t total, bool batch) {
  return !batch && total != 0 && sent == total &&
         (status == TransferStatus::Sending || status == TransferStatus::Receiving);
}

// 工作台只能停止单个本机发送任务。排队的任务尚未开始，正在等待回执时不能承诺撤回文件。
inline bool CanStopOutgoing(TransferStatus status, bool receiving, bool batch, uint64_t sent, uint64_t total) {
  if (receiving || batch) return false;
  return status == TransferStatus::Queued ||
         (status == TransferStatus::Sending && !WaitingForResult(status, sent, total, false));
}

// 文件管理器还支持取消下载，已收齐等待写入结果时也要隐藏取消入口。
inline bool CanCancelBrowserTask(TransferStatus status, bool receiving, bool batch, uint64_t sent, uint64_t total) {
  if (!receiving) return CanStopOutgoing(status, false, batch, sent, total);
  if (batch) return false;
  return status == TransferStatus::Queued ||
         (status == TransferStatus::Receiving && !WaitingForResult(status, sent, total, false));
}

// 字节已齐时，接收端仍可能因写入失败而拒绝文件。只有成功终态才显示 100%。
inline float DisplayProgress(uint64_t sent, uint64_t total, bool completed) {
  if (completed) return 1.f;
  if (!total) return 0.f;
  return (std::min)(0.99f, static_cast<float>(static_cast<double>(sent) / total));
}

// 不从进度条的单精度值反推百分比，避免 29% 显示成 28%。
inline int DisplayProgressPercent(uint64_t sent, uint64_t total, bool completed) {
  if (completed) return 100;
  if (!total) return 0;
  if (sent >= total) return 99;
  if (sent <= UINT64_MAX / 100) return static_cast<int>(sent * 100 / total);
  return (std::min)(99, static_cast<int>(static_cast<double>(sent) * 100 / total));
}

// 扫描和实际打开文件之间可能隔着整个队列。收齐子项后使用当前大小，
// 清单尚不完整时保留预估总量，且总量不得低于已知文件的大小之和。
struct BatchBytes {
  size_t count = 0;
  uint64_t total = 0;
  uint64_t sent = 0;

  void Add(uint64_t file_size, uint64_t transferred) {
    ++count;
    total += (std::min)(UINT64_MAX - total, (std::max)(file_size, transferred));
    sent += (std::min)(UINT64_MAX - sent, transferred);
  }

  uint64_t Total(size_t planned_files, uint64_t planned_bytes) const {
    return count >= planned_files ? total : (std::max)(total, planned_bytes);
  }
};

}

#endif
