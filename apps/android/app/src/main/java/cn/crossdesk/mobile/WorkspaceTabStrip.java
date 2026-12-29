package cn.crossdesk.mobile;

import android.content.Context;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.TextPaint;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;

/** 工作台页签。优先等宽，译文较长时借用其他项的空白，最后才换成短标签。 */
final class WorkspaceTabStrip extends LinearLayout {
    private record Slot(TextView caption, String title, String compact, int normalWidth, int compactWidth) {}

    private final ArrayList<Slot> slots = new ArrayList<>();
    private final float density;
    private int fullWidth, shortWidth;
    private boolean stackable;

    WorkspaceTabStrip(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        setGravity(Gravity.CENTER_VERTICAL);
    }

    void addNavigation(View button, TextView caption, String compact) {
        append(button, caption, compact, 56, 8);
    }

    void addFilter(TextView button, String compact) {
        stackable = true;
        append(button, button, compact, 48, 10);
    }

    private void append(View button, TextView caption, String compact, int minDp, int insetDp) {
        // 按选中态的字重测量，切换时按钮位置保持不变。
        TextPaint paint = new TextPaint(caption.getPaint());
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        String title = caption.getText().toString();
        int min = Math.round(minDp * density);
        int inset = Math.round(insetDp * density);
        int normal = Math.max(min, (int) Math.ceil(Layout.getDesiredWidth(title, paint)) + inset);
        int reduced = Math.max(min, (int) Math.ceil(Layout.getDesiredWidth(compact, paint)) + inset);
        slots.add(new Slot(caption, title, compact, normal, Math.min(normal, reduced)));
        fullWidth += normal;
        shortWidth += Math.min(normal, reduced);
        button.setTooltipText(title);
        addView(button, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
    }

    int preferredWidth() {
        return fullWidth + getPaddingLeft() + getPaddingRight();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int available = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED ? fullWidth
                : MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight();
        boolean fits = shortWidth <= available;
        boolean stack = stackable && !fits;
        boolean compact = !stack && fullWidth > available;
        int even = available / Math.max(1, slots.size());
        boolean equal = true;
        for (Slot slot : slots) equal &= (compact ? slot.compactWidth() : slot.normalWidth()) <= even;
        setOrientation(stack ? VERTICAL : HORIZONTAL);
        for (int i = 0; i < slots.size(); i++) {
            Slot slot = slots.get(i);
            boolean shorter = compact && slot.compactWidth() < slot.normalWidth();
            String label = shorter ? slot.compact() : slot.title();
            if (!label.contentEquals(slot.caption().getText())) slot.caption().setText(label);
            LayoutParams params = (LayoutParams) getChildAt(i).getLayoutParams();
            int width = shorter ? slot.compactWidth() : slot.normalWidth();
            params.width = stack ? LayoutParams.MATCH_PARENT : fits && !equal ? width : 0;
            params.weight = stack ? 0 : 1;
        }
        super.onMeasure(widthSpec, heightSpec);
    }
}
