package cn.crossdesk.mobile;

import android.annotation.SuppressLint;
import android.text.Layout;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import static cn.crossdesk.mobile.MobileUi.*;

/** 会话内的实时网络信息。宽度足够时按列比较，较窄窗口或大字体改为按媒体类型分组。 */
@SuppressLint("ViewConstructor")
final class SessionNetworkPanel extends LinearLayout {
    private final MobileUi ui;
    private final LinearLayout heading;
    private final LinearLayout[] streams = new LinearLayout[4];
    private final Metric[][] rates = new Metric[4][3];
    private final int[] widths = new int[4];
    private final Metric[] details;
    private static final int MODE = 4, LOCAL = 5, REMOTE = 6, ENCRYPTION = 7;
    private RemoteNetworkStatistics.Snapshot network;
    private boolean expanded;

    SessionNetworkPanel(MobileUi ui) {
        super(ui.context);
        this.ui = ui;
        setOrientation(VERTICAL);
        String[] names = {L10n.tr("视频"), L10n.tr("音频"), L10n.tr("数据"), L10n.tr("合计")};
        String[] labels = {L10n.tr("接收"), L10n.tr("发送"), L10n.tr("丢包率")};
        heading = ui.row();
        heading.addView(new View(getContext()), ui.size(-2, -2));
        for (var label : labels) {
            var caption = ui.text(label, 11, false);
            caption.setTextColor(SECONDARY);
            caption.setGravity(Gravity.END);
            heading.addView(caption, ui.size(-2, -2));
        }
        addView(heading, ui.size(-1, -2));
        for (int i = 0; i < names.length; i++) {
            boolean total = i == names.length - 1;
            var group = streams[i] = ui.row();
            group.setPadding(0, ui.dp(6), 0, ui.dp(6));
            if (total) group.setBackground(ui.background(SURFACE_SOFT, 8));
            group.addView(ui.text(names[i], 12, total), ui.size(-2, -2));
            for (int j = 0; j < labels.length; j++) {
                var metric = rates[i][j] = new Metric(labels[j], total);
                group.addView(metric, ui.size(-2, -2));
            }
            addView(group, ui.size(-1, -2));
        }
        ui.gap(this, 10);
        ui.divider(this);
        ui.gap(this, 7);
        String[] keys = {L10n.tr("帧率"), L10n.tr("分辨率"), L10n.tr("画面延时"), L10n.tr("连接延时（RTT）"),
                L10n.tr("连接方式"), L10n.tr("本端地址"), L10n.tr("对端地址"), L10n.tr("媒体加密"),
                L10n.tr("控制端"), L10n.tr("被控端"), L10n.tr("采集方式"), L10n.tr("被控端编码器"), L10n.tr("控制端解码器")};
        details = new Metric[keys.length];
        for (int i = 0; i < keys.length; i++) {
            details[i] = new Metric(keys[i], false);
            details[i].setMinimumHeight(ui.dp(30));
            addView(details[i], ui.size(-1, -2));
        }
        details[MODE].setOnClickListener(v -> {
            if (!direct(network)) return;
            expanded = !expanded;
            renderDetails();
        });
    }

    private static boolean direct(RemoteNetworkStatistics.Snapshot state) {
        return state != null && state.report != null && state.report.mode == 0
                && !state.report.localEndpoint.isEmpty() && !state.report.remoteEndpoint.isEmpty();
    }

    void update(RemoteNetworkStatistics.Snapshot next) {
        // 中继、断开或直连端点发生变化后，不能自动展示另一条连接的地址。
        if (expanded && (!direct(next) || !direct(network)
                || !next.report.localEndpoint.equals(network.report.localEndpoint)
                || !next.report.remoteEndpoint.equals(network.report.remoteEndpoint))) expanded = false;
        network = next;
        for (int i = 0; i < streams.length; i++) {
            var data = next.report == null ? null : next.report.traffic[i];
            rates[i][0].update(RemoteNetworkStatistics.bitrate(data == null ? -1 : data.inbound));
            rates[i][1].update(RemoteNetworkStatistics.bitrate(data == null ? -1 : data.outbound));
            rates[i][2].update(RemoteNetworkStatistics.loss(data == null ? Double.NaN : data.loss));
        }
        renderDetails();
    }

