package cn.crossdesk.mobile;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** 默认只测试离线交互。公网登记只在显式指定的空白测试模拟器运行，禁止打印设备身份。 */
@RunWith(AndroidJUnit4.class)
public class RtcProfileTest {
    private SharedPreferences settings;
    private Map<String, ?> original;

    private static boolean enabled(String name) {
        return "1".equals(InstrumentationRegistry.getArguments().getString(name));
    }

    @Before public void prepare() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        settings = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        original = settings.getAll();
        assertTrue(settings.edit().putBoolean("networkConsent", false).putString("host", "")
                .remove("port").remove(NativeSession.PROXY_PREFERENCE).remove(NativeSession.SESSION_PROXY_PREFERENCE)
                .remove(NativeSession.FORCE_RELAY_PREFERENCE).remove(NativeSession.RELAY_TRANSPORT_PREFERENCE).commit());
    }

    @After public void restore() {
        if (settings == null || original == null) return;
        SharedPreferences.Editor editor = settings.edit();
        for (String key : new String[]{"networkConsent", "host", "port", NativeSession.PROXY_PREFERENCE,
                NativeSession.SESSION_PROXY_PREFERENCE, NativeSession.FORCE_RELAY_PREFERENCE,
                NativeSession.RELAY_TRANSPORT_PREFERENCE}) {
            editor.remove(key);
            Object value = original.get(key);
            if (value instanceof String s) editor.putString(key, s);
            if (value instanceof Boolean b) editor.putBoolean(key, b);
            if (value instanceof Integer i) editor.putInt(key, i);
        }
        assertTrue(editor.commit());
    }

    private static Object field(MainActivity activity, String name) {
        try {
            var field = MainActivity.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(activity);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private static TextView find(View view, String value) {
        if (view instanceof TextView label && label.getText().toString().equals(value)) return label;
        if (view instanceof ViewGroup parent) {
            for (int i = 0; i < parent.getChildCount(); ++i) {
                TextView child = find(parent.getChildAt(i), value);
                if (child != null) return child;
            }
        }
        return null;
    }

    private static void click(View view) {
        assertNotNull(view);
        assertTrue(view.isShown());
        assertTrue(view.performClick());
    }

    private static View open(MainActivity activity) {
        Dialog dialog = (Dialog) field(activity, "privacyDialog");
        if (dialog != null && dialog.isShowing()) click(find(dialog.getWindow().getDecorView(), L10n.tr("暂不同意")));
        try {
            var method = MainActivity.class.getDeclaredMethod("settings");
            method.setAccessible(true);
            method.invoke(activity);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        View root = (View) field(activity, "root");
        click(header(root));
        return root;
    }

    private static View header(View root) {
        return TestViews.clickableRow(find(root, L10n.tr("服务器")));
    }

    private static TextView presetButton(View root) {
        return find(root, L10n.tr("使用千里目连接服务"));
    }

    private void offline(MainActivity activity) {
        assertEquals("", settings.getString("host", ""));
        assertEquals("", field(activity, "host"));
        assertNull(field(activity, "signaling"));
    }

    private static android.widget.EditText input(View root, String name) {
        if (root instanceof android.widget.EditText text && L10n.tr(name).equals(text.getContentDescription()))
            return text;
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                var match = input(group.getChildAt(i), name);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static View described(View view, String key) {
        if (L10n.tr(key).equals(view.getContentDescription())) return view;
        if (view instanceof ViewGroup parent) {
            for (int i = 0; i < parent.getChildCount(); i++) {
                View child = described(parent.getChildAt(i), key);
                if (child != null) return child;
            }
        }
        return null;
    }

    private static void assertTitleFits(MainActivity activity, String title) {
        TextView label = (TextView) field(activity, "navigationTitle");
        assertEquals(L10n.tr(title), label.getText().toString());
        var layout = label.getLayout();
        assertNotNull(layout);
        assertTrue(layout.getLineCount() > 0);
        assertEquals(label.length(), layout.getLineEnd(layout.getLineCount() - 1));
        for (int i = 0; i < layout.getLineCount(); i++) assertEquals(0, layout.getEllipsisCount(i));
        assertTrue(layout.getHeight() <= label.getHeight());
    }

    private static void captureSearch(String name) throws Exception {
        var runner = InstrumentationRegistry.getInstrumentation();
        runner.waitForIdleSync();
        if (!enabled("qlmRelayProof")) return;
        assertTrue(Build.HARDWARE.startsWith("ranchu") || Build.HARDWARE.startsWith("goldfish"));
        SystemClock.sleep(520);
        var frame = runner.getUiAutomation().takeScreenshot();
        assertNotNull(frame);
        try (var output = runner.getTargetContext().openFileOutput("qa-" + name + ".png", Context.MODE_PRIVATE)) {
            assertTrue(frame.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output));
        } finally {
            frame.recycle();
        }
    }

    @Test public void searchLocatesSettingsWithoutSavingOrLosingDraft() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                View root = open(activity);
                ((android.widget.Switch) find(root, L10n.tr("启用设备码"))).setChecked(true);
                input(root, "服务器地址").setText("draft.example.invalid");
                input(root, "服务器端口").setText("23456");
                input(root, "网络代理").setText("draftproxy.invalid:8123");
                click(described(root, "搜索设置"));
                assertEquals("settings-search", field(activity, "page"));
                root = (View) field(activity, "root");
                var query = input(root, "搜索设置");
                query.setText("draftproxy.invalid");
                assertTrue(find(root, L10n.tr("没有匹配的设置")).isShown());
                click(described(root, "清空搜索"));
                assertEquals("", query.getText().toString());
                assertTrue(described(root, "服务器").isShown());
                assertTrue(described(root, "实体按键替代").isShown());
                query.setText("１２０　ＦＰＳ");
                assertTrue(described(root, "画面采集帧率").isShown());
                assertFalse(described(root, "网络代理").isShown());
            });
            captureSearch("settings-query");
            scenario.onActivity(activity -> {
                View root = (View) field(activity, "root");
                input(root, "搜索设置").onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
                assertEquals("session-settings", field(activity, "page"));
                offline(activity);
            });
            captureSearch("settings-rate");
            scenario.onActivity(activity -> {
                View root = (View) field(activity, "root");
                assertTitleFits(activity, "会话设置");
                assertTrue(find(root, L10n.tr("画面采集帧率")).getGlobalVisibleRect(new android.graphics.Rect()));
                click(described(root, "搜索设置"));
                root = (View) field(activity, "root");
                var query = input(root, "搜索设置");
                query.setText("CTRL Win");
                assertTrue(described(root, "实体按键替代").isShown());
                query.setText("udp");
                assertTrue(described(root, "强制中继连接").isShown());
                query.setText("ｐＲｏｘＹ");
                click(described(root, "网络代理"));
                assertEquals("settings", field(activity, "page"));
            });
            captureSearch("settings-proxy");
            scenario.onActivity(activity -> {
                View root = (View) field(activity, "root");
                assertTitleFits(activity, "设置");
                assertTrue(input(root, "网络代理").getGlobalVisibleRect(new android.graphics.Rect()));
                assertEquals("draft.example.invalid", input(root, "服务器地址").getText().toString());
                assertEquals("23456", input(root, "服务器端口").getText().toString());
                assertEquals("draftproxy.invalid:8123", input(root, "网络代理").getText().toString());
                assertFalse(settings.contains(NativeSession.PROXY_PREFERENCE));
                assertFalse(settings.contains(NativeSession.FORCE_RELAY_PREFERENCE));
                offline(activity);
            });
        }
    }

    private static boolean findShortcut(MainActivity activity) {
        return activity.dispatchKeyShortcutEvent(new KeyEvent(0, 0, KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_F, 0, KeyEvent.META_CTRL_ON));
    }

    @Test public void settingsKeyboardSearchReselectsClearsAndReturns() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                open(activity);
                assertTrue(findShortcut(activity));
                assertEquals("settings-search", field(activity, "page"));
                var search = input((View) field(activity, "root"), "搜索设置");
                search.setText("udp");
                assertTrue(findShortcut(activity));
                assertEquals(0, search.getSelectionStart());
                assertEquals(search.length(), search.getSelectionEnd());
                assertTrue(activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)));
                assertEquals("", search.getText().toString());
                assertEquals("settings-search", field(activity, "page"));
                assertTrue(activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)));
                assertEquals("settings", field(activity, "page"));
                assertNull(field(activity, "activeSettingsSearch"));
                offline(activity);
            });
        }
    }

    @Test public void searchServerOpensOnlyTheFormAndLeavesNetworkUnchanged() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                View root = open(activity);
                click(header(root));
                assertFalse(input(root, "网络代理").isShown());
                click(described(root, "搜索设置"));
                root = (View) field(activity, "root");
                input(root, "搜索设置").setText(L10n.tr("服务器端口"));
                click(described(root, "服务器"));
                root = (View) field(activity, "root");
                var toggle = (android.widget.Switch) find(root, L10n.tr("启用设备码"));
                assertTrue(toggle.isShown());
                assertFalse(toggle.isChecked());
                assertFalse(input(root, "服务器端口").isShown());
                ((Runnable) field(activity, "backAction")).run();
                assertEquals("home", field(activity, "page"));
                assertFalse(settings.contains("port"));
                assertFalse(settings.contains(NativeSession.PROXY_PREFERENCE));
                assertFalse(settings.contains(NativeSession.SESSION_PROXY_PREFERENCE));
                offline(activity);
            });
        }
    }

    @Test public void searchBackRestoresPageAndClearResultDoesNotDelete() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                View root = open(activity);
                click(TestViews.clickableRow(find(root, L10n.tr("会话设置"))));
                click(described((View) field(activity, "root"), "搜索设置"));
                click(described((View) field(activity, "root"), "返回"));
                assertEquals("session-settings", field(activity, "page"));
                click(described((View) field(activity, "root"), "搜索设置"));
                root = (View) field(activity, "root");
                input(root, "搜索设置").setText(L10n.tr("清除预览图"));
                click(described(root, "清除预览图"));
                assertEquals("settings", field(activity, "page"));
                assertNull(field(activity, "previewDialog"));
                assertTrue(((View) field(activity, "clearPreviewsButton")).isEnabled());
                offline(activity);
            });
        }
    }

    @Test public void switchingSettingsKeepsDraftAndRejectsTruncatedPorts() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                View root = open(activity);
                var toggle = (android.widget.Switch) find(root, L10n.tr("启用设备码"));
                toggle.setChecked(true);
                var address = input(root, "服务器地址");
                var number = input(root, "服务器端口");
                address.setText("server..test");
                number.setText("123456");
                assertEquals("123456", number.getText().toString());
                click(find(root, L10n.tr("完成")));
                assertNotNull(address.getError());
                offline(activity);
                address.setText("office.example.test");
                click(find(root, L10n.tr("完成")));
                assertNotNull(number.getError());
                offline(activity);
                number.setText("12345");
                click(TestViews.clickableRow(find(root, L10n.tr("会话设置"))));
                assertEquals("session-settings", field(activity, "page"));
                offline(activity);
                ((Runnable) field(activity, "backAction")).run();
                root = (View) field(activity, "root");
                assertTrue(input(root, "服务器地址").isShown());
                assertEquals("office.example.test", input(root, "服务器地址").getText().toString());
                assertEquals("12345", input(root, "服务器端口").getText().toString());
                offline(activity);
                input(root, "网络代理").onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
                assertEquals("office.example.test", settings.getString("host", ""));
                assertEquals(12345, settings.getInt("port", 0));
                assertNull(field(activity, "signaling"));
                assertFalse(input(root, "服务器地址").isShown());
            });
        }
    }

    @Test public void reopenedNetworkFormComparesWithLastSaveAndCanReturnToDirectMode() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                View root = open(activity);
                var proxy = input(root, "网络代理");
                // 反复启用再清空代理。第二次修改恰好等于刚进入设置页时的值。
                for (boolean back : new boolean[]{false, true}) {
                    proxy.setText("proxy.example.test:8080");
                    proxy.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
                    assertFalse(proxy.isShown());
                    assertFalse(settings.getString(NativeSession.PROXY_PREFERENCE, "").isEmpty());
                    click(header(root));
                    assertTrue(proxy.isShown());
                    assertFalse(proxy.getText().toString().isEmpty());
                    proxy.setText("");
                    if (back) ((Runnable) field(activity, "backAction")).run();
                    else click(header(root));
                    assertEquals("", settings.getString(NativeSession.PROXY_PREFERENCE, ""));
                    assertFalse(settings.getBoolean(NativeSession.SESSION_PROXY_PREFERENCE, false));
                    offline(activity);
                    if (!back) click(header(root));
                }
                assertEquals("home", field(activity, "page"));
            });
        }
    }

    @Test public void disabledServerIgnoresHiddenFieldsWhenCheckingForEdits() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                View root = open(activity);
                var toggle = (android.widget.Switch) find(root, L10n.tr("启用设备码"));
                toggle.setChecked(true);
                input(root, "服务器地址").setText("unused.example.test");
                input(root, "服务器端口").setText("123456");
                toggle.setChecked(false);
                click(header(root));
                assertFalse(input(root, "网络代理").isShown());
                assertFalse(settings.contains("port"));
                assertFalse(settings.contains(NativeSession.PROXY_PREFERENCE));
                click(header(root));
                input(root, "网络代理").onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
                assertFalse(settings.contains("port"));
                assertFalse(settings.contains(NativeSession.PROXY_PREFERENCE));
                offline(activity);
            });
        }
    }

    @Test public void previewDoesNotConnectOrSaveUntilConfirmed() {
        String preset = NativeSession.publicServerPreset();
        if (enabled("qlmExpectPublic")) assertTrue(DeviceCode.hasPreset(preset) && preset.endsWith(":19099"));
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                View root = open(activity);
                offline(activity);
                if (preset.isEmpty()) {
                    assertNull(presetButton(root));
                    return;
                }
                String[] endpoint = preset.split(":");
                click(presetButton(root));
                assertNotNull(find(root, endpoint[0]));
                assertNotNull(find(root, endpoint[1]));
                offline(activity);
                click(header(root));
                offline(activity);
                click(header(root));
                assertNull(find(root, endpoint[0]));
                click(presetButton(root));
                ((Runnable) field(activity, "backAction")).run();
                offline(activity);
                root = open(activity);
                click(presetButton(root));
                click(find(root, L10n.tr("完成")));
                assertEquals(endpoint[0], settings.getString("host", ""));
                assertEquals(Integer.parseInt(endpoint[1]), settings.getInt("port", -1));
                // 拒绝联网授权后，即使已经保存服务器，也不能创建连接。
                assertNull(field(activity, "signaling"));
            });
        }
    }

    @Test public void onlyAcceptNineDigitsAndTrustTheBundledService() {
        assertEquals("123456789", DeviceCode.compact("１２３　456 ７８９"));
        for (String bad : new String[]{"", "12345678", "1234567890", "123.456.789", "localhost:52888",
                "192.168.1.100:52888", "123-456-789", "12345678x", "1.2.3.4:56789"}) {
            assertFalse(DeviceCode.valid(DeviceCode.compact(bad)));
        }
        assertTrue(DeviceCode.hasPreset("rtc.example.test:19099"));
        assertTrue(DeviceCode.validHost("localhost"));
        assertTrue(DeviceCode.validHost("192.168.0.1"));
        assertFalse(DeviceCode.validHost("127.10.300.2"));
        assertFalse(DeviceCode.validHost("bad..example"));
        assertFalse(DeviceCode.validHost("example-.test"));
        for (String bad : new String[]{"", "https://example.test:19099", "example.test:0", "test:65536",
                "-a.example:80", "host:80/path", "example..test:8080", "host:080"}) {
            assertFalse(DeviceCode.hasPreset(bad));
        }
    }

    @Test public void dismissingActivationKeepsDraftAndDoesNotRegister() {
        assumeTrue(DeviceCode.hasPreset(NativeSession.publicServerPreset()));
        assertTrue(settings.edit().putBoolean("networkConsent", true).commit());
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                var editor = (android.widget.EditText) field(activity, "remote");
                editor.setText("123456789");
                editor.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
                var first = (android.app.AlertDialog) field(activity, "codeServiceDialog");
                assertTrue(first.isShowing());
                editor.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
                assertSame(first, field(activity, "codeServiceDialog"));
                first.cancel();
                offline(activity);
                assertNull(field(activity, "session"));
                assertNull(field(activity, "passwordDialog"));
                assertEquals("123 456 789", editor.getText().toString());
            });
        }
    }

    @Test public void passwordStartsMaskedAndMaintainsSelectionWhileToggling() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                Dialog privacy = (Dialog) field(activity, "privacyDialog");
                if (privacy != null && privacy.isShowing()) click(find(privacy.getWindow().getDecorView(), L10n.tr("暂不同意")));
                try {
                    var method = MainActivity.class.getDeclaredMethod("passwordSheet", String.class, String.class, boolean.class, boolean.class);
                    method.setAccessible(true);
                    method.invoke(activity, "123456789", "", false, false);
                } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                Dialog dialog = (Dialog) field(activity, "passwordDialog");
                View root = dialog.getWindow().getDecorView();
                var fields = new java.util.ArrayList<View>();
                root.findViewsWithText(fields, L10n.tr("访问密码"), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                var password = (android.widget.EditText) fields.stream()
                        .filter(v -> v instanceof android.widget.EditText).findFirst().orElseThrow();
                assertTrue(password.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod);
                password.setText("sample");
                password.setSelection(1, 4);
                var buttons = new java.util.ArrayList<View>();
                root.findViewsWithText(buttons, L10n.tr("显示密码"), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                View toggle = buttons.get(0);
                click(toggle);
                assertNull(password.getTransformationMethod());
                assertEquals(L10n.tr("隐藏密码"), toggle.getContentDescription());
                click(toggle);
                assertTrue(password.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod);
                assertEquals(L10n.tr("显示密码"), toggle.getContentDescription());
                assertEquals("sample", password.getText().toString());
                assertEquals(1, password.getSelectionStart());
                assertEquals(4, password.getSelectionEnd());
                dialog.dismiss();
                assertNull(field(activity, "session"));
            });
        }
    }

    private void toggleRelay(View root) {
        ViewGroup row = (ViewGroup) find(root, L10n.tr("强制中继连接")).getParent();
        android.widget.Switch toggle = (android.widget.Switch) row.getChildAt(1);
        assertTrue(toggle.isShown() && toggle.isEnabled());
        boolean next = !toggle.isChecked();
        // 开关只注册了状态监听。验证实际选中状态和持久化结果，不依赖普通点击监听的返回值。
        toggle.performClick();
        assertEquals(next, toggle.isChecked());
        assertTrue(settings.contains(NativeSession.FORCE_RELAY_PREFERENCE));
        assertEquals(next, settings.getBoolean(NativeSession.FORCE_RELAY_PREFERENCE, !next));
    }

    private static ViewGroup relaySelector(View root) {
        return (ViewGroup) find(root, "UDP / TCP").getParent();
    }

    private static int verifySettingChoices(View view, int minimum) {
        if (!view.isShown()) return 0;
        if (view instanceof SegmentedControl picker) {
            int selected = 0;
            for (int i = 0; i < picker.getChildCount(); ++i) {
                TextView option = (TextView) picker.getChildAt(i);
                String name = option.getText().toString();
                assertTrue("选项超出容器 " + name, option.getLeft() >= 0 && option.getRight() <= picker.getWidth());
                assertTrue("选项点击范围不足 " + name, option.getHeight() >= minimum && option.getWidth() >= minimum);
                android.text.Layout layout = option.getLayout();
                assertNotNull(name, layout);
                assertTrue(name, layout.getHeight() <= option.getHeight());
                for (int line = 0; line < layout.getLineCount(); line++) {
                    assertEquals("文字被省略 " + name, 0, layout.getEllipsisCount(line));
                    assertTrue("文字超出宽度 " + name, layout.getLineWidth(line) <= layout.getWidth() + 1);
                }
                if (option.isSelected()) selected++;
            }
            assertEquals("每个选择控件都应保留唯一选中项", 1, selected);
            return 1;
        }
        int count = 0;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) count += verifySettingChoices(group.getChildAt(i), minimum);
        }
        return count;
    }

    private static void verifyRelayLayout(MainActivity activity) {
        ViewGroup picker = relaySelector((View) field(activity, "root"));
        assertTrue(picker.isShown());
        for (int i = 0; i < 3; ++i) {
            TextView choice = (TextView) picker.getChildAt(i);
            assertTrue(choice.getWidth() > 0 && choice.getHeight() > 0);
            assertNotNull(choice.getContentDescription());
            assertTrue(choice.getPaint().measureText(choice.getText().toString()) <= choice.getWidth());
        }
        assertEquals(1, verifySettingChoices(picker, new MobileUi(activity).dp(48)));
        saveChoiceCard(activity, (View) picker.getParent().getParent().getParent(), "relay");
    }

    @Test public void sessionOptionsFitAndRetainTheSelection() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                View root = open(activity);
                click(TestViews.clickableRow(find(root, L10n.tr("会话设置"))));
                assertEquals("session-settings", field(activity, "page"));
                offline(activity);
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> {
                View root = (View) field(activity, "root");
                assertEquals("会话设置中应检查鼠标和画面的六组选项", 6,
                        verifySettingChoices(root, new MobileUi(activity).dp(48)));
                View rates = (View) find(root, "144 fps").getParent();
                saveChoiceCard(activity, (View) rates.getParent(), "preferences");
                offline(activity);
            });
        }
    }

    private static void saveChoiceCard(MainActivity activity, View card, String name) {
        if (!enabled("qlmRelayProof")) return;
        // 只在独立模拟器上输出正在测试的卡片，不读取窗口、屏幕或其他设置。
        assertTrue(Build.HARDWARE.startsWith("ranchu") || Build.HARDWARE.startsWith("goldfish"));
        assertTrue(card.getWidth() > 0 && card.getHeight() > 0);
        android.graphics.Bitmap image = android.graphics.Bitmap.createBitmap(
                card.getWidth(), card.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
        try (var output = activity.openFileOutput("qa-" + name + ".png", Context.MODE_PRIVATE)) {
            card.draw(new android.graphics.Canvas(image));
            assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output));
        } catch (java.io.IOException e) { throw new AssertionError(e); }
        finally { image.recycle(); }
    }

    @Test public void relaySelectionPersistsButCannotStartNetworking() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                View root = open(activity);
                assertFalse(relaySelector(root).isShown());
                toggleRelay(root);
                assertTrue(relaySelector(root).isShown());
                assertTrue(relaySelector(root).getChildAt(0).isSelected());
                click(find(relaySelector(root), "TCP"));
                offline(activity);
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertEquals(1, NativeSession.relayTransport(settings));
            // 等待原生选择控件的短动画完成，再按实际布局宽度核对内容。
            SystemClock.sleep(320);
            scenario.onActivity(RtcProfileTest::verifyRelayLayout);
            scenario.recreate();
            scenario.onActivity(activity -> {
                View root = open(activity);
                assertTrue(find(relaySelector(root), "TCP").isSelected());
                toggleRelay(root);
                assertFalse(relaySelector(root).isShown());
                assertFalse(NativeSession.canSelectRelayTransport(settings));
                toggleRelay(root);
                click(find(relaySelector(root), "UDP"));
                offline(activity);
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertEquals(2, NativeSession.relayTransport(settings));
        }
    }

    @Test public void proxyOwnsMediaAndInvalidPreferenceReturnsToDualTransport() {
        assertTrue(settings.edit().putBoolean(NativeSession.FORCE_RELAY_PREFERENCE, true)
                .putString(NativeSession.PROXY_PREFERENCE, "http://proxy.example.test:8080")
                .putBoolean(NativeSession.SESSION_PROXY_PREFERENCE, true)
                .putInt(NativeSession.RELAY_TRANSPORT_PREFERENCE, 99).commit());
        assertFalse(NativeSession.canSelectRelayTransport(settings));
        assertEquals(0, NativeSession.relayTransport(settings));
        assertTrue(settings.edit().putBoolean(NativeSession.SESSION_PROXY_PREFERENCE, false)
                .putString(NativeSession.RELAY_TRANSPORT_PREFERENCE, "bad").commit());
        assertTrue(NativeSession.canSelectRelayTransport(settings));
        assertEquals(0, NativeSession.relayTransport(settings));
    }

    @Test public void signalTimeoutDistinguishesVpnWithoutChangingRouting() {
        String vpn = NativeSession.serverTimeoutMessage(true);
        String ordinary = NativeSession.serverTimeoutMessage(false);
        assertTrue(vpn.contains("VPN"));
        assertFalse(ordinary.contains("VPN"));
        assertEquals(L10n.tr("VPN 下超时 · 重试"), MainActivity.signalFailureLabel(vpn));
        assertEquals(L10n.tr("连接失败 · 点击重试"), MainActivity.signalFailureLabel(ordinary));
        assertEquals(L10n.tr("证书校验失败 · 点击重试"),
                MainActivity.signalFailureLabel(L10n.tr("服务器 TLS 证书校验失败")));
        assertFalse(settings.getBoolean("networkConsent", false));
        assertFalse(settings.contains(NativeSession.PROXY_PREFERENCE));
    }

    @Test public void explicitDisposableEmulatorGetsDeviceId() {
        assumeTrue(enabled("qlmLiveRtc"));
        assertTrue(Build.HARDWARE.startsWith("ranchu") || Build.HARDWARE.startsWith("goldfish"));
        assertFalse(NativeSession.publicServerPreset().isEmpty());
        assertTrue(original.getOrDefault("host", null) == null || "".equals(original.get("host")));
        assertTrue(settings.edit().putBoolean("networkConsent", true).commit());
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                // 实测新用户从首页启用，不经过服务器设置。
                click(find((View) field(activity, "root"), L10n.tr("启用设备码")));
                offline(activity);
                var activation = (android.app.AlertDialog) field(activity, "codeServiceDialog");
                assertTrue(activation.isShowing());
                click(activation.getButton(android.app.AlertDialog.BUTTON_POSITIVE));
            });
            AtomicBoolean loggedIn = new AtomicBoolean();
            long deadline = SystemClock.elapsedRealtime() + 35000;
            while (!loggedIn.get() && SystemClock.elapsedRealtime() < deadline) {
                scenario.onActivity(activity -> loggedIn.set(Integer.valueOf(1).equals(field(activity, "signalState"))
                        && ((String) field(activity, "localIdentity")).matches("[0-9]{9}")));
                if (!loggedIn.get()) SystemClock.sleep(200);
            }
            assertTrue("模拟器未取得设备 ID", loggedIn.get());
        }
    }
}
