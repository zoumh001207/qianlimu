package cn.crossdesk.mobile;

import android.os.SystemClock;
import android.text.format.DateFormat;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.function.Consumer;

import cn.crossdesk.mobile.MobileAccountClient.Computer;

/** 已登录账号的电脑列表。只更新受影响的设备行，避免定时同步重建输入框或打断键盘操作。 */
final class AccountComputerList {
    final LinearLayout view;
    private final MobileUi ui;
    private final Consumer<Computer> connect;
    private final AccountDeviceFilter filter;
    private final LinearLayout rows;
    private final TextView refresh;
    private final TextView totals;
    private final ArrayList<Card> cards = new ArrayList<>();
    private long nextExpiry = Long.MAX_VALUE;

    AccountComputerList(MobileUi ui, boolean standalone, Runnable reload, Consumer<Computer> connect) {
        this.ui = ui;
        this.connect = connect;
        view = ui.column();
        var title = ui.text(standalone ? "" : L10n.tr("我的电脑"), standalone ? 15 : 18, true);
        totals = standalone ? title : null;
        if (standalone) {
            title.setTextColor(MobileUi.SECONDARY);
            MobileUi.remeasureOnChange(title);
        }
        if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        refresh = ui.action(L10n.tr("刷新"), MobileUi.accent(), reload);
        refresh.setTextSize(14);
        refresh.setSingleLine(false);
        refresh.setMinWidth(ui.dp(66));
        refresh.setMaxLines(2);
        view.addView(ui.actionRow(title, refresh, () -> ui.dp(8) + (int) Math.ceil(
                android.text.Layout.getDesiredWidth(title.getText(), title.getPaint())), false), ui.size(-1, -2));
        filter = new AccountDeviceFilter(ui, true, this::applyFilter);
        var bar = ui.size(-1, -2);
        bar.bottomMargin = ui.dp(8);
        view.addView(filter.view, bar);
        rows = ui.column();
        view.addView(rows, ui.size(-1, -2));
    }

    long nextExpiry() { return nextExpiry; }

    AccountDeviceFilter deviceFilter() { return filter; }

    void clear() {
        nextExpiry = Long.MAX_VALUE;
        cards.clear();
        rows.removeAllViews();
        filter.reset();
    }

    void showRefreshState(boolean busy, long retryAt, long now) {
        long seconds = Math.max(0, (retryAt - now + 999) / 1000);
        refresh.setEnabled(!busy && seconds == 0);
        refresh.setAlpha(refresh.isEnabled() ? 1f : .6f);
        String label = seconds > 0 ? seconds + " s" : L10n.tr("刷新");
        if (!label.contentEquals(refresh.getText())) refresh.setText(label);
    }

    void update(List<Computer> list, long readAt, boolean failed) {
        long now = SystemClock.elapsedRealtime();
        nextExpiry = Long.MAX_VALUE;
        if (list == null || list.isEmpty()) {
            cards.clear();
            showTotals(list == null ? "—" : "0 / 0");
            filter.showFor(0);
            rows.removeAllViews();
            String note = list == null ? (failed ? "暂时无法查看电脑，请刷新重试。" : "正在同步电脑…")
                    : "在电脑端用同一邮箱登录，选择「加入我的电脑」。手机仅作控制端。";
            empty(note, false);
            return;
        }
        var previous = new java.util.HashMap<String, Card>();
        for (var card : cards) previous.put(card.computer.id(), card);
        cards.clear();
        int available = 0;
        for (var computer : list) {
            boolean online = fresh(computer, readAt, now);
            if (online) {
                available++;
                nextExpiry = Math.min(nextExpiry, readAt + computer.validForMs());
            }
            Card card = previous.get(computer.id());
            if (card == null || !card.sameIdentityAndState(computer, online)) card = new Card(computer, online);
            else card.update(computer);
            cards.add(card);
        }
        showTotals(available + " / " + list.size());
        filter.showFor(list.size());
        applyFilter();
    }

    private void showTotals(String count) {
        if (totals == null) return;
        String label = L10n.tr("在线") + "  " + count;
        if (!label.contentEquals(totals.getText())) totals.setText(label);
    }

    static boolean fresh(Computer computer, long readAt, long now) {
        return computer.available() && now >= readAt && now - readAt < computer.validForMs();
    }

