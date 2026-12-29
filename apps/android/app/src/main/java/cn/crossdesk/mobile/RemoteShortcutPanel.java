package cn.crossdesk.mobile;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** The preset panel occupies the keyboard keybed; editing uses a separate local window. */
final class RemoteShortcutPanel {
    private final Context context;
    private final MobileUi ui;
    final RemoteShortcuts store;
    private final Consumer<RemoteShortcuts.Item> send;
    private final Runnable changed;
    private String platform="unknown";
    private int category,page;
    private ShortcutManager manager;
    RemoteShortcutPanel(Context context,MobileUi ui,Consumer<RemoteShortcuts.Item> send,Runnable changed){this.context=context;this.ui=ui;this.send=send;this.changed=changed;store=new RemoteShortcuts(context);}
    void platform(String value){String next=RemoteShortcuts.platform(value);if(!platform.equals(next)){platform=next;page=0;close();}}
    void close() {
        if (manager == null) return;
        var window = manager;
        manager = null;
        window.dismiss();
    }
    private boolean dark(){return (context.getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;}
    private int ink(){return dark()?Color.WHITE:0xFF202124;}
    private int surface(){return dark()?0xFF202124:0xFFF1F3F6;}
    private TextView text(String value,int size){TextView text=ui.text(value,size,false);text.setTextColor(ink());return text;}
    private TextView button(String value,Runnable action){TextView button=ui.action(value,ink(),action);button.setTextSize(13);button.setMinHeight(ui.dp(48));button.setPadding(ui.dp(8),0,ui.dp(8),0);return button;}
    private void refresh(){changed.run();}
    View create(int width) {
        LinearLayout root = ui.column();
        root.setPadding(ui.dp(6), 0, ui.dp(6), 0);
        String[] groups = {"common", "keys", "system", "mine"};
        String[] labels = {L10n.tr("常用"), L10n.tr("按键"), L10n.tr("系统"), L10n.tr("我的")};
        var tabs = new SegmentedControl(ui, labels, category, true, index -> {
            category = index;
            page = 0;
            refresh();
        });
        for (int i = 0; i < tabs.getChildCount(); ++i) {
            var tab = (TextView) tabs.getChildAt(i);
            tab.getLayoutParams().height = LinearLayout.LayoutParams.MATCH_PARENT;
            tab.setPadding(ui.dp(4), 0, ui.dp(4), 0);
            RemoteKeyLabels.fit(tab, 13, 1);
        }
        root.addView(tabs, ui.size(-1, 48));
        if (category == 2 && platform.equals("linux")) {
            Spinner desktop = spinner(new String[]{L10n.tr("选择桌面方案"), "GNOME", "KDE Plasma"},
                    store.desktop().equals("gnome") ? 1 : store.desktop().equals("kde") ? 2 : 0, index -> {
                        String next = index == 1 ? "gnome" : index == 2 ? "kde" : "";
                        if (!store.desktop().equals(next)) {
                            store.desktop(next);
                            page = 0;
                            refresh();
                        }
                    });
            root.addView(desktop, ui.size(-1, 40));
        }

        List<RemoteShortcuts.Item> items = new ArrayList<>();
        for (RemoteShortcuts.Item item : store.items(platform))
            if (item.group.equals(groups[category])) items.add(item);
        int count = Math.max(1, (items.size() + 5) / 6);
        page = Math.min(page, count - 1);
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout grid = ui.column();
        scroll.addView(grid, new FrameLayout.LayoutParams(-1, -2));
        if (items.isEmpty()) {
            TextView empty = text(L10n.tr(platform.equals("unknown") ? "等待远端平台信息"
                    : category == 2 ? "选择桌面方案以加载系统预设" : "还没有自定义快捷键"), 13);
            empty.setGravity(Gravity.CENTER);
            grid.addView(empty, ui.size(-1, -1));
        } else {
            // 每页六个快捷键的顺序不变。窄屏大字改用两列，必要时在面板内滚动。
            float font = context.getResources().getConfiguration().fontScale;
            int columns = width < ui.dp(300 + Math.max(0, font - 1) * 144) ? 2 : 3;
            int textWidth = (width - root.getPaddingLeft() - root.getPaddingRight()) / columns
                    - 2 * (ui.dp(3) + ui.dp(4)) - 1;
            for (int offset = 0; offset < 6; offset += columns) {
                LinearLayout line = ui.row();
                for (int col = 0; col < columns; ++col) {
                    int index = page * 6 + offset + col;
                    var params = new LinearLayout.LayoutParams(0, -1, 1);
                    params.setMargins(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3));
                    line.addView(index < items.size() ? shortcutTile(items.get(index), textWidth) : new View(context), params);
                }
                grid.addView(line, new LinearLayout.LayoutParams(-1, -2, 1));
            }
        }
        root.addView(pageActions(count), ui.size(-1, 48));
        return root;
    }

