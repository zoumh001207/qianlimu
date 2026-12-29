package cn.crossdesk.mobile;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Base64;

/** 头像只保留 96 像素正方形预览，不读取文件路径，也不传输图片原件或拍摄信息。 */
final class AccountAvatar {
    private static final int SIDE = 96;
    private static final int[] COLORS = {0xFF285CD4, 0xFF16805A, 0xFFD97520, 0xFF7255C5, 0xFF008A9C, 0xFFD24D80};

    static final int PRESET_COUNT = COLORS.length;

    private AccountAvatar() {}

    // 预设改为两行时，把预览和选择入口放在同一行，给下面的编辑框留出空间。
    static LinearLayout picker(MobileUi ui, ImageView preview, TextView photo) {
        var row = new LinearLayout(ui.context) {
            @Override protected void onMeasure(int w, int h) {
                int width = MeasureSpec.getSize(w);
                boolean compact = width >= ui.dp(188) && width < ui.dp(48) * COLORS.length;
                setOrientation(compact ? HORIZONTAL : VERTICAL);
                setPadding(0, 0, 0, compact ? ui.dp(6) : 0);
                int side = ui.dp(compact ? 64 : 80);
                preview.getLayoutParams().width = side;
                preview.getLayoutParams().height = side;
                super.onMeasure(w, h);
            }
        };
        row.setGravity(Gravity.CENTER);
        row.addView(preview, ui.size(80, 80));
        photo.setSingleLine(false);
        photo.setEllipsize(null);
        photo.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
        MobileUi.wrapLabel(photo);
        row.addView(photo, ui.size(-2, -2));
        return row;
    }