    private void applyFilter() {
        if (cards.isEmpty()) return;
        int visible = 0;
        boolean anyOnline = false;
        for (var card : cards) {
            anyOnline |= card.online;
            if ((filter.onlyOnline() && !card.online)
                    || !filter.matches(card.computer.label(), card.platform)) continue;
            // 同一设备仅报告时间变化时保留原有按钮。名称、平台或可连接性变化会换成新行。
            if (rows.getChildAt(visible) != card.item) {
                rows.removeView(card.item);
                rows.addView(card.item, visible);
            }
            visible++;
        }
        if (rows.getChildCount() > visible) rows.removeViews(visible, rows.getChildCount() - visible);
        if (visible == 0) empty(filter.onlyOnline() && !anyOnline ? "没有在线设备" : "没有匹配的电脑", true);
    }

    private void empty(String text, boolean reset) {
        var box = ui.column();
        ui.card(box, 12);
        box.setPadding(ui.dp(16), ui.dp(18), ui.dp(16), ui.dp(reset ? 4 : 18));
        var note = ui.text(L10n.tr(text), 14, false);
        note.setTextColor(MobileUi.SECONDARY);
        note.setLineSpacing(ui.dp(4), 1);
        box.addView(note, ui.size(-1, -2));
        if (reset) box.addView(ui.action(L10n.tr("清除筛选"), MobileUi.accent(), filter::reset), ui.size(-1, -2));
        rows.addView(box, ui.size(-1, -2));
    }

    private final class Card {
        private Computer computer;
        final boolean online;
        final String platform;
        final LinearLayout item;
        final TextView reported;

        Card(Computer value, boolean online) {
            this.online = online;
            platform = switch (value.platform()) {
                case "windows" -> "Windows";
                case "macos" -> "macOS";
                default -> "Linux";
            };
            String state = switch (value.state()) {
                case "online" -> online ? "在线" : "等待刷新";
                case "lan" -> "未启用设备码";
                case "paused" -> "已暂停协助";
                case "connecting" -> "正在连接";
                case "unverified" -> "在线状态待核验";
                default -> "离线";
            };
            var title = ui.row();
            var icon = ui.icon(value.platform().equals("macos") ? "laptop" : "display",
                    online ? MobileUi.accent() : MobileUi.SECONDARY);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            title.addView(icon, ui.size(24, 24));
            var names = ui.column();
            names.setPaddingRelative(ui.dp(10), 0, 0, 0);
            var name = ui.text(value.label(), 16, true);
            name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setSaveEnabled(false);
            names.addView(name, ui.size(-1, -2));
            var status = ui.text(platform + "  ·  " + L10n.tr(state), 13, false);
            status.setTextColor(online ? MobileUi.GREEN : MobileUi.SECONDARY);
            status.setPadding(0, ui.dp(4), 0, 0);
            names.addView(status, ui.size(-1, -2));
            title.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
            item = ui.column();
            ui.card(item, 14);
            item.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
            var size = ui.size(-1, -2);
            size.bottomMargin = ui.dp(8);
            item.setLayoutParams(size);
            if (online) {
                var button = ui.primary(L10n.tr("连接"), () -> connect.accept(computer));
                button.setMinWidth(ui.dp(76));
                button.setPaddingRelative(ui.dp(10), 0, ui.dp(10), 0);
                button.setContentDescription(L10n.tr("连接") + " " + value.label());
                item.addView(ui.actionRow(title, button, () -> ui.dp(34) + Math.max(ui.dp(88),
                        (int) Math.ceil(android.text.Layout.getDesiredWidth(status.getText(), status.getPaint()))),
                        true, 8), ui.size(-1, -2));
            } else item.addView(title, ui.size(-1, -2));
            reported = ui.text("", 12, false);
            reported.setPaddingRelative(ui.dp(34), ui.dp(6), 0, 0);
            reported.setTextColor(MobileUi.SECONDARY);
            reported.setSaveEnabled(false);
            item.addView(reported, ui.size(-1, -2));
            update(value);
        }

        boolean sameIdentityAndState(Computer value, boolean current) {
            return online == current && value.label().equals(computer.label())
                    && value.platform().equals(computer.platform()) && value.state().equals(computer.state());
        }

        void update(Computer value) {
            long before = computer == null ? -1 : computer.reportedAt();
            computer = value;
            if (before == value.reportedAt()) return;
            reported.setVisibility(value.reportedAt() == 0 ? View.GONE : View.VISIBLE);
            if (value.reportedAt() > 0) {
                var date = new Date(value.reportedAt());
                String time = DateFormat.getDateFormat(ui.context).format(date)
                        + " " + DateFormat.getTimeFormat(ui.context).format(date);
                reported.setText(String.format(java.util.Locale.ROOT, "%s  %s", L10n.tr("上次更新"), time));
            }
        }
    }
}