    private View shortcutTile(RemoteShortcuts.Item item, int width) {
        LinearLayout tile = ui.column();
        tile.setGravity(Gravity.CENTER);
        tile.setMinimumHeight(ui.dp(48));
        tile.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        tile.setBackground(ui.background(dark() ? 0xFF353A43 : Color.WHITE, 7));
        TextView name = text(item.title(), 13);
        name.setGravity(Gravity.CENTER);
        if (!item.custom) {
            // 预设里较长的单词尽量完整显示。多词短语仍按词换行。
            float longest = 0;
            for (String word : item.title().split(" +")) longest = Math.max(longest, name.getPaint().measureText(word));
            if (longest > width && width > 0)
                name.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                        Math.max(ui.dp(13), (int) (name.getTextSize() * width / longest)));
            MobileUi.wrapLabel(name);
        } else {
            name.setMaxLines(3);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tile.setTooltipText(item.title());
        }
        tile.addView(name, ui.size(-1, -2));
        String keys = item.chord();
        if (!keys.equals(item.title())) {
            TextView chord = text(keys, 11);
            chord.setTextDirection(View.TEXT_DIRECTION_LTR);
            chord.setGravity(Gravity.CENTER);
            chord.setTextColor(dark() ? 0xFFBFCDE0 : 0xFF425A7B);
            tile.addView(chord, ui.size(-1, -2));
            tile.setContentDescription(item.title() + ", " + keys);
        } else {
            tile.setContentDescription(item.title());
        }
        tile.setFocusable(true);
        tile.setOnClickListener(v -> {
            if (v.isShown() && v.isAttachedToWindow()) send.accept(item);
        });
        return tile;
    }

    private View pageActions(int count) {
        LinearLayout footer = ui.row();
        if (count > 1) {
            var previous = pageButton(false, page > 0);
            var next = pageButton(true, page + 1 < count);
            footer.addView(previous, ui.size(48, 48));
            TextView number = text((page + 1) + " / " + count, 12);
            number.setGravity(Gravity.CENTER);
            // 导航布局跟随语言方向，页码与总页数仍按数字顺序阅读。
            number.setTextDirection(View.TEXT_DIRECTION_LTR);
            RemoteKeyLabels.fit(number, 12, 1);
            footer.addView(number, ui.size(52, 48));
            footer.addView(next, ui.size(48, 48));
        } else {
            TextView system = text(RemoteShortcuts.platformName(platform), 12);
            system.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            RemoteKeyLabels.fit(system, 12, 1);
            footer.addView(system, new LinearLayout.LayoutParams(0, -1, 1));
        }
        TextView edit = button(L10n.tr("管理与自定义"), this::manage);
        edit.setOnClickListener(view -> {
            if (view.isShown() && view.isAttachedToWindow()) manage();
        });
        edit.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        edit.setEnabled(!platform.equals("unknown"));
        edit.setTextColor(edit.isEnabled() ? MobileUi.accent() : ink());
        edit.setAlpha(edit.isEnabled() ? 1 : .6f);
        RemoteKeyLabels.fit(edit, 13, 2);
        footer.addView(edit, new LinearLayout.LayoutParams(0, -1, 2));
        return footer;
    }

    private View pageButton(boolean next, boolean enabled) {
        boolean rtl = context.getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        TextView view = button(next != rtl ? "›" : "‹", () -> {
            page += next ? 1 : -1;
            refresh();
        });
        // 箭头已按布局方向选择，避免系统再次镜像。
        view.setTextDirection(View.TEXT_DIRECTION_LTR);
        view.setTextSize(20);
        RemoteKeyLabels.fit(view, 20, 1);
        view.setEnabled(enabled);
        view.setAlpha(enabled ? 1 : .4f);
        view.setContentDescription(L10n.tr(next ? "下一页" : "上一页"));
        return view;
    }

    private Spinner spinner(String[] labels,int selected,Consumer<Integer> changed){Spinner spinner=new Spinner(context);ArrayAdapter<String> adapter=new ArrayAdapter<>(context,android.R.layout.simple_spinner_dropdown_item,labels);spinner.setAdapter(adapter);spinner.setSelection(selected);spinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){public void onNothingSelected(android.widget.AdapterView<?> p){}public void onItemSelected(android.widget.AdapterView<?> p,View v,int position,long id){changed.accept(position);}});return spinner;}
    private void manage() {
        if (manager != null || platform.equals("unknown")) return;
        manager = new ShortcutManager(context, ui, store, platform);
        manager.setOnDismissListener(dialog -> {
            if (manager != dialog) return;
            manager = null;
            refresh();
        });
        manager.show();
    }
}
