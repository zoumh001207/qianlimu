package cn.crossdesk.mobile;

import android.annotation.SuppressLint;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;

/** 会话菜单只改变控件位置，旋转和分屏时沿用原来的滚动内容、焦点及返回路径。 */
@SuppressLint("ViewConstructor")
final class SessionMenuLayout extends ViewGroup {
    private final MobileUi ui;
    private final View back, close, divider;
    private final TextView title, disconnect;
    private final ScrollView scroll;
    private int rail, header;
    private boolean split;

    SessionMenuLayout(MobileUi ui, View back, TextView title, View close, ScrollView scroll, TextView disconnect) {
        super(title.getContext());
        this.ui = ui;
        this.back = back;
        this.title = title;
        this.close = close;
        this.scroll = scroll;
        this.disconnect = disconnect;
        divider = new View(getContext());
        divider.setBackgroundColor(MobileUi.LINE);
        divider.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (back != null) addView(back);
        addView(title);
        addView(close);
        addView(scroll);
        addView(disconnect);
        addView(divider);
        ui.card(this, 18);
        setElevation(ui.dp(12));
        setClickable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            setAccessibilityPaneTitle(title.getText());
            title.setAccessibilityHeading(true);
        }
    }

    static int width(MobileUi ui, int width, int height, int columns) {
        int target = columns == 4 ? ui.dp(380) : columns == 2 ? ui.dp(360)
                : Math.max(ui.dp(280), Math.min(ui.dp(340), width - ui.dp(160)));
        // 两栏至少给工具保留约 300 dp。额外宽度只用于短窗口，避免平时遮挡远端画面。
        if (width >= ui.dp(540) && height <= ui.dp(360)) {
            target += ui.dp(columns == 2 ? 200 : 168);
        }
        return Math.max(1, Math.min(width - ui.dp(16), target));
    }

    private static int exact(int value) {
        return MeasureSpec.makeMeasureSpec(Math.max(1, value), MeasureSpec.EXACTLY);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int space = Math.max(1, width - 2 * ui.dp(12));
        int limit = Math.max(1, MeasureSpec.getSize(heightSpec) - 2 * ui.dp(12));
        int button = ui.dp(48);
        int natural = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        if (back != null) back.measure(exact(button), exact(button));
        close.measure(exact(button), exact(button));
        // 单栏宽度最多 380 dp。先试排侧栏，超大字体和长译文排不下时回退到通栏。
        split = width >= ui.dp(440);
        if (split) {
            rail = ui.dp(getResources().getConfiguration().fontScale > 1.4f ? 176 : 144);
            title.measure(exact(rail), natural);
            disconnect.measure(exact(rail), natural);
            header = button + title.getMeasuredHeight() + disconnect.getMeasuredHeight() + ui.dp(12);
            split = header <= limit;
        }
        int used;
        if (split) {
            int body = space - rail - ui.dp(24);
            scroll.measure(exact(body), MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
            used = Math.max(header, scroll.getMeasuredHeight());
            divider.measure(exact(1), exact(used));
        } else {
            title.measure(exact(space - button * (back == null ? 1 : 2)), natural);
            disconnect.measure(exact(space), natural);
            header = Math.max(title.getMeasuredHeight(), button);
            int fixed = header + ui.dp(6) + ui.dp(8) + disconnect.getMeasuredHeight();
            scroll.measure(exact(space), MeasureSpec.makeMeasureSpec(Math.max(1, limit - fixed), MeasureSpec.AT_MOST));
            used = Math.min(limit, fixed + scroll.getMeasuredHeight());
            divider.measure(exact(1), exact(1));
        }
        setMeasuredDimension(width, resolveSize(used + 2 * ui.dp(12), heightSpec));
    }

    private void place(View child, int start, int y) {
        int x = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? getWidth() - start - child.getMeasuredWidth() : start;
        child.layout(x, y, x + child.getMeasuredWidth(), y + child.getMeasuredHeight());
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int pad = ui.dp(12);
        int button = close.getMeasuredHeight();
        int actionY = getHeight() - pad - disconnect.getMeasuredHeight();
        int navY = split ? pad : pad + (header - button) / 2;
        if (back != null) place(back, pad, navY);
        place(close, split ? pad + rail - button : getWidth() - pad - button, navY);
        place(disconnect, pad, actionY);
        if (split) {
            place(title, pad, (pad + button + actionY - title.getMeasuredHeight()) / 2);
            place(divider, pad + rail + ui.dp(12), pad);
            place(scroll, pad + rail + ui.dp(24), pad);
        } else {
            divider.layout(0, 0, 0, 0);
            place(title, pad + (back == null ? 0 : button), pad + (header - title.getMeasuredHeight()) / 2);
            place(scroll, pad, pad + header + ui.dp(6));
        }
    }
}
