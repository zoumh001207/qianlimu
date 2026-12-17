package cn.crossdesk.mobile;

import android.annotation.SuppressLint;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Locale;
import java.util.function.Consumer;

/** 竖屏会话在实际画面上下放置操作区。不拦截触控板上的单指、缩放或滚动手势。 */
@SuppressLint("ViewConstructor")
final class PortraitSessionPanel extends FrameLayout {
    static final int HEADER_DP = 73;
    private static final int NIGHT = 0xFF111826, BRIGHT = 0xFFF8FBFF, GREEN = 0xFF57E1B0;
    private final MobileUi ui;
    private final Consumer<String> command;
    private final TextView name, latency, elapsed;
    private final LinearLayout footer, drawingTools;
    private final Ink ink;
    private final Pad pad;
    private final LinearLayout audio, keyboard, file, pen, rotate;
    private final LinearLayout undo, clear;
    private boolean muted, readOnly;
    private long started = SystemClock.elapsedRealtime();
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            long seconds = Math.max(0, (SystemClock.elapsedRealtime() - started) / 1000);
            elapsed.setText(String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60));
            postDelayed(this, 1000);
        }
    };

    private int dp(float value) { return ui.dp(value); }

    private TextView label(String value, int size, int color, boolean bold) {
        TextView text = ui.text(value, size, bold);
        text.setTextColor(color);
        text.setSingleLine();
        text.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return text;
    }

    PortraitSessionPanel(MobileUi ui, Consumer<String> command) {
        super(ui.context);
        this.ui = ui;
        this.command = command;
        LinearLayout header = ui.row();
        header.setBackgroundColor(NIGHT);
        header.setPadding(dp(18), 0, dp(18), 0);
        header.setClickable(true);
        LinearLayout info = ui.column();
        info.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout title = ui.row();
        View dot = new View(getContext());
        dot.setBackground(ui.background(0xFF13C392, 4));
        title.addView(dot, ui.size(7, 7));
        name = label("", 16, BRIGHT, true);
        name.setPadding(dp(8), 0, dp(3), 0);
        title.addView(name, new LinearLayout.LayoutParams(-2, -2, 1));
        title.addView(ui.icon("next", 0xFFABC1DF), ui.size(15, 15));
        info.addView(title, ui.size(-2, -2));
        ui.gap(info, 4);
        LinearLayout stats = ui.row();
        stats.addView(ui.icon("signal", GREEN), ui.size(13, 13));
        latency = label("—", 12, GREEN, true);
        latency.setPadding(dp(5), 0, dp(8), 0);
        stats.addView(latency);
        View line = new View(getContext());
        line.setBackgroundColor(0xFF54627B);
        stats.addView(line, ui.size(1, 11));
        elapsed = label("00:00:00", 12, 0xFFB7C7DE, false);
        elapsed.setPadding(dp(8), 0, 0, 0);
        stats.addView(elapsed);
        info.addView(stats);
        WorkspaceViews.command(info, L10n.tr("更多操作"), () -> command.accept("more"));
        header.addView(info, new LinearLayout.LayoutParams(0, -1, 1));
        LinearLayout hangup = ui.row();
        hangup.setGravity(Gravity.CENTER);
        hangup.setBackground(ui.background(0xFFCE364E, 11));
        hangup.setPadding(dp(11), 0, dp(11), 0);
        hangup.addView(ui.icon("hangup", Color.WHITE), ui.size(17, 17));
        TextView hangupLabel = label(L10n.tr("断开"), 13, Color.WHITE, true);
        hangupLabel.setPadding(dp(5), 0, 0, 0);
        hangupLabel.setMaxWidth(dp(88));
        hangup.addView(hangupLabel);
        WorkspaceViews.command(hangup, L10n.tr("断开"), () -> command.accept("disconnect"));
        header.addView(hangup, ui.size(-2, 40));
        addView(header, new LayoutParams(-1, dp(HEADER_DP), Gravity.TOP));

        pad = new Pad();
        addView(pad, new LayoutParams(-1, 0, Gravity.TOP));
        footer = dock();
        keyboard = tool(footer, "keyboard", L10n.tr("键盘"), () -> command.accept("keyboard"));
        file = tool(footer, "folder", L10n.tr("文件"), () -> command.accept("file"));
        tool(footer, "display", L10n.tr("画质"), () -> command.accept("quality"));
        audio = tool(footer, "audio", L10n.tr("声音"), () -> command.accept("audio"));
        pen = tool(footer, "pen", L10n.tr("标注"), () -> command.accept("pen"));
        rotate = tool(footer, "rotate", L10n.tr("横屏"), () -> command.accept("rotate"));
        ink = new Ink();
        // 预先测量画布，在点击标注与下一次布局之间也能截住第一笔。
        ink.setVisibility(INVISIBLE);
        addView(ink, new LayoutParams(-1, -1));
        drawingTools = dock();
        drawingTools.setVisibility(GONE);
        undo = tool(drawingTools, "undo", L10n.tr("撤销"), () -> { ink.undo(); refreshInk(); });
        clear = tool(drawingTools, "erase", L10n.tr("清除"), () -> { ink.clear(); refreshInk(); });
        tool(drawingTools, "tick", L10n.tr("完成"), () -> command.accept("done"));
        setVisibility(GONE);
    }

    private LinearLayout dock() {
        LinearLayout row = ui.row();
        row.setPadding(dp(9), dp(5), dp(9), dp(10));
        row.setBackgroundColor(NIGHT);
        row.setClickable(true);
        addView(row, new LayoutParams(-1, dp(78), Gravity.BOTTOM));
        return row;
    }

    private LinearLayout tool(LinearLayout row, String icon, String label, Runnable action) {
        LinearLayout tile = ui.column();
        tile.setGravity(Gravity.CENTER);
        tile.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33FFFFFF), null, ui.background(Color.WHITE, 10)));
        WorkspaceViews.command(tile, label, action);
        tile.setTooltipText(label);
        renderTool(tile, icon, label);
        row.addView(tile, new LinearLayout.LayoutParams(0, -1, 1));
        return tile;
    }

    private void renderTool(LinearLayout tile, String icon, String title) {
        tile.removeAllViews();
        tile.setContentDescription(title);
        tile.setTooltipText(title);
        tile.addView(ui.icon(icon, BRIGHT), ui.size(21, 21));
        ui.gap(tile, 5);
        TextView caption = label(title, 11, BRIGHT, true);
        caption.setGravity(Gravity.CENTER);
        tile.addView(caption, ui.size(-1, -2));
    }

    void identify(String title, long since) {
        name.setText(title);
        if (since > 0) started = since;
    }

    void stats(double value) { latency.setText(RemoteNetworkStatistics.latency(value)); }

    void sound(boolean silence) {
        if (muted == silence) return;
        muted = silence;
        renderTool(audio, muted ? "mute" : "audio", L10n.tr(muted ? "静音" : "声音"));
    }

    private static void available(View button, boolean value) {
        button.setEnabled(value);
        button.setAlpha(value ? 1 : .42f);
    }

    void show(int videoBottom, boolean only, boolean canRotate) {
        if (readOnly != only) {
            readOnly = only;
            available(pen, !only);
            available(file, !only);
            available(keyboard, !only);
            pad.invalidate();
        }
        available(rotate, canRotate);
        LayoutParams params = (LayoutParams) pad.getLayoutParams();
        int height = Math.max(0, getParent() instanceof View view ? view.getHeight() - videoBottom - dp(78) : 0);
        if (params.topMargin != videoBottom || params.height != height) {
            params.topMargin = videoBottom;
            params.height = height;
            pad.setLayoutParams(params);
        }
        setVisibility(VISIBLE);
    }

    boolean marking() { return ink.getVisibility() == VISIBLE; }

    void mark(boolean active) {
        if (active && readOnly) return;
        ink.clear();
        ink.setVisibility(active ? VISIBLE : INVISIBLE);
        footer.setVisibility(active ? GONE : VISIBLE);
        drawingTools.setVisibility(active ? VISIBLE : GONE);
        refreshInk();
        pad.invalidate();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        // 先交给按钮或画布处理。重排时画布之外的空白区域也不能向远端透传笔迹。
        return super.dispatchTouchEvent(event) || marking();
    }

    private void refreshInk() {
        boolean canUndo = !ink.strokes.isEmpty();
        available(undo, canUndo);
        available(clear, canUndo);
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        removeCallbacks(tick);
        if (visible) tick.run();
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    private final class Pad extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF area = new android.graphics.RectF();
        private float[] points = new float[0];

        Pad() {
            super(PortraitSessionPanel.this.getContext());
            setBackgroundColor(NIGHT);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        private void write(Canvas canvas, String text, float x, float y, int size, int color, Paint.Align align, float limit) {
            paint.setTextSize(dp(size));
            paint.setColor(color);
            paint.setTextAlign(align);
            if (paint.measureText(text) > limit) return;
            canvas.drawText(text, x, y, paint);
        }

        @Override protected void onSizeChanged(int w, int h, int lastWidth, int lastHeight) {
            area.set(dp(18), dp(45), w - dp(18), h - dp(6));
            int gap = dp(13);
            int columns = Math.max(0, (int) area.width() / gap - 1);
            int rows = Math.max(0, (int) area.height() / gap - 1);
            points = new float[columns * rows * 2];
            int i = 0;
            for (int y = 0; y < rows; ++y) for (int x = 0; x < columns; ++x) {
                points[i++] = area.centerX() + (x - (columns - 1) / 2f) * gap;
                points[i++] = area.centerY() + (y - (rows - 1) / 2f) * gap;
            }
        }

        @Override protected void onDraw(Canvas c) {
            if (area.height() <= 0) return;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF1F2C40);
            c.drawRoundRect(area, dp(17), dp(17), paint);
            paint.setColor(0xFF41536A);
            paint.setStrokeWidth(Math.max(1, dp(.8f)));
            c.drawPoints(points, paint);
            paint.setColor(0xFF354456);
            paint.setStyle(Paint.Style.STROKE);
            c.drawRoundRect(area, dp(17), dp(17), paint);
            paint.setStyle(Paint.Style.FILL);
            String title = L10n.tr(marking() ? "标注" : readOnly ? "仅观看" : "触控板");
            write(c, title, area.left, dp(28), 13, BRIGHT, Paint.Align.LEFT, area.width());
            if (!marking() && !readOnly) {
                write(c, L10n.tr("轻点单击，滑动移动"), area.right, dp(28), 11, 0xFFC3D3ED, Paint.Align.RIGHT, area.width() * .62f);
            }
            float x = area.centerX(), y = area.centerY();
            paint.setStrokeWidth(dp(1.5f));
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0xFFA9BDD7);
            c.drawRoundRect(x - dp(12), y - dp(21), x + dp(12), y - dp(2), dp(2.5f), dp(2.5f), paint);
            c.drawLine(x - dp(12), y - dp(9), x + dp(12), y - dp(9), paint);
            c.drawLine(x, y - dp(9), x, y - dp(2), paint);
            paint.setStyle(Paint.Style.FILL);
            write(c, L10n.tr(marking() ? "仅在本机显示标注" : readOnly ? "仅观看" : "双指滚动，捏合缩放"),
                  x, y + dp(24), 12, 0xFFC3D3ED, Paint.Align.CENTER, area.width() - dp(8));
        }
    }

    /** 操作面覆盖视频和触控板；标注只使用本机画布，退出或切换模式时立即清空。 */
    private final class Ink extends View {
        final ArrayList<Path> strokes = new ArrayList<>();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Path active;
        private int count;

        Ink() {
            super(PortraitSessionPanel.this.getContext());
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0xFFFF435C);
            paint.setStrokeWidth(dp(3));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        void undo() {
            if (!strokes.isEmpty()) strokes.remove(strokes.size() - 1);
            active = null;
            invalidate();
        }

        void clear() { strokes.clear(); active = null; invalidate(); }

        @Override protected void onDraw(Canvas canvas) {
            for (Path path : strokes) canvas.drawPath(path, paint);
        }

        @Override public boolean onGenericMotionEvent(MotionEvent event) { return true; }

        // 画布只采集连续坐标，没有按钮式点击动作。撤销、清除和完成使用独立的可访问控件。
        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (event.getY() < dp(HEADER_DP) || event.getY() >= pad.getTop()) return true;
                    active = new Path();
                    active.moveTo(event.getX(), event.getY());
                    active.rLineTo(.1f, 0);
                    if (strokes.size() == 128) strokes.remove(0);
                    strokes.add(active);
                    count = 0;
                    refreshInk();
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (active == null || ++count > 2048) return true;
                    active.lineTo(event.getX(), Math.max(dp(HEADER_DP), Math.min(pad.getTop(), event.getY())));
                    break;
                default:
                    active = null;
            }
            invalidate();
            return true;
        }
    }
}
