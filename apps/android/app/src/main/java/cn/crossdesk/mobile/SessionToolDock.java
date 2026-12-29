package cn.crossdesk.mobile;

import android.annotation.SuppressLint;
import android.text.Layout;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 竖屏会话底部操作区。排版只占用画面下方的空间，不更改视频比例或鼠标坐标。 */
@SuppressLint("ViewConstructor")
final class SessionToolDock extends HorizontalScrollView {
    private final FrameLayout tools;
    private final MobileUi ui;
    private final int[] widths = new int[6];

    SessionToolDock(MobileUi ui) {
        super(ui.context);
        this.ui = ui;
        tools = new FrameLayout(ui.context);
        tools.setClickable(true);
        addView(tools, new LayoutParams(-2, -1));
        setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        setFillViewport(true);
        setHorizontalFadingEdgeEnabled(true);
        setFadingEdgeLength(ui.dp(14));
    }

    void addTool(LinearLayout tile) {
        tools.addView(tile, new LayoutParams(-2, -1, Gravity.START | Gravity.TOP));
    }

    static void measureCaption(LinearLayout tile, TextView caption, MobileUi ui) {
        int text = (int) Math.ceil(Layout.getDesiredWidth(caption.getText(), caption.getPaint()));
        tile.setMinimumWidth(Math.max(ui.dp(48), text + ui.dp(10)));
    }

    // 空间充裕时等宽，长译名先借用短标签的空白。大字号换行后仍给触控板保留操作空间。
    int arrange(int width, int room) {
        int edge = ui.dp(9), available = Math.max(0, width - edge * 2);
        int count = 0, total = 0;
        for (int i = 0; i < tools.getChildCount(); ++i) {
            var tile = tools.getChildAt(i);
            if (tile.getVisibility() == GONE) continue;
            widths[count++] = tile.getMinimumWidth();
            total += tile.getMinimumWidth();
        }
        boolean wrap = count == 6 && total > available && room >= ui.dp(255);
        int columns = wrap ? 3 : count;
        int rowHeight = wrap ? ui.dp(60) : ui.dp(63);
        // 特别窄的分屏或长译名允许横向滑动，避免缩小字号或截掉按钮名。
        int x = edge, right = 0, column = 0, row = 0, offset = 0, spare = 0;
        boolean equal = false;
        for (int i = 0; i < tools.getChildCount(); ++i) {
            var tile = tools.getChildAt(i);
            if (tile.getVisibility() == GONE) continue;
            if (column == 0) {
                int largest = 0, sum = 0;
                for (int c = 0; c < columns; ++c) {
                    largest = Math.max(largest, widths[offset + c]);
                    sum += widths[offset + c];
                }
                equal = largest * columns <= available;
                spare = equal ? available : Math.max(0, available - sum);
                x = edge;
            }
            int part = spare / (columns - column);
            spare -= part;
            var params = (LayoutParams) tile.getLayoutParams();
            params.setMarginStart(x);
            params.resolveLayoutDirection(getLayoutDirection());
            params.topMargin = ui.dp(5) + row * rowHeight;
            params.width = (equal ? 0 : widths[offset]) + part;
            params.height = rowHeight;
            x += params.width;
            right = Math.max(right, x);
            ++offset;
            if (++column == columns) {
                column = 0;
                ++row;
            }
        }
        if (tools.getMinimumWidth() != right + edge) tools.setMinimumWidth(right + edge);
        int height = rowHeight * (wrap ? 2 : 1) + ui.dp(15);
        getLayoutParams().height = height;
        return height;
    }
}
