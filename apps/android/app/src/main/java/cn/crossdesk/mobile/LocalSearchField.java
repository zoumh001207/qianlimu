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
import android.widget.EditText;
import android.widget.LinearLayout;
import java.util.function.Consumer;

/** 仅在当前窗口保留的本地筛选栏，关闭自动填充并请求输入法不要学习搜索词。 */
final class LocalSearchField {
    final LinearLayout view;
    final EditText search;

    LocalSearchField(MobileUi ui, String hint, Consumer<String> changed) {
        view = ui.row();
        ui.card(view, 12);
        view.setMinimumHeight(ui.dp(48));
        var icon = ui.icon("search", MobileUi.SECONDARY);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        var size = ui.size(18, 18);
        size.setMarginStart(ui.dp(13));
        view.addView(icon, size);
        search = new EditText(ui.context);
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        search.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        if (Build.VERSION.SDK_INT >= 30) search.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO);
        search.setFilters(new InputFilter[]{new InputFilter.LengthFilter(128)});
        search.setSaveEnabled(false);
        search.setSingleLine();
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
        view.addView(search, new LinearLayout.LayoutParams(0, -2, 1));
        View clear = new WorkspaceViews(ui).tool("close", L10n.tr("清空输入"), MobileUi.SECONDARY, 17,
                () -> { search.setText(""); search.requestFocus(); });
        clear.setVisibility(View.GONE);
        view.addView(clear, ui.size(48, 48));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) {
                clear.setVisibility(text.length() == 0 ? View.GONE : View.VISIBLE);
                changed.accept(text.toString());
            }
        });
    }
}