    // 以表单的实际可用宽度排布六个头像，避免折叠屏或分屏沿用打开时的列数。
    static LinearLayout presets(MobileUi ui) {
        return new LinearLayout(ui.context) {
            private int columns;
            @Override protected void onMeasure(int w, int h) {
                int min = ui.dp(48);
                int width = MeasureSpec.getMode(w) == MeasureSpec.UNSPECIFIED ? min * COLORS.length : MeasureSpec.getSize(w);
                columns = width >= min * COLORS.length ? COLORS.length : Math.max(1, Math.min(3, width / min));
                int rows = (getChildCount() + columns - 1) / columns;
                int height = ui.dp(48);
                int cellWidth = MeasureSpec.makeMeasureSpec(width / columns, MeasureSpec.EXACTLY);
                int cellHeight = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY);
                for (int i = 0; i < getChildCount(); ++i) getChildAt(i).measure(cellWidth, cellHeight);
                setMeasuredDimension(resolveSize(width, w), resolveSize(rows * height, h));
            }

            @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
                for (int i = 0; i < getChildCount(); ++i) {
                    View cell = getChildAt(i);
                    int column = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? columns - 1 - i % columns : i % columns;
                    int x = column * getWidth() / columns;
                    int y = i / columns * cell.getMeasuredHeight();
                    cell.layout(x, y, x + cell.getMeasuredWidth(), y + cell.getMeasuredHeight());
                }
            }
        };
    }

    static ImageView view(MobileUi ui, String value) {
        ImageView view = new ImageView(ui.context);
        view.setSaveEnabled(false);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
        view.setClipToOutline(true);
        show(ui, view, value);
        return view;
    }

    static void show(MobileUi ui, ImageView view, String value) {
        Bitmap image = value.matches("avatar-[1-6]") ? preset(value.charAt(7) - '1') : decode(value);
        view.setBackground(ui.background(MobileUi.SOFT_BLUE, 100));
        view.setImageBitmap(image == null ? preset(-1) : image);
    }

    private static Bitmap decode(String value) {
        if (value.isEmpty() || value.length() > 16000) return null;
        try {
            byte[] bytes = Base64.getDecoder().decode(value);
            var bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            if (bounds.outWidth != SIDE || bounds.outHeight != SIDE || !"image/jpeg".equals(bounds.outMimeType))
                return null;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static Bitmap preset(int index) {
        Bitmap image = Bitmap.createBitmap(SIDE * 3, SIDE * 3, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(image);
        canvas.scale(3, 3);
        canvas.drawColor(index < 0 ? MobileUi.SOFT_BLUE : COLORS[index]);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.WHITE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(5);
        switch (index) {
            case -1 -> {
                paint.setColor(MobileUi.BLUE);
                paint.setStyle(Paint.Style.STROKE);
                canvas.drawCircle(48, 35, 13, paint);
                canvas.drawArc(24, 55, 72, 91, 180, 180, false, paint);
            }
            case 0 -> {
                Path peaks = new Path();
                peaks.moveTo(13, 66); peaks.lineTo(39, 27); peaks.lineTo(55, 50);
                peaks.lineTo(64, 38); peaks.lineTo(83, 66); peaks.close();
                canvas.drawPath(peaks, paint);
                canvas.drawCircle(61, 25, 6, paint);
            }
            case 1 -> {
                canvas.drawLine(48, 43, 48, 74, paint);
                canvas.drawCircle(47, 36, 17, paint);
                canvas.drawCircle(36, 48, 14, paint);
                canvas.drawCircle(59, 48, 15, paint);
            }
            case 2 -> {
                canvas.drawCircle(48, 48, 15, paint);
                for (int i = 0; i < 8; i++) {
                    canvas.drawLine(48, 17, 48, 24, paint);
                    canvas.rotate(45, 48, 48);
                }
            }
            case 3 -> {
                canvas.drawCircle(45, 48, 27, paint);
                paint.setColor(COLORS[index]);
                canvas.drawCircle(57, 36, 25, paint);
                paint.setColor(Color.WHITE);
                canvas.drawCircle(64, 32, 5, paint);
            }
            case 4 -> {
                paint.setStyle(Paint.Style.STROKE);
                for (int y = 34; y <= 62; y += 14) {
                    Path path = new Path();
                    path.moveTo(18, y); path.cubicTo(42, y - 20, 54, y + 20, 78, y);
                    canvas.drawPath(path, paint);
                }
            }
            case 5 -> {
                for (int i = 0; i < 6; i++) {
                    canvas.drawOval(38, 17, 58, 49, paint);
                    canvas.rotate(60, 48, 48);
                }
                paint.setColor(COLORS[index]);
                canvas.drawCircle(48, 48, 8, paint);
            }
        }
        return image;
    }

    private static void checkDimensions(int w, int h) {
        if (w <= 0 || h <= 0 || (long) w * h > 80_000_000L || Math.max(w, h) > 16L * Math.min(w, h))
            throw new IllegalArgumentException();
    }

    // 按短边采样，先限制内存开销，再居中裁切。新版系统解码器同时处理照片旋转。
    private static Bitmap sample(ContentResolver resolver, Uri uri) throws IOException {
        if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) throw new IOException();
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri), (decoder, info, src) -> {
                int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                checkDimensions(w, h);
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                decoder.setTargetSampleSize(Math.max(1, Math.min(w, h) / SIDE));
            });
        }
        var options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream input = resolver.openInputStream(uri)) {
            BitmapFactory.decodeStream(input, null, options);
        }
        checkDimensions(options.outWidth, options.outHeight);
        options.inJustDecodeBounds = false;
        options.inSampleSize = Math.max(1, Integer.highestOneBit(Math.min(options.outWidth, options.outHeight) / SIDE));
        try (InputStream input = resolver.openInputStream(uri)) {
            return BitmapFactory.decodeStream(input, null, options);
        }
    }

    static String photo(ContentResolver resolver, Uri uri) throws IOException {
        Bitmap source = sample(resolver, uri);
        if (source == null) throw new IOException();
        Bitmap image = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(image);
            canvas.drawColor(Color.WHITE);
            int w = source.getWidth(), h = source.getHeight(), size = Math.min(w, h);
            int x = (w - size) / 2, y = (h - size) / 2;
            canvas.drawBitmap(source, new Rect(x, y, x + size, y + size), new Rect(0, 0, SIDE, SIDE),
                    new Paint(Paint.FILTER_BITMAP_FLAG));
            var bytes = new ByteArrayOutputStream();
            if (!image.compress(Bitmap.CompressFormat.JPEG, 86, bytes) || bytes.size() > 12000) throw new IOException();
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        } finally {
            source.recycle();
            image.recycle();
        }
    }
}
