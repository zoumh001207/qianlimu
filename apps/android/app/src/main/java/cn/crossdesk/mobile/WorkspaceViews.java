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

    void touchFeedback(View target) {
        target.setForeground(ripple(Color.TRANSPARENT, 12));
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
        heading.setSingleLine(false);
        heading.setMaxLines(2);
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        bar.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(bar, ui.size(-1, -2));
        return bar;
    }

    View navigation(LinearLayout root, int selected, boolean searching, IntConsumer navigate) {
        View badge = new View(context);
        badge.setVisibility(View.GONE);
        badge.setBackground(ui.background(0xFFDF3857, 5));
        badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        String[] labels = {L10n.tr("设备页签"), L10n.tr("传输"), L10n.tr("记录"), L10n.tr("个人页签")};
        String[] compact = {L10n.tr("首页"), L10n.tr("文件"), L10n.tr("历史简称"), L10n.tr("我")};
        String[] icons = {"display", "transfer", "history", "user"};
        var divider = ui.divider(root);
        var bar = new WorkspaceTabStrip(context);
        bar.setBackgroundColor(SURFACE);
        bar.setPadding(dp(7), 0, dp(7), 0);
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            int color = selected == i ? accent() : SECONDARY;
            LinearLayout button = ui.column();
            button.setGravity(Gravity.CENTER);
            button.setPadding(dp(3), dp(5), dp(3), dp(5));
            button.setMinimumHeight(dp(64));
            button.setBackground(ripple(SURFACE, 14));
            FrameLayout icon = new FrameLayout(context);
            if (i == selected) icon.setBackground(ui.background(SOFT_BLUE, 14));
            icon.addView(ui.icon(icons[i], color), new FrameLayout.LayoutParams(dp(21), dp(21), Gravity.CENTER));
            if (index == PROFILE)
                icon.addView(badge, new FrameLayout.LayoutParams(dp(7), dp(7), Gravity.TOP | Gravity.END));
            button.addView(icon, ui.size(50, 28));
            ui.gap(button, 2);
            TextView caption = label(labels[i], 12, color, selected == i);
            caption.setSingleLine(false);
            caption.setMaxLines(2);
            caption.setGravity(Gravity.CENTER);
            button.addView(caption, ui.size(-1, -2));
            button.setSelected(i == selected);
            command(button, labels[i], () -> navigate.accept(index));
            bar.addNavigation(button, caption, compact[i]);
        }
        root.addView(bar, ui.size(-1, -2));
        if (searching) {
            // 用扣除系统栏和键盘后的高度判断。空间紧张时保留返回键和筛选，优先显示搜索结果。
            root.addOnLayoutChangeListener((host, l, t, r, b, oldL, oldT, oldR, oldB) -> {
                int visibility = b - t < dp(380) ? View.GONE : View.VISIBLE;
                if (bar.getVisibility() != visibility) {
                    divider.setVisibility(visibility);
                    bar.setVisibility(visibility);
                }
            });
        }
        return badge;
    }

    void background(View canvas) {
        canvas.setBackgroundColor(BACKGROUND);
    }

    LinearLayout section(LinearLayout parent, String name) {
        TextView heading = twoLineLabel(name, 17, INK, true);
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        LinearLayout actions = ui.row();
        LinearLayout section = ui.actionRow(heading, actions, () -> textWidth(heading) + dp(6), false);
        section.setMinimumHeight(dp(53));
        parent.addView(section, ui.size(-1, -2));
        return actions;
    }

    LinearLayout moreLink(String text, Runnable action) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        row.setMinimumHeight(dp(48));
        row.setPaddingRelative(dp(7), 0, 0, 0);
        row.setBackground(ripple(Color.TRANSPARENT, 10));
        // 先按完整标题参与宽度测量，窄屏由所在操作行决定是否换行。
        TextView caption = label(text, 12, SECONDARY, false);
        caption.setSingleLine(false);
        caption.setMaxLines(3);
        row.addView(caption, new LinearLayout.LayoutParams(-2, -2, 1));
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
        String title = L10n.tr("快速连接");
        LinearLayout open = ui.row();
        open.setMinimumHeight(dp(48));
        touchFeedback(open);
        TextView caption = label(title, 16, INK, true);
        caption.setSingleLine(false);
        caption.setMaxLines(2);
        open.addView(caption, new LinearLayout.LayoutParams(-2, -2, 1));
        open.addView(ui.icon("next", SECONDARY), ui.size(16, 16));
        command(open, title, expand);
        LinearLayout modes = ui.row();
        // 权限是互斥选项。共享一个浅色底轨，蓝色主按钮留给连接操作。
        modes.setBackground(ui.background(SOFT_BLUE, 11));
        TextView[] options = new TextView[2];
        String[] labels = {L10n.tr("远程控制"), L10n.tr("仅观看")};
        String[] compact = {L10n.tr("控制"), L10n.tr("只看")};
        java.util.function.Consumer<Boolean> select = value -> {
            for (int index = 0; index < options.length; index++) {
                boolean chosen = value == (index == 1);
                TextView item = options[index];
                item.setSelected(chosen);
                item.setBackground(chosen
                        ? new android.graphics.drawable.InsetDrawable(ripple(SURFACE, 8), dp(4))
                        : ripple(Color.TRANSPARENT, 8));
                item.setTypeface(null, chosen ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
                item.setTextColor(chosen ? accent() : SECONDARY);
            }
        };
        for (int i = 0; i < options.length; i++) {
            boolean viewOnly = i == 1;
            String text = labels[i];
            TextView item = ui.action(text, Color.WHITE, () -> {
                select.accept(viewOnly);
                change.accept(viewOnly);
            });
            item.setTextSize(13);
            item.setSingleLine(false);
            item.setEllipsize(null);
            item.setPadding(dp(6), dp(4), dp(6), dp(4));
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
        // 用最宽字重测量两种状态，切换权限时按钮不跳位。读屏始终使用完整权限名称。
        Paint bold = new Paint(options[0].getPaint());
        bold.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        java.util.function.ToIntFunction<String[]> pairWidth = pair -> 2 * Math.max(dp(48),
                dp(16) + (int) Math.ceil(Math.max(bold.measureText(pair[0]), bold.measureText(pair[1]))));
        int fullWidth = pairWidth.applyAsInt(labels);
        int compactWidth = pairWidth.applyAsInt(compact);
        // 按当前译文和实际可用宽度排版。分屏时保留设备码、焦点和权限选中状态。
        LinearLayout heading = new LinearLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int available = MeasureSpec.getSize(widthSpec);
                int nameWidth = dp(16) + textWidth(caption);
                boolean shorten = fullWidth > available && compactWidth <= available;
                int modesWidth = shorten ? compactWidth : fullWidth;
                boolean vertical = modesWidth > available;
                modes.setOrientation(vertical ? VERTICAL : HORIZONTAL);
                for (int i = 0; i < options.length; i++) {
                    String label = shorten ? compact[i] : labels[i];
                    if (!label.contentEquals(options[i].getText())) options[i].setText(label);
                    var size = (LayoutParams) options[i].getLayoutParams();
                    size.width = vertical ? -1 : 0;
                    size.weight = vertical ? 0 : 1;
                }
                boolean stack = nameWidth + dp(8) + modesWidth > available;
                setOrientation(stack ? VERTICAL : HORIZONTAL);
                int targetWidth = Math.max(modesWidth, Math.round(available * .62f));
                var buttons = (LayoutParams) modes.getLayoutParams();
                buttons.width = stack ? -1 : Math.min(targetWidth, available - nameWidth - dp(8));
                open.getLayoutParams().width = stack ? -1 : available - buttons.width;
                ((LayoutParams) caption.getLayoutParams()).weight = stack ? 1 : 0;
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.addView(open, ui.size(-2, -2));
        heading.addView(modes, ui.size(-1, -2));
        form.addView(heading, ui.size(-1, -2));
        ui.gap(form, 8);
        card.addView(form, new FrameLayout.LayoutParams(-1, -2));
        parent.addView(card, ui.size(-1, -2));
        return form;
    }

    private static int textWidth(TextView label) {
        return (int) Math.ceil(android.text.Layout.getDesiredWidth(label.getText(), label.getPaint()));
    }

    LinearLayout profileHeader(ImageView avatar, TextView name, TextView detail, Runnable open) {
        var names = ui.column();
        names.addView(name);
        ui.gap(names, 4);
        names.addView(detail);
        for (TextView label : new TextView[]{name, detail}) {
            MobileUi.wrapLabel(label);
            MobileUi.remeasureOnChange(label);
        }
        // 长昵称、较大的字体或翻译较长时把一部分头像和边距的空间让给文字。
        LinearLayout header = new LinearLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int width = MeasureSpec.getSize(widthSpec) - dp(30 + 56 + 14 + 6 + 19);
                boolean compact = MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED &&
                        (textWidth(name) > width || textWidth(detail) > width * 2);
                int side = dp(compact ? 10 : 15);
                setPaddingRelative(side, dp(12), side, dp(12));
                var size = avatar.getLayoutParams();
                size.width = size.height = dp(compact ? 42 : 56);
                names.setPaddingRelative(dp(compact ? 9 : 14), 0, dp(6), 0);
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        header.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        header.setMinimumHeight(dp(92));
        ui.card(header, 14);
        touchFeedback(header);
        header.addView(avatar, ui.size(56, 56));
        header.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(ui.icon("next", SECONDARY), ui.size(19, 19));
        command(header, L10n.tr("账号中心"), open);
        return header;
    }

    LinearLayout profileShortcuts(TextView... buttons) {
        // 单行时平分宽度。大字号、长译文和账号状态变化后重新测量，避免把按钮挤成省略号。
        LinearLayout bar = new LinearLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int available = MeasureSpec.getSize(widthSpec) - getPaddingStart() - getPaddingEnd();
                int widest = 0;
                for (var button : buttons) widest = Math.max(widest, textWidth(button)
                        + button.getPaddingStart() + button.getPaddingEnd());
                int needed = widest * buttons.length + dp(1) * (buttons.length - 1);
                boolean stack = MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED && needed > available;
                setOrientation(stack ? VERTICAL : HORIZONTAL);
                for (int i = 0; i < getChildCount(); i++) {
                    var params = (LayoutParams) getChildAt(i).getLayoutParams();
                    if (getChildAt(i) instanceof TextView) {
                        params.width = stack ? LayoutParams.MATCH_PARENT : 0;
                        params.weight = stack ? 0 : 1;
                    } else {
                        params.width = stack ? LayoutParams.MATCH_PARENT : dp(1);
                        params.height = stack ? dp(0.5f) : dp(16);
                    }
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPaddingRelative(dp(8), dp(2), dp(8), dp(2));
        for (var button : buttons) {
            if (bar.getChildCount() > 0) {
                var divider = new View(context);
                divider.setBackgroundColor(LINE);
                bar.addView(divider, ui.size(1, 16));
            }
            touchFeedback(button);
            button.setTextSize(14);
            button.setSingleLine(false);
            button.setMaxLines(3);
            button.setPaddingRelative(dp(6), dp(6), dp(6), dp(6));
            MobileUi.wrapLabel(button);
            MobileUi.remeasureOnChange(button);
            bar.addView(button, ui.size(-1, -2));
        }
        return bar;
    }

    LinearLayout whitePanel() {
        LinearLayout panel = ui.column();
        ui.card(panel, 14);
        return panel;
    }

    static void resetPreview(ImageView image) {
        image.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        image.setImageResource(R.drawable.device_preview_placeholder);
        // 只修改当前占位图，不能给 ImageView 设置会作用于真实预览的滤镜。
        if (DARK) image.getDrawable().mutate().setTint(SECONDARY);
    }

    private ImageView preview() {
        ImageView image = new ImageView(context);
        image.setBackgroundColor(DARK ? SURFACE_SOFT : 0xFFF3F7FE);
        resetPreview(image);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }

    private FrameLayout cover() {
        return new FrameLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                // 预览图按整页宽度计算，和官网手机体验的 34cqw 同步。分屏时使用实际窗口宽度。
                int pageWidth = MeasureSpec.getSize(widthSpec) + 2 * dp(18);
                int height = pageWidth < dp(340) ? dp(90)
                        : Math.max(dp(115), Math.min(dp(205), Math.round(pageWidth * .34f)));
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
        if (android.os.Build.VERSION.SDK_INT >= 29)
            detail.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
        detail.setMaxWidth(dp(320));
        panel.addView(detail, ui.size(-2, -2));
        parent.addView(panel, ui.size(-1, -2));
    }

    private LinearLayout presence(String status, boolean online, boolean overPhoto) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        if (overPhoto) {
            // 预览明暗不可控，使用不透明的主题背景和细描边，让状态文字始终清晰。
            GradientDrawable chip = ui.background(SURFACE, 24);
            chip.setStroke(Math.max(1, dp(.5f)), LINE);
            row.setBackground(chip);
            row.setPadding(dp(10), dp(5), dp(10), dp(5));
            row.setMinimumHeight(dp(27.6f));
        }
        View dot = new View(context);
        int color = online ? GREEN : SECONDARY;
        dot.setBackground(ui.background(DARK ? color : online ? 0xFF11AC7C : 0xFF9BAEC4, 4));
        LinearLayout.LayoutParams size = ui.size(6, 6);
        size.setMarginEnd(dp(6));
        row.addView(dot, size);
        TextView state = ui.text(status, 12, true);
        state.setTextColor(color);
        row.addView(state);
        return row;
    }

    void divider(LinearLayout list) {
        View line = new View(context);
        line.setBackgroundColor(LINE);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, Math.max(1, dp(.75f)));
        params.setMargins(dp(15), 0, dp(15), 0);
        list.addView(line, params);
    }

    private View systemIcon(String platform) {
        if ("macos".equals(platform) || "ios".equals(platform)) {
            ImageView mac = new ImageView(context);
            mac.setImageResource(R.drawable.workspace_mac);
            if (DARK) mac.setImageTintList(ColorStateList.valueOf(INK));
            mac.setScaleType(ImageView.ScaleType.FIT_CENTER);
            mac.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            return mac;
        }
        return ui.icon("windows".equals(platform) ? "all-windows"
                : "linux".equals(platform) ? "terminal" : "android".equals(platform) ? "phone" : "display", INK);
    }

    static String systemName(String platform) {
        return switch (platform) {
            case "windows" -> "Windows";
            case "macos" -> "macOS";
            case "android" -> "Android";
            case "ios" -> "iOS";
            case "linux" -> "Linux";
            default -> "";
        };
    }

    private View platformTile(String platform, boolean featured) {
        FrameLayout icon = new FrameLayout(context);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        icon.setBackground(ui.background(SOFT_BLUE, featured ? 13 : 9));
        int size = dp(featured ? 25 : 21);
        icon.addView(systemIcon(platform), new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
        return icon;
    }

    private FrameLayout monitor(ImageView photo) {
        FrameLayout frame = new FrameLayout(context);
        photo.setBackground(ui.background(DARK ? SURFACE_SOFT : 0xFFF3F7FE, 5));
        photo.setClipToOutline(true);
        frame.addView(photo, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        return frame;
    }

    private TextView twoLineLabel(String value, int size, int color, boolean bold) {
        TextView text = label(value, size, color, bold);
        text.setSingleLine(false);
        text.setMaxLines(2);
        return text;
    }

    private TextView deviceCode(String code) {
        TextView detail = ui.text(code, 12, false);
        detail.setTextColor(SECONDARY);
        detail.setTextDirection(View.TEXT_DIRECTION_LTR);
        return detail;
    }

    // 设备状态、收发方向和设备码采用同一布局。空间不够时整段移到下一行。
    private LinearLayout pairedDetails(View badge, TextView detail) {
        if (detail.getText().length() == 0) {
            LinearLayout row = ui.row();
            row.addView(badge);
            return row;
        }
        View separator = new View(context);
        separator.setBackgroundColor(LINE);
        LinearLayout line = new LinearLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                badge.measure(free, free);
                boolean stack = MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED
                        && badge.getMeasuredWidth() + dp(17) + textWidth(detail) > MeasureSpec.getSize(widthSpec);
                setOrientation(stack ? VERTICAL : HORIZONTAL);
                separator.setVisibility(stack ? GONE : VISIBLE);
                detail.setPaddingRelative(stack ? 0 : dp(8), stack ? dp(3) : 0, 0, 0);
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        line.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        line.addView(badge, ui.size(-2, -2));
        LinearLayout.LayoutParams rule = ui.size(1, 12);
        rule.setMarginStart(dp(8));
        line.addView(separator, rule);
        line.addView(detail, ui.size(-2, -2));
        return line;
    }

    // 横排按钮可能将九位设备码挤成两行。优先利用信息行本身的高度，两个操作都保留 48dp 热区。
    private LinearLayout directoryCaption(TextView code, LinearLayout buttons) {
        return new LinearLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int required = getPaddingStart() + getPaddingEnd() + textWidth(code);
                for (int i = 0; i < getChildCount(); i++) {
                    View child = getChildAt(i);
                    if (child == buttons) {
                        for (int n = 0; n < buttons.getChildCount(); n++)
                            required += buttons.getChildAt(n).getLayoutParams().width;
                    } else {
                        int fixed = child.getLayoutParams().width;
                        required += fixed > 0 ? fixed : child.getPaddingStart() + child.getPaddingEnd();
                    }
                }
                buttons.setOrientation(MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED
                        && required > MeasureSpec.getSize(widthSpec) ? VERTICAL : HORIZONTAL);
                super.onMeasure(widthSpec, heightSpec);
            }
        };
    }

    enum DeviceLayout { ROW, PREVIEW_ROW, RECENT, COVER }

    // 目录行可直接收藏，首页仅标出已收藏设备，避免为每行再占一列按钮。
    ImageView device(LinearLayout parent, String title, String platform, String subtitle, String groups,
                     String status, boolean online, boolean remembered, DeviceLayout layout,
                     String description, Runnable open, Runnable menu, boolean favorite, Runnable star) {
        boolean featured = layout == DeviceLayout.RECENT || layout == DeviceLayout.COVER;
        boolean showCover = layout == DeviceLayout.COVER;
        LinearLayout item = featured ? whitePanel() : ui.column();
        ImageView photo = showCover || layout == DeviceLayout.PREVIEW_ROW ? preview() : null;
        if (showCover) {
            FrameLayout cover = cover();
            cover.addView(photo, new FrameLayout.LayoutParams(-1, -1));
            FrameLayout.LayoutParams chip = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
            chip.topMargin = dp(11);
            chip.setMarginStart(dp(13));
            cover.addView(presence(status, online, true), chip);
            item.addView(cover, ui.size(-1, 126));
        }
        TextView code = star == null ? null : deviceCode(subtitle);
        LinearLayout actions = star == null ? null : ui.row();
        LinearLayout caption = star == null ? ui.row() : directoryCaption(code, actions);
        caption.setGravity(Gravity.CENTER_VERTICAL);
        caption.setMinimumHeight(dp(showCover ? 59 : featured ? 84 : 70));
        caption.setPaddingRelative(dp(featured ? 17 : 15), dp(4), dp(9), dp(4));
        if (showCover) {
            caption.addView(systemIcon(platform), ui.size(22, 22));
        } else if (featured) {
            caption.addView(platformTile(platform, true), ui.size(48, 48));
        } else {
            caption.addView(photo == null ? platformTile(platform, false) : monitor(photo), ui.size(46, 33));
        }
        LinearLayout text = ui.column();
        text.setPaddingRelative(dp(showCover ? 11 : 14), dp(showCover ? 2 : 7), 0, dp(showCover ? 2 : 7));
        TextView name = twoLineLabel(title, layout == DeviceLayout.RECENT ? 16 : 15, INK, true);
        text.addView(name, ui.size(-1, -2));
        // 首张设备只补充系统和分组，避免把连接地址作为第二行展示。
        if (star != null) {
            ui.gap(text, 4);
            text.addView(pairedDetails(presence(status, online, false), code), ui.size(-1, -2));
            if (!groups.isEmpty()) {
                ui.gap(text, 3);
                text.addView(twoLineLabel(groups, 12, SECONDARY, false), ui.size(-1, -2));
            }
        } else if (showCover && !subtitle.isEmpty() && !subtitle.equals(title)) {
            text.addView(twoLineLabel(subtitle, 12, SECONDARY, false), ui.size(-1, -2));
        } else if (!showCover) {
            ui.gap(text, featured ? 6 : 4);
            TextView system = twoLineLabel(subtitle.equals(title) ? "" : subtitle, 12, SECONDARY, false);
            text.addView(pairedDetails(presence(status, online, false), system), ui.size(-1, -2));
        }
        caption.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
        if (star == null && favorite) {
            View marker = ui.icon("star-filled", AMBER);
            marker.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams params = ui.size(16, 16);
            params.setMarginEnd(dp(5));
            caption.addView(marker, params);
        }
        if (remembered) {
            View key = ui.icon("key", SECONDARY);
            key.setContentDescription(L10n.tr("已保存密码"));
            caption.addView(key, ui.size(13, 13));
        }
        if (star != null) {
            String action = favorite ? L10n.tr("取消收藏") : L10n.tr("加入收藏");
            View button = tool(favorite ? "star-filled" : "star", action + " · " + title,
                    favorite ? AMBER : SECONDARY, 20, star);
            button.setTooltipText(action);
            button.setSelected(favorite);
            actions.addView(button, ui.size(48, 48));
            caption.addView(actions, ui.size(-2, -2));
        }
        LinearLayout tools = actions == null ? caption : actions;
        tools.addView(tool("more", L10n.tr("更多操作"), SECONDARY, 20, menu), ui.size(48, 48));
        item.addView(caption, ui.size(-1, -2));
        item.setForeground(ripple(Color.TRANSPARENT, featured ? 18 : 0));
        command(item, description, open);
        item.setOnLongClickListener(v -> { menu.run(); return true; });
        parent.addView(item, ui.size(-1, -2));
        return photo;
    }

    View favoriteFilter(boolean checked, Runnable change) {
        String name = L10n.tr("只看收藏");
        FrameLayout filter = tool(checked ? "star-filled" : "star", name, checked ? AMBER : SECONDARY, 21, change);
        filter.setTooltipText(name);
        if (checked) filter.setBackground(ripple(SOFT_AMBER, 14));
        checkableFilter(filter, checked);
        return filter;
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
        TextView only = label(name, 13, checked ? accent() : SECONDARY, checked);
        only.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        only.setPaddingRelative(dp(6), 0, 0, 0);
        filter.addView(only);
        filter.setFocusable(true);
        filter.setContentDescription(name);
        filter.setOnClickListener(v -> change.run());
        checkableFilter(filter, checked);
        return filter;
    }

    private void checkableFilter(View filter, boolean checked) {
        filter.setSelected(checked);
        filter.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.CheckBox");
                info.setCheckable(true);
                info.setChecked(checked);
            }
        });
    }

    /** 筛选项始终可见。右侧操作较长时单独换行，避免重建列表后把选中项挤到屏幕外。 */
    LinearLayout filterBar(LinearLayout parent, String[] labels, int selected, IntConsumer choose) {
        var tabs = new WorkspaceTabStrip(context);
        ui.card(tabs, 12);
        tabs.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            boolean active = selected == i;
            TextView tab = label(labels[i], 13, active ? accent() : SECONDARY, active);
            tab.setGravity(Gravity.CENTER);
            tab.setMinHeight(dp(48));
            tab.setPadding(dp(4), dp(5), dp(4), dp(5));
            tab.setSingleLine(false);
            tab.setMaxLines(2);
            tab.setSelected(active);
            tab.setBackground(new android.graphics.drawable.InsetDrawable(
                    ripple(active ? SOFT_BLUE : Color.TRANSPARENT, 9), dp(3)));
            command(tab, labels[i], () -> choose.accept(index));
            tabs.addFilter(tab, labels[i].equals(L10n.tr("已完成")) ? L10n.tr("完成") : labels[i]);
        }
        LinearLayout bar = new LinearLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int available = MeasureSpec.getSize(widthSpec);
                View action = getChildAt(1);
                int required = 0;
                if (action != null) {
                    int free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                    action.measure(free, free);
                    required = action.getMeasuredWidth() + dp(8);
                }
                boolean stack = action != null && required + tabs.preferredWidth() > available;
                setOrientation(stack ? VERTICAL : HORIZONTAL);
                var size = (LayoutParams) tabs.getLayoutParams();
                size.width = stack ? -1 : available - required;
                size.bottomMargin = stack ? dp(6) : 0;
                if (action != null) {
                    var params = (LayoutParams) action.getLayoutParams();
                    params.setMarginStart(stack ? 0 : dp(8));
                    params.resolveLayoutDirection(getLayoutDirection());
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        bar.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        bar.addView(tabs, ui.size(-1, -2));
        parent.addView(bar, ui.size(-1, -2));
        return bar;
    }

    LinearLayout transferButton(boolean primary, Runnable choose) {
        String title = primary ? L10n.tr("新建传输") : L10n.tr("选择设备传文件");
        LinearLayout button = ui.row();
        button.setGravity(Gravity.CENTER);
        int inset = dp(primary ? 13 : 19);
        int color = Color.WHITE;
        button.setPadding(inset, 0, inset, 0);
        button.setMinimumHeight(dp(48));
        button.setBackground(ripple(DARK ? 0xFF2458CE : BLUE, 12));
        button.addView(ui.icon(primary ? "plus" : "transfer", color), ui.size(17, 17));
        TextView text = label(title, primary ? 13 : 15, color, true);
        text.setSingleLine(false);
        text.setMaxLines(2);
        text.setGravity(Gravity.CENTER);
        text.setPaddingRelative(dp(7), dp(5), 0, dp(5));
        button.addView(text);
        command(button, title, choose);
        return button;
    }

    void transferEmpty(LinearLayout parent, int tab, boolean searching, Runnable choose, Runnable resetFilter) {
        LinearLayout box = whitePanel();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(14), dp(24), dp(14), dp(26));
        ImageView folder = new ImageView(context);
        folder.setImageResource(R.drawable.transfer_folder);
        folder.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        box.addView(folder, ui.size(84, 84));
        ui.gap(box, 12);
        String heading = searching ? L10n.tr("没有匹配的文件") :
                tab == 1 ? L10n.tr("目前没有传输任务") :
                tab == 2 ? L10n.tr("还没有已完成的文件") :
                tab == 3 ? L10n.tr("没有需要关注的传输") : L10n.tr("还没有传输记录");
        TextView title = ui.text(heading, 17, true);
        title.setGravity(Gravity.CENTER);
        box.addView(title, ui.size(-1, -2));
        if (resetFilter == null) {
            ui.gap(box, 7);
            TextView message = ui.text(L10n.tr("在本机与远程电脑之间收发文件"), 14, false);
            message.setTextColor(SECONDARY);
            message.setGravity(Gravity.CENTER);
            box.addView(message, ui.size(-1, -2));
            ui.gap(box, 20);
            box.addView(transferButton(false, choose), ui.size(-2, -2));
        } else {
            ui.gap(box, 8);
            box.addView(pill(L10n.tr("清除筛选"), resetFilter), ui.size(-2, 48));
        }
        parent.addView(box, ui.size(-1, -2));
    }

    View transferRow(TransferHistory.Entry entry, String displayName) {
        LinearLayout row = ui.row();
        row.setPadding(dp(15), dp(14), dp(15), dp(14));
        // 图标只表达收发方向，结果由下方的独立状态文字说明。
        FrameLayout direction = new FrameLayout(context);
        int fill = entry.sending ? (DARK ? SOFT_BLUE : 0xFFEAF1FF) : (DARK ? SOFT_GREEN : 0xFFE3F7EF);
        int ink = entry.sending ? accent() : GREEN;
        direction.setBackground(ui.background(fill, 12));
        direction.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        direction.addView(ui.icon(entry.sending ? "upload" : "download", ink),
                new FrameLayout.LayoutParams(dp(23), dp(23), Gravity.CENTER));
        row.addView(direction, ui.size(42, 42));
        LinearLayout copy = ui.column();
        copy.setPaddingRelative(dp(12), 0, 0, 0);
        TextView title = label(entry.name, 14, INK, true);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout heading = ui.row();
        heading.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        var arrow = ui.icon("down", SECONDARY);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        var chevron = ui.size(16, 16);
        chevron.setMarginStart(dp(8));
        heading.addView(arrow, chevron);
        copy.addView(heading, ui.size(-1, -2));
        ui.gap(copy, 4);
        String code = DeviceCode.format(entry.peer);
        boolean named = !displayName.trim().isEmpty() && !displayName.equals(entry.peer) && !displayName.equals(code);
        TextView name = label(named ? displayName : "", 12, SECONDARY, false);
        TextView identity = deviceCode(code);
        if (named) copy.addView(pairedDetails(name, identity), ui.size(-1, -2));
        else copy.addView(identity);
        ui.gap(copy, 4);
        TextView action = ui.text(entry.direction(), 12, false);
        action.setTextColor(SECONDARY);
        TextView state = ui.text(entry.status(), 12, false);
        state.setTextColor(switch (entry.state) {
            case SAVED, SENT -> GREEN;
            case ACTIVE, SAVING -> accent();
            case RECEIVED, UNKNOWN -> AMBER;
            default -> RED;
        });
        long recordedAt = entry.recordedAt();
        String brief = android.text.format.DateUtils.isToday(recordedAt)
                ? android.text.format.DateFormat.format("HH:mm", recordedAt).toString() : visitDate(recordedAt);
        TextView time = ui.text(brief, 12, false);
        time.setTextColor(SECONDARY);
        copy.addView(ui.actionRow(pairedDetails(action, state), time,
                () -> textWidth(action) + dp(17) + textWidth(state), false, 6), ui.size(-1, -2));
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        // 就地展开长文件名和完整时间。展开操作不读取缓存、不重新发起传输。
        row.setFocusable(true);
        row.setOnClickListener(v -> {
            boolean expanded = !row.isActivated();
            row.setActivated(expanded);
            arrow.setRotation(expanded ? 180 : 0);
            title.setSingleLine(!expanded);
            title.setEllipsize(expanded ? null : TextUtils.TruncateAt.MIDDLE);
            name.setSingleLine(!expanded);
            name.setEllipsize(expanded ? null : TextUtils.TruncateAt.END);
            if (expanded) {
                var locale = context.getResources().getConfiguration().getLocales().get(0);
                String pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "yMMMdHHmmss");
                String exact = new java.text.SimpleDateFormat(pattern, locale).format(new java.util.Date(recordedAt));
                time.setText(entry.receipt > 0 ? "#" + entry.receipt + " · " + exact : exact);
            } else time.setText(brief);
        });
        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
                info.setContentDescription(entry.name + "\n" + (named ? displayName + " · " : "") + code
                        + "\n" + entry.direction() + " · " + entry.status() + " · " + time.getText());
                info.addAction(host.isActivated() ? AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE
                        : AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND);
            }

            @Override public boolean performAccessibilityAction(View host, int actionId, android.os.Bundle arguments) {
                if (actionId == AccessibilityNodeInfo.ACTION_EXPAND || actionId == AccessibilityNodeInfo.ACTION_COLLAPSE)
                    return host.isActivated() != (actionId == AccessibilityNodeInfo.ACTION_EXPAND) && host.performClick();
                return super.performAccessibilityAction(host, actionId, arguments);
            }
        });
        touchFeedback(row);
        return row;
    }

    View clearButton(Runnable clear) {
        return historyAction("wastebasket", L10n.tr("清空记录"), SECONDARY, clear);
    }

    View resetFilters(Runnable reset) {
        return historyAction("undo", L10n.tr("清除筛选"), accent(), reset);
    }

    private View historyAction(String icon, String text, int color, Runnable action) {
        LinearLayout link = ui.row();
        link.setBackground(ripple(Color.TRANSPARENT, 10));
        link.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        link.addView(ui.icon(icon, color), ui.size(16, 16));
        TextView caption = label(text, 13, color, true);
        caption.setSingleLine(false);
        caption.setMaxLines(3);
        caption.setPaddingRelative(dp(5), 0, 0, 0);
        link.addView(caption, new LinearLayout.LayoutParams(-2, -2, 1));
        link.setMinimumHeight(dp(48));
        command(link, text, action);
        return link;
    }

    private String visitDate(long millis) {
        java.util.Locale locale = context.getResources().getConfiguration().getLocales().get(0);
        if (android.text.format.DateUtils.isToday(millis)) {
            return L10n.tr("今天") + " " + android.text.format.DateFormat.format("HH:mm", millis);
        }
        // 今年的记录省略年份，跨年则明确区分，日期格式仍交给当前语言处理。
        var date = java.util.Calendar.getInstance(locale);
        int year = date.get(java.util.Calendar.YEAR);
        date.setTimeInMillis(millis);
        String skeleton = year == date.get(java.util.Calendar.YEAR) ? "MMMdHHmm" : "yMMMdHHmm";
        String pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton);
        return new java.text.SimpleDateFormat(pattern, locale).format(new java.util.Date(millis));
    }

    ImageView historyRow(LinearLayout parent, String title, String identity, String platform, boolean hasPreview,
                         long date, long seconds, Runnable open, Runnable menu) {
        LinearLayout summary = ui.row();
        ImageView image = hasPreview ? preview() : null;
        summary.addView(image == null ? platformTile(platform, false) : monitor(image), ui.size(42, 32));
        LinearLayout details = ui.column();
        details.setPaddingRelative(dp(12), 0, dp(6), 0);
        // 同名设备必须在重新连接前可区分。没有设置名称时直接用分组设备码作标题。
        boolean named = !title.trim().isEmpty() && !DeviceCode.compact(title).equals(DeviceCode.compact(identity));
        TextView name = twoLineLabel(named ? title : identity, 14, INK, true);
        details.addView(name);
        TextView code = named ? deviceCode(identity) : name;
        if (named) {
            ui.gap(details, 3);
            details.addView(code);
        } else code.setTextDirection(View.TEXT_DIRECTION_LTR);
        String system = systemName(platform);
        String time = date > 0 ? visitDate(date) : system;
        String duration = "";
        LinearLayout elapsed = ui.row();
        elapsed.setGravity(Gravity.CENTER_VERTICAL);
        // 旧版只保存设备，不用虚构的连接时长填补旧记录。
        if (seconds >= 0) {
            elapsed.addView(ui.icon("clock", SECONDARY), ui.size(15, 15));
            duration = String.format(java.util.Locale.ROOT, "%02d:%02d:%02d",
                    seconds / 3600, (seconds / 60) % 60, seconds % 60);
            TextView durationLabel = label(duration, 12, SECONDARY, false);
            durationLabel.setTextDirection(View.TEXT_DIRECTION_LTR);
            durationLabel.setPaddingRelative(dp(6), 0, 0, 0);
            elapsed.addView(durationLabel);
        }
        if (seconds >= 0 || !time.isEmpty()) {
            ui.gap(details, 4);
            TextView stamp = ui.text(time, 12, false);
            stamp.setTextColor(SECONDARY);
            details.addView(seconds >= 0 ? pairedDetails(elapsed, stamp) : stamp, ui.size(-1, -2));
        }
        summary.addView(details, new LinearLayout.LayoutParams(0, -2, 1));
        String device = named ? title + " · " + identity : identity;
        TextView reconnect = pill(L10n.tr("重新连接"), open);
        reconnect.setContentDescription(L10n.tr("重新连接") + " " + device);
        reconnect.setMinimumWidth(dp(76));
        reconnect.setMinHeight(dp(48));
        reconnect.setSingleLine(false);
        reconnect.setMaxLines(3);
        MobileUi.wrapLabel(reconnect);
        LinearLayout line = ui.actionRow(summary, reconnect, () -> {
            int free = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
            elapsed.measure(free, free);
            // 缩窄时先将重连按钮移至下一行，不折断设备码和时长。
            return dp(60) + Math.max(textWidth(code), Math.max(dp(80), elapsed.getMeasuredWidth()));
        }, true);
        line.setMinimumHeight(dp(90));
        line.setPaddingRelative(dp(15), dp(9), dp(14), dp(9));
        line.setBackground(ripple(Color.TRANSPARENT, 12));
        String description = device + (time.isEmpty() ? "" : " · " + time)
                + (duration.isEmpty() ? "" : " · " + duration);
        command(line, description + " · " + L10n.tr("更多操作"), menu);
        parent.addView(line, ui.size(-1, -2));
        return image;
    }

    TextView pill(String title, Runnable action) {
        TextView link = label(title, 12, accent(), true);
        link.setMaxWidth(dp(126));
        link.setGravity(Gravity.CENTER);
        link.setBackground(new android.graphics.drawable.InsetDrawable(ripple(SOFT_BLUE, 9), 0, dp(6), 0, dp(6)));
        link.setPadding(dp(11), 0, dp(11), 0);
        command(link, title, action);
        return link;
    }

    void groupLabel(LinearLayout parent, String text) {
        TextView heading = label(text, 14, SECONDARY, true);
        heading.setPaddingRelative(dp(2), dp(4), 0, 0);
        heading.setSingleLine(false);
        heading.setMinimumHeight(dp(43));
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        parent.addView(heading, ui.size(-1, -2));
    }

    private LinearLayout preference(LinearLayout group, String icon, String title, View action) {
        var caption = ui.row();
        caption.addView(ui.icon(icon, SECONDARY), ui.size(21, 21));
        var text = ui.text(title, 15, false);
        text.setPaddingRelative(dp(12), 0, dp(8), 0);
        caption.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
        // 标题优先占满可用区域。较长的画质选项可沿末端单独排一行。
        LinearLayout line = ui.actionRow(caption, action, () -> dp(41) + textWidth(text), false);
        line.setPaddingRelative(dp(15), dp(4), dp(14), dp(4));
        line.setMinimumHeight(dp(56));
        group.addView(line, ui.size(-1, -2));
        return line;
    }

    void qualityPicker(LinearLayout group, String[] choices, int selected, IntConsumer apply) {
        String name = L10n.tr("默认画质");
        LinearLayout picker = ui.row();
        picker.setMinimumHeight(dp(48));
        picker.setGravity(Gravity.CENTER);
        picker.setBackground(new android.graphics.drawable.InsetDrawable(ui.background(SOFT_BLUE, 9), 0, dp(6), 0, dp(6)));
        picker.setPaddingRelative(dp(10), dp(7), dp(6), dp(7));
        picker.setMinimumWidth(dp(64));
        TextView current = label(choices[selected], 13, accent(), true);
        current.setSingleLine(false);
        MobileUi.remeasureOnChange(current);
        current.setGravity(Gravity.CENTER);
        picker.addView(current, new LinearLayout.LayoutParams(0, -2, 1));
        picker.addView(ui.icon("qualityMenu", accent()), ui.size(17, 17));
        LinearLayout row = preference(group, "display", name, picker);
        if (android.os.Build.VERSION.SDK_INT >= 30) row.setStateDescription(current.getText());
        row.setBackground(ripple(Color.TRANSPARENT, 12));
        command(row, name, () -> new android.app.AlertDialog.Builder(context).setTitle(name)
                .setSingleChoiceItems(choices, current.getTag() instanceof Integer value ? value : selected,
                        (dialog, index) -> {
                            current.setText(choices[index]);
                            current.setTag(index);
                            if (android.os.Build.VERSION.SDK_INT >= 30) row.setStateDescription(current.getText());
                            apply.accept(index);
                            dialog.dismiss();
                        }).show());
    }

    void soundSwitch(LinearLayout group, boolean play, java.util.function.Consumer<Boolean> apply) {
        String title = L10n.tr("远程声音");
        android.widget.Switch toggle = new android.widget.Switch(context);
        toggle.setContentDescription(title);
        styleToggle(toggle);
        toggle.setChecked(play);
        toggle.setOnCheckedChangeListener((button, enabled) -> apply.accept(enabled));
        toggle.setMinimumHeight(dp(48));
        LinearLayout row = preference(group, "audio", title, toggle);
        row.setBackground(ripple(Color.TRANSPARENT, 12));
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
        row.setPaddingRelative(dp(15), dp(7), dp(14), dp(7));
        row.addView(ui.icon(icon, SECONDARY), ui.size(21, 21));
        TextView label = label(title, 15, INK, false);
        label.setPaddingRelative(dp(12), 0, dp(6), 0);
        label.setSingleLine(false);
        label.setMaxLines(2);
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(ui.icon("next", SECONDARY), ui.size(16, 16));
        command(row, title, action);
        parent.addView(row, ui.size(-1, -2));
        return row;
    }
}
