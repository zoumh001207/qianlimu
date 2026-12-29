package cn.crossdesk.mobile;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.SystemClock;
import android.view.KeyEvent;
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

    @Test public void localSaveIsIndependentOfTransportAndDisconnect() {
        var log = new TransferHistory();
        var first = new java.io.File("first/report.pdf");
        var second = new java.io.File("second/report.pdf");
        log.record("123456789", "report.pdf", .7, false, null);
        log.record("123456789", "report.pdf", 1, false, first);
        log.record("123456789", "report.pdf", 1, false, second);
        assertEquals(2, log.available().size());
        assertEquals(2, log.available().get(0).receipt);
        assertEquals(1, log.available().get(1).receipt);
        assertTrue(log.available().get(0).receivedAt > 0);
        assertFalse(log.rows.get(0).matches(2));
        assertTrue(log.beginSave(first));
        assertFalse(log.beginSave(first));
        assertTrue(log.saved(first, false));
        assertEquals(TransferHistory.State.SAVE_FAILED, log.rows.get(1).state);
        assertTrue(log.beginSave(first));
        assertTrue(log.saved(first, true));
        assertTrue(log.rows.get(1).matches(2));
        assertEquals(1, log.available().size());
        assertEquals(second, log.available().get(0).cache);
        assertEquals(2, log.available().get(0).receipt);
        assertFalse(log.beginSave(first));
        assertFalse(log.saved(first, false));
        assertTrue(log.rows.get(1).matches(2));
        assertTrue(log.beginSave(second));
        log.record("123456789", "report.pdf", .4, true, null);
        log.disconnect();
        assertFalse(log.saved(second, true));
        assertTrue(log.available().isEmpty());
        assertEquals(TransferHistory.State.INTERRUPTED, log.rows.get(0).state);
        assertEquals(TransferHistory.State.UNKNOWN, log.rows.get(1).state);
        assertEquals(TransferHistory.State.SAVED, log.rows.get(2).state);
        for (var row : log.rows) assertNull(row.cache);
        log.record("987654321", "report.pdf", 1, false, first);
        log.disconnect();
        assertEquals(TransferHistory.State.UNSAVED, log.rows.get(0).state);
        log.clear();
        assertTrue(log.rows.isEmpty());
        assertEquals("",log.latest);
    }

    @Test public void preparationCannotBeConfusedWithALocalizedFileName() {
        var files = new TransferHistory();
        files.preparing();
        assertTrue(files.rows.isEmpty());
        assertTrue(files.pending().transferring());
        files.record("123456789", "incoming.txt", 1, false, null);
        assertTrue(files.pending().transferring());
        String name = L10n.tr("正在读取所选文件…");
        files.record("123456789", name, 0, true, null);
        assertEquals(2, files.rows.size());
        assertEquals(name, files.rows.get(0).name);
        files.record("123456789", name, 1, true, null);
        assertFalse(files.pending().transferring());
        files.preparing();
        files.disconnect();
        assertEquals("", files.pending().warning());
    }

    @Test public void pendingTransfersDistinguishSavingAndCompletedFiles() {
        var files = new TransferHistory();
        var a = new java.io.File("session-a/one.pdf");
        var b = new java.io.File("session-b/one.pdf");
        files.record("123456789", "one.pdf", 1, false, a);
        files.record("123456789", "one.pdf", 1, false, b);
        files.record("123456789", "draft.pdf", .6, true, null);
        assertEquals(new TransferHistory.Pending(2, true, false), files.pending());
        assertTrue(files.beginSave(a));
        assertEquals(new TransferHistory.Pending(1, true, true), files.pending());
        assertTrue(files.saved(a, false));
        assertEquals(new TransferHistory.Pending(2, true, false), files.pending());
        assertTrue(files.beginSave(a));
        assertTrue(files.saved(a, true));
        files.record("123456789", "draft.pdf", 1, true, null);
        assertEquals(new TransferHistory.Pending(1, false, false), files.pending());
        files.disconnect();
        assertEquals("", files.pending().warning());
        assertFalse(files.saved(b, true));
        assertEquals("", files.pending().warning());
    }

    private static void setField(Object owner, String key, Object value) {
        try {
            var property = owner.getClass().getDeclaredField(key);
            property.setAccessible(true);
            property.set(owner, value);
        } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }

    // 不启动原生连接。向临时会话注入测试记录，验证断开前的另存入口只打开当前会话的文件列表。
    @Test public void disconnectOffersSaveBeforeDiscardingCachedFiles() throws Exception {
        var runner = InstrumentationRegistry.getInstrumentation();
        var prefs = runner.getTargetContext().getSharedPreferences("settings", Context.MODE_PRIVATE);
        var cache = runner.getTargetContext().getCacheDir();
        var first = java.io.File.createTempFile("receive-one-", ".pdf", cache);
        var second = java.io.File.createTempFile("receive-two-", ".pdf", cache);
        java.nio.file.Files.write(first.toPath(), new byte[13458]);
        java.nio.file.Files.write(second.toPath(), new byte[93218]);
        var sizes = new java.util.concurrent.CompletableFuture<Boolean>();
        boolean had = prefs.contains("networkConsent");
        boolean saved = prefs.getBoolean("networkConsent", false);
        prefs.edit().putBoolean("networkConsent", false).commit();
        try (var scene = ActivityScenario.launch(MainActivity.class)) {
            scene.onActivity(activity -> {
                ((Dialog) field(activity, "privacyDialog")).dismiss();
                var session = new NativeSession(activity, "127.0.0.1", 1, "123456789", "", activity);
                session.lockOnDisconnect = false;
                session.otherControllersConnected = true;
                setField(activity, "session", session);
                setField(activity, "ready", true);
                var files = (TransferHistory) field(field(activity, "workspace"), "files");
                files.clear();
                try {
                    var method = MainActivity.class.getDeclaredMethod("confirmDisconnect");
                    method.setAccessible(true);
                    method.invoke(activity);
                } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
                var warning = (TextView) field(activity, "disconnectWarning");
                var save = (TextView) field(activity, "saveBeforeDisconnect");
                var lock = (TextView) field(activity, "lockAction");
                assertEquals(View.GONE, warning.getVisibility());
                assertEquals(View.GONE, save.getVisibility());
                assertFalse(lock.isEnabled());
                files.record("123456789", "报告.pdf", .3, false, null);
                activity.disconnectLockChanged();
                assertEquals(View.VISIBLE, warning.getVisibility());
                assertEquals(View.GONE, save.getVisibility());
                assertEquals(L10n.tr("断开将中止正在传输的文件。"), warning.getText().toString());
                var a = first;
                files.record("123456789", "报告.pdf", 1, false, a);
                assertTrue(files.beginSave(a));
                activity.disconnectLockChanged();
                assertEquals(View.GONE, save.getVisibility());
                assertEquals(L10n.tr("文件正在保存，立即断开可能导致保存失败。"), warning.getText().toString());
                assertTrue(files.saved(a, false));
                files.record("123456789", "报告.pdf", 1, false, second);
                session.otherControllersConnected = false;
                activity.disconnectLockChanged();
                assertEquals(L10n.format("有 {0} 个文件还未保存，断开后将丢失。", 2), warning.getText().toString());
                assertTrue(lock.isEnabled());
                assertEquals(View.VISIBLE, save.getVisibility());
                assertEquals(L10n.tr("仍然断开"), ((TextView) field(activity, "disconnectAction")).getText().toString());
            });
            capture("disconnect-unsaved");
            scene.onActivity(activity -> {
                var dialog = (Dialog) field(activity, "disconnectDialog");
                assertTrue(dialog.isShowing());
                View panel = dialog.getWindow().getDecorView();
                checkCompleteLabel(panel, L10n.tr("断开会话？"));
                checkCompleteLabel(panel, L10n.tr("先保存文件"));
                var cancel = (TextView) field(activity, "cancelDisconnect");
                var bounds = new android.graphics.Rect();
                assertTrue("取消须始终可见", cancel.getGlobalVisibleRect(bounds));
                assertEquals("取消不应被遮挡", cancel.getHeight(), bounds.height());
                var save = (TextView) field(activity, "saveBeforeDisconnect");
                assertTrue(save.isEnabled() && save.getHeight() >= new MobileUi(activity).dp(48));
                assertTrue(save.performClick());
                assertFalse(dialog.isShowing());
                var picker = (Dialog) field(activity, "receivedPicker");
                assertNotNull(picker);
                assertTrue(picker.isShowing());
                assertTrue((Boolean) field(activity, "ready"));
                assertFalse(((NativeSession) field(activity, "session")).isClosed());
                var adapter = ((android.app.AlertDialog) picker).getListView().getAdapter();
                adapter.registerDataSetObserver(new android.database.DataSetObserver() {
                    @Override public void onChanged() { sizes.complete(true); }
                });
            });
            assertTrue(sizes.get(10, java.util.concurrent.TimeUnit.SECONDS));
            capture("received-choices");
            scene.onActivity(activity -> {
                var picker = (android.app.AlertDialog) field(activity, "receivedPicker");
                checkCompleteLabel(picker.getWindow().getDecorView(), L10n.tr("保存收到的文件"));
                var list = picker.getListView();
                var adapter = list.getAdapter();
                assertEquals(2, adapter.getCount());
                assertEquals(2, adapter.getItemId(0));
                assertEquals(1, adapter.getItemId(1));
                var failed = (ViewGroup) adapter.getView(1, null, list);
                assertEquals("报告.pdf", ((TextView) failed.getChildAt(0)).getText().toString());
                assertTrue(((TextView) failed.getChildAt(1)).getText().toString().contains(
                        android.text.format.Formatter.formatShortFileSize(activity, 13458)));
                assertEquals(View.VISIBLE, failed.getChildAt(2).getVisibility());
                var newest = (ViewGroup) adapter.getView(0, failed, list);
                assertEquals("报告.pdf", ((TextView) newest.getChildAt(0)).getText().toString());
                assertTrue(((TextView) newest.getChildAt(1)).getText().toString().contains(
                        android.text.format.Formatter.formatShortFileSize(activity, 93218)));
                assertEquals(View.GONE, newest.getChildAt(2).getVisibility());
                assertEquals(second, ((TransferHistory.Entry) adapter.getItem(0)).cache);
                picker.dismiss();
                assertFalse(prefs.getBoolean("networkConsent", true));
                setField(activity, "ready", false);
                ((NativeSession) field(activity, "session")).close();
                setField(activity, "session", null);
            });
        } finally {
            java.nio.file.Files.deleteIfExists(first.toPath());
            java.nio.file.Files.deleteIfExists(second.toPath());
            var restore = prefs.edit();
            if (had) restore.putBoolean("networkConsent", saved);
            else restore.remove("networkConsent");
            restore.commit();
        }
    }

    @Test public void historyLimitPreservesPendingFilesAndFailedExports() {
        var log = new TransferHistory();
        var pending = new java.io.File("first/合同.pdf");
        var retry = new java.io.File("second/合同.pdf");
        var saving = new java.io.File("third/合同.pdf");
        for (var file : new java.io.File[]{pending, retry, saving})
            log.record("123456789", file.getName(), 1, false, file);
        assertTrue(log.beginSave(retry));
        assertTrue(log.saved(retry, false));
        assertTrue(log.beginSave(saving));
        log.record("123456789", "传输中.zip", .5, true, null);
        for (int i = 0; i < 100; i++) log.record("123456789", i + ".txt", 1, true, null);
        assertEquals(80, log.rows.size());
        assertEquals(2, log.available().size());
        assertTrue(log.beginSave(pending));
        assertTrue(log.beginSave(retry));
        assertTrue(log.saved(retry, true));
        assertTrue(log.saved(saving, true));
        assertFalse(log.beginSave(retry));
        assertFalse(log.beginSave(saving));
        log.disconnect();
        assertEquals(TransferHistory.State.UNKNOWN, log.rows.get(79).state);
        assertEquals(TransferHistory.State.SAVED, log.rows.get(78).state);
        assertEquals(TransferHistory.State.SAVED, log.rows.get(77).state);
        assertEquals(TransferHistory.State.INTERRUPTED, log.rows.get(76).state);
    }

    @Test public void unsavedFilesMayExceedLimitUntilDisconnect() {
        var log = new TransferHistory();
        for (int i = 0; i < 85; i++) {
            String name = i + ".csv";
            log.record("123456789", name, 1, false, new java.io.File("inbox/" + name));
        }
        assertEquals(85, log.available().size());
        var first = new java.io.File("inbox/0.csv");
        assertTrue(log.beginSave(first));
        assertTrue(log.saved(first, false));
        assertTrue(log.beginSave(first));
        assertTrue(log.saved(first, true));
        assertEquals(84, log.available().size());
        log.disconnect();
        assertEquals(80, log.rows.size());
        assertEquals("84.csv", log.rows.get(0).name);
        assertTrue(log.available().isEmpty());
        for (var row : log.rows) {
            assertNull(row.cache);
            assertEquals(TransferHistory.State.UNSAVED, row.state);
        }
    }

    @Test public void deletingAVisitKeepsTheDeviceAndItsOwnSettingsUntilExplicitRemoval() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        RecentConnections history = new RecentConnections(context);
        String server = "visit-" + java.util.UUID.randomUUID() + ".invalid:9099";
        String other = server.replace(":9099", ":9100");
        String id = "526918370", second = "318472905";
        SharedPreferences profile = history.deviceProfile(server, id);
        SharedPreferences prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        try {
            history.save(other, id, "另一台设备", "linux", true, "other-test");
            history.save(server, second, "旧电脑", "macos", false, "").finish();
            var current = history.save(server, id, "Studio-PC", "windows", true, "saved-test");
            history.edit(server, id, "桌边电脑", java.util.Collections.singleton("设计小组"));
            profile.edit().putInt("quality", 3).commit();
            assertFalse(history.deleteHistoryEntry(server, ""));
            assertTrue(history.deleteHistoryEntry(server, id));
            current.finish();
            JSONArray devices = history.list(server);
            assertEquals(2, devices.length());
            assertEquals(second, RecentConnections.historyRows(devices).getJSONObject(0).getString("id"));
            assertEquals(1, RecentConnections.historyRows(devices).length());
            JSONObject removed = devices.getJSONObject(0);
            assertFalse(removed.has("connectedAt") || removed.has("connectedSeconds"));
            assertEquals("桌边电脑", RecentConnections.displayName(removed));
            assertTrue(RecentConnections.groups(removed).contains("设计小组"));
            assertEquals(3, profile.getInt("quality", 0));
            assertTrue(history.remembersPassword(server, id));
            assertEquals("saved-test", history.password(server, id));
            assertTrue(history.clearHistory(server));
            assertEquals(0, RecentConnections.historyRows(history.list(server)).length());
            assertEquals("saved-test", history.password(server, id));
            assertTrue(history.removeDevice(server, id));
            assertFalse(history.contains(server, id));
            assertTrue(history.password(server, id).isEmpty());
            assertTrue(profile.getAll().isEmpty());
            assertTrue(history.contains(server, second));
            assertEquals("other-test", history.password(other, id));
            assertEquals(1, RecentConnections.historyRows(history.list(other)).length());
        } finally {
            history.removeDevice(server, id);
            history.removeDevice(other, id);
            profile.edit().clear().commit();
            prefs.edit().remove("recentList:" + server).remove("recentList:" + other).commit();
        }
    }

    @Test public void favoritesBelongToDeviceAndSurviveHistoryRotation() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var store = new RecentConnections(context);
        String server = "star-" + java.util.UUID.randomUUID() + ".invalid:9099";
        String other = "other-" + server;
        String id = "526918370";
        var prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        try {
            JSONArray records = new JSONArray();
            for (int i = 0; i < 19; i++) {
                records.put(new JSONObject().put("id", Integer.toString(111111110 + i)));
            }
            records.put(new JSONObject().put("id", id).put("alias", "室内主机"));
            JSONObject old = new JSONObject().put("id", "192.168.1.20:52888").put("name", "旧设备");
            records.put(old);
            prefs.edit().putString("recentList:" + server, records.toString())
                    .putString("recentList:" + other, records.toString()).commit();
            assertTrue(store.setFavorite(server, id, true));
            assertFalse(store.list(other).getJSONObject(19).optBoolean("favorite"));
            assertTrue(store.clearHistory(server));
            assertEquals(0, RecentConnections.historyRows(store.list(server)).length());
            store.save(server, "987654321", "新设备", "windows", false, "").finish();
            JSONArray devices = store.list(server);
            assertEquals(21, devices.length());
            assertEquals("987654321", devices.getJSONObject(0).getString("id"));
            assertTrue(devices.getJSONObject(20).getBoolean("favorite"));
            assertEquals("室内主机", RecentConnections.displayName(devices.getJSONObject(20)));
            assertEquals(1, RecentConnections.historyRows(devices).length());
            store.save(server, id, "主机", "linux", false, "").finish();
            assertTrue(store.list(server).getJSONObject(0).getBoolean("favorite"));
            assertEquals(20, store.list(server).length());
            assertTrue(store.setFavorite(server, id, false));
            assertFalse(store.list(server).getJSONObject(0).optBoolean("favorite"));
            assertTrue(store.removeDevice(server, id));
            assertFalse(store.setFavorite(server, id, true));
            assertFalse(store.contains(server, id));
            assertTrue(new JSONArray(prefs.getString("recentList:" + server, "[]")).toString().contains("旧设备"));
        } finally {
            prefs.edit().remove("recentList:" + server).remove("recentList:" + other).commit();
        }
    }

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

    private static EditText findCodeEditor(View view) {
        if (view instanceof EditText field) return field;
        if (view instanceof ViewGroup parent) {
            for (int i = 0; i < parent.getChildCount(); i++) {
                EditText found = findCodeEditor(parent.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void verifyCodeEdits(EditText editor) {
        assertNotNull(editor);
        editor.setText("１２３　４５６　７８９");
        assertEquals("123 456 789", editor.getText().toString());
        editor.setSelection(2);
        editor.getText().delete(2, 3);
        assertEquals(2, editor.getSelectionStart());
        editor.getText().insert(editor.getSelectionStart(), "0");
        assertEquals("120 456 789", editor.getText().toString());
        assertEquals(3, editor.getSelectionStart());
        editor.setText("office.example:123456789");
        assertEquals("office.example:123456789", editor.getText().toString());
        editor.setText("1234567890");
        assertEquals("1234567890", editor.getText().toString());
    }

    private static void checkCompleteLabel(View page, String label) {
        // 工作台短标签沿用原读屏名称。复合按钮的同名外层不绘制文字，应继续查找内部标题。
        View candidate = find(page, label, false);
        if (candidate instanceof ViewGroup group) {
            var matches = new java.util.ArrayList<View>();
            group.findViewsWithText(matches, label, View.FIND_VIEWS_WITH_TEXT);
            candidate = matches.stream().filter(view -> view instanceof TextView text
                    && label.contentEquals(text.getText())).findFirst().orElse(null);
        }
        assertTrue(label, candidate instanceof TextView);
        TextView text = (TextView) candidate;
        assertTrue(label, text.length() > 0);
        var layout = text.getLayout();
        assertNotNull(label, layout);
        int last = layout.getLineCount() - 1;
        assertTrue(label, text.getWidth() > 0 && last >= 0);
        assertEquals(label + " 末尾不能丢字", text.length(), layout.getLineEnd(last));
        assertEquals(label + " 不应截断", 0, layout.getEllipsisCount(last));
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

    private static void checkNavigation(MainActivity activity, int selected) {
        String[] titles = {"设备页签", "传输", "记录", "个人页签"};
        int min = new MobileUi(activity).dp(48);
        for (int i = 0; i < titles.length; i++) {
            var button = (ViewGroup) find(root(activity), L10n.tr(titles[i]), true);
            assertNotNull(titles[i], button);
            assertEquals(titles[i], selected == i, button.isSelected());
            assertTrue("底栏触控区域 " + titles[i], button.getWidth() >= min && button.getHeight() >= min);
            TextView caption = (TextView) button.getChildAt(button.getChildCount() - 1);
            var layout = caption.getLayout();
            String text = caption.getText().toString();
            assertFalse(text.isEmpty());
            int last = layout.getLineCount() - 1;
            assertEquals(text, 0, layout.getEllipsisCount(last));
            assertEquals(text, text.length(), layout.getLineEnd(last));
            if (button.getResources().getConfiguration().fontScale <= 1.3f)
                assertEquals("常用字号的底栏不应拆行 " + text, 1, layout.getLineCount());
        }
    }

    private static void checkTabs(MainActivity activity, int selected, String... names) {
        for (int index = 0; index < names.length; index++) {
            View tab = find(root(activity), L10n.tr(names[index]), true);
            assertNotNull(names[index], tab);
            assertEquals(names[index], index == selected, tab.isSelected());
            int min = Math.round(48 * tab.getResources().getDisplayMetrics().density);
            assertTrue(names[index] + " 的触控范围不足", tab.getHeight() >= min && tab.getWidth() >= min);
            var area = new android.graphics.Rect();
            assertTrue(names[index] + " 被遮挡", tab.getGlobalVisibleRect(area));
            assertEquals(names[index] + " 只能看到部分内容", tab.getWidth(), area.width());
        }
    }

    // 用纯色背景模拟明暗两种桌面，不读取用户真实预览。
    private static void checkPreviewStatus(MainActivity activity) {
        var ui = new MobileUi(activity);
        var views = new WorkspaceViews(ui);
        for (boolean online : new boolean[]{true, false}) {
            String status = L10n.tr(online ? "在线" : "离线");
            var photo = views.device(ui.column(), "PC", "windows", "Windows", "", status, online,
                    false, WorkspaceViews.DeviceLayout.COVER, "PC", () -> {}, () -> {}, false, null);
            assertNull("占位图不能改变真实预览的颜色", photo.getImageTintList());
            assertNull(photo.getColorFilter());
            ViewGroup cover = (ViewGroup) photo.getParent();
            cover.measure(View.MeasureSpec.makeMeasureSpec(ui.dp(284), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            cover.layout(0, 0, cover.getMeasuredWidth(), cover.getMeasuredHeight());
            TextView label = (TextView) find(cover, status, false);
            assertEquals(online ? MobileUi.GREEN : MobileUi.SECONDARY, label.getCurrentTextColor());
            View chip = (View) label.getParent();
            Bitmap frame = Bitmap.createBitmap(cover.getWidth(), cover.getHeight(), Bitmap.Config.ARGB_8888);
            try {
                for (int color : new int[]{android.graphics.Color.BLACK, android.graphics.Color.WHITE}) {
                    photo.setImageDrawable(new android.graphics.drawable.ColorDrawable(color));
                    cover.draw(new android.graphics.Canvas(frame));
                    assertEquals(color, frame.getPixel(frame.getWidth() / 2, frame.getHeight() - ui.dp(8)));
                    assertEquals(MobileUi.SURFACE, frame.getPixel(chip.getLeft() + ui.dp(5),
                            chip.getTop() + chip.getHeight() / 2));
                }
            } finally {
                frame.recycle();
            }
        }
    }

    // 窄屏可以缩短可见占位文字，读屏名称仍须能完整说明输入内容。
    private static void checkInputHint(EditText input, String full, String compact, String minimal) {
        assertEquals(L10n.tr(full), input.getContentDescription().toString());
        int width = input.getWidth() - input.getCompoundPaddingLeft() - input.getCompoundPaddingRight();
        assertTrue("输入区域应可见", width > 0);
        float required = android.text.Layout.getDesiredWidth(L10n.tr(full), input.getPaint());
        float next = android.text.Layout.getDesiredWidth(L10n.tr(compact), input.getPaint());
        assertEquals(L10n.tr(required <= width ? full : next <= width ? compact : minimal), input.getHint().toString());
    }

    // 对照独立手机预览测量安全区内的控件，在大字号下保留系统的无障碍缩放。
    private static void checkHomeSize(MainActivity activity) {
        var page = (android.view.ViewGroup) root(activity);
        float dp = page.getResources().getDisplayMetrics().density;
        float width = page.getWidth() / dp;
        if (width < 319 || width > 600 || page.getResources().getConfiguration().fontScale > 1.01f
                || page.getHeight() < page.getWidth() || !L10n.tr("设备").equals("设备")) return;
        View entry = (View) field(activity, "remote");
        View card = (View) entry.getParent().getParent().getParent().getParent();
        assertEquals("快速连接的顶部距安全区", 72f, relativeTop(card, page) / dp, 1.1f);
        assertEquals("常规字号下快速连接的高度", 132f, card.getHeight() / dp, 1.1f);
        assertEquals("快速连接的左右边距", 18f, (page.getWidth() - card.getWidth()) / 2f / dp, .7f);
        View cover = ((android.view.ViewGroup) field(activity, "recentGrid")).getChildAt(2);
        assertEquals("首个设备的位置", 315f, relativeTop(cover, page) / dp, 1.5f);
        assertEquals("未开启预览的设备不应保留空白封面", 84f, cover.getHeight() / dp, 1.5f);
        assertNotNull(find(cover, L10n.tr("在线"), false));
        assertNotNull(find(cover, "macOS", false));
        assertEquals("底部导航的高度", 64f, page.getChildAt(page.getChildCount() - 1).getHeight() / dp, .7f);
    }

    private static void capture(String name) throws Exception {
        capture(name, null);
    }

    private static void capture(String name, SessionControls session) throws Exception {
        captureWindow(name, session, null);
    }

    private static void captureManager(String name, RemoteKeyboard keyboard) throws Exception {
        var runner = InstrumentationRegistry.getInstrumentation();
        Dialog[] dialog = new Dialog[1];
        runner.runOnMainSync(() -> dialog[0] = (Dialog) field(field(keyboard, "shortcutPanel"), "manager"));
        assertNotNull(dialog[0]);
        runner.waitForIdleSync();
        captureWindow(name, dialog[0].getWindow().getDecorView(), dialog[0].getWindow());
    }

    private static void captureWindow(String name, View session, android.view.Window overlay) throws Exception {
        var runner = InstrumentationRegistry.getInstrumentation();
        runner.waitForIdleSync();
        boolean save = name != null && "1".equals(InstrumentationRegistry.getArguments().getString("qlmWorkspace"));
        Bitmap frame;
        if (session == null) {
            if (!save) return;
            SystemClock.sleep(300);
            frame = runner.getUiAutomation().takeScreenshot();
        } else {
            // 连续切换菜单时，模拟器的桌面合成可能仍指向上一帧。等窗口提交再读取应用表面。
            var rendered = new java.util.concurrent.CountDownLatch(1);
            runner.runOnMainSync(() -> {
                if (android.os.Build.VERSION.SDK_INT >= 29 && session.isHardwareAccelerated()) {
                    session.getViewTreeObserver().registerFrameCommitCallback(rendered::countDown);
                    session.invalidate();
                } else {
                    session.postOnAnimation(() -> session.postOnAnimation(rendered::countDown));
                }
            });
            assertTrue("等待窗口刷新超时", rendered.await(5, java.util.concurrent.TimeUnit.SECONDS));
            if (!save) return;
            var result = new java.util.concurrent.CompletableFuture<Bitmap>();
            runner.runOnMainSync(() -> {
                var window = overlay != null ? overlay : ((android.app.Activity) session.getContext()).getWindow();
                var view = window.getDecorView();
                var bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
                android.view.PixelCopy.request(window, bitmap, code -> {
                    if (code == android.view.PixelCopy.SUCCESS) result.complete(bitmap);
                    else {
                        bitmap.recycle();
                        result.completeExceptionally(new AssertionError("读取窗口失败 " + code));
                    }
                }, session.getHandler());
            });
            frame = result.get(5, java.util.concurrent.TimeUnit.SECONDS);
        }
        assertNotNull(frame);
        try (FileOutputStream output = runner.getTargetContext().openFileOutput("qa-workspace-" + name + ".png",
                Context.MODE_PRIVATE)) {
            assertTrue(frame.compress(Bitmap.CompressFormat.PNG, 100, output));
        } finally {
            frame.recycle();
        }
    }

    // 用本地封面代替视频帧，检查浮层操作和触摸事件是否会穿透。测试不创建真实远控会话。
    @Test public void profileActionsAdaptWhenTheirLabelsOrAvailableWidthChange() {
        var runner = InstrumentationRegistry.getInstrumentation();
        runner.runOnMainSync(() -> {
            var ui = new MobileUi(runner.getTargetContext());
            var views = new WorkspaceViews(ui);
            var name = ui.text("一川", 19, true);
            var detail = ui.text("随身平板", 13, false);
            var avatar = AccountAvatar.view(ui, "");
            var header = views.profileHeader(avatar, name, detail, () -> {});
            var edit = ui.action("编辑", MobileUi.accent(), () -> {});
            var password = ui.action("密码", MobileUi.accent(), () -> {});
            var actions = views.profileShortcuts(edit, password);
            int horizontal = android.widget.LinearLayout.HORIZONTAL;
            int vertical = android.widget.LinearLayout.VERTICAL;
            int tight = View.MeasureSpec.makeMeasureSpec(ui.dp(268), View.MeasureSpec.EXACTLY);
            int wide = View.MeasureSpec.makeMeasureSpec(ui.dp(720), View.MeasureSpec.EXACTLY);
            int free = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
            header.measure(tight, free);
            assertEquals(ui.dp(56), avatar.getMeasuredWidth());
            detail.setText("Une description de l’appareil personnel plus longue");
            header.measure(tight, free);
            assertEquals(ui.dp(42), avatar.getMeasuredWidth());
            detail.setText("平板");
            header.measure(tight, free);
            assertEquals(ui.dp(56), avatar.getMeasuredWidth());
            actions.measure(tight, free);
            assertEquals(horizontal, actions.getOrientation());
            password.setText("Mot de passe du compte");
            actions.measure(tight, free);
            assertEquals(vertical, actions.getOrientation());
            assertTrue(password.getMeasuredHeight() >= ui.dp(48));
            assertTrue(edit.getMeasuredHeight() >= ui.dp(48));
            actions.layout(0, 0, actions.getMeasuredWidth(), actions.getMeasuredHeight());
            checkCompleteLabel(actions, password.getText().toString());
            actions.measure(wide, free);
            assertEquals(horizontal, actions.getOrientation());
            actions.measure(tight, free);
            assertEquals(vertical, actions.getOrientation());
            password.setText("密码");
            actions.measure(tight, free);
            assertEquals(horizontal, actions.getOrientation());
            actions.removeAllViews();
            var computers = ui.action("电脑", MobileUi.accent(), () -> {});
            var all = views.profileShortcuts(computers, edit, password);
            all.measure(wide, free);
            assertEquals(horizontal, all.getOrientation());
            assertTrue(Math.abs(computers.getMeasuredWidth() - password.getMeasuredWidth()) <= 1);
            computers.setText("Les ordinateurs de mon compte");
            all.measure(tight, free);
            assertEquals(vertical, all.getOrientation());
            assertTrue(computers.getMeasuredHeight() >= ui.dp(48));
            all.layout(0, 0, all.getMeasuredWidth(), all.getMeasuredHeight());
            checkCompleteLabel(all, computers.getText().toString());
            assertTrue(edit.getTop() >= computers.getBottom());
            assertTrue(password.getTop() >= edit.getBottom());
        });
    }

    private static void checkSessionLabels(View view) {
        if (view.getVisibility() != View.VISIBLE) return;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); ++i) checkSessionLabels(group.getChildAt(i));
        } else if (view instanceof TextView text && text.length() > 0) {
            String title = text.getText().toString();
            var layout = text.getLayout();
            assertNotNull(title, layout);
            int last = layout.getLineCount() - 1;
            assertTrue(title, last >= 0 && text.getWidth() > 0);
            assertEquals(title, text.length(), layout.getLineEnd(last));
            assertEquals(title, 0, layout.getEllipsisCount(last));
            assertTrue(title + " 高度不足 " + layout.getHeight() + "/" + text.getHeight(),
                    layout.getHeight() <= text.getHeight() + 1);
            for (int i = 0; i <= last; i++) {
                // 换行时行尾空格不绘制，按实际可见的字形宽度核验，排除控件内边距。
                int room = text.getWidth() - text.getCompoundPaddingLeft() - text.getCompoundPaddingRight();
                float width = layout.getLineMax(i);
                assertTrue(title + " 第 " + (i + 1) + " 行宽度 " + width + "/" + room, width <= room + 2);
            }
        }
    }

    private static RemoteNetworkStatistics.Snapshot sampleNetwork(String peer) throws Exception {
        // 只使用文档示例地址和内存快照，测试不会发起连接。
        var report = new JSONObject().put("mode", peer == null ? 1 : 0).put("srtp", true)
                .put("localEndpoint", "192.0.2.10:31000").put("remoteEndpoint", peer)
                .put("video", new JSONObject().put("inbound", 12345670).put("outbound", 1234).put("loss", .014))
                .put("total", new JSONObject().put("inbound", 12345990).put("outbound", 2000).put("loss", .011));
        return new RemoteNetworkStatistics.Snapshot(new RemoteNetworkStatistics.Report(report),
                60, 1600, 1000, 32, 16, "Windows Video Encoder", "Android Hardware Decoder", "Windows", "DXGI");
    }

    @Test public void portraitToolsUseOnlyLocalCallbacks() throws Exception {
        exerciseSessionTools(false, false);
    }

    @Test public void landscapeMenuFitsShortWindows() throws Exception {
        exerciseSessionTools(true, false);
    }

    private static void checkShortMenu(SessionControls panel) {
        var menu = (ViewGroup) field(panel, "menu");
        var scroll = (android.widget.ScrollView) field(panel, "menuScroll");
        var ui = new MobileUi(panel.getContext());
        assertTrue("菜单超出横屏", menu.getX() >= 0 && menu.getY() >= 0 &&
                menu.getX() + menu.getWidth() <= panel.getWidth() + 1 &&
                menu.getY() + menu.getHeight() <= panel.getHeight() + 1);
        assertTrue("内容可见高度不足 " + scroll.getHeight() + "/" + ui.dp(56), scroll.getHeight() >= ui.dp(56));
        var disconnect = find(menu, L10n.tr("断开连接"), false);
        var rect = new android.graphics.Rect();
        assertTrue("断开按钮不可见", disconnect.getLocalVisibleRect(rect));
        assertEquals("断开按钮被裁切", disconnect.getHeight(), rect.height(), 1);
        assertEquals(disconnect.getWidth(), rect.width(), 1);
        assertFalse("菜单打开时应拦截触控板滚动", panel.acceptsTouchpadScroll());
        var body = new android.graphics.Rect();
        var action = new android.graphics.Rect();
        assertTrue(scroll.getGlobalVisibleRect(body));
        for (String label : new String[]{"关闭控制栏", "断开连接"}) {
            View control = find(menu, L10n.tr(label), true);
            assertTrue(label, control.getGlobalVisibleRect(action));
            assertFalse(label + "与滚动内容重叠", android.graphics.Rect.intersects(body, action));
            assertTrue(label, action.height() >= ui.dp(48) - 1);
        }
        if (panel.getWidth() >= ui.dp(540) && panel.getHeight() >= ui.dp(230)) {
            assertTrue("横屏应把断开按钮放在独立侧栏", action.right <= body.left || action.left >= body.right);
            assertTrue("横屏正文应使用完整可用高度", body.height() >= panel.getHeight() - ui.dp(42));
        }
        checkSessionLabels(menu);
    }

    private static void tapSessionControl(SessionControls panel, View target) {
        var parent = (ViewGroup) panel.getParent();
        int[] outer = new int[2], at = new int[2];
        parent.getLocationOnScreen(outer);
        target.getLocationOnScreen(at);
        long now = SystemClock.uptimeMillis();
        for (int action : new int[]{android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP}) {
            var event = android.view.MotionEvent.obtain(now, now, action, at[0] - outer[0] + target.getWidth() / 2f,
                    at[1] - outer[1] + target.getHeight() / 2f, 0);
            try { assertTrue(parent.dispatchTouchEvent(event)); }
            finally { event.recycle(); }
        }
    }

    @Test public void keyboardPagesKeepActionsInsideTheSession() throws Exception {
        exerciseSessionTools(false, true);
    }

    @Test public void keyboardPagesFitLandscapeAndCannotForwardAfterClose() throws Exception {
        exerciseSessionTools(true, true);
    }

    private static void settleWindow() {
        var runner = InstrumentationRegistry.getInstrumentation();
        runner.waitForIdleSync();
        runner.runOnMainSync(() -> {});
    }

    private static View dialogRoot(Dialog dialog) {
        assertTrue(dialog.isShowing());
        return dialog.getWindow().getDecorView();
    }

    private static void captureDialog(String name, Dialog dialog) throws Exception {
        settleWindow();
        captureWindow(name, dialogRoot(dialog), dialog.getWindow());
    }

    private static void shortcutKey(Dialog dialog, int code, int modifiers, int repeat) {
        long now = SystemClock.uptimeMillis();
        assertTrue(dialog.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, repeat, modifiers)));
        assertTrue(dialog.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, modifiers)));
    }

    private static void toggleShortcut(View dialog, String label) {
        var box = (android.widget.CheckBox) find(dialog, L10n.tr(label), true);
        assertNotNull(label, box);
        boolean before = box.isChecked();
        // 系统复选框可能在没有额外点击监听器时返回 false，状态变化才是有效行为。
        box.performClick();
        assertNotEquals(label, before, box.isChecked());
    }

    private static void shortcutTool(View dialog, String action, String name) {
        var view = find(dialog, L10n.tr(action) + " · " + name, true);
        assertNotNull(action + " · " + name, view);
        int min = Math.round(48 * view.getResources().getDisplayMetrics().density);
        assertTrue(action, view.getWidth() >= min && view.getHeight() >= min && view.isEnabled());
        assertTrue(action, view.performClick());
    }

    @Test public void shortcutLibraryKeepsDraftsAndPlatformChangesLocal() throws Exception {
        var runner = InstrumentationRegistry.getInstrumentation();
        var context = runner.getTargetContext();
        var settings = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        boolean had = settings.contains("networkConsent");
        boolean saved = settings.getBoolean("networkConsent", false);
        settings.edit().putBoolean("networkConsent", false).commit();
        String testKey = "shortcut-qa-" + java.util.UUID.randomUUID();
        // 绑定独立的偏好文件，创建、固定和删除都不能触碰用户自己的快捷键。
        var store = new RemoteShortcuts(new android.content.ContextWrapper(context) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return context.getSharedPreferences(testKey, mode);
            }
        });
        ShortcutManager[] window = new ShortcutManager[1];
        android.app.AlertDialog[] alert = new android.app.AlertDialog[1];
        String title = "测试窗口 A";
        try (var scene = ActivityScenario.launch(MainActivity.class)) {
            try {
                scene.onActivity(activity -> {
                    Dialog privacy = (Dialog) field(activity, "privacyDialog");
                    if (privacy != null) click(dialogRoot(privacy), "暂不同意");
                    window[0] = new ShortcutManager(activity, new MobileUi(activity), store, "windows");
                    window[0].show();
                });
                settleWindow();
                var manager = window[0];
                var original = store.pins("windows");
                scene.onActivity(activity -> {
                    var page = dialogRoot(manager);
                    var count = (TextView) find(page, "4 / 8", false);
                    assertNotNull(count);
                    assertEquals(1, count.getLayout().getParagraphDirection(0));
                    var input = findCodeEditor(page);
                    input.setText("shift");
                    shortcutKey(manager, KeyEvent.KEYCODE_F, KeyEvent.META_CTRL_ON, 0);
                    assertTrue(input.hasFocus());
                    assertEquals(0, input.getSelectionStart());
                    assertEquals(input.length(), input.getSelectionEnd());
                    shortcutKey(manager, KeyEvent.KEYCODE_ESCAPE, 0, 0);
                    shortcutKey(manager, KeyEvent.KEYCODE_ESCAPE, 0, 1);
                    assertEquals(0, input.length());
                    assertTrue(manager.isShowing());
                });
                settleWindow();
                scene.onActivity(activity -> shortcutTool(dialogRoot(manager), "向下移动", "Esc"));
                settleWindow();
                scene.onActivity(activity -> {
                    assertEquals("tab", store.pins("windows").get(0));
                    shortcutTool(dialogRoot(manager), "向上移动", "Esc");
                });
                settleWindow();
                scene.onActivity(activity -> {
                    assertEquals(original, store.pins("windows"));
                    click(dialogRoot(manager), "新建");
                });
                settleWindow();
                scene.onActivity(activity -> {
                    var page = dialogRoot(manager);
                    click(page, "保存");
                    assertNotNull(findCodeEditor(page).getError());
                    findCodeEditor(page).setText(title);
                    toggleShortcut(page, "Shift");
                    click(page, "返回");
                    alert[0] = (android.app.AlertDialog) field(manager, "confirmation");
                    assertNotNull(alert[0]);
                });
                captureDialog("shortcut-discard", alert[0]);
                scene.onActivity(activity -> {
                    assertTrue(store.custom().isEmpty());
                    alert[0].getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick();
                });
                settleWindow();
                scene.onActivity(activity -> {
                    var page = dialogRoot(manager);
                    assertEquals(title, findCodeEditor(page).getText().toString());
                    assertNotNull(find(page, "Ctrl + Shift + S", false));
                    shortcutKey(manager, KeyEvent.KEYCODE_S, KeyEvent.META_CTRL_ON, 0);
                });
                captureDialog("shortcut-pinned", manager);
                scene.onActivity(activity -> {
                    assertEquals(1, store.custom().size());
                    assertEquals("windows", store.custom().get(0).platform);
                    assertTrue(store.pins("windows").contains(store.custom().get(0).id));
                    shortcutTool(dialogRoot(manager), "从常用栏移除", title);
                });
                settleWindow();
                scene.onActivity(activity -> {
                    assertEquals(1, store.custom().size());
                    assertEquals(original, store.pins("windows"));
                    shortcutTool(dialogRoot(manager), "编辑", title);
                });
                settleWindow();
                scene.onActivity(activity -> {
                    var page = dialogRoot(manager);
                    click(page, "macOS");
                    toggleShortcut(page, "固定到键盘上方");
                    click(page, "保存");
                });
                settleWindow();
                scene.onActivity(activity -> {
                    var item = store.custom().get(0);
                    assertEquals("macos", item.platform);
                    assertEquals("Ctrl + Shift + S", item.chord());
                    assertFalse(store.pins("windows").contains(item.id));
                    assertTrue(store.pins("macos").contains(item.id));
                    shortcutTool(dialogRoot(manager), "编辑", title);
                });
                settleWindow();
                scene.onActivity(activity -> {
                    var page = dialogRoot(manager);
                    completeShortcutLabel(page, "Option");
                    completeShortcutLabel(page, "Cmd");
                    findCodeEditor(page).setText("未保存的名称");
                    manager.cancel();
                    alert[0] = (android.app.AlertDialog) field(manager, "confirmation");
                    assertNotNull(alert[0]);
                    alert[0].getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
                });
                settleWindow();
                scene.onActivity(activity -> {
                    assertEquals(title, store.custom().get(0).name);
                    shortcutTool(dialogRoot(manager), "编辑", title);
                });
                settleWindow();
                scene.onActivity(activity -> {
                    click(dialogRoot(manager), "删除");
                    assertEquals(1, store.custom().size());
                    alert[0] = (android.app.AlertDialog) field(manager, "confirmation");
                    assertNotNull(alert[0]);
                });
                captureDialog("shortcut-delete", alert[0]);
                scene.onActivity(activity -> alert[0].cancel());
                settleWindow();
                scene.onActivity(activity -> {
                    assertEquals(1, store.custom().size());
                    click(dialogRoot(manager), "删除");
                    var confirm = (android.app.AlertDialog) field(manager, "confirmation");
                    confirm.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
                });
                settleWindow();
                scene.onActivity(activity -> {
                    assertTrue(store.custom().isEmpty());
                    assertEquals(original, store.pins("windows"));
                    assertEquals(original, store.pins("macos"));
                    assertNull(field(activity, "session"));
                });
            } finally {
                scene.onActivity(activity -> {
                    if (window[0] != null) window[0].dismiss();
                });
            }
        } finally {
            context.deleteSharedPreferences(testKey);
            var edit = settings.edit();
            if (had) edit.putBoolean("networkConsent", saved);
            else edit.remove("networkConsent");
            edit.commit();
        }
    }

    private static void checkKeycaps(RemoteKeyboard keyboard) {
        var keys = (java.util.Map<?, ?>) field(keyboard, "keyViews");
        assertTrue(keys.size() > 20);
        for (Object value : keys.values()) {
            TextView key = (TextView) value;
            String name = key.getText().toString();
            assertTrue(name, key.isShown() && key.getHeight() > 0 && key.getWidth() > 0);
            assertNotNull(name, key.getLayout());
            assertEquals(name, 1, key.getLayout().getLineCount());
            assertEquals(name, 0, key.getLayout().getEllipsisCount(0));
            assertEquals(name, name.length(), key.getLayout().getLineEnd(0));
            int width = key.getWidth() - key.getPaddingLeft() - key.getPaddingRight();
            assertTrue(name + " 的文字不能越过键帽 " + width, key.getLayout().getLineWidth(0) <= width + 1);
        }
    }

    private static void completeShortcutLabel(View dialog, String word) {
        String label = L10n.tr(word);
        checkCompleteLabel(dialog, label);
        var text = (TextView) find(dialog, label, false);
        var layout = text.getLayout();
        int height = text.getHeight() - text.getCompoundPaddingTop() - text.getCompoundPaddingBottom();
        int width = text.getWidth() - text.getCompoundPaddingLeft() - text.getCompoundPaddingRight();
        assertTrue(label + " 实际文字高度 " + layout.getHeight() + " > " + height, layout.getHeight() <= height + 1);
        for (int line = 0; line < layout.getLineCount(); ++line)
            assertTrue(label + " 文字超出控件宽度", layout.getLineWidth(line) <= width + 1);
    }

    private static View shortcutManager(RemoteKeyboard keyboard) {
        var shortcuts = (RemoteShortcutPanel) field(keyboard, "shortcutPanel");
        var dialog = (Dialog) field(shortcuts, "manager");
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());
        return dialog.getWindow().getDecorView();
    }

    private void exerciseKeyboard(ActivityScenario<MainActivity> scene, SessionControls panel, boolean landscape) throws Exception {
        String prefix = landscape ? "keyboard-wide-" : "keyboard-";
        var keyboard = (RemoteKeyboard) field(panel, "keyboard");
        scene.onActivity(activity -> {
            panel.setHostPlatform("windows");
            setField(panel, "orbY", (float) panel.getHeight());
            // 模拟硬件键盘在线的情况。初始布局不依赖模拟器安装的具体输入法。
            keyboard.open();
            keyboard.editor.start();
        });
        capture(prefix + "native", panel);
        scene.onActivity(activity -> {
            assertTrue(keyboard.isOpen());
            assertTrue(keyboard.editor.isAcceptingInput());
            click(keyboard, "电脑键盘");
            panel.keyboardInsets(0, false, new MobileUi(activity).dp(24));
        });
        capture(prefix + "letters", panel);
        scene.onActivity(activity -> {
            assertTrue(keyboard.isComputer());
            assertFalse(keyboard.editor.isAcceptingInput());
            checkKeycaps(keyboard);
            assertTrue(find(keyboard, "q", true).getLeft() < find(keyboard, "p", true).getLeft());
            var win = find(keyboard, "Win+", true);
            assertTrue(win.getContentDescription().toString().contains(L10n.tr("修饰键")));
            assertTrue(win.performClick());
            assertTrue(win.isSelected());
            assertTrue(win.performClick());
            assertFalse(win.isSelected());
            click(keyboard, "符号功能");
        });
        capture(prefix + "functions", panel);
        scene.onActivity(activity -> {
            checkKeycaps(keyboard);
            click(keyboard, "更多快捷键");
        });
        capture(prefix + "shortcuts", panel);
        scene.onActivity(activity -> {
            checkCompleteLabel(keyboard, L10n.tr("管理与自定义"));
            click(keyboard, "管理与自定义");
        });
        captureManager(prefix + "manager", keyboard);
        scene.onActivity(activity -> {
            var dialog = shortcutManager(keyboard);
            click(dialog, "新建");
        });
        captureManager(prefix + "editor", keyboard);
        scene.onActivity(activity -> {
            var dialog = shortcutManager(keyboard);
            for (String label : new String[]{"Ctrl", "Shift", "Alt", "Win", "固定到键盘上方"})
                completeShortcutLabel(dialog, label);
            completeShortcutLabel(dialog, "新建快捷键");
            completeShortcutLabel(dialog, "保存");
            assertEquals(1, ((TextView) find(dialog, L10n.tr("保存"), false)).getLineCount());
            completeShortcutLabel(dialog, "本地编辑，输入不会发送到远端");
            assertFalse(keyboard.editor.isAcceptingInput());
            click(dialog, "返回");
        });
        capture(null);
        scene.onActivity(activity -> {
            var dialog = shortcutManager(keyboard);
            completeShortcutLabel(dialog, "管理快捷键");
            var search = findCodeEditor(dialog);
            assertNotNull(search);
            search.setText("ＣＴＲＬ＋Ｃ");
            assertNotNull(find(dialog, L10n.tr("复制"), false));
            assertNull(find(dialog, L10n.tr("粘贴"), false));
            search.setText("qianlimu_no_results");
            assertNotNull(find(dialog, L10n.tr("没有匹配的快捷键"), false));
            click(dialog, "清空输入");
            assertNotNull(find(dialog, L10n.tr("粘贴"), false));
            completeShortcutLabel(dialog, "新建");
            click(dialog, "返回");
        });
        capture(null, panel);
        scene.onActivity(activity -> {
            click(keyboard, "按键");
        });
        capture(prefix + "special", panel);
        View[] stale = new View[1];
        scene.onActivity(activity -> {
            checkCompleteLabel(keyboard, L10n.tr("管理与自定义"));
            long count = new RemoteShortcuts(activity).items("windows").stream()
                    .filter(item -> "keys".equals(item.group)).count();
            TextView counter = (TextView) find(keyboard, "1 / " + ((count + 5) / 6), false);
            assertNotNull(counter);
            assertEquals(1, counter.getLayout().getParagraphDirection(0));
            stale[0] = find(keyboard, "Esc", true);
            assertNotNull(stale[0]);
            click(keyboard, "下一页");
        });
        capture(prefix + "next", panel);
        scene.onActivity(activity -> {
            assertTrue(find(keyboard, L10n.tr("上一页"), true).isEnabled());
            assertFalse(stale[0].isAttachedToWindow());
            stale[0].performClick();
            click(keyboard, "电脑键盘");
        });
        capture(null, panel);
        scene.onActivity(activity -> {
            assertTrue(keyboard.isComputer());
            assertTrue(find(keyboard, L10n.tr("符号功能"), true).isSelected());
            var function = find(keyboard, "F12", true);
            assertTrue(function.isShown());
            var orb = (View) field(panel, "orb");
            if (orb.isShown()) {
                assertTrue("悬浮入口不能沉到键盘下", orb.getBottom() <= keyboard.getTop());
                tapSessionControl(panel, orb);
                assertTrue(panel.menuOpen());
                assertFalse(keyboard.isOpen());
                assertFalse(keyboard.editor.isAcceptingInput());
                panel.dismissPanelOnBack();
                assertFalse(panel.menuOpen());
            } else {
                click(keyboard, "收起键盘");
            }
            assertFalse(keyboard.isOpen());
            // 触发已收起键盘上排队的事件，测试结束时统一核对所有远端回调。
            function.performClick();
        });
    }

    private void exerciseSessionTools(boolean landscape, boolean keyboardOnly) throws Exception {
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
                if (landscape) {
                    // 使用会话的临时横屏方式，保持网络和原生连接关闭。
                    setField(activity, "page", "session");
                    setField(activity, "temporaryLandscape", true);
                    RemoteOrientation.apply(activity, false, true);
                }
            });
            runner.waitForIdleSync();
            scene.onActivity(activity -> {
                var ui = new MobileUi(activity);
                var content = (android.widget.LinearLayout) root(activity);
                var frame = new android.widget.FrameLayout(activity);
                content.removeAllViews();
                content.setBackgroundColor(0xFF111826);
                // 大屏设备也覆盖窄分屏，给菜单的高度至多相当于常见横屏手机扣除系统栏之后的空间。
                int width = content.getWidth(), height = content.getHeight();
                if (landscape) height = Math.min(height, ui.dp(236));
                content.addView(frame, new android.widget.LinearLayout.LayoutParams(-1, landscape ? height : -1));
                var viewport = new RemoteViewport();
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
            SessionControls panel = overlay[0];
            if (keyboardOnly) {
                exerciseKeyboard(scene, panel, landscape);
                assertTrue(events.toString(), events.isEmpty());
                assertEquals(0, sent[0]);
                return;
            }
            if (landscape) {
                capture(null, panel);
                var orb = (View) field(panel, "orb");
                var direct = sampleNetwork("198.51.100.20:32000");
                scene.onActivity(activity -> {
                    assertTrue(panel.getWidth() > panel.getHeight());
                    assertEquals(View.VISIBLE, orb.getVisibility());
                    assertEquals(View.GONE, ((View) field(panel, "portrait")).getVisibility());
                    tapSessionControl(panel, orb);
                    assertTrue(panel.menuOpen());
                });
                capture("landscape-controls", panel);
                scene.onActivity(activity -> {
                    checkShortMenu(panel);
                    click((View) field(panel, "menu"), "网络状态");
                    panel.statistics(direct);
                });
                capture("landscape-network", panel);
                var networkScroll = (android.widget.ScrollView) field(panel, "menuScroll");
                scene.onActivity(activity -> {
                    checkShortMenu(panel);
                    // 更改分屏宽度时仍应留在网络页，避免重新创建控件丢失滚动位置。
                    networkScroll.scrollTo(0, new MobileUi(activity).dp(24));
                    assertTrue(networkScroll.getScrollY() > 0);
                    var frame = (View) panel.getParent();
                    var params = frame.getLayoutParams();
                    // 标准字号的菜单宽度为 280 dp，360 dp 仍可并排显示悬浮球。
                    params.width = Math.min(panel.getWidth(), new MobileUi(activity).dp(324));
                    frame.setLayoutParams(params);
                });
                capture("landscape-narrow", panel);
                scene.onActivity(activity -> {
                    checkShortMenu(panel);
                    assertSame(networkScroll, field(panel, "menuScroll"));
                    assertTrue(networkScroll.getScrollY() > 0);
                    assertEquals(View.INVISIBLE, orb.getVisibility());
                    var frame = (View) panel.getParent();
                    var params = frame.getLayoutParams();
                    params.width = -1;
                    frame.setLayoutParams(params);
                });
                capture(null, panel);
                scene.onActivity(activity -> {
                    checkShortMenu(panel);
                    assertSame(networkScroll, field(panel, "menuScroll"));
                    assertTrue(networkScroll.getScrollY() > 0);
                    panel.dismissPanelOnBack();
                    assertEquals("controls", field(panel, "menuPage"));
                    click((View) field(panel, "menu"), "画面设置");
                });
                capture("landscape-video", panel);
                scene.onActivity(activity -> {
                    checkShortMenu(panel);
                    var scroll = (android.widget.ScrollView) field(panel, "menuScroll");
                    scroll.scrollTo(0, Integer.MAX_VALUE / 2);
                    assertTrue(scroll.getScrollY() > 0);
                    var close = find((View) field(panel, "menu"), L10n.tr("关闭控制栏"), true);
                    tapSessionControl(panel, close);
                });
                // 普通按钮在触摸抬起后异步派发点击，等界面提交下一帧再验证结果。
                capture("landscape-closed", panel);
                scene.onActivity(activity -> {
                    assertFalse("触摸关闭图标后仍显示菜单", panel.menuOpen());
                    assertTrue(panel.acceptsTouchpadScroll());
                    assertNull(field(activity, "session"));
                    assertTrue(events.isEmpty());
                    assertEquals(0, sent[0]);
                });
                return;
            }
            capture("session", panel);
            var tools = (PortraitSessionPanel) field(panel, "portrait");
            if (panel.getHeight() <= panel.getWidth() ||
                    panel.getHeight() - panel.getWidth() * .625 < 4 * new MobileUi(context).dp(PortraitSessionPanel.HEADER_DP)) {
                assertEquals(View.GONE, tools.getVisibility());
                return;
            }
            scene.onActivity(activity -> {
                assertTrue(tools.isShown());
                assertTrue(((View) field(tools, "info")).performClick());
                assertTrue(panel.menuOpen());
            });
            capture("controls", panel);
            int[] originalScroll = {0};
            scene.onActivity(activity -> {
                var menu = (View) field(panel, "menu");
                assertEquals("竖屏菜单居中", (panel.getWidth() - menu.getWidth()) / 2f, menu.getX(), 1);
                assertEquals("菜单旁不重复显示悬浮入口", View.INVISIBLE, ((View) field(panel, "orb")).getVisibility());
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, tools.getImportantForAccessibility());
                assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, tools.getDescendantFocusability());
                // 模拟收到多个文件后的长菜单，检查切换设置和返回时能回到上一处操作。
                var sample = new StringBuilder();
                for (int i = 1; i <= 30; ++i) sample.append("Photo ").append(i).append(".jpg").append('\n');
                panel.fileStatus(sample.toString(), true);
            });
            capture(null, panel);
            scene.onActivity(activity -> {
                var menu = (View) field(panel, "menu");
                checkSessionLabels(menu);
                var scroll = (android.widget.ScrollView) field(panel, "menuScroll");
                scroll.scrollTo(0, Integer.MAX_VALUE / 2);
                originalScroll[0] = scroll.getScrollY();
                assertTrue("模拟数据需产生可滚动内容", originalScroll[0] > 0);
                checkCompleteLabel(menu, L10n.tr("保存收到的文件"));
                panel.refreshMicrophone();
            });
            capture("controls-received", panel);
            scene.onActivity(activity -> {
                var menu = (View) field(panel, "menu");
                assertEquals("刷新控制栏时保持滚动位置", originalScroll[0], ((View) field(panel, "menuScroll")).getScrollY());
                assertNotNull(find(menu, L10n.tr("●  已连接"), false));
                click(menu, "画面设置");
                assertEquals("video", field(panel, "menuPage"));
            });
            capture("controls-video", panel);
            var direct = sampleNetwork("198.51.100.20:32000");
            var switched = sampleNetwork("198.51.100.21:32000");
            var relay = sampleNetwork(null);
            scene.onActivity(activity -> {
                checkSessionLabels((View) field(panel, "menu"));
                click((View) field(panel, "menu"), "返回控制栏");
                assertEquals("controls", field(panel, "menuPage"));
            });
            capture(null, panel);
            scene.onActivity(activity -> {
                assertEquals("从画面设置返回时保持滚动位置", originalScroll[0],
                        ((View) field(panel, "menuScroll")).getScrollY());
                click((View) field(panel, "menu"), "网络状态");
                assertEquals("network", field(panel, "menuPage"));
                panel.statistics(direct);
            });
            capture("controls-network", panel);
            scene.onActivity(activity -> {
                var menu = (View) field(panel, "menu");
                checkSessionLabels(menu);
                assertNotNull(find(menu, "12.3 Mbps", false));
                assertNotNull(find(menu, "1.4%", false));
                assertNull(find(menu, direct.report.remoteEndpoint, false));
                var mode = (View) find(menu, L10n.tr("连接方式"), false).getParent();
                assertTrue(mode.isClickable() && mode.performClick());
                panel.statistics(direct);
                assertNotNull(find(menu, direct.report.remoteEndpoint, false));
                var scroll = (android.widget.ScrollView) field(panel, "menuScroll");
                scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
            });
            capture("controls-endpoints", panel);
            scene.onActivity(activity -> {
                var menu = (View) field(panel, "menu");
                checkSessionLabels(menu);
                panel.statistics(switched);
                assertNull(find(menu, direct.report.remoteEndpoint, false));
                assertNull(find(menu, switched.report.remoteEndpoint, false));
                var mode = (View) find(menu, L10n.tr("连接方式"), false).getParent();
                assertTrue(mode.performClick());
                assertNotNull(find(menu, switched.report.remoteEndpoint, false));
                panel.statistics(relay);
                assertFalse(mode.isClickable());
                assertNull(find(menu, switched.report.remoteEndpoint, false));
                panel.dismissPanelOnBack();
                assertEquals("从子页按系统返回键先回控制栏", "controls", field(panel, "menuPage"));
            });
            capture(null, panel);
            scene.onActivity(activity -> {
                assertEquals("从网络详情返回时保持滚动位置", originalScroll[0],
                        ((View) field(panel, "menuScroll")).getScrollY());
                click((View) field(panel, "menu"), "关闭控制栏");
                assertFalse(panel.menuOpen());
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, tools.getImportantForAccessibility());
                panel.fileStatus("", false);
                click(tools, "画质");
                assertEquals("video", field(panel, "menuPage"));
                panel.dismissPanelOnBack();
                assertFalse("从快捷入口打开画质设置，返回时直接回到会话", panel.menuOpen());
                assertEquals("菜单内的触控不能穿过本地浮层", 0, sent[0]);
                var pad = (View) field(tools, "pad");
                assertEquals((int) field(panel, "videoBottom"), pad.getTop());
                var dock = (SessionToolDock) field(tools, "footer");
                var mobileUi = new MobileUi(activity);
                assertEquals("工具栏不应侵入触控区域", dock.getTop(), pad.getBottom());
                assertTrue("为手势保留触控区域", pad.getHeight() >= mobileUi.dp(118));
                assertTrue(dock.getHeight() >= mobileUi.dp(77));
                for (String label : new String[]{"键盘", "文件", "画质", "声音", "标注", "横屏"})
                    checkCompleteLabel(dock, L10n.tr(label));
                var end = find(tools, L10n.tr("断开"), true);
                assertTrue(end.getHeight() >= mobileUi.dp(48) && end.getWidth() >= mobileUi.dp(48));
                assertEquals(L10n.tr("断开"), end.getContentDescription());
                if (((View) field(tools, "hangupLabel")).isShown()) checkCompleteLabel(end, L10n.tr("断开"));
                var time = (TextView) field(tools, "elapsed");
                assertTrue(time.isShown());
                checkCompleteLabel(tools, time.getText().toString());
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
            capture("ink", panel);
            scene.onActivity(activity -> {
                for (String label : new String[]{"撤销", "清除", "完成"})
                    checkCompleteLabel(tools, L10n.tr(label));
                click(tools, "撤销");
                assertFalse(find(tools, L10n.tr("撤销"), true).isEnabled());
                click(tools, "完成");
                assertTrue(panel.acceptsTouchpadScroll());
                // 只构造本地会话状态，不启动信令、媒体或网络连接。
                var viewing = new NativeSession(activity, "127.0.0.1", 1, "123456789", "", activity);
                viewing.setViewOnly(true);
                setField(panel, "gameSession", viewing);
                tools.show((int) field(panel, "videoBottom"), true, true);
                tools.mark(true);
                assertFalse(tools.marking());
            });
            capture("view-only", panel);
            scene.onActivity(activity -> {
                var dock = (SessionToolDock) field(tools, "footer");
                for (String label : new String[]{"键盘", "文件", "标注"})
                    assertFalse(find(dock, L10n.tr(label), true).isShown());
                for (String label : new String[]{"画质", "声音", "横屏"})
                    checkCompleteLabel(dock, L10n.tr(label));
                var pad = (View) field(tools, "pad");
                assertTrue(pad.getContentDescription().toString().contains(L10n.tr("仅观看")));
                assertTrue(pad.getContentDescription().toString().contains(L10n.tr("双指缩放画面")));
                checkCompleteLabel(pad, L10n.tr("双指缩放画面"));
                assertEquals(dock.getTop(), pad.getBottom());
                ((NativeSession) field(panel, "gameSession")).close();
                setField(panel, "gameSession", null);
                tools.show((int) field(panel, "videoBottom"), false, true);
                assertTrue(find(dock, L10n.tr("键盘"), true).isShown());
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

    @Test public void deviceSearchCombinesFieldsAndKeepsGroupedDigitsTogether() throws Exception {
        var device = new JSONObject().put("id", "123456789").put("alias", "我的工作站")
                .put("name", "Studio-PC").put("platform", "windows")
                .put("groups", new JSONArray().put("书房").put("Office"))
                .put("hidden", "绝不参与搜索");
        for (String query : new String[]{"　", "书房 wIn", "ＳｔｕＤｉｏ　ＰＣ 书房 123 456",
                "123‑456—789", "１２３－４５６ Office 工作站", "123\u00a0456\u202f789"})
            assertTrue(query, new DeviceSearch(query).matches(device));
        for (String query : new String[]{"123 789", "win 123 - 789", "書房", "书房 linux", "站Studio",
                "1234567890", "--", "绝不参与搜索"})
            assertFalse(query, new DeviceSearch(query).matches(device));
        assertTrue(new DeviceSearch("ｍａｃ  Büro").matchesLabel("BÜRO", "macos"));
        assertFalse(new DeviceSearch("linux Büro").matchesLabel("Büro", "macos"));
        assertTrue(new DeviceSearch("ＭＡＣ １２３—４５６ .pdf").matchesTransfer("项目文件.PDF", "我的 Mac", "123456789"));
        assertFalse(new DeviceSearch("123 789").matchesTransfer("项目文件.PDF", "我的 Mac", "123456789"));
        assertFalse(new DeviceSearch("PDF我的").matchesTransfer("项目文件.PDF", "我的 Mac", "123456789"));
        assertEquals("123456789", device.getString("id"));
    }

    private static boolean workspaceFind(MainActivity activity) {
        return activity.dispatchKeyShortcutEvent(new KeyEvent(0, 0, KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_F, 0, KeyEvent.META_CTRL_ON));
    }

    @Test public void reconnectIdentifiesSameNameDevicesAndKeepsLegacyRowsHonest() {
        var runner = InstrumentationRegistry.getInstrumentation();
        runner.runOnMainSync(() -> {
            var ui = new MobileUi(runner.getTargetContext());
            var views = new WorkspaceViews(ui);
            var list = ui.column();
            int[] clicks = new int[3];
            var past = java.util.Calendar.getInstance();
            past.set(2020, java.util.Calendar.MARCH, 15, 10, 20, 0);
            assertNull(views.historyRow(list, "工作站", "123 456 789", "windows", false,
                    past.getTimeInMillis(), 3810, () -> clicks[0]++, () -> clicks[2]++));
            assertNotNull(views.historyRow(list, "工作站", "987 654 321", "macos", true,
                    System.currentTimeMillis(), 12, () -> clicks[1]++, () -> clicks[2]++));
            assertNull(views.historyRow(list, "456123789", "456 123 789", "linux", false,
                    0, -1, () -> {}, () -> {}));
            int width = View.MeasureSpec.makeMeasureSpec(ui.dp(278), View.MeasureSpec.EXACTLY);
            list.measure(width, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            list.layout(0, 0, list.getMeasuredWidth(), list.getMeasuredHeight());
            for (String code : new String[]{"123 456 789", "987 654 321", "456 123 789"})
                checkCompleteLabel(list, code);
            checkCompleteLabel(list, "01:03:30");
            checkCompleteLabel(list, "00:00:12");
            assertTrue(list.getChildAt(0).getContentDescription().toString().contains("2020"));
            assertNotNull(find(list.getChildAt(2), "Linux", false));
            assertNull(find(list.getChildAt(2), "00:00:00", false));
            assertNull(find(list.getChildAt(2), "456123789", false));
            String prefix = L10n.tr("重新连接") + " 工作站 · ";
            View first = find(list, prefix + "123 456 789", true);
            View second = find(list, prefix + "987 654 321", true);
            assertNotNull(first);
            assertNotNull(second);
            assertTrue(second.performClick());
            assertArrayEquals(new int[]{0, 1, 0}, clicks);
            assertTrue(list.getChildAt(0).performClick());
            assertArrayEquals(new int[]{0, 1, 1}, clicks);
        });
    }

    @Test public void searchGivesSpaceToResultsAndRestoresNavigationWhenHeightReturns() {
        var runner = InstrumentationRegistry.getInstrumentation();
        runner.runOnMainSync(() -> {
            var ui = new MobileUi(runner.getTargetContext());
            var views = new WorkspaceViews(ui);
            for (boolean searching : new boolean[]{true, false}) {
                var root = ui.column();
                views.navigation(root, WorkspaceViews.TRANSFERS, searching, ignored -> {});
                for (int height : new int[]{620, 318, 620}) {
                    root.measure(View.MeasureSpec.makeMeasureSpec(ui.dp(320), View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(ui.dp(height), View.MeasureSpec.EXACTLY));
                    root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());
                    int expected = searching && height == 318 ? View.GONE : View.VISIBLE;
                    assertEquals(expected, root.getChildAt(0).getVisibility());
                    assertEquals(expected, root.getChildAt(1).getVisibility());
                }
            }
        });
    }

    @Test public void workspaceShortcutsRespectPageDraftFiltersAndKeyRepeats() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        boolean had = prefs.contains("networkConsent");
        boolean saved = prefs.getBoolean("networkConsent", false);
        prefs.edit().putBoolean("networkConsent", false).commit();
        try (var scene = ActivityScenario.launch(MainActivity.class)) {
            scene.onActivity(activity -> {
                Dialog privacy = (Dialog) field(activity, "privacyDialog");
                click(privacy.getWindow().getDecorView(), "暂不同意");
                Object state = field(activity, "workspace");
                EditText remote = (EditText) field(activity, "remote");
                remote.setText("123456");
                String draft = remote.getText().toString();
                assertTrue(workspaceFind(activity));
                EditText search = (EditText) field(state, "search");
                search.setText("工作室");
                assertTrue(workspaceFind(activity));
                assertEquals(0, search.getSelectionStart());
                assertEquals(search.length(), search.getSelectionEnd());
                assertTrue(activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)));
                assertEquals("", search.getText().toString());
                assertTrue(activity.dispatchKeyEvent(new KeyEvent(0, 0, KeyEvent.ACTION_DOWN,
                        KeyEvent.KEYCODE_ESCAPE, 1)));
                assertSame(search, field(state, "search"));
                assertTrue(activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)));
                assertNull(field(state, "search"));
                assertEquals(draft, ((EditText) field(activity, "remote")).getText().toString());
                click(root(activity), "记录");
                click(root(activity), "手机端");
                Object filter = field(state, "historyTab");
                assertTrue(workspaceFind(activity));
                assertEquals(WorkspaceViews.HISTORY, field(state, "tab"));
                assertEquals(filter, field(state, "historyTab"));
                assertTrue(activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)));
                assertEquals(filter, field(state, "historyTab"));
                assertEquals(WorkspaceViews.HISTORY, field(state, "tab"));
                click(root(activity), "传输");
                assertFalse(workspaceFind(activity));
                click(root(activity), "个人页签");
                assertFalse(workspaceFind(activity));
                assertNull(field(activity, "session"));
            });
        } finally {
            var edit = prefs.edit();
            if (had) edit.putBoolean("networkConsent", saved);
            else edit.remove("networkConsent");
            edit.commit();
        }
    }

    private static void restoreWorkspace(SharedPreferences prefs, Map<String, ?> original) {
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

    private static View optionsSheet(MainActivity activity) {
        var dialog = (Dialog) field(activity, "quickSheet");
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());
        return dialog.getWindow().getDecorView();
    }

    private static void chooseRadio(View sheet, String label) {
        var item = (android.widget.RadioButton) find(sheet, label, true);
        assertNotNull(label, item);
        item.performClick();
        assertTrue(label, item.isChecked());
    }

    @Test public void deviceDirectorySortAndGroupShareOneDraftAndDoNotRewriteHistory() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        var original = prefs.getAll();
        var devices = new JSONArray();
        String[] names = {"Studio 10", "Studio 2", "Studio 31"};
        for (int i = 0; i < names.length; i++) {
            devices.put(new JSONObject().put("id", "67392410" + i).put("alias", names[i])
                    .put("platform", "windows").put("name", i == 0 ? "Alpha" : "Zulu")
                    .put("groups", new JSONArray().put(i < 2 ? "项目 A" : "项目 B"))
                    .put("connectedAt", 1700000000000L - i * 60000L));
        }
        var copies = new JSONArray(devices.toString());
        copies.getJSONObject(0).put("connectedAt", 1690000000000L);
        copies.getJSONObject(2).put("historyCleared", true).put("connectedAt", 1750000000000L);
        var local = new RecentConnectionPresence();
        var sorted = DeviceDirectoryOptions.Order.RECENT.apply(copies, local, 0, java.util.Locale.ROOT);
        assertEquals("Studio 2", sorted.getJSONObject(0).getString("alias"));
        assertEquals("Studio 31", sorted.getJSONObject(2).getString("alias"));
        assertEquals("Studio 10", copies.getJSONObject(0).getString("alias"));
        prefs.edit().putString("host", HOST).putInt("port", 9099).putBoolean("networkConsent", false)
                .putString(KEY, devices.toString()).commit();
        try (var scene = ActivityScenario.launch(MainActivity.class)) {
            scene.onActivity(activity -> {
                var privacy = (Dialog) field(activity, "privacyDialog");
                click(privacy.getWindow().getDecorView(), "暂不同意");
                click(root(activity), "搜索设备");
                var state = field(activity, "workspace");
                ((EditText) field(state, "search")).setText("Studio");
                click(root(activity), "筛选与排序");
                View sheet = optionsSheet(activity);
                chooseRadio(sheet, L10n.tr("设备名称"));
                chooseRadio(sheet, "项目 A");
                click(sheet, "取消");
                assertEquals(DeviceDirectoryOptions.Order.ONLINE, field(state, "deviceOrder"));
                assertNull(field(state, "deviceGroup"));
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scene.onActivity(activity -> {
                click(root(activity), "筛选与排序");
                var sheet = optionsSheet(activity);
                chooseRadio(sheet, L10n.tr("设备名称"));
                chooseRadio(sheet, "项目 A");
            });
            capture("directory-options");
            scene.onActivity(activity -> {
                var sheet = optionsSheet(activity);
                checkCompleteLabel(sheet, L10n.tr("筛选与排序"));
                checkCompleteLabel(sheet, L10n.tr("在线优先"));
                checkCompleteLabel(sheet, L10n.tr("设备名称"));
                checkCompleteLabel(sheet, L10n.tr("完成"));
                click(sheet, "完成");
                var state = field(activity, "workspace");
                assertEquals("Studio", field(state, "query"));
                assertEquals("项目 A", field(state, "deviceGroup"));
                assertEquals(DeviceDirectoryOptions.Order.NAME, field(state, "deviceOrder"));
                assertNull(find(root(activity), "Studio 31", false));
            });
            capture("directory-sorted");
            scene.onActivity(activity -> {
                assertTrue(relativeTop(find(root(activity), "Studio 2", false),
                        find(root(activity), "Studio 10", false)) < 0);
                click(root(activity), "取消");
                click(root(activity), "记录");
                assertNotNull(find(root(activity), "Studio 31", false));
                assertEquals(devices.toString(), prefs.getString(KEY, ""));
                assertNull(field(activity, "session"));
                assertNull(field(activity, "signaling"));
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scene.onActivity(activity -> assertTrue(relativeTop(find(root(activity), "Studio 10", false),
                    find(root(activity), "Studio 2", false)) < 0));
        } finally {
            restoreWorkspace(prefs, original);
        }
    }

    private static void selectHistoryFields(View page) {
        // 原生复选框和单选框没有额外点击监听时也会改变状态，核对勾选结果。
        for (String label : new String[]{L10n.tr("只看收藏"), "摄影小组"}) {
            var choice = (android.widget.CompoundButton) find(page, label, true);
            assertNotNull(label, choice);
            choice.performClick();
            assertTrue(label, choice.isChecked());
        }
    }

    @Test public void transferFiltersKeepTheirLabelsAndOrderAcrossWidthsAndDirections() {
        var runner = InstrumentationRegistry.getInstrumentation();
        runner.runOnMainSync(() -> {
            var ui = new MobileUi(runner.getTargetContext());
            var views = new WorkspaceViews(ui);
            // 长译名稳定触发两列布局，往返切换时也要恢复单行和原来的选择。
            var names = new String[]{"All transfers", "In progress", "Completed", "Needs review"};
            var bar = views.filterBar(ui.column(), names, 3, ignored -> {});
            var tabs = (WorkspaceTabStrip) bar.getChildAt(0);
            int free = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
            for (int direction : new int[]{View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL}) {
                bar.setLayoutDirection(direction);
                tabs.setLayoutDirection(direction);
                for (boolean narrow : new boolean[]{true, false, true}) {
                    int width = narrow ? ui.dp(210) + 1 : tabs.preferredWidth() + ui.dp(40);
                    bar.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), free);
                    bar.layout(0, 0, width, bar.getMeasuredHeight());
                    int cellHeight = tabs.getChildAt(0).getHeight();
                    assertTrue(cellHeight >= ui.dp(48));
                    for (int i = 0; i < names.length; ++i) {
                        View cell = tabs.getChildAt(i);
                        assertEquals(i == 3, cell.isSelected());
                        assertEquals(narrow ? i / 2 * cellHeight : 0, cell.getTop());
                        assertTrue(cell.getWidth() >= ui.dp(48));
                        assertTrue(cell.getRight() <= width && cell.getBottom() <= bar.getHeight());
                        if (i % 2 == 1) {
                            View previous = tabs.getChildAt(i - 1);
                            assertTrue("相邻筛选按钮不能互相遮挡", direction == View.LAYOUT_DIRECTION_RTL
                                    ? cell.getRight() <= previous.getLeft() : previous.getRight() <= cell.getLeft());
                        }
                        checkCompleteLabel(cell, names[i]);
                    }
                }
            }
        });
    }

    @Test public void everyTransferOutcomeHasExactlyOneCategory() {
        for (var state : TransferHistory.State.values()) {
            var item = new TransferHistory.Entry("123456789", "行程.pdf", false);
            item.state = state;
            int expected = switch (state) {
                case ACTIVE, SAVING -> 1;
                case SENT, SAVED -> 2;
                case FAILED, INTERRUPTED, RECEIVED, SAVE_FAILED, UNKNOWN, UNSAVED -> 3;
            };
            assertTrue(item.matches(0));
            for (int tab = 1; tab <= 4; tab++)
                assertEquals(state.name(), expected == tab, item.matches(tab));
        }
    }

    @Test public void devicesSearchFilterAndNavigationStayLocal() throws Exception {
        var runner = InstrumentationRegistry.getInstrumentation();
        Context context = runner.getTargetContext();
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
        fixtures.getJSONObject(1).put("alias", names[1]).put("name", "Studio PC")
                .put("groups", new JSONArray().put("摄影小组"));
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
            });
            capture("devices");
            scene.onActivity(activity -> {
                checkHomeSize(activity);
                checkNavigation(activity, WorkspaceViews.DEVICES);
                View home = root(activity);
                for (String label : new String[]{L10n.tr("远程控制"), L10n.tr("仅观看")}) {
                    checkCompleteLabel(home, label);
                    View option = find(home, label, true);
                    assertEquals(label, option.getContentDescription());
                    assertTrue(option.getHeight() >= new MobileUi(activity).dp(48));
                }
                click(home, "仅观看");
                assertTrue((Boolean) field(activity, "connectViewOnly"));
                assertNull(field(activity, "session"));
                click(home, "远程控制");
                assertFalse((Boolean) field(activity, "connectViewOnly"));
                var editor = (EditText) field(activity, "remote");
                verifyCodeEdits(editor);
                editor.setText("");
                checkCompleteLabel(root(activity), L10n.tr("等待隐私授权"));
                checkPreviewStatus(activity);
                var page = (ViewGroup) root(activity);
                if (page.getResources().getConfiguration().fontScale <= 1.15f
                        && page.getHeight() >= new MobileUi(activity).dp(580)
                        && page.getResources().getConfiguration().screenWidthDp >= 320
                        && page.getResources().getConfiguration().screenWidthDp <= 420 && L10n.tr("设备").equals("设备")) {
                    View card = ((ViewGroup) field(activity, "recentGrid")).getChildAt(2);
                    View nav = page.getChildAt(page.getChildCount() - 1);
                    assertTrue("首台设备名称和系统信息应完整可见", relativeTop(card, nav) + card.getHeight() <= 0);
                }
                checkInputHint((EditText) field(activity, "remote"), "输入对方的 9 位设备码", "输入 9 位设备码", "设备码");
                checkOnlineFilter(activity, false);
                click(root(activity), "只看在线");
                checkOnlineFilter(activity, true);
                assertNull(find(root(activity), names[2], false));
                assertNotNull(find(root(activity), names[1], false));
                click(root(activity), "只看在线");
                checkOnlineFilter(activity, false);
                click(root(activity), "搜索设备");
                click(root(activity), "只看收藏");
                assertNotNull(find(root(activity), L10n.tr("还没有收藏"), false));
                assertNull(find(root(activity), names[0], false));
                click(root(activity), "清除筛选");
                for (int index : new int[]{1, 2}) {
                    View star = find(root(activity), L10n.tr("加入收藏") + " · " + names[index], true);
                    assertNotNull(star);
                    assertTrue(star.performClick());
                    assertNotNull(find(root(activity), L10n.tr("取消收藏") + " · " + names[index], true));
                }
                click(root(activity), "只看收藏");
                var filter = find(root(activity), L10n.tr("只看收藏"), true).createAccessibilityNodeInfo();
                assertTrue(filter.isCheckable() && filter.isChecked());
                assertNull(find(root(activity), names[0], false));
                assertNotNull(find(root(activity), names[1], false));
                assertNotNull(find(root(activity), names[2], false));
            });
            capture("favorites");
            scene.onActivity(activity -> {
                View star = find(root(activity), L10n.tr("取消收藏") + " · " + names[1], true);
                int target = new MobileUi(activity).dp(48);
                assertTrue("收藏按钮的触控区域不能小于 48dp", star.getWidth() >= target && star.getHeight() >= target);
                checkCompleteLabel(root(activity), "318 472 905");
                checkCompleteLabel(root(activity), "704 186 329");
                checkCompleteLabel(root(activity), L10n.tr("离线"));
                checkCompleteLabel(root(activity), "摄影小组");
                View cancel = find(root(activity), L10n.tr("取消"), true);
                assertNotNull(cancel);
                assertTrue("退出搜索的点击范围不足", cancel.getWidth() >= target && cancel.getHeight() >= target);
                float textLight = android.graphics.Color.luminance(MobileUi.accent());
                for (int background : new int[]{MobileUi.BACKGROUND, MobileUi.SURFACE, MobileUi.SOFT_BLUE}) {
                    float bgLight = android.graphics.Color.luminance(background);
                    float contrast = (Math.max(textLight, bgLight) + .05f) / (Math.min(textLight, bgLight) + .05f);
                    assertTrue("操作文字对比度 " + contrast, contrast >= 4.5f);
                }
                click(root(activity), "只看在线");
                assertNull(find(root(activity), names[2], false));
                assertNotNull(find(root(activity), names[1], false));
                var search = (EditText) field(field(activity, "workspace"), "search");
                search.setText("旅行");
                assertNotNull(find(root(activity), L10n.tr("没有匹配的设备"), false));
                click(root(activity), "清除筛选");
                assertEquals("", search.getText().toString());
                checkOnlineFilter(activity, false);
                click(root(activity), "只看收藏");
                assertTrue(find(root(activity), L10n.tr("取消收藏") + " · " + names[2], true).performClick());
                assertNull(find(root(activity), names[2], false));
                click(root(activity), "取消");
                assertNotNull("目录筛选不应带回首页", find(root(activity), names[2], false));
                assertNull(find(root(activity), L10n.tr("只看收藏"), true));
            });
            capture("devices-starred");
            scene.onActivity(activity -> {
                checkCompleteLabel(root(activity), "Windows · 摄影小组");
                click(root(activity), "搜索设备");
                var search = (EditText) field(field(activity, "workspace"), "search");
                search.setText("318 472");
                assertNotNull(find(root(activity), names[1], false));
                assertNull(find(root(activity), names[0], false));
                search.setText("３１８　４７２");
                assertNotNull(find(root(activity), names[1], false));
                for (String query : new String[]{"３１８-４７２-９０５", "ＳｔｕＤＩＯ pc", "摄影 小组", "家里",
                        "win 摄影 318 472", "家里 Ｓｔｕｄｉｏ ４７２－９０５"}) {
                    search.setText(query);
                    assertNotNull(query, find(root(activity), names[1], false));
                    assertNull(query, find(root(activity), names[2], false));
                }
                click(root(activity), "清空输入");
                assertEquals("", search.getText().toString());
                assertNotNull(find(root(activity), names[2], false));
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
                checkInputHint((EditText) field(field(activity, "workspace"), "search"),
                        "搜索名称、设备码或分组", "搜索设备", "搜索");
                click(root(activity), "取消");
                click(root(activity), "传输");
                assertNotNull(find(root(activity), L10n.tr("文件传输"), false));
                assertNotNull(find(root(activity), L10n.tr("选择设备传文件"), true));
                assertNull("空状态只有一个传输入口", find(root(activity), L10n.tr("新建传输"), true));
                assertEquals(View.GONE, find(root(activity), L10n.tr("搜索文件"), true).getVisibility());
                click(root(activity), "传输中");
                assertNotNull(find(root(activity), L10n.tr("目前没有传输任务"), false));
                click(root(activity), "已完成");
                assertNotNull(find(root(activity), L10n.tr("还没有已完成的文件"), false));
                click(root(activity), "全部");
                assertNotNull(find(root(activity), L10n.tr("还没有传输记录"), false));
            });
            capture("transfer");
            scene.onActivity(activity -> {
                checkTabs(activity, 0, "全部", "传输中", "已完成");
                checkNavigation(activity, WorkspaceViews.TRANSFERS);
                assertNull(find(root(activity), L10n.tr("需关注"), true));
                var files = (TransferHistory) field(field(activity, "workspace"), "files");
                files.record(numbers[0], "会议纪要.pdf", 1, true, null);
                files.record(numbers[0], "报告.zip", .56, true, null);
                files.disconnect();
                files.record(numbers[1], "行程表.xlsx", 1, false, new java.io.File("mock/行程表.xlsx"));
                files.record("615204907", "产品设计评审记录-工作室-提交版本-附件清单-终稿.pdf", 1, false,
                        new java.io.File("mock/第二个临时文件"));
                var second = files.rows.get(0);
                second.receivedAt = System.currentTimeMillis() - 90_000_000;
                files.disconnect();
                assertEquals(second.receivedAt, second.recordedAt());
                assertNull(second.cache);
                click(root(activity), "已完成");
                assertNotNull(find(root(activity), "会议纪要.pdf", false));
                assertNull(find(root(activity), "行程表.xlsx", false));
                click(root(activity), "传输中");
                assertNotNull(find(root(activity), L10n.tr("新建传输"), true));
                assertNull(find(root(activity), L10n.tr("选择设备传文件"), true));
                click(root(activity), "清除筛选");
                assertNotNull(find(root(activity), L10n.tr("传输中断"), false));
                assertNotNull(find(root(activity), L10n.tr("未保存到本机"), false));
            });
            capture("transfer-results");
            scene.onActivity(activity -> {
                checkTabs(activity, 0, "全部", "传输中", "已完成", "需关注");
                click(root(activity), "需关注");
                assertNull(find(root(activity), "会议纪要.pdf", false));
                assertNotNull(find(root(activity), "报告.zip", false));
                assertNotNull(find(root(activity), "行程表.xlsx", false));
            });
            capture("transfer-review");
            scene.onActivity(activity -> {
                checkTabs(activity, 3, "全部", "传输中", "已完成", "需关注");
                var first = find(root(activity), L10n.tr("全部"), true);
                var last = find(root(activity), L10n.tr("需关注"), true);
                assertTrue("四个分类不能排成四行", last.getTop() <= first.getBottom() + 1);
                for (String title : new String[]{"全部", "传输中", "已完成", "需关注"}) {
                    var button = (TextView) find(root(activity), L10n.tr(title), true);
                    assertEquals(0, button.getLayout().getEllipsisCount(button.getLineCount() - 1));
                }
                click(root(activity), "全部");
            });
            capture(null);
            scene.onActivity(activity -> {
                assertEquals(View.VISIBLE, find(root(activity), L10n.tr("搜索文件"), true).getVisibility());
                assertNotNull(find(root(activity), names[1], false));
                assertNull(find(root(activity), "Studio PC", false));
                checkCompleteLabel(root(activity), "615 204 907");
                var title = find(root(activity), "产品设计评审记录-工作室-提交版本-附件清单-终稿.pdf", false);
                var row = TestViews.clickableRow(title);
                assertFalse(row.isActivated());
                assertTrue(row.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_EXPAND, null));
                assertTrue(row.isActivated());
                assertFalse(row.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_EXPAND, null));
                String description = row.createAccessibilityNodeInfo().getContentDescription().toString();
                assertTrue(description.contains("#2"));
                assertTrue(description.contains("615 204 907"));
                assertFalse(description.contains("mock/"));
                assertNull(field(activity, "session"));
            });
            capture("transfer-details");
            scene.onActivity(activity -> {
                String file = "产品设计评审记录-工作室-提交版本-附件清单-终稿.pdf";
                checkCompleteLabel(root(activity), file);
                var row = TestViews.clickableRow(find(root(activity), file, false));
                assertTrue(row.performClick());
                assertFalse(row.isActivated());
                assertTrue(row.createAccessibilityNodeInfo().getActionList().contains(
                        android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND));
                checkTabs(activity, 0, "全部", "传输中", "已完成");
                click(root(activity), "已完成");
            });
            capture("transfer-completed");
            scene.onActivity(activity -> {
                checkTabs(activity, 2, "全部", "传输中", "已完成");
                checkCompleteLabel(root(activity), "526 918 370");
                checkCompleteLabel(root(activity), L10n.tr("发送 ").trim());
                assertTrue(workspaceFind(activity));
                var state = field(activity, "workspace");
                var search = (EditText) field(state, "search");
                assertFalse(search.isSaveEnabled());
                assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO, search.getImportantForAutofill());
                assertNull(find(root(activity), L10n.tr("分组"), true));
                assertNull(find(root(activity), L10n.tr("新建传输"), true));
                assertEquals(2, field(state, "transferTab"));
                search.setText("会议 ＭＡＣ 526 918");
                View row = TestViews.clickableRow(find(root(activity), "会议纪要.pdf", false));
                assertTrue(row.performClick());
                assertTrue(row.isActivated());
                search.setText("行程");
                assertNotNull(find(root(activity), L10n.tr("没有匹配的文件"), false));
                assertNull(find(root(activity), L10n.tr("还没有传输记录"), false));
                click(root(activity), "全部");
                assertEquals("行程", search.getText().toString());
                assertNotNull(find(root(activity), "行程表.xlsx", false));
                assertNull(find(root(activity), "会议纪要.pdf", false));
                search.setText("pdf");
                assertSame(row, TestViews.clickableRow(find(root(activity), "会议纪要.pdf", false)));
                assertTrue(row.isActivated());
                assertTrue(row.performClick());
                assertFalse(row.isActivated());
                assertNull(find(root(activity), "报告.zip", false));
            });
            capture("transfer-search");
            scene.onActivity(activity -> {
                var state = field(activity, "workspace");
                var search = (EditText) field(state, "search");
                checkInputHint(search, "搜索文件名、设备或设备码", "搜索文件", "搜索");
                // 真实文件路径和设备被别名隐藏的原名都不能参与匹配。
                for (String query : new String[]{"第二个临时文件", "mock/", "Studio PC"}) {
                    search.setText(query);
                    assertNotNull(query, find(root(activity), L10n.tr("没有匹配的文件"), false));
                }
                click(root(activity), "需关注");
                assertNotNull(find(root(activity), L10n.tr("没有匹配的文件"), false));
                search.setText("行程");
                assertNotNull(find(root(activity), "行程表.xlsx", false));
                assertNull(find(root(activity), "报告.zip", false));
                assertEquals(3, field(state, "transferTab"));
                click(root(activity), "传输中");
                click(root(activity), "清除筛选");
                assertEquals(0, field(state, "transferTab"));
                assertEquals("", search.getText().toString());
                assertNotNull(find(root(activity), "报告.zip", false));
                search.setText("行程");
                assertTrue(activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)));
                assertEquals("", search.getText().toString());
                assertTrue(activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)));
                assertNull(field(state, "search"));
                click(root(activity), "搜索文件");
                ((EditText) field(state, "search")).setText("会议");
                assertNull(field(activity, "session"));
                activity.clearAccountTransfers();
                assertNull(field(state, "search"));
                assertEquals("", field(state, "query"));
                assertFalse(workspaceFind(activity));
                assertEquals(View.GONE, find(root(activity), L10n.tr("搜索文件"), true).getVisibility());
                assertNull(find(root(activity), "会议纪要.pdf", false));
                assertNotNull(find(root(activity), L10n.tr("还没有传输记录"), false));
            });
            scene.onActivity(activity -> {
                click(root(activity), "记录");
                assertNotNull(find(root(activity), L10n.tr("连接记录"), false));
                assertNotNull(find(root(activity), L10n.tr("清空记录"), true));
                assertNotNull(find(root(activity), L10n.tr("重新连接"), true));
                assertNotNull(find(root(activity), "00:29:43", false));
                assertNotNull(find(root(activity), names[3], false));
                click(root(activity), "手机端");
                assertNull(find(root(activity), names[3], false));
                assertNull(find(root(activity), L10n.tr("清空记录"), true));
                click(root(activity), "清除筛选");
                assertNotNull(find(root(activity), names[3], false));
                click(root(activity), "电脑端");
                assertNotNull(find(root(activity), names[3], false));
                click(root(activity), "搜索设备");
                var search = (EditText) field(field(activity, "workspace"), "search");
                search.setText("摄影小组");
                assertNotNull(find(root(activity), names[1], false));
                assertNull(find(root(activity), names[0], false));
                assertNull(find(root(activity), L10n.tr("清空记录"), true));
                click(root(activity), "取消");
                assertNotNull(find(root(activity), L10n.tr("连接记录"), false));
                assertNotNull(find(root(activity), names[0], false));
                click(root(activity), "全部");
                assertNotNull(find(root(activity), L10n.tr("清空记录"), true));
            });
            capture("history");
            var beforeFilter = prefs.getString(KEY, "");
            scene.onActivity(activity -> {
                click(root(activity), "筛选记录");
                var dialog = (Dialog) field(activity, "quickSheet");
                var page = dialog.getWindow().getDecorView();
                assertNull(find(page, L10n.tr("排序"), false));
                assertNull(find(page, L10n.tr("删除分组"), false));
                selectHistoryFields(page);
                click(page, "取消");
            });
            runner.waitForIdleSync();
            scene.onActivity(activity -> {
                assertNotNull("取消不应用选择", find(root(activity), names[0], false));
                assertNotNull(find(root(activity), L10n.tr("清空记录"), true));
                click(root(activity), "筛选记录");
                var dialog = (Dialog) field(activity, "quickSheet");
                var page = dialog.getWindow().getDecorView();
                var favorites = (android.widget.CheckBox) find(page, L10n.tr("只看收藏"), true);
                assertFalse(favorites.isChecked());
                selectHistoryFields(page);
            });
            capture("history-filters");
            scene.onActivity(activity -> {
                var dialog = (Dialog) field(activity, "quickSheet");
                var page = dialog.getWindow().getDecorView();
                checkCompleteLabel(page, L10n.tr("筛选记录"));
                checkCompleteLabel(page, L10n.tr("只看收藏"));
                checkCompleteLabel(page, L10n.tr("完成"));
                assertTrue(find(page, L10n.tr("只看收藏"), true).createAccessibilityNodeInfo().isChecked());
                click(page, "完成");
                assertNotNull(find(root(activity), names[1], false));
                assertNull(find(root(activity), names[0], false));
                assertNull(find(root(activity), names[2], false));
                assertNull(find(root(activity), L10n.tr("清空记录"), true));
                assertNotNull(find(root(activity), L10n.tr("清除筛选"), true));
            });
            capture("history-filtered");
            scene.onActivity(activity -> {
                checkCompleteLabel(root(activity), L10n.tr("清除筛选"));
                click(root(activity), "搜索设备");
                var source = (EditText) field(field(activity, "workspace"), "search");
                source.setText("家里 318");
                assertNotNull(find(root(activity), names[1], false));
                click(root(activity), "手机端");
                assertNull(find(root(activity), names[1], false));
                assertNull(find(root(activity), L10n.tr("清空记录"), true));
                click(root(activity), "清除筛选");
                assertEquals("", source.getText().toString());
                assertNotNull(find(root(activity), names[0], false));
                assertNotNull(find(root(activity), names[2], false));
                assertNull(find(root(activity), L10n.tr("清空记录"), true));
                click(root(activity), "取消");
                assertNotNull(find(root(activity), L10n.tr("清空记录"), true));
                assertEquals("筛选不改收藏或连接历史", beforeFilter, prefs.getString(KEY, ""));
            });
            runner.waitForIdleSync();
            scene.onActivity(activity -> {
                checkCompleteLabel(root(activity), names[0]);
                checkCompleteLabel(root(activity), "00:29:43");
                for (var number : numbers) checkCompleteLabel(root(activity), DeviceCode.format(number));
                checkTabs(activity, 0, "全部", "电脑端", "手机端");
                var history = (RecentConnections) field(activity, "history");
                assertTrue(history.deleteHistoryEntry(HOST + ":9099", numbers[0]));
                click(root(activity), "设备页签");
                assertNotNull(find(root(activity), names[0], false));
                var grid = (ViewGroup) field(activity, "recentGrid");
                assertNotNull(find(grid.getChildAt(2), names[1], false));
                click(root(activity), "记录");
                assertNull(find(root(activity), names[0], false));
                assertNotNull(find(root(activity), names[1], false));
                assertTrue(history.clearHistory(HOST + ":9099"));
                click(root(activity), "设备页签");
                assertNull(find(root(activity), L10n.tr("最近连接"), false));
                for (String name : names) assertNotNull(find(root(activity), name, false));
                click(root(activity), "记录");
                assertNotNull(find(root(activity), L10n.tr("还没有连接记录"), false));
                assertNull(find(root(activity), L10n.tr("清空记录"), true));
            });
            capture("history-empty");
            scene.onActivity(activity -> {
                click(root(activity), "个人页签");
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
                checkNavigation(activity, WorkspaceViews.PROFILE);
                checkCompleteLabel(profile, L10n.tr("登录后查看我的电脑"));
                var quality = find(profile, L10n.tr("默认画质"), true);
                int chosen = prefs.getInt(RemoteVideoSettings.DEFAULT_QUALITY, -1);
                String[] qualities = {"流畅", "高清", "超清"};
                checkCompleteLabel(quality, L10n.tr(chosen >= 0 && chosen < qualities.length ? qualities[chosen] : "自动"));
                assertTrue("软键盘收起后个人页应占满可用高度", profile.getHeight() > activity.getWindow().getDecorView().getHeight() * .78);
                click(root(activity), "设备页签");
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
                assertNull("更正设备码后应撤掉旧错误", entry.getError());
                assertEquals("123 456 789", entry.getText().toString());
                entry.setText("123456789");
                assertEquals("123 456 789", entry.getText().toString());
                click(root(activity), "清空输入");
                assertEquals("", entry.getText().toString());
                assertNull(entry.getError());
                click(root(activity), "连接");
                assertNotNull(entry.getError());
                click(root(activity), "添加设备");
                assertNull("打开新表单后不能保留下层气泡", entry.getError());
                assertNull(field(activity, "session"));
                assertNull(field(activity, "signaling"));
                assertFalse(prefs.getBoolean("networkConsent", true));
            });
            capture("add");
            scene.onActivity(activity -> {
                Dialog dialog = (Dialog) field(activity, "quickSheet");
                assertNotNull(dialog);
                View sheet = dialog.getWindow().getDecorView();
                var computers = find(sheet, L10n.tr("我的电脑"), true);
                assertNotNull(computers);
                computers.requestRectangleOnScreen(new android.graphics.Rect(0, 0, computers.getWidth(),
                        computers.getHeight()), true);
            });
            capture("add-account");
            scene.onActivity(activity -> {
                Dialog dialog = (Dialog) field(activity, "quickSheet");
                View sheet = dialog.getWindow().getDecorView();
                var computers = find(sheet, L10n.tr("我的电脑"), true);
                var hit = new android.graphics.Rect();
                assertTrue(computers.getLocalVisibleRect(hit));
                assertEquals("添加时可滚动到完整的账号电脑按钮", computers.getHeight(), hit.height());
                if (android.os.Build.VERSION.SDK_INT >= 30 && sheet.getRootWindowInsets() != null) {
                    int keyboard = sheet.getRootWindowInsets().getInsets(android.view.WindowInsets.Type.ime()).bottom;
                    int bottom = relativeTop(computers, sheet) + computers.getHeight();
                    assertTrue("键盘不能覆盖账号电脑入口 " + bottom + "/" + sheet.getHeight() + "-" + keyboard,
                            bottom <= sheet.getHeight() - keyboard + 1);
                }
                assertTrue("切换页签后立即添加设备，弹层也必须可见", sheet.getWidth() > 0 && sheet.getHeight() > 0);
                if (activity.getResources().getConfiguration().screenWidthDp >= 600) {
                    assertTrue("平板弹层应居中限宽", sheet.getWidth() <= new MobileUi(activity).dp(500));
                    assertEquals(android.view.Gravity.CENTER, dialog.getWindow().getAttributes().gravity);
                }
                var viewOnly = (android.widget.RadioButton) find(sheet, L10n.tr("仅观看"), true);
                assertNotNull(viewOnly);
                checkCompleteLabel(sheet, L10n.tr("远程控制"));
                checkCompleteLabel(sheet, L10n.tr("仅观看"));
                checkCompleteLabel(sheet, L10n.tr("发起连接"));
                verifyCodeEdits(findCodeEditor(sheet));
                String draft = ((EditText) field(activity, "remote")).getText().toString();
                assertNotEquals("1234567890", draft);
                // 单选按钮自身会切换状态，返回值只表示有无额外的点击监听。
                viewOnly.performClick();
                assertTrue(viewOnly.isChecked());
                assertFalse(((android.widget.RadioButton) find(sheet, L10n.tr("远程控制"), true)).isChecked());
                click(sheet, "取消");
                assertNull(field(activity, "session"));
                assertEquals(draft, ((EditText) field(activity, "remote")).getText().toString());
                assertFalse((Boolean) field(activity, "connectViewOnly"));
                RecentConnections history = (RecentConnections) field(activity, "history");
                var profile = history.deviceProfile(HOST + ":9099", numbers[0]);
                try {
                    var method = MainActivity.class.getDeclaredMethod("deviceSettings", JSONObject.class);
                    method.setAccessible(true);
                    method.invoke(activity, fixtures.optJSONObject(0));
                    // Switch 没有额外的点击监听时也会切换状态，直接断言写入的配置。
                    find(root(activity), L10n.tr("使用设备专属设置"), true).performClick();
                    assertTrue(profile.getBoolean("enabled", false));
                    profile.edit().putInt(RemoteVideoSettings.DEFAULT_FRAME_RATE, 144).apply();
                    find(root(activity), L10n.tr("使用设备专属设置"), true).performClick();
                    assertFalse(profile.getBoolean("enabled", true));
                    find(root(activity), L10n.tr("使用设备专属设置"), true).performClick();
                    assertEquals(144, profile.getInt(RemoteVideoSettings.DEFAULT_FRAME_RATE, 0));
                } catch (ReflectiveOperationException error) {
                    throw new AssertionError(error);
                } finally {
                    profile.edit().clear().commit();
                }
            });
        } finally {
            restoreWorkspace(prefs, original);
        }
    }
}
