package cn.crossdesk.mobile;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.function.IntConsumer;

import static cn.crossdesk.mobile.MobileUi.*;

/** 移动工作台的原生控件。设备身份、连接、预览权限都由宿主提供。 */
final class WorkspaceViews {
    static final int DEVICES = 0, TRANSFERS = 1, HISTORY = 2, PROFILE = 3;
    private final Context context;
    private final MobileUi ui;

    WorkspaceViews(MobileUi ui) {
        this.ui = ui;
        context = ui.context;
    }

    private int dp(float value) { return ui.dp(value); }

    static void command(View view, String label, Runnable action) {
        view.setClickable(true);
        view.setFocusable(true);
        view.setContentDescription(label);
        view.setOnClickListener(v -> action.run());
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
    }

    private RippleDrawable ripple(int fill, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x16205BE2),
                ui.background(fill, radius), ui.background(SURFACE, radius));
    }

    TextView label(String caption, int size, int color, boolean bold) {
        TextView view = ui.text(caption, size, bold);
        view.setTextColor(color);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    FrameLayout tool(String icon, String description, int color, int size, Runnable action) {
        FrameLayout box = new FrameLayout(context);
        box.setBackground(ripple(Color.TRANSPARENT, 14));
        box.addView(ui.icon(icon, color), new FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER));
        command(box, description, action);
        return box;
    }

    LinearLayout toolbar(LinearLayout root, String title) {
        LinearLayout bar = ui.row();
        bar.setPadding(dp(18), dp(6), dp(9), 0);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setMinimumHeight(dp(66));
        TextView heading = label(title, 23, INK, true);
        heading.setMaxLines(2);
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        bar.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(bar, ui.size(-1, -2));
        return bar;
    }

    View navigation(LinearLayout root, int selected, IntConsumer navigate) {
        View badge = new View(context);
        badge.setVisibility(View.GONE);
        badge.setBackground(ui.background(0xFFDF3857, 5));
        badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        String[] labels = {L10n.tr("设备"), L10n.tr("传输"), L10n.tr("记录"), L10n.tr("我的")};
        String[] icons = {"display", "transfer", "history", "user"};
        ui.divider(root);
        LinearLayout bar = ui.row();
        bar.setBackgroundColor(SURFACE);
        bar.setPadding(dp(7), 0, dp(7), 0);
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            int color = selected == i ? BLUE : SECONDARY;
            LinearLayout button = ui.column();
            button.setGravity(Gravity.CENTER);
            button.setPadding(dp(3), dp(8), dp(3), dp(7));
            button.setMinimumHeight(dp(64));
            button.setBackground(ripple(SURFACE, 14));
            if (index == PROFILE) {
                FrameLayout avatar = new FrameLayout(context);
                avatar.addView(ui.icon(icons[i], color), new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
                avatar.addView(badge, new FrameLayout.LayoutParams(dp(7), dp(7), Gravity.TOP | Gravity.END));
                button.addView(avatar, ui.size(36, 22));
            } else {
                button.addView(ui.icon(icons[i], color), ui.size(22, 22));
            }
            ui.gap(button, 4);
            TextView caption = label(labels[i], 12, color, selected == i);
            caption.setGravity(Gravity.CENTER);
            button.addView(caption, ui.size(-1, -2));
            button.setSelected(i == selected);
            command(button, labels[i], () -> navigate.accept(index));
            bar.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
        }
        root.addView(bar, ui.size(-1, -2));
        return badge;
    }

    void background(View canvas) {
        canvas.setBackgroundColor(BACKGROUND);
    }

    LinearLayout section(LinearLayout parent, String name) {
        LinearLayout section = ui.row();
        section.setMinimumHeight(dp(53));
        TextView heading = label(name, 17, INK, true);
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        section.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        parent.addView(section, ui.size(-1, -2));
        return section;
    }

    LinearLayout moreLink(String text, Runnable action) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        row.setMinimumHeight(dp(48));
        row.setPadding(dp(7), 0, 0, 0);
        row.setBackground(ripple(Color.TRANSPARENT, 10));
        row.addView(label(text, 12, SECONDARY, false));
        row.addView(ui.icon("next", SECONDARY), ui.size(14, 14));
        command(row, text, action);
        return row;
    }

    /** 入口始终显示当前权限。调整模式只影响随后发起的连接，不会自动提交目标。 */
    LinearLayout connectPanel(LinearLayout parent, boolean watch, Runnable expand,
                              java.util.function.Consumer<Boolean> change) {
        FrameLayout card = new FrameLayout(context);
        ui.card(card, 16);
        LinearLayout form = ui.column();
        form.setPadding(dp(15), dp(8), dp(15), dp(16));
        LinearLayout heading = ui.row();
        String title = L10n.tr("快速连接");
        LinearLayout open = ui.row();
        open.setMinimumHeight(dp(48));
        TextView caption = label(title, 16, INK, true);
        caption.setMaxLines(2);
        open.addView(caption);
        open.addView(ui.icon("next", SECONDARY), ui.size(16, 16));
        command(open, title, expand);
        boolean stacked = context.getResources().getConfiguration().fontScale > 1.12f ||
                context.getResources().getConfiguration().screenWidthDp < 340 || title.length() > 7;
        if (stacked) form.addView(open, ui.size(-1, -2));
        else heading.addView(open, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout modes = ui.row();
        // 权限是互斥选项。共享一个浅色底轨，蓝色主按钮留给连接操作。
        modes.setBackground(ui.background(SOFT_BLUE, 11));
        TextView[] options = new TextView[2];
        java.util.function.Consumer<Boolean> select = value -> {
            for (int index = 0; index < options.length; index++) {
                boolean chosen = value == (index == 1);
                TextView item = options[index];
                item.setSelected(chosen);
                item.setBackground(chosen
                        ? new android.graphics.drawable.InsetDrawable(ripple(SURFACE, 8), dp(4))
                        : ripple(Color.TRANSPARENT, 8));
                item.setTypeface(null, chosen ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
                item.setTextColor(chosen ? BLUE : SECONDARY);
            }
        };
        for (int i = 0; i < options.length; i++) {
            boolean viewOnly = i == 1;
            String text = L10n.tr(viewOnly ? "仅观看" : "远程控制");
            TextView item = ui.action(text, Color.WHITE, () -> {
                select.accept(viewOnly);
                change.accept(viewOnly);
            });
            item.setTextSize(13);
            item.setSingleLine(false);
            item.setMaxLines(2);
            item.setPadding(dp(4), dp(3), dp(4), dp(3));
            item.setMinHeight(dp(48));
            item.setContentDescription(text);
            item.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName("android.widget.RadioButton");
                    info.setCheckable(true);
                    info.setChecked(host.isSelected());
                }
            });
            options[i] = item;
            var params = new LinearLayout.LayoutParams(0, -2, 1);
            modes.addView(item, params);
        }
        select.accept(watch);
        heading.addView(modes, stacked ? ui.size(-1, -2) : new LinearLayout.LayoutParams(0, -2, 1.65f));
        form.addView(heading, ui.size(-1, -2));
        ui.gap(form, 8);
        card.addView(form, new FrameLayout.LayoutParams(-1, -2));
        parent.addView(card, ui.size(-1, -2));
        return form;
    }

    LinearLayout whitePanel() {
        LinearLayout panel = ui.column();
        ui.card(panel, 14);
        return panel;
    }

    static void resetPreview(ImageView image) {
        image.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        image.setImageResource(R.drawable.device_preview_placeholder);
    }

    private ImageView preview() {
        ImageView image = new ImageView(context);
        image.setBackgroundColor(0xFFF3F7FE);
        resetPreview(image);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }

    private FrameLayout cover() {
        return new FrameLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                // 预览图按整页宽度计算，和官网手机体验的 34cqw 同步。分屏时使用实际窗口宽度。
                int pageWidth = MeasureSpec.getSize(widthSpec) + 2 * dp(18);
                int height = Math.max(dp(115), Math.min(dp(205), Math.round(pageWidth * .34f)));
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
            }
        };
    }

    // 空白页用同一套设备轮廓。无位图资源依赖，并随系统深浅色和像素密度重绘。
    private View devicePair() {
        var symbol = new View(context) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                canvas.scale(getWidth() / 116f, getHeight() / 78f);
                paint.setColor(SOFT_BLUE);
                canvas.drawRoundRect(0, 3, 116, 71, 34, 34, paint);
                paint.setColor(DARK ? 0xFF5677B4 : 0xFF96B8F2);
                canvas.drawRoundRect(45, 48, 55, 65, 2, 2, paint);
                canvas.drawRoundRect(34, 62, 66, 66, 2, 2, paint);
                canvas.drawRoundRect(14, 11, 86, 55, 6, 6, paint);
                paint.setColor(SURFACE);
                canvas.drawRoundRect(17, 14, 83, 50, 4, 4, paint);
                paint.setColor(BLUE);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeWidth(2.6f);
                canvas.drawLine(40, 28, 58, 28, paint);
                canvas.drawLine(54, 24, 58, 28, paint);
                canvas.drawLine(40, 36, 58, 36, paint);
                canvas.drawLine(40, 36, 44, 40, paint);
                canvas.drawRoundRect(72, 26, 100, 70, 5, 5, paint);
                paint.setColor(SURFACE);
                canvas.drawRoundRect(74.5f, 28.5f, 97.5f, 67.5f, 3, 3, paint);
                paint.setColor(BLUE);
                canvas.drawLine(83, 64, 89, 64, paint);
                canvas.drawLine(83, 30, 89, 30, paint);
            }
        };
        symbol.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return symbol;
    }

    void empty(LinearLayout parent, String title, String hint) {
        LinearLayout panel = whitePanel();
        panel.setPadding(dp(18), dp(25), dp(18), dp(27));
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.addView(devicePair(), ui.size(116, 78));
        TextView text = ui.text(title, 16, true);
        text.setGravity(Gravity.CENTER);
        text.setPadding(0, dp(14), 0, dp(5));
        panel.addView(text);
        TextView detail = ui.text(hint, 14, false);
        detail.setGravity(Gravity.CENTER);
        detail.setLineSpacing(dp(4), 1);
        detail.setTextColor(SECONDARY);
        detail.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_BALANCED);
        detail.setMaxWidth(dp(320));
        panel.addView(detail, ui.size(-2, -2));
        parent.addView(panel, ui.size(-1, -2));
    }

    private LinearLayout presence(String status, boolean online, boolean overPhoto) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        if (overPhoto) {
            row.setBackground(ui.background(0xBD0A214C, 14));
            row.setPadding(dp(10), dp(5), dp(10), dp(5));
            row.setMinimumHeight(dp(27.6f));
        }
        View dot = new View(context);
        int color = online ? (overPhoto ? 0xFF46FFAF : 0xFF14BF8E) : (overPhoto ? 0xFFDFE5F1 : 0xFF95A6C2);
        dot.setBackground(ui.background(color, 4));
        LinearLayout.LayoutParams size = ui.size(6, 6);
        size.setMarginEnd(dp(6));
        row.addView(dot, size);
        row.addView(label(status, 12, overPhoto ? Color.WHITE : online ? GREEN : SECONDARY, true));
        return row;
    }

    void divider(LinearLayout list) {
        View line = new View(context);
        line.setBackgroundColor(LINE);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, Math.max(1, dp(.75f)));
        params.setMargins(dp(15), 0, dp(9), 0);
        list.addView(line, params);
    }

    private View systemIcon(String platform) {
        if ("macos".equals(platform) || "ios".equals(platform)) {
            ImageView mac = new ImageView(context);
            mac.setImageResource(R.drawable.workspace_mac);
            mac.setScaleType(ImageView.ScaleType.FIT_CENTER);
            mac.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            return mac;
        }
        return ui.icon("windows".equals(platform) ? "all-windows"
                : "linux".equals(platform) ? "terminal" : "display", INK);
    }

    private FrameLayout monitor(ImageView photo) {
        FrameLayout frame = new FrameLayout(context);
        photo.setBackground(ui.background(0xFFF3F7FE, 5));
        photo.setClipToOutline(true);
        frame.addView(photo, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        return frame;
    }

    ImageView device(LinearLayout parent, String title, String platform, String subtitle,
                     String status, boolean online, boolean remembered, boolean featured,
                     String description, Runnable open, Runnable menu) {
        LinearLayout item = featured ? whitePanel() : ui.column();
        ImageView photo = preview();
        if (featured) {
            FrameLayout cover = cover();
            cover.addView(photo, new FrameLayout.LayoutParams(-1, -1));
            FrameLayout.LayoutParams chip = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
            chip.topMargin = dp(11);
            chip.setMarginStart(dp(13));
            cover.addView(presence(status, online, true), chip);
            item.addView(cover, ui.size(-1, 126));
        }
        LinearLayout caption = ui.row();
        caption.setMinimumHeight(dp(featured ? 59 : 70));
        caption.setPadding(dp(featured ? 17 : 15), dp(4), dp(9), dp(4));
        if (featured) {
            caption.addView(systemIcon(platform), ui.size(22, 22));
        } else {
            caption.addView(monitor(photo), ui.size(46, 33));
        }
        LinearLayout text = ui.column();
        text.setPaddingRelative(dp(featured ? 11 : 14), dp(featured ? 2 : 7), 0, dp(featured ? 2 : 7));
        TextView name = label(title, 15, INK, true);
        text.addView(name, ui.size(-1, -2));
        // 首张设备只补充系统和分组，避免把连接地址作为第二行展示。
        if (featured && !subtitle.isEmpty() && !subtitle.equals(title)) {
            text.addView(label(subtitle, 12, SECONDARY, false), ui.size(-1, -2));
        } else if (!featured) {
            ui.gap(text, 4);
            LinearLayout details = ui.row();
            details.addView(presence(status, online, false));
            View separator = new View(context);
            separator.setBackgroundColor(LINE);
            LinearLayout.LayoutParams rule = ui.size(1, 12);
            rule.setMarginStart(dp(10));
            details.addView(separator, rule);
            TextView detail = label(subtitle, 12, SECONDARY, false);
            detail.setPadding(dp(10), 0, 0, 0);
            details.addView(detail, new LinearLayout.LayoutParams(0, -2, 1));
            text.addView(details);
        }
        caption.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
        if (remembered) {
            View key = ui.icon("key", SECONDARY);
            key.setContentDescription(L10n.tr("已保存密码"));
            caption.addView(key, ui.size(13, 13));
        }
        caption.addView(tool("more", L10n.tr("更多操作"), SECONDARY, 20, menu), ui.size(48, 48));
        item.addView(caption, ui.size(-1, -2));
        item.setForeground(ripple(Color.TRANSPARENT, featured ? 18 : 0));
        command(item, description, open);
        item.setOnLongClickListener(v -> { menu.run(); return true; });
        parent.addView(item, ui.size(-1, -2));
        return photo;
    }

    /** 整行都能切换筛选，读屏时同步报告复选框状态。 */
    LinearLayout onlineFilter(boolean checked, Runnable change) {
        LinearLayout filter = ui.row();
        filter.setMinimumHeight(dp(48));
        filter.setPaddingRelative(dp(8), 0, dp(2), 0);
        filter.setBackground(ripple(Color.TRANSPARENT, 10));
        FrameLayout box = new FrameLayout(context);
        GradientDrawable border = ui.background(checked ? BLUE : SURFACE, 5);
        box.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        border.setStroke(Math.max(1, dp(1)), checked ? BLUE : SECONDARY);
        box.setBackground(border);
        if (checked) box.addView(ui.icon("tick", Color.WHITE),
                new FrameLayout.LayoutParams(dp(13), dp(13), Gravity.CENTER));
        filter.addView(box, ui.size(17, 17));
        String name = L10n.tr("只看在线");
        TextView only = label(name, 13, checked ? BLUE : SECONDARY, checked);
        only.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        only.setPaddingRelative(dp(6), 0, 0, 0);
        filter.addView(only);
        filter.setFocusable(true);
        filter.setContentDescription(name);
        filter.setOnClickListener(v -> change.run());
        filter.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.CheckBox");
                info.setCheckable(true);
                info.setChecked(checked);
            }
        });
        return filter;
    }

    /** 同一组页签用于传输和记录，右边保留当前页面的主操作。 */
    LinearLayout filterBar(LinearLayout parent, String[] labels, int selected, IntConsumer choose) {
        LinearLayout bar = ui.row();
        bar.setMinimumHeight(dp(48));
        bar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout tabs = ui.row();
        tabs.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            boolean active = selected == i;
            FrameLayout tab = new FrameLayout(context);
            tab.setSelected(active);
            tab.setBackground(ripple(Color.TRANSPARENT, 8));
            TextView title = label(labels[i], 13, active ? BLUE : SECONDARY, active);
            title.setMaxWidth(dp(84));
            tab.addView(title, new FrameLayout.LayoutParams(-2, -1, Gravity.CENTER));
            if (active) {
                View line = new View(context);
                line.setBackground(ui.background(BLUE, 2));
                tab.addView(line, new FrameLayout.LayoutParams(dp(22), dp(3), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
            }
            command(tab, labels[i], () -> choose.accept(index));
            LinearLayout.LayoutParams params = ui.size(-2, 48);
            if (i != 0) params.setMarginStart(dp(15));
            tabs.addView(tab, params);
        }
        android.widget.HorizontalScrollView scroller = new android.widget.HorizontalScrollView(context);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroller.addView(tabs, new FrameLayout.LayoutParams(-2, -2));
        bar.addView(scroller, new LinearLayout.LayoutParams(0, -2, 1));
        parent.addView(bar, ui.size(-1, -2));
        return bar;
    }

    LinearLayout transferButton(boolean primary, Runnable choose) {
        String title = primary ? L10n.tr("新建传输") : L10n.tr("选择设备传文件");
        LinearLayout button = ui.row();
        button.setGravity(Gravity.CENTER);
        int inset = dp(primary ? 13 : 19);
        int color = primary ? Color.WHITE : BLUE;
        button.setPadding(inset, 0, inset, 0);
        button.setMinimumHeight(dp(48));
        button.setBackground(ripple(primary ? BLUE : SURFACE, primary ? 9 : 12));
        button.addView(ui.icon(primary ? "plus" : "transfer", color), ui.size(17, 17));
        TextView text = label(title, primary ? 13 : 15, color, true);
        text.setMaxWidth(dp(primary ? 115 : 228));
        text.setPadding(dp(7), 0, 0, 0);
        button.addView(text);
        command(button, title, choose);
        if (!primary) {
            button.setElevation(dp(3));
            if (android.os.Build.VERSION.SDK_INT >= 28) button.setOutlineSpotShadowColor(0x55345FAD);
        }
        return button;
    }

    void transferEmpty(LinearLayout parent, int tab, Runnable choose) {
        LinearLayout box = ui.column();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(0, dp(78), 0, dp(30));
        ImageView folder = new ImageView(context);
        folder.setImageResource(R.drawable.transfer_folder);
        folder.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        box.addView(folder, ui.size(99, 99));
        ui.gap(box, 14);
        String heading = tab == 1 ? L10n.tr("目前没有传输任务") :
                tab == 2 ? L10n.tr("还没有已完成的文件") : L10n.tr("还没有传输记录");
        TextView title = ui.text(heading, 17, true);
        title.setGravity(Gravity.CENTER);
        box.addView(title, ui.size(-1, -2));
        ui.gap(box, 9);
        TextView message = ui.text(L10n.tr("在本机与远程电脑之间收发文件"), 13, false);
        message.setTextColor(SECONDARY);
        message.setGravity(Gravity.CENTER);
        message.setPadding(dp(16), 0, dp(16), 0);
        box.addView(message, ui.size(-1, -2));
        ui.gap(box, 22);
        box.addView(transferButton(false, choose), ui.size(-2, -2));
        parent.addView(box, ui.size(-1, -2));
    }

    void transferRow(LinearLayout list, String filename, String status, double progress) {
        LinearLayout row = ui.row();
        row.setPadding(dp(15), dp(14), dp(15), dp(14));
        ImageView folder = new ImageView(context);
        folder.setImageResource(R.drawable.transfer_folder);
        folder.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(folder, ui.size(42, 42));
        LinearLayout copy = ui.column();
        copy.setPadding(dp(12), 0, 0, 0);
        copy.addView(label(filename, 14, INK, true));
        ui.gap(copy, 5);
        copy.addView(label(status, 12, progress >= 1 ? GREEN : progress < 0 ? RED : SECONDARY, false));
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        list.addView(row, ui.size(-1, -2));
    }

    View clearButton(boolean enabled, Runnable clear) {
        String text = L10n.tr("清空记录");
        LinearLayout link = ui.row();
        link.setBackground(ripple(Color.TRANSPARENT, 10));
        link.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        link.addView(ui.icon("wastebasket", SECONDARY), ui.size(16, 16));
        TextView caption = label(text, 13, SECONDARY, true);
        caption.setMaxWidth(dp(122));
        caption.setPadding(dp(5), 0, 0, 0);
        link.addView(caption);
        link.setMinimumHeight(dp(48));
        command(link, text, clear);
        link.setEnabled(enabled);
        link.setAlpha(enabled ? 1f : .45f);
        return link;
    }

    private String visitDate(long millis) {
        java.util.Locale locale = context.getResources().getConfiguration().getLocales().get(0);
        if (android.text.format.DateUtils.isToday(millis)) {
            return L10n.tr("今天") + " " + android.text.format.DateFormat.format("HH:mm", millis);
        }
        String pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "MMMdHHmm");
        return new java.text.SimpleDateFormat(pattern, locale).format(new java.util.Date(millis));
    }

    ImageView historyRow(LinearLayout parent, String title, String identity, String system, long date,
                         long seconds, Runnable open, Runnable menu) {
        LinearLayout line = ui.row();
        line.setMinimumHeight(dp(90));
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(15), dp(9), dp(14), dp(9));
        ImageView image = preview();
        line.addView(monitor(image), ui.size(42, 32));
        LinearLayout details = ui.column();
        details.setPadding(dp(12), 0, dp(6), 0);
        details.addView(label(title, 14, INK, true));
        ui.gap(details, 3);
        String time = date > 0 ? visitDate(date) : identity;
        details.addView(label(time, 12, SECONDARY, false));
        ui.gap(details, 5);
        LinearLayout elapsed = ui.row();
        elapsed.setGravity(Gravity.CENTER_VERTICAL);
        // 旧版只保存设备，不用虚构的连接时长填补旧记录。
        if (seconds >= 0) {
            elapsed.addView(ui.icon("clock", SECONDARY), ui.size(15, 15));
            String duration = String.format(java.util.Locale.ROOT, "%02d:%02d:%02d",
                    seconds / 3600, (seconds / 60) % 60, seconds % 60);
            TextView durationLabel = label(duration, 12, SECONDARY, false);
            durationLabel.setPadding(dp(6), 0, 0, 0);
            elapsed.addView(durationLabel);
        } else if (date > 0 || !system.isEmpty()) {
            elapsed.addView(label(date > 0 ? identity : system, 12, SECONDARY, false));
        }
        details.addView(elapsed);
        line.addView(details, new LinearLayout.LayoutParams(0, -2, 1));
        line.setBackground(ripple(Color.TRANSPARENT, 12));
        command(line, title + "，" + time + "，" + L10n.tr("更多操作"), menu);
        TextView reconnect = pill(L10n.tr("重新连接"), open);
        reconnect.setMinimumWidth(dp(76));
        line.addView(reconnect, ui.size(-2, 48));
        parent.addView(line, ui.size(-1, -2));
        return image;
    }

    TextView pill(String title, Runnable action) {
        TextView link = label(title, 12, BLUE, true);
        link.setMaxWidth(dp(126));
        link.setGravity(Gravity.CENTER);
        link.setBackground(new android.graphics.drawable.InsetDrawable(ripple(SOFT_BLUE, 9), 0, dp(6), 0, dp(6)));
        link.setPadding(dp(11), 0, dp(11), 0);
        command(link, title, action);
        return link;
    }

    void groupLabel(LinearLayout parent, String text) {
        TextView heading = label(text, 14, SECONDARY, true);
        heading.setPadding(0, dp(8), 0, 0);
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        parent.addView(heading, ui.size(-1, 49));
    }

    LinearLayout preference(LinearLayout group, String title) {
        LinearLayout line = ui.row();
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(14), dp(8), dp(14), dp(8));
        line.setMinimumHeight(dp(58));
        var text = label(title, 15, INK, false);
        text.setPaddingRelative(0, 0, dp(8), 0);
        text.setSingleLine(false);
        text.setMaxLines(2);
        line.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
        group.addView(line);
        return line;
    }

    void qualityPicker(LinearLayout group, String[] choices, int selected, IntConsumer apply) {
        String name = L10n.tr("默认画质");
        LinearLayout row = preference(group, name);
        LinearLayout picker = ui.row();
        picker.setGravity(Gravity.CENTER);
        picker.setBackground(ui.background(SOFT_BLUE, 8));
        picker.setPadding(dp(10), 0, dp(6), 0);
        picker.setMinimumWidth(dp(64));
        TextView current = label(choices[selected], 13, BLUE, true);
        current.setMaxWidth(dp(88));
        picker.addView(current);
        picker.addView(ui.icon("qualityMenu", BLUE), ui.size(17, 17));
        row.addView(picker, ui.size(-2, 48));
        row.setBackground(ripple(Color.TRANSPARENT, 12));
        command(row, name, () -> new android.app.AlertDialog.Builder(context).setTitle(name)
                .setSingleChoiceItems(choices, current.getTag() instanceof Integer value ? value : selected,
                        (dialog, index) -> {
                            current.setText(choices[index]);
                            current.setTag(index);
                            apply.accept(index);
                            dialog.dismiss();
                        }).show());
    }

    void soundSwitch(LinearLayout group, boolean play, java.util.function.Consumer<Boolean> apply) {
        String title = L10n.tr("远程声音");
        LinearLayout row = preference(group, title);
        android.widget.Switch toggle = new android.widget.Switch(context);
        toggle.setContentDescription(title);
        styleToggle(toggle);
        toggle.setChecked(play);
        toggle.setOnCheckedChangeListener((button, enabled) -> apply.accept(enabled));
        row.addView(toggle, ui.size(-2, 48));
        row.setOnClickListener(v -> toggle.toggle());
    }

    void styleToggle(android.widget.Switch toggle) {
        toggle.setShowText(false);
        toggle.setSplitTrack(false);
        toggle.setSwitchMinWidth(dp(42));
        // Switch 会用滑块的光学边距裁剪轨道。把留白画在滑块内部，保留系统的拖动和无障碍行为。
        GradientDrawable knob = new GradientDrawable() {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override public void draw(Canvas canvas) {
                paint.setColor(Color.WHITE);
                canvas.drawCircle(getBounds().exactCenterX(), getBounds().exactCenterY(), dp(9), paint);
            }
        };
        knob.setSize(dp(21), dp(24));
        toggle.setThumbDrawable(knob);
        GradientDrawable track = ui.background(BLUE, 12);
        track.setSize(dp(42), dp(24));
        toggle.setTrackDrawable(track);
        toggle.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        toggle.setTrackTintList(new ColorStateList(new int[][]{
                new int[]{android.R.attr.state_checked}, new int[]{}
        }, new int[]{BLUE, FIELD_LINE}));
    }

    LinearLayout entry(LinearLayout parent, String icon, String title, Runnable action) {
        LinearLayout row = ui.row();
        row.setMinimumHeight(dp(54));
        row.setBackground(ripple(Color.TRANSPARENT, 12));
        row.setPadding(dp(17), dp(7), dp(13), dp(7));
        row.addView(ui.icon(icon, SECONDARY), ui.size(21, 21));
        TextView label = label(title, 15, INK, false);
        label.setPadding(dp(13), 0, dp(6), 0);
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(ui.icon("next", SECONDARY), ui.size(16, 16));
        command(row, title, action);
        parent.addView(row, ui.size(-1, -2));
        return row;
    }
}