    private void renderDetails() {
        var report = network.report;
        boolean direct = direct(network);
        var mode = details[MODE];
        mode.setClickable(direct);
        mode.setFocusable(direct);
        int target = ui.dp(direct ? 48 : 30);
        if (mode.getMinimumHeight() != target) mode.setMinimumHeight(target);
        mode.value.setTextColor(direct ? accent() : INK);
        details[LOCAL].setVisibility(expanded ? VISIBLE : GONE);
        details[REMOTE].setVisibility(expanded ? VISIBLE : GONE);
        String[] values = {network.fps + " FPS", network.resolution(),
                RemoteNetworkStatistics.latency(network.latency), RemoteNetworkStatistics.latency(network.rtt),
                network.mode() + (direct ? expanded ? "  ▾" : "  ▸" : ""),
                expanded ? report.localEndpoint : "", expanded ? report.remoteEndpoint : "",
                report == null ? "—" : report.srtp ? L10n.tr("SRTP 已启用") : L10n.tr("未启用"),
                "Android / " + BuildConfig.VERSION_NAME, network.host, network.captureMethod,
                network.remoteEncoder, network.localDecoder};
        for (int i = 0; i < details.length; i++) details[i].update(TextUtils.isEmpty(values[i]) ? "—" : values[i]);
        var security = details[ENCRYPTION];
        security.value.setTextColor(report != null && report.srtp ? GREEN : SECONDARY);
        security.status(report == null ? null : report.srtp);
    }

    private static int width(TextView label) {
        return (int) Math.ceil(Layout.getDesiredWidth(label.getText(), label.getPaint())) + 1;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        // 给速率预留常用数字宽度，防止一次统计刷新就让表格来回折行。
        int required = 0;
        for (int col = 0; col < widths.length; col++) {
            int size = col == 0 ? 0 : width((TextView) heading.getChildAt(col));
            for (int row = 0; row < streams.length; row++) {
                var text = col == 0 ? (TextView) streams[row].getChildAt(0) : rates[row][col - 1].value;
                size = Math.max(size, width(text));
            }
            if (col > 0) size = Math.max(size, (int) Math.ceil(rates[3][col - 1].value.getPaint()
                    .measureText(col == 3 ? "100.0%" : "999.9 Mbps")));
            widths[col] = size + ui.dp(8);
            required += widths[col];
        }
        int available = MeasureSpec.getSize(widthSpec);
        boolean table = required <= available;
        heading.setVisibility(table ? VISIBLE : GONE);
        if (table) {
            int spare = available - required;
            for (int i = 0; i < widths.length; i++) {
                int extra = spare / (widths.length - i);
                spare -= extra;
                widths[i] += extra;
                heading.getChildAt(i).getLayoutParams().width = widths[i];
            }
        }
        for (int i = 0; i < streams.length; i++) {
            var group = streams[i];
            group.setOrientation(table ? HORIZONTAL : VERTICAL);
            for (int j = 0; j < widths.length; j++) {
                group.getChildAt(j).getLayoutParams().width = table ? widths[j] : LayoutParams.MATCH_PARENT;
                if (j != 0) rates[i][j - 1].label.setVisibility(table ? GONE : VISIBLE);
            }
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    /** 长标题和值分别占一行。地址、编解码器和帧率均可完整阅读，无需等待文字滚动。 */
    private final class Metric extends LinearLayout {
        private final TextView label, value;
        private final LinearLayout result;
        private MobileUi.Icon icon;
        private Boolean secured;

        Metric(String name, boolean bold) {
            super(ui.context);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(0, ui.dp(3), 0, ui.dp(3));
            label = ui.text(name, 12, false);
            MobileUi.wrapLabel(label);
            label.setTextColor(SECONDARY);
            addView(label, ui.size(-2, -2));
            result = ui.row();
            value = ui.text("—", 12, bold);
            value.setFontFeatureSettings("tnum");
            result.addView(value, new LayoutParams(0, -2, 1));
            addView(result, ui.size(-1, -2));
        }

        void update(String text) {
            if (!TextUtils.equals(value.getText(), text)) value.setText(text);
        }

        void status(Boolean secure) {
            if (java.util.Objects.equals(secure, secured)) return;
            secured = secure;
            if (icon != null) result.removeView(icon);
            icon = secure == null ? null : ui.icon(secure ? "lock" : "unlock", secure ? GREEN : SECONDARY);
            if (icon != null) {
                var size = ui.size(16, 16);
                size.setMarginEnd(ui.dp(4));
                result.addView(icon, 0, size);
            }
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int space = MeasureSpec.getSize(widthSpec);
            int symbol = icon == null ? 0 : ui.dp(20);
            boolean stack = label.getVisibility() == VISIBLE
                    && width(label) + width(value) + symbol + ui.dp(12) > space;
            setOrientation(stack ? VERTICAL : HORIZONTAL);
            int resultWidth = label.getVisibility() == VISIBLE ? width(value) + symbol : space;
            label.getLayoutParams().width = stack ? -1 : Math.max(0, space - resultWidth);
            result.getLayoutParams().width = stack ? -1 : resultWidth;
            value.setGravity(stack ? Gravity.START : Gravity.END);
            super.onMeasure(widthSpec, heightSpec);
        }
    }
}
