package cn.crossdesk.mobile;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.util.Arrays;
import java.util.List;

import static cn.crossdesk.mobile.MobileUi.*;

/** 独立的本地管理窗口。没有远端发送接口，平台筛选也不改变当前会话的目标系统。 */
final class ShortcutManager extends Dialog {
    private final MobileUi ui;
    private final RemoteShortcuts store;
    private final WorkspaceViews views;
    private final Context context;
    private final String[] platforms = {"Windows", "macOS", "Linux"};
    private String platform;
    private String query = "";
    private int scrollY;
    private EditText filter;
    private Editor editor;
    private AlertDialog confirmation;

    ShortcutManager(Context context, MobileUi ui, RemoteShortcuts store, String platform) {
        super(context);
        this.context = context;
        this.ui = ui;
        this.views = new WorkspaceViews(ui);
        this.store = store;
        this.platform = platform;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setCanceledOnTouchOutside(false);
        manage();
    }

    @Override public void show() {
        super.show();
        Window window = getWindow();
        if (window == null) return;
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.setLayout(-1, -1);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
    }

    private void hideInput() {
        if (isShowing() && getWindow() != null)
            context.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(
                    getWindow().getDecorView().getWindowToken(), 0);
    }

    @Override public void dismiss() {
        hideInput();
        editor = null;
        if (confirmation != null) {
            confirmation.dismiss();
            confirmation = null;
        }
        super.dismiss();
    }

    // Android 系统返回和页内返回走同一条路径。切换会话时由宿主直接关闭整个窗口。
    @Override public void cancel() {
        if (confirmation != null) return;
        if (editor != null) editor.leave();
        else if (filter != null && filter.length() != 0) filter.setText("");
        else super.cancel();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        // 此窗口拥有焦点时，查找和保存只作用于本地。避免按住 Esc 连续退出多层页面。
        int code = event.getKeyCode();
        boolean back = code == KeyEvent.KEYCODE_ESCAPE && event.hasNoModifiers();
        boolean find = code == KeyEvent.KEYCODE_F && event.hasModifiers(KeyEvent.META_CTRL_ON);
        boolean save = code == KeyEvent.KEYCODE_S && event.hasModifiers(KeyEvent.META_CTRL_ON);
        if (!back && !find && !save) return super.dispatchKeyEvent(event);
        if (event.getAction() != KeyEvent.ACTION_DOWN || event.getRepeatCount() != 0
                || !isShowing() || confirmation != null) return true;
        if (back) cancel();
        else if (find && editor == null && filter != null) {
            filter.requestFocus();
            filter.selectAll();
            filter.requestRectangleOnScreen(new android.graphics.Rect(0, 0, filter.getWidth(), filter.getHeight()), true);
        } else if (save && editor != null) editor.save();
        return true;
    }

    private TextView label(String value, int size, int color, boolean bold) {
        var view = ui.text(value, size, bold);
        view.setTextColor(color);
        MobileUi.wrapLabel(view);
        return view;
    }

    private TextView section(String value) {
        var view = label(value, 14, INK, true);
        view.setPadding(0, ui.dp(16), 0, ui.dp(8));
        if (android.os.Build.VERSION.SDK_INT >= 28) view.setAccessibilityHeading(true);
        return view;
    }

    private final class Page {
        final FrameLayout root = new FrameLayout(context);
        final ScrollView scroll = new ScrollView(context);
        final LinearLayout body = ui.column();

