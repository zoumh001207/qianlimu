package cn.crossdesk.mobile;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** 仅由主线程更新。前后台共用同一份内存记录，不持有界面、系统文档地址或账号凭据。 */
final class TransferHistory {
    private static final int HISTORY_LIMIT = 80;
    enum State { ACTIVE, SENT, RECEIVED, SAVING, SAVED, SAVE_FAILED, FAILED, INTERRUPTED, UNSAVED, UNKNOWN }

    static final class Entry {
        final String peer, name;
        final boolean sending;
        // 第一次收到进度的时间固定不变。收齐文件后改用回执时间，与保存选择器一致。
        final long startedAt = System.currentTimeMillis();
        double progress;
        State state;
        File cache;
        long receipt, receivedAt;

        Entry(String peer, String name, boolean sending) {
            this.peer = peer;
            this.name = name;
            this.sending = sending;
        }

        long recordedAt() { return receivedAt > 0 ? receivedAt : startedAt; }
        boolean completed() { return state == State.SENT || state == State.SAVED; }
        boolean active() { return state == State.ACTIVE || state == State.SAVING; }
        // 已收齐但未另存、保存结果未知和中断都要能找回，不能把它们显示成已完成。
        boolean needsReview() { return !active() && !completed(); }

        boolean matches(int tab) {
            return switch (tab) {
                case 0 -> true;
                case 1 -> active();
                case 2 -> completed();
                case 3 -> needsReview();
                default -> false;
            };
        }

        String status() {
            return switch (state) {
                case ACTIVE -> (int)(100 * progress) + "%";
                case SENT -> L10n.tr("已完成");
                case RECEIVED -> L10n.tr("已接收，请在断开前保存");
                case SAVING -> L10n.tr("保存") + "…";
                case SAVED -> L10n.tr("文件已保存");
                case SAVE_FAILED -> L10n.tr("文件保存失败，请重试");
                case FAILED -> L10n.tr(" 传输失败").trim();
                case INTERRUPTED -> L10n.tr("传输中断");
                case UNSAVED -> L10n.tr("未保存到本机");
                case UNKNOWN -> L10n.tr("保存结果未确认");
            };
        }

        String direction() { return L10n.tr(sending ? "发送 " : "接收 ").trim(); }
        String description() { return direction() + " " + name + " · " + status(); }
    }

    final List<Entry> rows = new ArrayList<>();
    String latest = "";
    private boolean preparingSend;
    private long lastReceipt;

    // 系统文件选择器返回后可能需要先从云盘读取。准备阶段独立于真实文件名和界面语言。
    void preparing() {
        preparingSend = true;
        latest = L10n.tr("正在读取所选文件…");
    }

    void clear() {
        lastReceipt = 0;
        preparingSend = false;
        rows.clear();
        latest = "";
    }

    private void trimHistory() {
        // 限制的是历史记录，不能淘汰仍在收发、等待另存或允许重试的文件。
        // 若全是待办，允许暂时超过上限，断开后再统一收缩。
        for (int i = rows.size() - 1; rows.size() > HISTORY_LIMIT && i >= 0; i--) {
            Entry row = rows.get(i);
            if (!row.active() && row.cache == null) rows.remove(i);
        }
    }

    void record(String peer, String name, double progress, boolean sending, File received) {
        if (name == null || name.isEmpty() || !Double.isFinite(progress)) return;
        if (sending) preparingSend = false;
        String label = SessionDocuments.safeName(name);
        Entry row = null;
        for (Entry candidate : rows) {
            if (candidate.state == State.ACTIVE && candidate.sending == sending
                    && candidate.peer.equals(peer) && candidate.name.equals(label)) {
                row = candidate;
                break;
            }
        }
        if (row == null) {
            row = new Entry(peer, label, sending);
            rows.add(0, row);
        }
        row.progress = progress;
        if (progress < 0) row.state = State.FAILED;
        else if (progress < 1) row.state = State.ACTIVE;
        else if (sending) row.state = State.SENT;
        else {
            // 协议确认接收完成只代表文件已到会话缓存，用户仍需另存到系统文档。
            row.cache = received;
            row.state = received == null ? State.FAILED : State.RECEIVED;
            if (received != null) {
                // 同名文件甚至可能在同一秒到达，序号必须跟随文件，另存其他项后不能重排。
                row.receipt = ++lastReceipt;
                row.receivedAt = System.currentTimeMillis();
            }
        }
        latest = row.description();
        trimHistory();
    }

    record Pending(int unsaved, boolean transferring, boolean saving) {
        String warning() {
            var lines = new ArrayList<String>(3);
            if (unsaved > 0) lines.add(L10n.format("有 {0} 个文件还未保存，断开后将丢失。", unsaved));
            if (saving) lines.add(L10n.tr("文件正在保存，立即断开可能导致保存失败。"));
            if (transferring) lines.add(L10n.tr("断开将中止正在传输的文件。"));
            return String.join("\n", lines);
        }
    }

    // 只统计当前会话仍有操作风险的记录。保存失败仍可重试，已保存或已断开的记录不再提示。
    Pending pending() {
        int unsaved = 0;
        boolean transferring = preparingSend, saving = false;
        for (Entry row : rows) {
            if (row.state == State.ACTIVE) transferring = true;
            else if (row.state == State.SAVING) saving = true;
            else if (row.cache != null) unsaved++;
        }
        return new Pending(unsaved, transferring, saving);
    }

    List<Entry> available() {
        List<Entry> files = new ArrayList<>();
        for (Entry row : rows) if (row.cache != null && row.state != State.SAVING) files.add(row);
        return files;
    }

    // 使用本次接收的独立缓存路径定位结果，不能按文件名回写到下一份同名文件。
    boolean beginSave(File file) {
        for (Entry row : rows) {
            if (file.equals(row.cache) && row.state != State.SAVING) {
                row.state = State.SAVING;
                latest = row.description();
                return true;
            }
        }
        return false;
    }

    boolean saved(File file, boolean success) {
        for (Entry row : rows) {
            if (file.equals(row.cache) && row.state == State.SAVING) {
                row.state = success ? State.SAVED : State.SAVE_FAILED;
                // 成功后退出待保存列表，过期的文件选择结果不能覆盖已经确认的保存状态。
                if (success) row.cache = null;
                latest = row.description();
                if (success) trimHistory();
                return true;
            }
        }
        return false;
    }

    void disconnect() {
        preparingSend = false;
        for (Entry row : rows) {
            if (row.state == State.ACTIVE) row.state = State.INTERRUPTED;
            else if (row.state == State.SAVING) row.state = State.UNKNOWN;
            else if (row.cache != null && row.state != State.SAVED) row.state = State.UNSAVED;
            row.cache = null;
        }
        trimHistory();
        latest = "";
    }
}
