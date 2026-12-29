package cn.crossdesk.mobile;

import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;

/** 同名收件也按独立缓存和接收序号区分。系统文档选择器仍由会话页统一启动。 */
final class ReceivedFileChoices extends BaseAdapter {
    private final MobileUi ui;
    private final List<TransferHistory.Entry> entries;
    private final SimpleDateFormat clock;
    private Map<File, Long> sizes = Collections.emptyMap();

    ReceivedFileChoices(MobileUi ui, List<TransferHistory.Entry> entries) {
        this.ui = ui;
        this.entries = entries;
        var locale = ui.context.getResources().getConfiguration().getLocales().get(0);
        String pattern = DateFormat.getBestDateTimePattern(locale,
                DateFormat.is24HourFormat(ui.context) ? "Hms" : "hms");
        clock = new SimpleDateFormat(pattern, locale);
    }

    void showSizes(Map<File, Long> bytes) {
        sizes = bytes;
        notifyDataSetChanged();
    }

    @Override public int getCount() { return entries.size(); }
    @Override public TransferHistory.Entry getItem(int index) { return entries.get(index); }
    @Override public long getItemId(int index) { return getItem(index).receipt; }
    @Override public boolean hasStableIds() { return true; }

    @Override public View getView(int index, View recycled, ViewGroup parent) {
        LinearLayout row = (LinearLayout) recycled;
        if (row == null) {
            row = ui.column();
            row.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(12));
            row.setMinimumHeight(ui.dp(64));
            row.addView(ui.text("", 16, true));
            TextView details = ui.text("", 13, false);
            details.setTextColor(MobileUi.SECONDARY);
            details.setPadding(0, ui.dp(5), 0, 0);
            row.addView(details);
            TextView retry = ui.text("", 13, false);
            retry.setTextColor(MobileUi.AMBER);
            retry.setPadding(0, ui.dp(5), 0, 0);
            row.addView(retry);
        }
        var entry = getItem(index);
        ((TextView) row.getChildAt(0)).setText(entry.name);
        String details = "#" + entry.receipt + " · " + clock.format(new Date(entry.receivedAt));
        Long bytes = sizes.get(entry.cache);
        if (bytes != null) details += " · " + Formatter.formatShortFileSize(ui.context, bytes);
        ((TextView) row.getChildAt(1)).setText(details);
        TextView retry = (TextView) row.getChildAt(2);
        boolean failed = entry.state == TransferHistory.State.SAVE_FAILED;
        retry.setText(failed ? entry.status() : "");
        retry.setVisibility(failed ? View.VISIBLE : View.GONE);
        return row;
    }
}