        Page(String title, String action, Runnable submit) {
            root.setBackgroundColor(BACKGROUND);
            var content = ui.pageColumn(640);
            root.addView(content, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER_HORIZONTAL));
            var header = ui.row();
            header.setBackgroundColor(SURFACE);
            header.setPaddingRelative(ui.dp(4), ui.dp(6), ui.dp(12), ui.dp(6));
            var back = views.tool("back", L10n.tr("返回"), INK, 22, () -> {
                if (root.isShown()) ShortcutManager.this.cancel();
            });
            header.addView(back, ui.size(48, 48));
            var heading = label(title, 18, INK, true);
            if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
            heading.setPaddingRelative(0, 0, ui.dp(8), 0);
            heading.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            heading.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
            RemoteKeyLabels.fit(heading, 18, 2);
            header.addView(heading, new LinearLayout.LayoutParams(0, ui.dp(56), 1));
            var button = ui.primary(action, () -> {
                if (root.isShown() && confirmation == null) submit.run();
            });
            button.setPadding(ui.dp(6), 0, ui.dp(6), 0);
            RemoteKeyLabels.fit(button, 15, 1);
            int width = Math.min(124, Math.max(92, context.getResources().getConfiguration().screenWidthDp / 4));
            header.addView(button, ui.size(width, 48));
            content.addView(header);
            ui.divider(content);
            content.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
            body.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(20));
            body.setFocusableInTouchMode(true);
            var note = label(L10n.tr("本地编辑，输入不会发送到远端"), 13, SECONDARY, false);
            note.setPadding(0, 0, 0, ui.dp(12));
            body.addView(note);
            scroll.addView(body);
        }

        void present() {
            hideInput();
            setContentView(root);
            body.requestFocus();
        }
    }

    private SegmentedControl platformTabs(String selected, java.util.function.Consumer<String> change) {
        int index = Arrays.asList(RemoteShortcuts.PLATFORMS).indexOf(selected);
        var control = new SegmentedControl(ui, platforms, index, true, i -> change.accept(RemoteShortcuts.PLATFORMS[i]));
        for (int i = 0; i < control.getChildCount(); ++i) {
            var tab = (TextView) control.getChildAt(i);
            tab.getLayoutParams().height = -1;
            tab.setPadding(ui.dp(4), 0, ui.dp(4), 0);
            RemoteKeyLabels.fit(tab, 14, 1);
        }
        return control;
    }

    private void manage() {
        editor = null;
        var page = new Page(L10n.tr("管理快捷键"), L10n.tr("新建"), () -> openEditor(null));
        var lists = ui.column();
        var search = new LocalSearchField(ui, L10n.tr("搜索名称或按键"), value -> {
            query = value;
            fill(lists);
        });
        page.body.addView(platformTabs(platform, next -> {
            if (platform.equals(next)) return;
            platform = next;
            fill(lists);
        }), ui.size(-1, 52));
        ui.gap(page.body, 12);
        filter = search.search;
        page.body.addView(search.view);
        page.body.addView(lists);
        if (query.isEmpty()) fill(lists);
        else search.search.setText(query);
        page.present();
        if (scrollY > 0) page.scroll.post(() -> page.scroll.scrollTo(0, scrollY));
        page.scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> {
            if (editor == null && page.root.isShown()) scrollY = y;
        });
    }

    private void fill(LinearLayout lists) {
        lists.removeAllViews();
        var search = new DeviceSearch(query);
        var pins = store.pins(platform);
        var all = store.items(platform);
        var pinned = store.pinned(platform);
        all.removeIf(item -> pins.contains(item.id));
        // 自定义项目排在预设之前，编辑一个未固定的组合不必滚过全部功能键。
        all.sort((first, second) -> Boolean.compare(second.custom, first.custom));
        for (var group : Arrays.asList(pinned, all)) {
            group.removeIf(item -> !search.matchesLabel(item.title(), item.chord()));
            if (group.isEmpty()) continue;
            boolean favorite = group == pinned;
            var heading = section(L10n.tr(favorite ? "键盘上方常用栏" : "添加到常用栏"));
            if (favorite) {
                // 从右向左阅读时仍先报已用数量。标题换行不会拆分计数。
                var count = label(pins.size() + " / " + RemoteShortcuts.MAX_PINNED, 13, SECONDARY, true);
                count.setTextDirection(View.TEXT_DIRECTION_LTR);
                var line = ui.row();
                line.setPadding(0, ui.dp(16), 0, ui.dp(8));
                heading.setPaddingRelative(0, 0, ui.dp(12), 0);
                line.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
                line.addView(count);
                lists.addView(line);
            } else {
                lists.addView(heading);
            }
            var card = ui.column();
            ui.card(card, 14);
            for (var item : group) {
                if (card.getChildCount() > 0) ui.divider(card);
                card.addView(row(item, pins, search.isEmpty(), () -> fill(lists)));
            }
            lists.addView(card);
        }
        if (lists.getChildCount() == 0) {
            var empty = label(L10n.tr("没有匹配的快捷键"), 15, SECONDARY, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, ui.dp(32), 0, ui.dp(32));
            empty.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            lists.addView(empty);
        }
    }

    private View row(RemoteShortcuts.Item item, List<String> pins, boolean unfiltered, Runnable refresh) {
        String title = item.title(), chord = item.chord();
        var caption = ui.column();
        var name = label(title, 15, INK, true);
        name.setMaxLines(3);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setTooltipText(title);
        caption.addView(name);
        if (!title.equals(chord)) {
            var keys = label(chord, 13, SECONDARY, false);
            keys.setTextDirection(View.TEXT_DIRECTION_LTR);
            keys.setGravity(Gravity.START);
            keys.setPadding(0, ui.dp(3), 0, 0);
            caption.addView(keys);
        }
        var actions = ui.row();
        if (item.custom)
            tool(actions, "pen", L10n.tr("编辑"), title, accent(), () -> openEditor(item));
        int index = pins.indexOf(item.id);
        if (index < 0) {
            tool(actions, "plus", L10n.tr("添加到常用栏"), title, accent(), () -> {
                if (pins.size() >= RemoteShortcuts.MAX_PINNED) {
                    Toast.makeText(context, L10n.tr("最多固定 8 个快捷键"), Toast.LENGTH_SHORT).show();
                    return;
                }
                pins.add(item.id);
                store.pins(platform, pins);
                refresh.run();
            });
        } else {
            // 有筛选时相邻项可能被隐藏，不能用屏幕位置调整原始顺序。
            if (unfiltered) {
                for (int move : new int[]{-1, 1}) {
                    int other = index + move;
                    var button = tool(actions, "down", L10n.tr(move < 0 ? "向上移动" : "向下移动"), title, INK, () -> {
                        if (other < 0 || other >= pins.size()) return;
                        java.util.Collections.swap(pins, index, other);
                        store.pins(platform, pins);
                        refresh.run();
                    });
                    if (move < 0) button.getChildAt(0).setRotation(180);
                    if (other < 0 || other >= pins.size()) {
                        button.setEnabled(false);
                        button.setAlpha(.32f);
                    }
                }
            }
            tool(actions, "close", L10n.tr("从常用栏移除"), title, SECONDARY, () -> {
                pins.remove(item.id);
                store.pins(platform, pins);
                refresh.run();
            });
        }
        // Esc、Tab 等短键名和操作放在同一行。长名称和组合在窄屏上优先显示完整内容。
        int labelWidth = (int) Math.ceil(Math.max(name.getPaint().measureText(title), name.getPaint().measureText(chord)));
        var row = ui.actionRow(caption, actions, () -> Math.max(ui.dp(48), Math.min(ui.dp(180), labelWidth + ui.dp(4))), false, 4);
        row.setPaddingRelative(ui.dp(14), ui.dp(7), ui.dp(6), ui.dp(7));
        return row;
    }

    private FrameLayout tool(LinearLayout actions, String icon, String label, String title, int color, Runnable action) {
        var button = views.tool(icon, label + " · " + title, color, 20, () -> {
            if (actions.isShown() && editor == null && confirmation == null) action.run();
        });
        button.setTooltipText(label);
        actions.addView(button, ui.size(48, 48));
        return button;
    }

    private void openEditor(RemoteShortcuts.Item item) {
        filter = null;
        editor = new Editor(item);
        editor.page.present();
    }

    private record Draft(String name, String platform, int key, List<Integer> modifiers, boolean pin) {}

    private final class Editor {
        final RemoteShortcuts.Item existing;
        final Page page;
        final EditText name = new EditText(context);
        final CheckBox pin = new CheckBox(context);
        final CheckBox[] toggles = new CheckBox[RemoteShortcuts.MODIFIERS.length];
        final List<Integer> keys = RemoteShortcuts.keys();
        final Spinner mainKey = new Spinner(context);
        final TextView preview = label("", 17, accent(), true);
        final TextView error = label("", 14, RED, false);
        String target = platform;
        final Draft initial;

        Editor(RemoteShortcuts.Item item) {
            existing = item;
            page = new Page(L10n.tr(item == null ? "新建快捷键" : "编辑快捷键"), L10n.tr("保存"), this::save);
            name.setTextColor(INK);
            name.setHintTextColor(SECONDARY);
            name.setSingleLine(true);
            name.setHint(L10n.tr("名称"));
            name.setContentDescription(L10n.tr("名称"));
            name.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            name.setSaveEnabled(false);
            name.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(64)});
            name.setText(item == null ? "" : item.name);
            name.setTextSize(16);
            name.setMinHeight(ui.dp(52));
            name.setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9));
            ui.accountInput(name);
            page.body.addView(name);
            page.body.addView(section(L10n.tr("适用远端")));
            page.body.addView(platformTabs(target, value -> {
                if (value.equals(target)) return;
                target = value;
                selectKey(key());
                update();
            }), ui.size(-1, 52));

            page.body.addView(section(L10n.tr("主按键")));
            mainKey.setContentDescription(L10n.tr("主按键"));
            mainKey.setMinimumHeight(ui.dp(48));
            selectKey(item == null ? 83 : item.key);
            mainKey.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override public void onNothingSelected(AdapterView<?> parent) {}
                @Override public void onItemSelected(AdapterView<?> parent, View child, int position, long id) {
                    if (editor == Editor.this) update();
                }
            });
            page.body.addView(mainKey, ui.size(-1, -2));
            page.body.addView(section(L10n.tr("修饰键")));
            var controls = ui.column();
            ui.card(controls, 12);
            // 外接键盘的修饰键名不翻译。两列给 Option、Shift 和超大系统字体留出空间。
            int[] selected = item == null ? new int[]{target.equals("macos") ? 91 : 17} : item.modifiers;
            for (int i = 0; i < toggles.length; i += 2) {
                var line = ui.row();
                for (int j = i; j < i + 2; ++j) {
                    final int code = RemoteShortcuts.MODIFIERS[j];
                    CheckBox toggle = toggles[j] = new CheckBox(context);
                    toggle.setTextSize(14);
                    toggle.setTextColor(INK);
                    toggle.setTextDirection(View.TEXT_DIRECTION_LTR);
                    toggle.setMinHeight(ui.dp(48));
                    toggle.setChecked(Arrays.stream(selected).anyMatch(value -> code == value));
                    toggle.setOnCheckedChangeListener((button, checked) -> update());
                    line.addView(toggle, new LinearLayout.LayoutParams(0, -2, 1));
                }
                controls.addView(line);
            }
            page.body.addView(controls);
            page.body.addView(section(L10n.tr("发送组合")));
            preview.setTextDirection(View.TEXT_DIRECTION_LTR);
            preview.setBackground(ui.background(SOFT_BLUE, 12));
            preview.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
            page.body.addView(preview, ui.size(-1, -2));
            pin.setText(L10n.tr("固定到键盘上方"));
            pin.setTextSize(15);
            pin.setTextColor(INK);
            pin.setMinHeight(ui.dp(52));
            pin.setChecked(item == null ? store.pins(target).size() < RemoteShortcuts.MAX_PINNED
                    : store.pins(target).contains(item.id));
            page.body.addView(pin);
            error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
            error.setVisibility(View.GONE);
            page.body.addView(error);
            if (item != null) {
                var delete = ui.action(L10n.tr("删除"), RED, this::remove);
                delete.setBackground(ui.background(SOFT_RED, 12));
                delete.setSingleLine(false);
                delete.setEllipsize(null);
                ui.gap(page.body, 12);
                page.body.addView(delete, ui.size(-1, -2));
            }
            update();
            initial = draft();
        }

        private int key() {
            return keys.get(Math.max(0, mainKey.getSelectedItemPosition()));
        }

        private void selectKey(int code) {
            String[] options = keys.stream().map(value -> RemoteShortcuts.keyName(value, target)).toArray(String[]::new);
            var adapter = new ArrayAdapter<>(context, android.R.layout.simple_spinner_item, options);
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            mainKey.setAdapter(adapter);
            mainKey.setSelection(keys.indexOf(code));
        }

        private Draft draft() {
            List<Integer> modifiers = new java.util.ArrayList<>();
            for (int i = 0; i < toggles.length; ++i)
                if (toggles[i].isChecked()) modifiers.add(RemoteShortcuts.MODIFIERS[i]);
            return new Draft(name.getText().toString().trim(), target, key(), modifiers, pin.isChecked());
        }

        private void update() {
            for (int i = 0; i < toggles.length; ++i)
                toggles[i].setText(RemoteShortcuts.modifierName(RemoteShortcuts.MODIFIERS[i], target));
            var draft = draft();
            preview.setText(new RemoteShortcuts.Item("", "", target, "mine", draft.key(),
                    draft.modifiers().stream().mapToInt(Integer::intValue).toArray(), false, true).chord());
            error.setVisibility(View.GONE);
        }

        private void save() {
            if (editor != this) return;
            if (android.view.inputmethod.BaseInputConnection.getComposingSpanStart(name.getText()) >= 0) {
                Toast.makeText(context, L10n.tr("请先选词或取消组词"), Toast.LENGTH_SHORT).show();
                return;
            }
            Draft value = draft();
            String result = store.save(existing == null ? null : existing.id, value.name(), value.platform(),
                    value.key(), value.modifiers().stream().mapToInt(Integer::intValue).toArray(), value.pin());
            if (result.isEmpty()) {
                platform = target;
                query = "";
                scrollY = 0;
                manage();
            } else if (value.name().isEmpty()) {
                name.setError(result);
                name.requestFocus();
                page.scroll.smoothScrollTo(0, 0);
            } else {
                hideInput();
                error.setText(result);
                error.setVisibility(View.VISIBLE);
                error.post(() -> page.scroll.smoothScrollTo(0, error.getTop()));
            }
        }

        private void remove() {
            if (existing == null) return;
            confirm(L10n.tr("删除快捷键？"), existing.name + "\n" + existing.chord(), L10n.tr("删除"),
                    L10n.tr("取消"), () -> {
                        store.remove(existing.id);
                        manage();
                    });
        }

        private void leave() {
            Draft value = draft();
            if (initial.equals(value)) {
                manage();
                return;
            }
            confirm(L10n.tr("放弃修改？"), value.name().isEmpty() ? preview.getText().toString() : value.name(),
                    L10n.tr("放弃修改"), L10n.tr("继续编辑"), ShortcutManager.this::manage);
        }

        private void confirm(String title, String detail, String accept, String cancel, Runnable action) {
            if (editor != this || confirmation != null || !isShowing()) return;
            hideInput();
            var dialog = new AlertDialog.Builder(context).setTitle(title).setMessage(detail)
                    .setNegativeButton(cancel, null)
                    .setPositiveButton(accept, (which, button) -> {
                        // 远端结束或平台变更会使整份编辑失效，不能继续处理旧窗口里的删除或放弃。
                        if (confirmation == which && confirmation.isShowing() && editor == this && isShowing())
                            action.run();
                    }).create();
            confirmation = dialog;
            dialog.setOnDismissListener(which -> {
                if (confirmation == which) confirmation = null;
            });
            dialog.show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(RED);
        }
    }
}
