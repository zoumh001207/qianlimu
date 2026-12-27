package cn.crossdesk.mobile;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.FileOutputStream;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** 在隔离的测试域下检查设备页。只向内存中的在线状态缓存喂入测试数据，不发送网络请求。 */
@RunWith(AndroidJUnit4.class)
public class WorkspaceRenderingTest {
    private static final String HOST = "workspace-test.invalid";
    private static final String KEY = "recentList:" + HOST + ":9099";

    @Test public void clearHistoryKeepsDevicesAndRejectsDelayedEvents() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        RecentConnections history = new RecentConnections(context);
        String server = "visit-" + java.util.UUID.randomUUID() + ".invalid:9099";
        String key = "recentList:" + server;
        SharedPreferences prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        String id = "526918370";
        try {
            JSONObject legacy = new JSONObject().put("id", "192.168.1.20:52888").put("name", "旧设备");
            prefs.edit().putString(key, new JSONArray().put(legacy).toString()).commit();
            assertEquals(0, history.list(server).length());
            RecentConnections.Visit event = history.save(server, id, "工作室", "macos", false, "");
            history.edit(server, id, "主机", java.util.Collections.singleton("工作"));
            event.finish();
            JSONObject row = history.list(server).getJSONObject(0);
            assertEquals(1, history.list(server).length());
            assertEquals("旧设备", new JSONArray(prefs.getString(key, "[]")).getJSONObject(1).getString("name"));
            assertTrue(row.getLong("connectedAt") > 0);
            assertTrue(row.getLong("connectedSeconds") >= 0);

            RecentConnections.Visit pending = history.save(server, id, "工作室", "macos", false, "");
            assertTrue(history.clearHistory(server));
            pending.finish();
            row = history.list(server).getJSONObject(0);
            assertTrue(row.getBoolean("historyCleared"));
            assertFalse(row.has("connectedAt") || row.has("connectedSeconds"));
            assertEquals("主机", RecentConnections.displayName(row));
            assertTrue(RecentConnections.groups(row).contains("工作"));

            history.save(server, id, "工作室", "macos", false, "");
            row = history.list(server).getJSONObject(0);
            assertFalse(row.optBoolean("historyCleared"));
            assertTrue(row.has("connectedAt"));
        } finally {
            prefs.edit().remove(key).commit();
        }
    }

    private static View find(View node, String label, boolean button) {
        if ((!button || node.isClickable()) && (label.contentEquals(node.getContentDescription() == null
                ? "" : node.getContentDescription()) || node instanceof TextView text && label.contentEquals(text.getText()))) return node;
        if (node instanceof ViewGroup parent) {
            for (int i = 0; i < parent.getChildCount(); i++) {
                View match = find(parent.getChildAt(i), label, button);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static Object field(Object owner, String name) {
        try {
            var field = owner.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(owner);
        } catch (Exception error) { throw new AssertionError(error); }
    }

    private static View root(MainActivity activity) { return (View) field(activity, "root"); }

    private static void click(View root, String command) {
        View button = find(root, L10n.tr(command), true);
        assertNotNull(command, button);
        assertTrue(command, button.performClick());
    }

    private static int relativeTop(View target, View parent) {
        int[] location = new int[2];
        target.getLocationInWindow(location);
        int y = location[1];
        parent.getLocationInWindow(location);
        return y - location[1];
    }

    private static void checkOnlineFilter(MainActivity activity, boolean checked) {
        View filter = find(root(activity), L10n.tr("只看在线"), true);
        assertNotNull(filter);
        var info = filter.createAccessibilityNodeInfo();
        assertEquals("android.widget.CheckBox", info.getClassName().toString());
        assertTrue(info.isCheckable());
        assertEquals(checked, info.isChecked());
        assertTrue("在线筛选应提供完整点击区域",
                filter.getMinimumHeight() >= Math.round(48 * filter.getResources().getDisplayMetrics().density));
    }

    // 对照独立手机预览测量安全区内的控件，在大字号下保留系统的无障碍缩放。
    private static void checkHomeSize(MainActivity activity) {
        var page = (android.view.ViewGroup) root(activity);
        float dp = page.getResources().getDisplayMetrics().density;
        float width = page.getWidth() / dp;
        if (width < 319 || width > 600 || page.getResources().getConfiguration().fontScale > 1.01f
                || page.getHeight() < page.getWidth() || !L10n.tr("设备").equals("设备")) return;
        View entry = (View) field(activity, "remote");
        View card = (View) entry.getParent().getParent().getParent();
        assertEquals("快速连接的顶部距安全区", 72f, relativeTop(card, page) / dp, 1.1f);
        int stacked = page.getResources().getConfiguration().screenWidthDp < 340 ? 48 : 0;
        assertEquals("快速连接的高度", 132f + stacked, card.getHeight() / dp, 1.1f);
        assertEquals("快速连接的左右边距", 18f, (page.getWidth() - card.getWidth()) / 2f / dp, .7f);
        View cover = ((android.view.ViewGroup) field(activity, "recentGrid")).getChildAt(2);
        assertEquals("首个设备的位置", 263f + stacked, relativeTop(cover, page) / dp, 1.5f);
        assertEquals("封面与设备名总高度", Math.max(115, .34f * width) + 59, cover.getHeight() / dp, 1.5f);
        assertEquals("底部导航的高度", 64f, page.getChildAt(page.getChildCount() - 1).getHeight() / dp, .7f);
    }

    private static void capture(String name) throws Exception {
        var runner = InstrumentationRegistry.getInstrumentation();
        runner.waitForIdleSync();
        if (!"1".equals(InstrumentationRegistry.getArguments().getString("qlmWorkspace"))) return;
        SystemClock.sleep(300);
        Bitmap frame = runner.getUiAutomation().takeScreenshot();
        assertNotNull(frame);
        try (FileOutputStream output = runner.getTargetContext().openFileOutput("qa-workspace-" + name + ".png",
                Context.MODE_PRIVATE)) {
            assertTrue(frame.compress(Bitmap.CompressFormat.PNG, 100, output));
        } finally {
            frame.recycle();
        }
    }

    // 用本地封面代替视频帧，检查浮层操作和触摸事件是否会穿透。测试不创建真实远控会话。
    @Test public void portraitToolsUseOnlyLocalCallbacks() throws Exception {
        var runner = InstrumentationRegistry.getInstrumentation();
        var context = runner.getTargetContext();
        var prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        boolean had = prefs.contains("networkConsent");
        boolean saved = prefs.getBoolean("networkConsent", false);
        prefs.edit().putBoolean("networkConsent", false).commit();
        SessionControls[] overlay = new SessionControls[1];
        int[] sent = {0};
        java.util.List<String> events = new java.util.ArrayList<>();
        try (var scene = ActivityScenario.launch(MainActivity.class)) {
            scene.onActivity(activity -> {
                Dialog privacy = (Dialog) field(activity, "privacyDialog");
                if (privacy != null) click(privacy.getWindow().getDecorView(), "暂不同意");
            });
            runner.waitForIdleSync();
            scene.onActivity(activity -> {
                var ui = new MobileUi(activity);
                var content = (android.widget.LinearLayout) root(activity);
                var frame = new android.widget.FrameLayout(activity);
                content.removeAllViews();
                content.setBackgroundColor(0xFF111826);
                content.addView(frame, new android.widget.LinearLayout.LayoutParams(-1, -1));
                var viewport = new RemoteViewport();
                int width = content.getWidth(), height = content.getHeight();
                viewport.fit(width, height, 1600, 1000, ui.dp(PortraitSessionPanel.HEADER_DP));
                var image = new android.widget.ImageView(activity);
                image.setBackgroundColor(0xFFEAF1FB);
                WorkspaceViews.resetPreview(image);
                assertEquals(android.widget.ImageView.ScaleType.CENTER_INSIDE, image.getScaleType());
                assertNotNull(image.getDrawable());
                var placement = new android.widget.FrameLayout.LayoutParams(-1, viewport.baseHeight(), android.view.Gravity.TOP);
                placement.topMargin = viewport.baseTop();
                frame.addView(image, placement);
                frame.setOnTouchListener((view, event) -> { ++sent[0]; return true; });
                SessionControls.Actions actions = (SessionControls.Actions) java.lang.reflect.Proxy.newProxyInstance(
                        getClass().getClassLoader(), new Class<?>[]{SessionControls.Actions.class},
                        (proxy, method, args) -> {
                            if (method.getReturnType() == boolean.class) return method.getName().equals("canRotate");
                            events.add(method.getName());
                            return null;
                        });
                var panel = new SessionControls(activity, ui, unused -> {}, actions);
                overlay[0] = panel;
                panel.identify("工作室的 Mac");
                frame.addView(panel, new android.widget.FrameLayout.LayoutParams(-1, -1));
                panel.videoSize(1600, 1000);
                panel.pictureBounds(viewport.baseTop(), viewport.fittedBottom(), true);
                panel.statistics(new RemoteNetworkStatistics.Snapshot(null, 60, 1600, 1000, 0, 16, "", "", "", ""));
            });
            capture("session");
            SessionControls panel = overlay[0];
            var tools = (PortraitSessionPanel) field(panel, "portrait");
            if (panel.getHeight() <= panel.getWidth() ||
                    panel.getHeight() - panel.getWidth() * .625 < 4 * new MobileUi(context).dp(PortraitSessionPanel.HEADER_DP)) {
                assertEquals(View.GONE, tools.getVisibility());
                return;
            }
            scene.onActivity(activity -> {
                assertTrue(tools.isShown());
                var pad = (View) field(tools, "pad");
                assertEquals((int) field(panel, "videoBottom"), pad.getTop());
                assertEquals(panel.getHeight() - new MobileUi(activity).dp(78), pad.getBottom());
                click(tools, "声音");
                click(tools, "文件");
                click(tools, "横屏");
                click(tools, "断开");
                assertTrue(events.containsAll(java.util.Arrays.asList("mute", "sendFile", "landscape", "disconnect")));
                click(tools, "标注");
                assertTrue(panel.menuOpen());
                assertFalse(panel.acceptsTouchpadScroll());
                float width = panel.getWidth();
                long t = SystemClock.uptimeMillis();
                for (int i = 0; i < 3; ++i) {
                    int action = new int[]{android.view.MotionEvent.ACTION_DOWN,
                            android.view.MotionEvent.ACTION_MOVE, android.view.MotionEvent.ACTION_UP}[i];
                    var event = android.view.MotionEvent.obtain(t, t + 16 * i, action,
                            width * (.2f + i * .34f), width * (.35f + i * .13f), 0);
                    try { ((View) panel.getParent()).dispatchTouchEvent(event); }
                    finally { event.recycle(); }
                }
                assertEquals(0, sent[0]);
                assertTrue(find(tools, L10n.tr("撤销"), true).isEnabled());
            });
            capture("ink");
            scene.onActivity(activity -> {
                click(tools, "撤销");
                assertFalse(find(tools, L10n.tr("撤销"), true).isEnabled());
                click(tools, "完成");
                assertTrue(panel.acceptsTouchpadScroll());
                panel.setPictureInPicture(true);
                assertFalse(tools.isShown());
                panel.setPictureInPicture(false);
                panel.pictureBounds(0, panel.getHeight(), false);
                assertFalse(tools.isShown());
                assertEquals(View.VISIBLE, ((View) field(panel, "orb")).getVisibility());
                assertNull(field(activity, "session"));
                assertFalse(prefs.getBoolean("networkConsent", true));
            });
        } finally {
            var edit = prefs.edit();
            if (had) edit.putBoolean("networkConsent", saved);
            else edit.remove("networkConsent");
            edit.commit();
        }
    }

    @Test public void devicesSearchFilterAndNavigationStayLocal() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        Map<String, ?> original = prefs.getAll();
        String[] names = {"工作室的 Mac", "家里的电脑", "旅行笔记本", "我的办公本"};
        String[] numbers = {"526918370", "318472905", "704186329", "862459731"};
        JSONArray fixtures = new JSONArray(), states = new JSONArray();
        for (int i = 0; i < names.length; i++) {
            fixtures.put(new JSONObject().put("id", numbers[i]).put("name", names[i])
                    .put("platform", i == 0 ? "macos" : "windows")
                    .put("connectedAt", System.currentTimeMillis() - new long[]{0, 17460000, 97000000, 201000000}[i])
                    .put("connectedSeconds", new long[]{1783, 653, 4312, 325}[i]));
            states.put(new JSONObject().put("id", numbers[i]).put("online", i != 2));
        }
        fixtures.put(new JSONObject().put("id", "192.168.1.80:52888").put("name", "已停用的旧地址"));
        JSONObject presence = new JSONObject().put("type", "presence").put("devices", states);
        prefs.edit().putString("host", HOST).putInt("port", 9099).putBoolean("networkConsent", false)
                .putString("lastRemote", "192.168.1.80:52888").putString(KEY, fixtures.toString()).commit();
        try (var scene = ActivityScenario.launch(MainActivity.class)) {
            scene.onActivity(activity -> {
                Dialog privacy = (Dialog) field(activity, "privacyDialog");
                assertNotNull(privacy);
                click(privacy.getWindow().getDecorView(), "暂不同意");
                var cache = (RecentConnectionPresence) field(activity, "recentPresence");
                cache.sender = ignored -> {};
                cache.setConnected(true, SystemClock.elapsedRealtime());
                cache.receive(presence, SystemClock.elapsedRealtime());
                assertEquals("home", field(activity, "page"));
                assertNotNull(find(root(activity), names[0], false));
                assertNotNull(find(root(activity), names[2], false));
                EditText remote = (EditText) field(activity, "remote");
                assertTrue(remote.getText().toString().isEmpty());
                assertNull(find(root(activity), "已停用的旧地址", false));
                assertEquals(L10n.tr("输入对方的 9 位设备码"), remote.getHint().toString());
                assertEquals(remote.getHint().toString(), remote.getContentDescription().toString());
            });
            capture("devices");
            scene.onActivity(activity -> {
                checkHomeSize(activity);
                checkOnlineFilter(activity, false);
                click(root(activity), "只看在线");
                checkOnlineFilter(activity, true);
                assertNull(find(root(activity), names[2], false));
                assertNotNull(find(root(activity), names[1], false));
                click(root(activity), "只看在线");
                checkOnlineFilter(activity, false);
                click(root(activity), "搜索设备");
                var search = (EditText) field(field(activity, "workspace"), "search");
                search.setText("318 472");
                assertNotNull(find(root(activity), names[1], false));
                assertNull(find(root(activity), names[0], false));
                search.setText("３１８　４７２");
                assertNotNull(find(root(activity), names[1], false));
                search.setText("不存在的设备");
                assertNotNull(find(root(activity), L10n.tr("没有匹配的设备"), false));
                click(root(activity), "清除筛选");
                assertEquals("", search.getText().toString());
                assertNotNull(find(root(activity), names[0], false));
                search.setText("旅行");
                assertNotNull(find(root(activity), names[2], false));
                assertNull(find(root(activity), names[1], false));
            });
            capture("search");
            scene.onActivity(activity -> {
                click(root(activity), "取消");
                click(root(activity), "传输");
                assertNotNull(find(root(activity), L10n.tr("文件传输"), false));
                assertNotNull(find(root(activity), L10n.tr("选择设备传文件"), true));
                assertNotNull(find(root(activity), L10n.tr("新建传输"), true));
                click(root(activity), "传输中");
                assertNotNull(find(root(activity), L10n.tr("目前没有传输任务"), false));
                click(root(activity), "已完成");
                assertNotNull(find(root(activity), L10n.tr("还没有已完成的文件"), false));
                click(root(activity), "全部");
                assertNotNull(find(root(activity), L10n.tr("还没有传输记录"), false));
            });
            capture("transfer");
            scene.onActivity(activity -> {
                click(root(activity), "记录");
                assertNotNull(find(root(activity), L10n.tr("连接记录"), false));
                assertNotNull(find(root(activity), L10n.tr("清空记录"), true));
                assertNotNull(find(root(activity), L10n.tr("重新连接"), true));
                assertNotNull(find(root(activity), "00:29:43", false));
                assertNotNull(find(root(activity), names[3], false));
                click(root(activity), "手机端");
                assertNull(find(root(activity), names[3], false));
                click(root(activity), "电脑端");
                assertNotNull(find(root(activity), names[3], false));
                click(root(activity), "全部");
            });
            capture("history");
            scene.onActivity(activity -> {
                click(root(activity), "我的");
                assertNotNull(find(root(activity), L10n.tr("设置"), true));
                assertNotNull(find(root(activity), L10n.tr("账号中心"), true));
                assertNotNull(find(root(activity), L10n.tr("默认画质"), true));
                assertNotNull(find(root(activity), L10n.tr("体验指南"), true));
                boolean sound = prefs.getBoolean("playRemoteAudio", true);
                android.widget.Switch toggle = (android.widget.Switch) find(root(activity), L10n.tr("远程声音"), true);
                assertNotNull(toggle);
                assertEquals(sound, toggle.isChecked());
                toggle.performClick();
                assertEquals(!sound, toggle.isChecked());
                assertEquals(!sound, prefs.getBoolean("playRemoteAudio", sound));
                toggle.performClick();
                assertEquals(sound, toggle.isChecked());
                assertEquals(sound, prefs.getBoolean("playRemoteAudio", !sound));
                assertNotNull(find(root(activity), L10n.tr("通知公告"), true));
            });
            capture("profile");
            scene.onActivity(activity -> {
                View profile = root(activity);
                assertTrue("软键盘收起后个人页应占满可用高度", profile.getHeight() > activity.getWindow().getDecorView().getHeight() * .78);
                click(root(activity), "设备");
                var entry = (EditText) field(activity, "remote");
                // 不应从地址中截取九位数字，也不能因此打开联网确认或密码弹窗。
                for (String bad : new String[]{"123.456.789", "192.168.1.80:52888", "1234567890", "home.local"}) {
                    entry.setText(bad);
                    assertEquals(bad, entry.getText().toString());
                    click(root(activity), "连接");
                    assertNotNull(entry.getError());
                    assertNull(field(activity, "session"));
                    assertNull(field(activity, "passwordDialog"));
                }
                entry.setText("１２３　456 ７８９");
                assertEquals("123 456 789", entry.getText().toString());
                entry.setText("123456789");
                assertEquals("123 456 789", entry.getText().toString());
                click(root(activity), "清空输入");
                assertEquals("", entry.getText().toString());
                click(root(activity), "添加设备");
                assertNull(field(activity, "session"));
                assertNull(field(activity, "signaling"));
                assertFalse(prefs.getBoolean("networkConsent", true));
            });
            capture("add");
            scene.onActivity(activity -> {
                Dialog dialog = (Dialog) field(activity, "quickSheet");
                assertNotNull(dialog);
                View sheet = dialog.getWindow().getDecorView();
                var viewOnly = (android.widget.RadioButton) find(sheet, L10n.tr("仅观看"), true);
                assertNotNull(viewOnly);
                // 单选按钮自身会切换状态，返回值只表示有无额外的点击监听。
                viewOnly.performClick();
                assertTrue(viewOnly.isChecked());
                assertFalse(((android.widget.RadioButton) find(sheet, L10n.tr("远程控制"), true)).isChecked());
                click(sheet, "取消");
                assertNull(field(activity, "session"));
            });
        } finally {
            SharedPreferences.Editor edit = prefs.edit();
            for (String key : new String[]{"host", "port", "networkConsent", "lastRemote", "playRemoteAudio", KEY}) {
                edit.remove(key);
                Object value = original.get(key);
                if (value instanceof String text) edit.putString(key, text);
                if (value instanceof Boolean flag) edit.putBoolean(key, flag);
                if (value instanceof Integer number) edit.putInt(key, number);
            }
            edit.commit();
        }
    }
}
