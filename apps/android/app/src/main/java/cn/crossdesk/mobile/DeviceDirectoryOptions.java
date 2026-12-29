package cn.crossdesk.mobile;

import android.icu.text.Collator;
import android.icu.text.RuleBasedCollator;
import android.view.View;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Locale;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** 设备目录和连接记录的筛选草稿。不改写设备库、收藏或原始连接记录。 */
final class DeviceDirectoryOptions {
    enum Order {
        ONLINE("在线优先"), RECENT("最近连接"), NAME("设备名称");

        final String label;
        Order(String label) { this.label = label; }

        JSONArray apply(JSONArray source, RecentConnectionPresence presence, long now, Locale locale) {
            if (this == ONLINE) return presence.ordered(source, now);
            var devices = new ArrayList<JSONObject>();
            for (int i = 0; i < source.length(); i++) {
                var item = source.optJSONObject(i);
                if (item != null) devices.add(item);
            }
            if (this == NAME) {
                var collator = Collator.getInstance(locale);
                collator.setStrength(Collator.SECONDARY);
                // 保留当前语言的文字顺序，同时让「电脑 2」排在「电脑 10」前。
                if (collator instanceof RuleBasedCollator rules) rules.setNumericCollation(true);
                devices.sort((a, b) -> collator.compare(RecentConnections.displayName(a), RecentConnections.displayName(b)));
            } else {
                // 时间一致时保持原顺序。用户清理过的记录不能再通过时间排序还原。
                devices.sort(Comparator.comparingLong((JSONObject item) ->
                        item.optBoolean("historyCleared") ? 0 : Math.max(0, item.optLong("connectedAt"))).reversed());
            }
            return new JSONArray(devices);
        }
    }

    final LinearLayout panel;
    private final RadioGroup orders;
    private final RadioGroup groups;
    private final CheckBox favorites;

    DeviceDirectoryOptions(MobileUi ui, WorkspaceViews views, Order selected, String[] labels, int group,
                           Runnable cancel, Consumer<DeviceDirectoryOptions> apply, Runnable deleteGroup) {
        this(ui, views, selected, false, labels, group, cancel, apply, deleteGroup);
    }

    static DeviceDirectoryOptions history(MobileUi ui, WorkspaceViews views, boolean onlyFavorites, String[] labels,
                                          int group, Runnable cancel, Consumer<DeviceDirectoryOptions> apply) {
        // 历史页遵循原来的时间顺序，不提供排序或删除设备分组的入口。
        return new DeviceDirectoryOptions(ui, views, null, onlyFavorites, labels, group, cancel, apply, null);
    }

    private DeviceDirectoryOptions(MobileUi ui, WorkspaceViews views, Order selected, boolean onlyFavorites,
                                   String[] labels, int group, Runnable cancel,
                                   Consumer<DeviceDirectoryOptions> apply, Runnable deleteGroup) {
        boolean history = selected == null;
        panel = ui.column();
        panel.setBackground(ui.background(MobileUi.SURFACE, 22));
        panel.setPaddingRelative(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(20));
        var header = ui.row();
        var title = ui.text(history ? L10n.tr("筛选记录") : L10n.tr("筛选与排序"), 19, true);
        MobileUi.wrapLabel(title);
        if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(views.tool("close", L10n.tr("取消"), MobileUi.SECONDARY, 21, cancel), ui.size(48, 48));
        panel.addView(header, ui.size(-1, -2));

        var body = ui.column();
        if (history) {
            orders = null;
            favorites = new CheckBox(ui.context);
            favorites.setText(L10n.tr("只看收藏"));
            favorites.setSaveEnabled(false);
            favorites.setTextSize(15);
            favorites.setTextColor(MobileUi.INK);
            favorites.setMinHeight(ui.dp(48));
            favorites.setPaddingRelative(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6));
            favorites.setChecked(onlyFavorites);
            MobileUi.wrapLabel(favorites);
            body.addView(favorites, ui.size(-1, -2));
        } else {
            favorites = null;
            views.groupLabel(body, L10n.tr("排序"));
            var orderLabels = new String[Order.values().length];
            for (Order order : Order.values()) orderLabels[order.ordinal()] = L10n.tr(order.label);
            orders = choices(ui, body, orderLabels, selected.ordinal());
        }
        ui.divider(body);
        views.groupLabel(body, L10n.tr("分组"));
        groups = choices(ui, body, labels, Math.max(0, group));
        if (history) {
            var help = ui.text(L10n.tr("成功连接后，这里会显示最近的远程设备。"), 13, false);
            help.setPaddingRelative(0, ui.dp(10), 0, ui.dp(6));
            help.setTextColor(MobileUi.SECONDARY);
            body.addView(help, ui.size(-1, -2));
        } else if (deleteGroup != null) {
            var remove = ui.action(L10n.tr("删除分组"), MobileUi.RED, deleteGroup);
            remove.setTextSize(14);
            remove.setSingleLine(false);
            body.addView(remove, ui.size(-1, -2));
        }
        // 多分组、窄屏和大字号时只滚动选择区，取消和完成始终可达。
        var scroll = new ScrollView(ui.context);
        scroll.addView(body);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, -2, 1));
        ui.gap(panel, 12);
        panel.addView(ui.primary(L10n.tr("完成"), () -> apply.accept(this)), ui.size(-1, 50));
    }

    private static RadioGroup choices(MobileUi ui, LinearLayout parent, String[] labels, int selected) {
        var options = new RadioGroup(ui.context);
        options.setOrientation(LinearLayout.VERTICAL);
        for (String label : labels) {
            var choice = new RadioButton(ui.context);
            choice.setId(View.generateViewId());
            choice.setSaveEnabled(false);
            choice.setText(label);
            choice.setTextColor(MobileUi.INK);
            choice.setTextSize(15);
            choice.setMinHeight(ui.dp(48));
            choice.setPaddingRelative(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6));
            MobileUi.wrapLabel(choice);
            options.addView(choice, new RadioGroup.LayoutParams(-1, -2));
        }
        options.check(options.getChildAt(selected).getId());
        parent.addView(options, ui.size(-1, -2));
        return options;
    }

    Order order() { return orders == null ? Order.RECENT : Order.values()[selected(orders)]; }
    boolean favoritesOnly() { return favorites != null && favorites.isChecked(); }
    int group() { return selected(groups); }

    private static int selected(RadioGroup options) {
        return options.indexOfChild(options.findViewById(options.getCheckedRadioButtonId()));
    }
}
