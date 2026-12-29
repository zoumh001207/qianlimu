package cn.crossdesk.mobile;

import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;

/** 个人中心的本地筛选。查询条件只保留在当前页面，不写入账号、自动填充或历史记录。 */
final class AccountDeviceFilter {
    private static final int MIN_DEVICES = 4;
    final LinearLayout view;
    private final EditText search;
    private final CheckBox online;
    private final Runnable changed;
    private DeviceSearch matcher = new DeviceSearch("");
    private boolean clearing;

    AccountDeviceFilter(MobileUi ui, boolean includeOnline, Runnable changed) {
        this.changed = changed;
        String hint = L10n.tr("搜索设备");
        var field = new LocalSearchField(ui, hint, query -> {
            matcher = new DeviceSearch(query);
            if (!clearing) changed.run();
        });
        search = field.search;
        var box = field.view;
        if (includeOnline) {
            online = new CheckBox(ui.context);
            online.setMinHeight(ui.dp(48));
            online.setText(L10n.tr("只看在线"));
            online.setTextSize(14);
            online.setTextColor(MobileUi.SECONDARY);
            online.setSaveEnabled(false);
            online.setOnCheckedChangeListener((button, checked) -> {
                button.setTextColor(checked ? MobileUi.accent() : MobileUi.SECONDARY);
                if (!clearing) changed.run();
            });
            // 始终用完整提示计算分行，避免缩短提示后勾选框来回换行。
            view = ui.actionRow(box, online, () -> Math.max(ui.dp(146), ui.dp(50) +
                    (int) Math.ceil(android.text.Layout.getDesiredWidth(hint, search.getPaint()))), false, 6);
        } else {
            online = null;
            view = box;
        }
        view.setVisibility(View.GONE);
    }

    void showFor(int count) {
        // 少量设备直接展示；刷新导致条目减少时，已输入的条件和当前焦点仍可操作。
        view.setVisibility(count >= MIN_DEVICES || search.length() > 0 || onlyOnline() || view.hasFocus()
                ? View.VISIBLE : View.GONE);
    }

    boolean selectQuery(boolean repeat) {
        if (!search.isShown()) return false;
        if (!repeat) {
            if (!search.requestFocus()) return false;
            search.selectAll();
            // 列表可能已被手动滚到底部。即使搜索栏还拥有焦点，也要让它重新可见。
            search.requestRectangleOnScreen(new android.graphics.Rect(0, 0, search.getWidth(), search.getHeight()), true);
        }
        return true;
    }

    boolean clearFocusedQuery(boolean repeat) {
        if (!search.isShown() || !search.hasFocus()) return false;
        if (repeat) return true;
        if (search.length() == 0) return false;
        search.setText("");
        return true;
    }

    boolean onlyOnline() { return online != null && online.isChecked(); }

    boolean matches(String label, String platform) { return matcher.matchesLabel(label, platform); }

    void reset() {
        clearing = true;
        search.setText("");
        if (online != null) online.setChecked(false);
        clearing = false;
        changed.run();
    }
}
