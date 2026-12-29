package cn.crossdesk.mobile;

import android.text.TextPaint;
import android.util.TypedValue;
import android.widget.TextView;

/** 远程键盘的文字必须放进键帽，缩写只改变显示，不参与按键映射。 */
final class RemoteKeyLabels {
    private RemoteKeyLabels() {}

    private static int pixels(TextView view, int unit, int value) {
        return Math.round(TypedValue.applyDimension(unit, value, view.getResources().getDisplayMetrics()));
    }

    static void fit(TextView view, int maxSp, int lines) {
        // action 默认是可横向滚动的单行文本。先解除滚动，否则自动字号按无限宽度测量。
        view.setSingleLine(false);
        view.setHorizontallyScrolling(false);
        view.setMaxLines(lines);
        view.setEllipsize(null);
        int minimum = pixels(view, TypedValue.COMPLEX_UNIT_DIP, 10);
        int maximum = pixels(view, TypedValue.COMPLEX_UNIT_SP, maxSp);
        view.setAutoSizeTextTypeUniformWithConfiguration(minimum, Math.max(minimum + 1, maximum),
                1, TypedValue.COMPLEX_UNIT_PX);
    }

    static void command(TextView view, String full, String compact, int width) {
        // 用同样的目标字号计算长短标题，不能依赖上一次布局后已经缩小的字体。
        var paint = new TextPaint(view.getPaint());
        paint.setTextSize(pixels(view, TypedValue.COMPLEX_UNIT_SP, 13));
        boolean abbreviate = paint.measureText(full) + view.getPaddingLeft() + view.getPaddingRight() + 1 > width;
        String shown = abbreviate ? compact : full;
        if (!shown.contentEquals(view.getText())) view.setText(shown);
        view.setContentDescription(full);
        view.setTooltipText(abbreviate ? full : null);
    }
}
