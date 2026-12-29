package cn.crossdesk.mobile;

import android.graphics.Typeface;
import android.text.Layout;
import android.text.TextPaint;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 工作台页签。优先等宽，译文较长时借用其他项的空白，最后才换成短标签。 */
final class WorkspaceTabStrip extends LinearLayout {
    private final String[] titles, compact;
    private final TextView[] captions;
    private final int[] normalWidths, compactWidths;
    private final boolean canStack;
    private final int minWidth, inset;

    WorkspaceTabStrip(MobileUi ui, String[] titles, String[] compact, boolean navigation) {
        super(ui.context);
        this.titles = titles;
        this.compact = compact;
        captions = new TextView[titles.length];
        normalWidths = new int[titles.length];
        compactWidths = new int[titles.length];
        canStack = !navigation;
        minWidth = ui.dp(navigation ? 56 : 48);
        inset = ui.dp(navigation ? 8 : 10);
        setGravity(Gravity.CENTER_VERTICAL);
    }

    void addTab(View button, TextView caption) {
        int index = getChildCount();
        captions[index] = caption;
        // 按选中态的字重测量，切换时按钮位置保持不变。
        TextPaint paint = new TextPaint(caption.getPaint());
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        normalWidths[index] = requiredWidth(titles[index], paint);
        compactWidths[index] = Math.min(normalWidths[index], requiredWidth(compact[index], paint));
        button.setTooltipText(titles[index]);
        addView(button, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
    }

    private int requiredWidth(String text, TextPaint paint) {
        return Math.max(minWidth, (int) Math.ceil(Layout.getDesiredWidth(text, paint)) + inset);
    }

    int preferredWidth() {
        return sum(normalWidths) + getPaddingLeft() + getPaddingRight();
    }

    private static int sum(int[] widths) {
        int sum = 0;
        for (int width : widths) sum += width;
        return sum;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int available = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED ? preferredWidth()
                : MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight();
        int[] widths = sum(normalWidths) <= available ? normalWidths : compactWidths;
        boolean fits = sum(widths) <= available;
        boolean stack = canStack && !fits;
        int even = available / titles.length;
        boolean equal = true;
        for (int width : widths) equal &= width <= even;
        setOrientation(stack ? VERTICAL : HORIZONTAL);
        for (int i = 0; i < captions.length; i++) {
            String title = !stack && widths[i] < normalWidths[i] ? compact[i] : titles[i];
            if (!title.contentEquals(captions[i].getText())) captions[i].setText(title);
            LayoutParams params = (LayoutParams) getChildAt(i).getLayoutParams();
            params.width = stack ? LayoutParams.MATCH_PARENT : fits && !equal ? widths[i] : 0;
            params.weight = stack ? 0 : 1;
        }
        super.onMeasure(widthSpec, heightSpec);
    }
}
