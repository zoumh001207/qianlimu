package cn.crossdesk.mobile;

import android.app.AlertDialog;
import android.os.SystemClock;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import cn.crossdesk.mobile.MobileAccountClient.LoginDevice;

/** 登录设备和远控电脑是两份独立列表。这个页面只处理已确认的原生客户端会话。 */
final class LoginDevicesPage {
    interface Request {
        boolean start(LoginDevicesPage page, LoginDevice target);
    }

    private final MobileUi ui;
    private final LinearLayout screen;
    private final Request request;
    private final Runnable retryTimer = this::updateRefresh;
    private List<LoginDevice> devices = Collections.emptyList();
    private LoginDevice pending;
    private AlertDialog dialog;
    private final TextView refresh, message;
    private final AccountDeviceFilter filter;
    private final LinearLayout rows;
    private String currentId = "", warning = "";
    private boolean loading, closed;
    private long retryAt;

    LoginDevicesPage(MobileUi ui, LinearLayout screen, Request request) {
        this.ui = ui;
        this.screen = screen;
        this.request = request;
        screen.removeAllViews();
        message = ui.text("", 14, false);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        message.setLineSpacing(ui.dp(3), 1f);
        message.setPadding(ui.dp(4), ui.dp(6), ui.dp(4), ui.dp(14));
        message.setVisibility(View.GONE);
        screen.addView(message, ui.size(-1, -2));
        filter = new AccountDeviceFilter(ui, false, () -> {
            if (closed || loading) return;
            dismissConfirmation();
            renderRows();
        });
        var bar = ui.size(-1, -2);
        bar.bottomMargin = ui.dp(10);
        screen.addView(filter.view, bar);
        rows = ui.column();
        screen.addView(rows, ui.size(-1, -2));
        refresh = ui.action(L10n.tr("刷新"), MobileUi.accent(), this::refresh);
        refresh.setTextSize(15);
        screen.addView(refresh, ui.size(-1, -2));
        screen.post(() -> {
            if (!closed && screen.getParent() instanceof android.widget.ScrollView scroll) scroll.scrollTo(0, 0);
        });
    }

    AccountDeviceFilter deviceFilter() {
        return closed || loading || dialog != null ? null : filter;
    }

    void refresh() { start(null); }

    private void start(LoginDevice target) {
        if (closed || loading || SystemClock.elapsedRealtime() < retryAt) return;
        if (target != null && (target.current() || target.id().equals(currentId) || !devices.contains(target)
                || !filter.matches(target.label(), platform(target)))) return;
        if (!request.start(this, target)) return;
        loading = true;
        pending = target;
        if (target != null) warning = "";
        render(L10n.tr("正在加载…"), MobileUi.SECONDARY);
    }

    void received(List<LoginDevice> rows) {
        // 同一登录期间不接受本机标识变化。写入回包异常也只允许再读取一次。
        if (!currentId.isEmpty() && !currentId.equals(rows.get(0).id())) {
            failed(0, 0);
            return;
        }
        currentId = rows.get(0).id();
        boolean revoked = pending != null;
        pending = null;
        loading = false;
        devices = rows;
        render(revoked ? L10n.tr("已退出该设备上的账号。") : warning,
                revoked ? MobileUi.GREEN : MobileUi.AMBER);
        warning = "";
    }

    void failed(int status, int retrySeconds) {
        boolean attempted = pending != null;
        loading = false;
        pending = null;
        devices = Collections.emptyList();
        if (status == 404) {
            warning = "";
            render(L10n.tr("当前服务暂不支持此操作。"), MobileUi.SECONDARY);
        } else if (status == 429) {
            retryAt = SystemClock.elapsedRealtime() + retrySeconds * 1000L;
            render(L10n.tr("请求过于频繁，请稍后再试。"), MobileUi.AMBER);
        } else if (attempted) {
            warning = L10n.tr(status == 409 ? "设备状态已变化，请核对最新列表。" : "未能确认退出结果，请核对设备列表。");
            // 版本冲突、超时或响应不完整，均只重读列表。即使重读也失败，刷新仍只会走查询。
            refresh();
            if (!loading) render(warning, MobileUi.AMBER);
        } else {
            String failure = L10n.tr("无法获取登录设备，请刷新重试。");
            render(warning.isEmpty() ? failure : warning + "\n" + failure, MobileUi.AMBER);
        }
    }

    private void updateRefresh() {
        screen.removeCallbacks(retryTimer);
        if (closed) return;
        long seconds = Math.max(0, (retryAt - SystemClock.elapsedRealtime() + 999) / 1000);
        refresh.setEnabled(seconds == 0 && !loading);
        refresh.setAlpha(refresh.isEnabled() ? 1f : .6f);
        refresh.setText(seconds > 0 ? seconds + " s" : L10n.tr("刷新"));
        if (seconds > 0) screen.postDelayed(retryTimer, 1000);
    }

    private void render(String status, int color) {
        message.setTextColor(color);
        message.setText(status);
        message.setVisibility(status.isEmpty() ? View.GONE : View.VISIBLE);
        filter.showFor(devices.size());
        renderRows();
        updateRefresh();
    }

