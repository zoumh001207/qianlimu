package cn.crossdesk.mobile;

import android.content.Context;
import android.os.Build;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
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
        var box = ui.row();
        ui.card(box, 12);
        box.setMinimumHeight(ui.dp(48));
        var icon = ui.icon("search", MobileUi.SECONDARY);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        var size = ui.size(18, 18);
        size.setMarginStart(ui.dp(13));
        box.addView(icon, size);
        search = new EditText(ui.context);
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        search.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        if (Build.VERSION.SDK_INT >= 30) search.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO);
        search.setFilters(new InputFilter[]{new InputFilter.LengthFilter(128)});
        search.setSaveEnabled(false);
        search.setSingleLine();
        String hint = L10n.tr("搜索设备");
        search.setHint(hint);
        search.setContentDescription(hint);
        ui.compactHint(search, L10n.tr("搜索"));
        search.setTextColor(MobileUi.INK);
        search.setHintTextColor(MobileUi.SECONDARY);
        search.setTextSize(15);
        search.setMinHeight(ui.dp(48));
        search.setBackground(null);
        search.setPaddingRelative(ui.dp(9), ui.dp(6), ui.dp(8), ui.dp(6));
        search.setOnEditorActionListener((editor, action, key) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            var keyboard = (InputMethodManager) editor.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            keyboard.hideSoftInputFromWindow(editor.getWindowToken(), 0);
            return true;
        });
        box.addView(search, new LinearLayout.LayoutParams(0, -2, 1));
        View clear = new WorkspaceViews(ui).tool("close", L10n.tr("清空输入"), MobileUi.SECONDARY, 17,
                () -> { search.setText(""); search.requestFocus(); });
        clear.setVisibility(View.GONE);
        box.addView(clear, ui.size(48, 48));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) {
                clear.setVisibility(text.length() == 0 ? View.GONE : View.VISIBLE);
                matcher = new DeviceSearch(text.toString());
                if (!clearing) changed.run();
            }
        });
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
