package cn.crossdesk.mobile;

import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/** 旋转屏幕或打开软键盘时只重排现有视图，保留输入、焦点和滚动位置。 */
@android.annotation.SuppressLint("ViewConstructor")
final class HomeLayout extends ScrollView {
    final LinearLayout panels;
    private final MobileUi ui;

    HomeLayout(MobileUi ui) {
        super(ui.context);
        this.ui = ui;
        setOverScrollMode(View.OVER_SCROLL_NEVER);
        setFillViewport(true);
        setVerticalScrollBarEnabled(false);
        setClipChildren(false);
        setClipToPadding(false);
        panels = ui.column();
        panels.setGravity(Gravity.TOP);
        panels.setClipChildren(false);
        panels.setClipToPadding(false);
        addView(panels, new LayoutParams(-1, -2));
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int inset = ui.dp(18);
        panels.setPadding(inset, ui.dp(6), inset, ui.dp(22));
        boolean wide = width >= ui.dp(760) && panels.getChildCount() == 2;
        panels.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if (panels.getChildCount() == 2) {
            View lead = panels.getChildAt(0), records = panels.getChildAt(1);
            LinearLayout.LayoutParams first = (LinearLayout.LayoutParams) lead.getLayoutParams();
            first.width = wide ? ui.dp(330) : -1;
            first.height = -2;
            first.gravity = Gravity.TOP;
            LinearLayout.LayoutParams second = (LinearLayout.LayoutParams) records.getLayoutParams();
            second.width = wide ? 0 : -1;
            second.height = -2;
            second.weight = wide ? 1 : 0;
            second.setMarginStart(wide ? ui.dp(24) : 0);
            second.resolveLayoutDirection(panels.getLayoutDirection());
        }
        super.onMeasure(widthSpec, heightSpec);
    }
}