    private void renderRows() {
        rows.removeAllViews();
        if (loading || devices.isEmpty()) return;
        // 筛选不改变服务器返回的当前设备标识，也不把会话编号交给搜索框。
        for (var device : devices) {
            if (filter.matches(device.label(), platform(device))) addDevice(device);
        }
        if (rows.getChildCount() != 0) return;
        var info = ui.text(L10n.tr("没有匹配的设备"), 14, false);
        info.setTextColor(MobileUi.SECONDARY);
        info.setPadding(0, ui.dp(14), 0, 0);
        info.setGravity(Gravity.CENTER);
        rows.addView(info, ui.size(-1, -2));
        rows.addView(ui.action(L10n.tr("清除筛选"), MobileUi.accent(), filter::reset), ui.size(-1, -2));
    }

    private String platform(LoginDevice device) {
        return switch (device.platform()) {
            case "windows" -> "Windows";
            case "macos" -> "macOS";
            case "linux" -> "Linux";
            case "ios" -> "iOS";
            case "harmony" -> "HarmonyOS";
            default -> "Android";
        };
    }

    private String activity(LoginDevice device) {
        var date = new Date(device.seenAt());
        return L10n.tr("最近活动") + "  " + DateFormat.getDateFormat(ui.context).format(date)
                + " " + DateFormat.getTimeFormat(ui.context).format(date);
    }

    private void addDevice(LoginDevice device) {
        var card = ui.column();
        ui.card(card, 14);
        card.setPadding(ui.dp(15), ui.dp(13), ui.dp(15), ui.dp(14));
        var row = ui.row();
        String icon = switch (device.platform()) {
            case "windows", "linux" -> "display";
            case "macos" -> "laptop";
            default -> "phone";
        };
        var glyph = ui.icon(icon, MobileUi.accent());
        glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(glyph, ui.size(25, 25));
        var identity = ui.column();
        identity.setPaddingRelative(ui.dp(12), 0, ui.dp(8), 0);
        var name = ui.text(device.label(), 16, true);
        name.setSaveEnabled(false);
        identity.addView(name);
        var platform = ui.text(platform(device), 13, false);
        platform.setTextColor(MobileUi.SECONDARY);
        platform.setPadding(0, ui.dp(3), 0, 0);
        identity.addView(platform);
        row.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
        TextView action;
        if (device.current()) {
            var badge = ui.text(L10n.tr("当前设备"), 13, true);
            badge.setTextColor(MobileUi.accent());
            badge.setBackground(ui.background(MobileUi.SOFT_BLUE, 8));
            badge.setGravity(Gravity.CENTER);
            badge.setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6));
            action = badge;
        } else {
            var exit = ui.action(L10n.tr("退出登录"), MobileUi.RED, () -> confirm(device));
            exit.setTextSize(14);
            exit.setSingleLine(false);
            exit.setMaxLines(2);
            exit.setMinWidth(ui.dp(60));
            exit.setContentDescription(L10n.tr("退出登录") + " " + device.label() + " " + platform(device));
            action = exit;
        }
        // 大字号时优先保证名称和系统能读完整，避免设备标识或退出按钮只剩一字另起一行。
        card.addView(ui.actionRow(row, action, () -> ui.dp(45) + (int) Math.ceil(Math.max(
                android.text.Layout.getDesiredWidth(platform.getText(), platform.getPaint()),
                Math.min(name.getTextSize() * 6,
                        android.text.Layout.getDesiredWidth(name.getText(), name.getPaint())))), false), ui.size(-1, -2));
        var lastSeen = ui.text(activity(device), 13, false);
        lastSeen.setTextColor(MobileUi.SECONDARY);
        lastSeen.setPaddingRelative(ui.dp(37), ui.dp(8), 0, 0);
        card.addView(lastSeen);
        rows.addView(card, ui.size(-1, -2));
        ui.gap(rows, 10);
    }

    private void confirm(LoginDevice selected) {
        if (closed || loading || dialog != null || selected.current() || !devices.contains(selected)
                || !filter.matches(selected.label(), platform(selected))) return;
        String message = selected.label() + "  ·  " + platform(selected) + "\n" + activity(selected)
                + "\n\n" + L10n.tr("仅退出这台设备的账号，保留设备登记和正在进行的远控。");
        dialog = new AlertDialog.Builder(ui.context)
                .setTitle(L10n.tr("确认退出登录？"))
                .setMessage(message)
                .setNegativeButton(L10n.tr("取消"), null)
                .setPositiveButton(L10n.tr("退出登录"), (d, which) -> {
                    if (dialog == d) start(selected);
                }).create();
        dialog.setOnDismissListener(d -> { if (dialog == d) dialog = null; });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(MobileUi.RED);
    }

    void dismissConfirmation() {
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }

    void close() {
        closed = true;
        dismissConfirmation();
        screen.removeCallbacks(retryTimer);
        filter.reset();
        rows.removeAllViews();
        devices = Collections.emptyList();
        pending = null;
    }
}
