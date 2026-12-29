#ifdef NDEBUG
#undef NDEBUG
#endif
#include <cassert>

#include "gui/features/file_transfer/transfer_activity.h"
#include "gui/features/file_transfer/transfer_notification_state.h"
#include "gui/features/file_transfer/transfer_progress.h"

using crossdesk::file_transfer::BatchBytes;
using crossdesk::file_transfer::DisplayProgress;
using crossdesk::file_transfer::DisplayProgressPercent;

int main() {
  using crossdesk::file_transfer::PendingTransfers;
  using crossdesk::file_transfer::TransferStatus;
  using crossdesk::file_transfer::MatchesTransferFilter;
  using crossdesk::file_transfer::TransferPeerLabel;
  const auto label = [](const char* id, const char* name) {
    return TransferPeerLabel(id, name, "远程设备");
  };
  assert(label("001002003", "书房电脑") == "001 002 003 · 书房电脑");
  assert(label("001002003", "书房电脑") != label("001002004", "书房电脑"));
  assert(label("001002003", "001 002 003") == "001 002 003");
  assert(label("001002003", "001002003") == "001 002 003");
  assert(label("001002003", "") == "001 002 003");
  assert(label("lan-001002003", "") == "远程设备");
  assert(label("001002003@session", "001002003@session") == "远程设备");
  assert(label("01234567A", "会议室") == "会议室");
  assert(label("", "") == "远程设备");
  // 所有状态恰好落在一个具体分类内。取消尚未回执时不能提前归为中断。
  for (auto status : {TransferStatus::Queued, TransferStatus::Sending, TransferStatus::Completed,
                      TransferStatus::Failed, TransferStatus::Receiving, TransferStatus::Cancelling,
                      TransferStatus::Cancelled}) {
    assert(MatchesTransferFilter(status, 0));
    assert(!MatchesTransferFilter(status, -1));
    assert(!MatchesTransferFilter(status, 4));
    const int expected = status == TransferStatus::Completed ? 2
        : (status == TransferStatus::Failed || status == TransferStatus::Cancelled) ? 3 : 1;
    for (int index = 1; index <= 3; ++index)
      assert(MatchesTransferFilter(status, index) == (index == expected));
  }
  // 只有仍在收发、排队或等待取消的任务，才影响这一条会话。
  for (auto status : {TransferStatus::Queued, TransferStatus::Sending, TransferStatus::Receiving,
                      TransferStatus::Cancelling}) {
    PendingTransfers pending;
    pending.Observe("office", status);
    pending.Observe("office", status);
    assert(pending.Affects("office", "device-a"));
    assert(!pending.Affects("home", "device-a"));
    assert(!pending.Affects("home", "office"));
  }
  PendingTransfers pending;
  for (auto status : {TransferStatus::Completed, TransferStatus::Failed, TransferStatus::Cancelled})
    pending.Observe("office", status);
  pending.Observe("", TransferStatus::Sending);
  pending.QueueBatch("");
  assert(!pending.Affects("office", "device-a") && !pending.Affects("", ""));
  // 批量发送有时先取得设备记录，后建立实际会话。
  pending.QueueBatch("device-a");
  assert(pending.Affects("office", "device-a") && pending.Affects("device-a", "other"));
  assert(!pending.Affects("home", "device-b"));

  // 打开通知时，多个同设备任务可直达目录，多个设备只能打开总览。
  crossdesk::transfer_notification::Destinations targets;
  assert(targets.SinglePeer().empty() && !targets.Multiple());
  targets.Add("office");
  targets.Add("office");
  assert(targets.Count() == 1 && targets.SinglePeer() == "office");
  targets.Add("home");
  assert(targets.Multiple() && targets.Count() == 2 && targets.SinglePeer().empty());
  targets = {};
  targets.Add("home");
  assert(!targets.Multiple() && targets.SinglePeer() == "home");

  using crossdesk::file_transfer::CanStopOutgoing;
  assert(CanStopOutgoing(TransferStatus::Queued, false, false, 0, 0));
  assert(CanStopOutgoing(TransferStatus::Sending, false, false, 99, 100));
  assert(!CanStopOutgoing(TransferStatus::Sending, false, false, 100, 100));
  assert(!CanStopOutgoing(TransferStatus::Queued, true, false, 0, 100));
  assert(!CanStopOutgoing(TransferStatus::Queued, false, true, 0, 100));
  assert(!CanStopOutgoing(TransferStatus::Sending, false, true, 0, 100));
  for (auto status : {TransferStatus::Receiving, TransferStatus::Completed, TransferStatus::Failed,
                      TransferStatus::Cancelling, TransferStatus::Cancelled})
    assert(!CanStopOutgoing(status, false, false, 10, 100));

  using crossdesk::file_transfer::CanCancelBrowserTask;
  assert(CanCancelBrowserTask(TransferStatus::Queued, true, false, 0, 0));
  assert(CanCancelBrowserTask(TransferStatus::Receiving, true, false, 1, 2));
  assert(!CanCancelBrowserTask(TransferStatus::Receiving, true, false, 2, 2));
  assert(!CanCancelBrowserTask(TransferStatus::Receiving, true, true, 1, 2));
  assert(!CanCancelBrowserTask(TransferStatus::Cancelled, true, false, 1, 2));
  assert(!CanCancelBrowserTask(TransferStatus::Sending, false, false, 2, 2));
  assert(CanCancelBrowserTask(TransferStatus::Sending, false, false, 1, 2));
  using crossdesk::file_transfer::WaitingForResult;
  // 已经显示为 99% 的文件，可能仍在传最后几字节，不能只凭展示比例判断。
  for (auto status : {TransferStatus::Sending, TransferStatus::Receiving}) {
    assert(!WaitingForResult(status, 99, 100, false));
    assert(!WaitingForResult(status, UINT64_MAX - 1, UINT64_MAX, false));
    assert(WaitingForResult(status, 100, 100, false));
    assert(WaitingForResult(status, UINT64_MAX, UINT64_MAX, false));
    assert(!WaitingForResult(status, 0, 0, false));
    assert(!WaitingForResult(status, 101, 100, false));
    assert(!WaitingForResult(status, 100, 100, true));
  }
  for (auto status : {TransferStatus::Queued, TransferStatus::Completed, TransferStatus::Failed,
                      TransferStatus::Cancelling, TransferStatus::Cancelled})
    assert(!WaitingForResult(status, 100, 100, false));

  // 空文件也要收到成功结果才能完成。未确认、取消、写入失败均不能显示 100%。
  assert(DisplayProgress(0, 0, false) == 0.f);
  assert(DisplayProgressPercent(0, 0, false) == 0);
  assert(DisplayProgress(0, 0, true) == 1.f);
  assert(DisplayProgressPercent(0, 0, true) == 100);
  assert(DisplayProgress(100, 100, false) == .99f);
  assert(DisplayProgressPercent(100, 100, false) == 99);
  assert(DisplayProgressPercent(101, 100, false) == 99);
  assert(DisplayProgressPercent(100, 100, true) == 100);

  // 不经单精度浮点数截断整数百分比，大文件只剩最后一个字节时也不能显示完成。
  for (int percent = 0; percent < 100; ++percent) {
    assert(DisplayProgressPercent(percent, 100, false) == percent);
  }
  assert(DisplayProgressPercent(UINT64_MAX - 1, UINT64_MAX, false) == 99);
  assert(DisplayProgressPercent(UINT64_MAX / 2, UINT64_MAX - 1, false) == 50);
  assert(DisplayProgress(UINT64_MAX - 1, UINT64_MAX, false) <= .99f);

  // 等待后续清单时先使用扫描总量，全部文件到齐后用实际总量，包括文件缩小为零。
  BatchBytes shrunk;
  shrunk.Add(40, 30);
  assert(shrunk.Total(2, 110) == 110);
  shrunk.Add(0, 0);
  assert(shrunk.count == 2 && shrunk.Total(2, 110) == 40 && shrunk.sent == 30);
  assert(DisplayProgressPercent(shrunk.sent, shrunk.Total(2, 110), false) == 75);
  BatchBytes grown;
  grown.Add(120, 110);
  assert(grown.Total(2, 100) == 120);
  grown.Add(20, 0);
  assert(grown.Total(2, 100) == 140 && grown.sent == 110);
  assert(grown.Total(0, 0) == 140);

  // 多个超大文件的合计数值不得回绕。
  BatchBytes large;
  large.Add(UINT64_MAX - 10, UINT64_MAX - 20);
  large.Add(50, 30);
  assert(large.Total(2, 0) == UINT64_MAX && large.sent == UINT64_MAX);
}
