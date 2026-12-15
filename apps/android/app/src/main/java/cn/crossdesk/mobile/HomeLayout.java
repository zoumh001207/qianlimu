package cn.crossdesk.mobile;

import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/** 窗口变化时复用已有面板，保留输入、焦点和滚动状态。 */
@android.annotation.SuppressLint("ViewConstructor")
final class HomeLayout extends ScrollView {
    final LinearLayout panels;
    private final MobileUi ui;
    private int panelHeight;
    private MobileUi.EmptyHistory empty;

    void addEmptyHistory(LinearLayout recent, LinearLayout message) {
        empty = ui.new EmptyHistory(message);
        recent.addView(empty, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    HomeLayout(MobileUi ui){
        super(ui.context);this.ui=ui;
        setOverScrollMode(View.OVER_SCROLL_NEVER);
        setFillViewport(true);setClipChildren(false);setClipToPadding(false);
        panels=new LinearLayout(ui.context){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                // 先排版实际标题与开关。软键盘和大字同时出现时，给文字留足空间后再允许整页滚动。
                super.onMeasure(widthSpec,MeasureSpec.makeMeasureSpec(panelHeight,MeasureSpec.EXACTLY));
                if (empty != null && empty.neededHeight > empty.getMeasuredHeight()) {
                    int extra = empty.neededHeight - empty.getMeasuredHeight();
                    super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(panelHeight + extra, MeasureSpec.EXACTLY));
                }
            }
        };panels.setGravity(Gravity.TOP);
        panels.setPadding(ui.dp(20),ui.dp(24),ui.dp(20),ui.dp(12));
        panels.setClipChildren(false);panels.setClipToPadding(false);
        addView(panels,new LayoutParams(-1,-1));
    }

    @Override protected void onMeasure(int widthSpec,int heightSpec){
        boolean wide=MeasureSpec.getSize(widthSpec)>=ui.dp(900);
        panels.setOrientation(wide?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        // 短窗口也要留出连接列表的可用高度。
        panelHeight=Math.max(ui.dp(wide?360:440),MeasureSpec.getSize(heightSpec));
        if(panels.getChildCount()==2){
            View connection=panels.getChildAt(0),recent=panels.getChildAt(1);
            LinearLayout.LayoutParams first=(LinearLayout.LayoutParams)connection.getLayoutParams();
            first.width=wide?ui.dp(360):-1;first.height=-2;first.weight=0;first.gravity=Gravity.TOP;
            LinearLayout.LayoutParams second=(LinearLayout.LayoutParams)recent.getLayoutParams();
            second.width=wide?0:-1;second.height=wide?-1:0;second.weight=1;
            second.topMargin=wide?0:ui.dp(20);second.setMarginStart(wide?ui.dp(24):0);
            second.resolveLayoutDirection(panels.getLayoutDirection());
        }
        super.onMeasure(widthSpec,heightSpec);
    }
}
