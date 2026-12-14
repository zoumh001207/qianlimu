package cn.crossdesk.mobile;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.FileOutputStream;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

/** 按系统实际加载的图标检查小尺寸和主题模式，直接渲染资源，不读取设备屏幕。 */
@RunWith(AndroidJUnit4.class)
public class BrandRenderingTest {
    @Test public void launcherKeepsHorizonAndPointerAcrossSizes() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Drawable icon = context.getDrawable(R.mipmap.ic_launcher);
        assertTrue(icon instanceof AdaptiveIconDrawable);
        var adaptive = (AdaptiveIconDrawable) icon;
        for (int size : new int[]{48, 96, 216, 432}) {
            Bitmap result = render(adaptive, size);
            try {
                int white = 0, pointer = 0;
                for (int y = 0; y < size; ++y) {
                    for (int x = 0; x < size; ++x) {
                        int pixel = result.getPixel(x, y);
                        if (Color.alpha(pixel) < 240) continue;
                        if (Color.red(pixel) > 218 && Color.green(pixel) > 218 && Color.blue(pixel) > 218) white++;
                        if (x > size / 2 && y > size / 2 && Color.green(pixel) >= 220
                                && Color.red(pixel) >= 80 && Color.red(pixel) < 180 && Color.blue(pixel) > 185) {
                            pointer++;
                        }
                    }
                }
                assertTrue("主图形不可缺失或被填满", white > size * size * .08 && white < size * size * .34);
                assertTrue("右下角指针必须保留", pointer > size * size * .004);
                if (size == 432) save(context, "launcher", result);
            } finally {
                result.recycle();
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            Drawable mark = adaptive.getMonochrome();
            assertNotNull(mark);
            int foreground = 0xFFB2E6FF;
            mark.mutate().setTint(foreground);
            AdaptiveIconDrawable themed = new AdaptiveIconDrawable(new ColorDrawable(0xFF153349), mark);
            Bitmap result = render(themed, 432);
            try {
                int filled = 0;
                for (int y = 0; y < 432; y += 4) {
                    for (int x = 0; x < 432; x += 4) {
                        if (result.getPixel(x, y) == foreground) filled++;
                    }
                }
                assertTrue("单色主题需保留镂空和图形", filled > 900 && filled < 4000);
                save(context, "themed", result);
            } finally {
                result.recycle();
            }
        }
    }

    private static Bitmap render(Drawable icon, int size) {
        Bitmap result = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        icon.setBounds(0, 0, size, size);
        icon.draw(new Canvas(result));
        return result;
    }

    private static void save(Context context, String name, Bitmap image) throws Exception {
        if (!"1".equals(InstrumentationRegistry.getArguments().getString("qlmBrandImages"))) return;
        try (FileOutputStream output = context.openFileOutput("qa-icon-" + name + ".png", Context.MODE_PRIVATE)) {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, output));
        }
    }
}
