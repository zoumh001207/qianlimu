package cn.crossdesk.mobile;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayInputStream;
import java.io.FileOutputStream;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** 账号页只连接本次测试创建的 HTTPS 回环服务。联测证书只存在于当前测试进程。 */
@RunWith(AndroidJUnit4.class)
public class AccountPageTest {
    private Context context;
    private SharedPreferences settings, account;
    private Map<String, ?> previousSettings, previousAccount;

    @Before public void prepare() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        settings = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        account = context.getSharedPreferences("qianlimu-account", Context.MODE_PRIVATE);
        previousSettings = settings.getAll();
        previousAccount = account.getAll();
        settings.edit().putBoolean("networkConsent", false).putString("host", "").commit();
        account.edit().remove("origin").remove("installation").commit();
    }

    private static void restore(SharedPreferences store, Map<String, ?> saved, String... keys) {
        SharedPreferences.Editor edit = store.edit();
        for (String key : keys) {
            edit.remove(key);
            Object value = saved.get(key);
            if (value instanceof String s) edit.putString(key, s);
            if (value instanceof Boolean b) edit.putBoolean(key, b);
        }
        edit.commit();
    }

    @After public void cleanup() {
        restore(settings, previousSettings, "networkConsent", "host");
        restore(account, previousAccount, "origin", "installation");
    }

    private static Object field(Object owner, String name) {
        try {
            var field = owner.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(owner);
        } catch (Exception e) { throw new AssertionError(e); }
    }

    private static void invoke(Object owner, String name) {
        try {
            var method = owner.getClass().getDeclaredMethod(name);
            method.setAccessible(true);
            method.invoke(owner);
        } catch (Exception e) { throw new AssertionError(e); }
    }

    private static AccountPage page(MainActivity activity) {
        return (AccountPage) field(activity, "accountPage");
    }

    private static TextView find(View node, String value) {
        if (node instanceof TextView label && label.getText().toString().equals(value)) return label;
        if (node instanceof ViewGroup parent) {
            for (int i = 0; i < parent.getChildCount(); i++) {
                TextView child = find(parent.getChildAt(i), value);
                if (child != null) return child;
            }
        }
        return null;
    }

    private static boolean containsText(View node, String prefix) {
        if (node instanceof TextView text && text.getText().toString().startsWith(prefix)) return true;
        if (node instanceof ViewGroup group) {
            for (int index = 0; index < group.getChildCount(); index++) {
                if (containsText(group.getChildAt(index), prefix)) return true;
            }
        }
        return false;
    }

    private static View command(View node, String name) {
        if (node.isClickable() && L10n.tr(name).equals(node.getContentDescription())) return node;
        if (node instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View match = command(group.getChildAt(i), name);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static TextView action(View root, String label) {
        TextView found = find(root, L10n.tr(label));
        assertNotNull(label, found);
        return found;
    }

    private static View root(MainActivity activity) {
        return (View) field(activity, "root");
    }

    private static void enter(MainActivity activity) {
        Dialog dialog = (Dialog) field(activity, "privacyDialog");
        assertNotNull(dialog);
        action(dialog.getWindow().getDecorView(), "暂不同意").performClick();
        invoke(activity, "settings");
        View link = (View) action(root(activity), "账号中心").getParent();
        assertTrue(link.performClick());
        assertEquals("account", field(activity, "page"));
        showAdvanced(activity);
    }

    private static void showAdvanced(MainActivity activity) {
        if (field(page(activity), "address") == null) {
            assertNotNull(field(page(activity), "mailAddress"));
            assertTrue(action(root(activity), "设备码登录与服务设置").performClick());
        }
        assertNotNull(field(page(activity), "address"));
    }

    private static void start(MainActivity activity, String origin) {
        showAdvanced(activity);
        EditText address = (EditText) field(page(activity), "address");
        assertNotNull(address);
        address.setText(origin);
        assertTrue(action(root(activity), "获取设备码").performClick());
    }

    private static void await(ActivityScenario<MainActivity> scenario, String reason,
                              Predicate<AccountPage> condition) {
        long deadline = SystemClock.elapsedRealtime() + 15000;
        AtomicBoolean done = new AtomicBoolean();
        while (!done.get() && SystemClock.elapsedRealtime() < deadline) {
            scenario.onActivity(activity -> done.set(condition.test(page(activity))));
            if (!done.get()) SystemClock.sleep(130);
        }
        assertTrue(reason, done.get());
    }

    private static void assign(Object owner, String name, Object value) {
        try {
            var property = owner.getClass().getDeclaredField(name);
            property.setAccessible(true);
            property.set(owner, value);
        } catch (Exception e) { throw new AssertionError(e); }
    }

    // 模拟慢请求和服务端限流，所有流量都由内存中的测试传输层处理。
    private AccountPage waiting(MainActivity activity, MobileAccountClient.Transport transport) {
        settings.edit().putBoolean("networkConsent", true).apply();
        AccountPage page = page(activity);
        // 旧会话测试只对领取和资料请求计数。电脑目录用独立空列表隔离。
        assign(page, "api", new MobileAccountClient("https://example.test", (url, body, token) -> {
            if (url.endsWith("/computers")) return new org.json.JSONObject()
                    .put("serverTime", 10000L).put("computers", new org.json.JSONArray());
            return transport.request(url, body, token);
        }));
        assign(page, "challenge", new MobileAccountClient.Challenge(
                "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx", "ABCD-2345", 300, 12));
        assign(page, "expiresAt", SystemClock.elapsedRealtime() + 300000L);
        assign(page, "nextCheck", 0L);
        invoke(page, "render");
        invoke(page, "tick");
        return page;
    }

    @Test public void mailSupportsGeneralAddressesAndNumericQq() throws Exception {
        assertEquals("studio+1@sub.example.org", MobileAccountClient.mailbox(" Studio+１@Sub.Example.ORG "));
        assertEquals("12345678@qq.com", MobileAccountClient.mailbox("１２３４５６７８"));
        assertEquals("name@163.com", MobileAccountClient.mailbox("NAME@163.com"));
        var delivery = MobileAccountClient.Failure.mail(503, "53",
                new org.json.JSONObject().put("error", "mail_failed"));
        assertEquals(MobileAccountClient.MailIssue.DELIVERY_FAILED, delivery.mailIssue);
        assertEquals(53, delivery.retryAfter);
        var unrelated = MobileAccountClient.Failure.mail(503, "53",
                new org.json.JSONObject().put("error", "disabled"));
        assertEquals(MobileAccountClient.MailIssue.NONE, unrelated.mailIssue);
        assertEquals(0, unrelated.retryAfter);
        var scope = MobileAccountClient.Failure.mail(400, null,
                new org.json.JSONObject().put("error", "qq_only"));
        assertEquals(MobileAccountClient.MailIssue.QQ_ONLY, scope.mailIssue);
    }

    @Test public void emailStartsLocallyAndCannotSubmitWithoutFreshCodeAndConsent() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                Dialog initial = (Dialog) field(activity, "privacyDialog");
                action(initial.getWindow().getDecorView(), "暂不同意").performClick();
                assertTrue(action(root(activity), "我的电脑").performClick());
                var page = page(activity);
                assertNull(field(page, "address"));
                assertNull(field(page, "api"));
                var email = (EditText) field(page, "mailAddress");
                var code = (EditText) field(page, "verificationCode");
                var agree = (android.widget.CheckBox) field(page, "agreed");
                assertFalse(agree.isChecked());
                assertFalse(email.isSaveEnabled());
                assertFalse(code.isSaveEnabled());
                email.setText("example@-host.org");
                assertTrue(action(root(activity), "获取验证码").performClick());
                assertNotNull(email.getError());
                email.setText("12345678");
                code.setText("验证码 123456");
                assertEquals("", code.getText().toString());
                code.setText("１２３-４５６");
                assertEquals("123456", code.getText().toString());
                assertTrue(action(root(activity), "登录 / 注册").performClick());
                assertNotNull(email.getError());
                assign(page, "mailChallenge", new MobileAccountClient.MailChallenge("12345678@qq.com", "qa", 60, 300));
                assign(page, "codeUntil", SystemClock.elapsedRealtime() + 10000);
                assertTrue(action(root(activity), "登录 / 注册").performClick());
                assertNotNull(agree.getError());
                agree.setChecked(true);
                assertNull(agree.getError());
                assertEquals("", field(page, "mailError"));
                email.setText("87654321");
                assertEquals("", code.getText().toString());
                assertFalse(agree.isChecked());
                assertNull(field(page, "mailChallenge"));
                assertNull(field(page, "api"));
                assertFalse(activity.hasNetworkConsent());
                showAdvanced(activity);
                assertNull(field(page, "mailChallenge"));
                assertEquals(MobileAccountClient.OFFICIAL, ((EditText) field(page, "address")).getText().toString());
                assertTrue(action(root(activity), "使用千里目官方服务").performClick());
                assertEquals("", ((EditText) field(page, "mailAddress")).getText().toString());
                assertEquals("", ((EditText) field(page, "verificationCode")).getText().toString());
                invoke(activity, "navigateBack");
                assertEquals("home", field(activity, "page"));
                assertNull(field(page, "mailAddress"));
                assertTrue(account.getAll().isEmpty());
            });
        }
    }

    @Test public void directoryOnlyOffersVerifiedComputersAndDropsResultsOnSignOut() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> waiting(activity, (url, body, token) -> {
                if (url.endsWith("/poll")) return accepted(300);
                if (url.endsWith("/logout")) return new org.json.JSONObject();
                assertTrue(url.endsWith("/me"));
                return testProfile();
            }));
            await(scenario, "资料和空目录未就绪", p -> field(p, "computers") != null && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                var page = page(activity);
                long reported = System.currentTimeMillis() - 15000L;
                assign(page, "computers", java.util.Arrays.asList(
                        new MobileAccountClient.Computer("a", "测试电脑", "windows", "online", 15000L, reported),
                        new MobileAccountClient.Computer("b", "书房", "windows", "unverified", 15000L, reported)));
                assign(page, "directoryReadAt", SystemClock.elapsedRealtime());
                invoke(page, "render");
                assertEquals(L10n.tr("连接") + " 测试电脑", action(root(activity), "连接").getContentDescription());
                assertNotNull(find(root(activity), "Windows  ·  " + L10n.tr("在线状态待核验")));
                var updated = new java.util.Date(reported);
                assertNotNull(find(root(activity), L10n.tr("上次更新") + "  "
                        + android.text.format.DateFormat.getDateFormat(activity).format(updated) + " "
                        + android.text.format.DateFormat.getTimeFormat(activity).format(updated)));
                assign(page, "directoryReadAt", SystemClock.elapsedRealtime() - 16000L);
                invoke(page, "render");
                assertNull(find(root(activity), L10n.tr("连接")));
                assertTrue(action(root(activity), "退出登录").performClick());
                assertNull(field(page, "computers"));
                assertNull(find(root(activity), "测试电脑"));
                assertNotNull(field(page, "mailAddress"));
            });
        }
    }

    @Test public void lateDirectoryResolutionRefreshesInsteadOfOpeningPasswordDialog() {
        String preset = NativeSession.publicServerPreset();
        assumeTrue(DeviceCode.hasPreset(preset));
        AtomicInteger resolved = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> waiting(activity, (url, body, token) -> {
                if (url.endsWith("/poll")) return accepted(300);
                if (url.endsWith("/logout")) return new org.json.JSONObject();
                if (url.endsWith("/computers/resolve")) {
                    resolved.incrementAndGet();
                    return new org.json.JSONObject().put("peer", "123456789");
                }
                assertTrue(url.endsWith("/me"));
                return testProfile();
            }));
            await(scenario, "等待账号目录", p -> field(p, "computers") != null && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                // 只在内存模拟已选服务，不启动真实信令或访问公网。
                int split = preset.indexOf(':');
                assign(activity, "host", preset.substring(0, split));
                assign(activity, "port", Integer.parseInt(preset.substring(split + 1)));
                var page = page(activity);
                var computer = new MobileAccountClient.Computer("12345678-1234-1234-1234-123456789abc",
                        "测试电脑", "windows", "online", 15000L, 0L);
                assign(page, "computers", java.util.Collections.singletonList(computer));
                assign(page, "directoryReadAt", SystemClock.elapsedRealtime());
                invoke(page, "render");
                assertTrue(action(root(activity), "连接").performClick());
                // 确保在主线程处理返回结果前超过在线有效期。
                assign(page, "directoryReadAt", SystemClock.elapsedRealtime() - 16000L);
            });
            await(scenario, "过期结果应触发重新同步", p -> resolved.get() == 1
                    && !(boolean) field(p, "busy") && field(p, "computers") instanceof java.util.List<?> rows
                    && rows.isEmpty());
            scenario.onActivity(activity -> {
                assertEquals("account", field(activity, "page"));
                assertNull(field(activity, "passwordDialog"));
                assign(activity, "host", "");
            });
        }
    }

    @Test public void throttledPollRespectsServerDelayAcrossResumeAndExpiresOnTime() {
        AtomicInteger requests = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> {
                AccountPage page = waiting(activity, (url, payload, token) -> {
                    requests.incrementAndGet();
                    throw new MobileAccountClient.Failure(429, "90");
                });
                TextView code = find(root(activity), "ABCD-2345");
                assertNotNull(code);
                String spoken = code.getContentDescription().toString();
                assertTrue(spoken.contains("A B C D"));
                assertTrue(spoken.contains("2 3 4 5"));
                assertFalse(spoken.contains("xxxxxxxx"));
                assertFalse(code.isSaveEnabled());
                assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO, code.getImportantForAutofill());
                invoke(page, "tick");
            });
            await(scenario, "限流后保留设备码", page -> (long) field(page, "retryAt") > 0);
            scenario.onActivity(activity -> {
                AccountPage page = page(activity);
                assertNotNull(field(page, "challenge"));
                action(root(activity), "请求过于频繁，请稍后再试。");
                page.foreground(false);
                page.foreground(true);
                invoke(page, "tick");
                assertTrue((long) field(page, "nextCheck") > SystemClock.elapsedRealtime() + 80000L);
                assertFalse((boolean) field(page, "busy"));
                assign(page, "expiresAt", SystemClock.elapsedRealtime() - 1);
                invoke(page, "tick");
                action(root(activity), "设备码或登录已失效，请重新获取设备码。");
                assertNull(field(page, "challenge"));
                assertNull(field(page, "token"));
                assertNull(find(root(activity), "ABCD-2345"));
            });
            assertEquals(1, requests.get());
        }
    }

    @Test public void deviceLimitCancelsOnlyThePendingTicket() {
        AtomicInteger polls = new AtomicInteger(), cancels = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> waiting(activity, (url, payload, token) -> {
                assertNull(token);
                if (url.endsWith("/poll")) {
                    polls.incrementAndGet();
                    throw new MobileAccountClient.Failure(409);
                }
                assertTrue(url.endsWith("/cancel"));
                assertEquals("xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx", payload.getString("ticket"));
                cancels.incrementAndGet();
                return new org.json.JSONObject();
            }));
            await(scenario, "释放不可领取的设备码", page -> cancels.get() > 0);
            scenario.onActivity(activity -> {
                AccountPage page = page(activity);
                action(root(activity), "设备数量已达上限。请先在账号中心移除不用的设备。");
                assertNull(field(page, "challenge"));
                assertNull(field(page, "token"));
                assertNotNull(field(page, "mailAddress"));
                assertNull(field(page, "address"));
                invoke(page, "tick");
            });
            assertEquals(1, polls.get());
            assertEquals(1, cancels.get());
        }
    }

    private static final String ISSUED = "yyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyy";

    private static org.json.JSONObject accepted(Object seconds) throws org.json.JSONException {
        return new org.json.JSONObject().put("status", "accepted").put("token", ISSUED)
                .put("expiresIn", seconds);
    }

    private static org.json.JSONObject testProfile() throws org.json.JSONException {
        return new org.json.JSONObject().put("nickname", "一川").put("userId", "ABCD2345EF");
    }

    @Test public void invalidLifetimeOnlyRevokesAndNeverReadsTheProfile() {
        AtomicInteger calls = new AtomicInteger(), revoked = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> waiting(activity, (url, payload, token) -> {
                calls.incrementAndGet();
                if (url.endsWith("/poll")) return accepted("600");
                assertTrue(url.endsWith("/logout"));
                assertEquals(ISSUED, token);
                revoked.incrementAndGet();
                return new org.json.JSONObject();
            }));
            await(scenario, "应撤销寿命不合规的登录令牌", p -> revoked.get() == 1);
            scenario.onActivity(activity -> {
                AccountPage page = page(activity);
                assertNull(field(page, "token"));
                assertNull(field(page, "profile"));
                assertNull(field(page, "challenge"));
                assertNotNull(field(page, "mailAddress"));
                assertNull(field(page, "address"));
                invoke(page, "tick");
            });
            assertEquals(2, calls.get());
        }
    }

    @Test public void firstReadRetriesWithinReceiptWindowAndUsesOriginalDeadline() {
        AtomicInteger reads = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> waiting(activity, (url, payload, token) -> {
                if (url.endsWith("/poll")) return accepted(604800).put("confirmWithin", 120);
                if (url.endsWith("/logout")) return new org.json.JSONObject();
                assertEquals(ISSUED, token);
                if (reads.incrementAndGet() == 1) throw new java.io.IOException("模拟临时断线");
                return testProfile();
            }));
            await(scenario, "首次读取失败后未准备重试", p -> reads.get() == 1 && !(boolean) field(p, "busy"));
            AtomicReference<Long> end = new AtomicReference<>();
            scenario.onActivity(activity -> {
                var p = page(activity);
                end.set((long) field(p, "confirmedExpiresAt"));
                assertEquals(604680000L, end.get() - (long) field(p, "expiresAt"));
                assertNull(field(p, "profile"));
                assertNotNull(field(p, "detail"));
                action(root(activity), "正在确认登录…");
                assertTrue((long) field(p, "nextCheck") - SystemClock.elapsedRealtime() <= 5000L);
                assign(p, "nextCheck", 0L);
                invoke(p, "tick");
            });
            await(scenario, "没有在确认期限内恢复资料", p -> field(p, "profile") != null);
            scenario.onActivity(activity -> {
                var p = page(activity);
                assertEquals(end.get(), field(p, "expiresAt"));
                var expectedDay = android.text.format.DateFormat.getDateFormat(activity).format(new java.util.Date(
                        System.currentTimeMillis() + end.get() - SystemClock.elapsedRealtime()));
                assertTrue(containsText(root(activity), L10n.tr("登录有效至") + "  " + expectedDay));
                assertEquals(0L, field(p, "confirmedExpiresAt"));
                assertNull(field(p, "detail"));
                assertNotNull(find(root(activity), "一川"));
                assertTrue(account.getAll().isEmpty());
            });
            assertEquals(2, reads.get());
        }
    }

    @Test public void delayedFirstReadCannotRestoreLoginAndTriggersOneCleanup() throws Exception {
        CountDownLatch started = new CountDownLatch(1), finish = new CountDownLatch(1);
        AtomicInteger revoked = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> waiting(activity, (url, payload, token) -> {
                if (url.endsWith("/poll")) return accepted(604800).put("confirmWithin", 120);
                assertEquals(ISSUED, token);
                if (url.endsWith("/logout")) {
                    revoked.incrementAndGet();
                    throw new MobileAccountClient.Failure(401);
                }
                started.countDown();
                try { assertTrue(finish.await(8, TimeUnit.SECONDS)); }
                catch (InterruptedException error) { throw new AssertionError(error); }
                return testProfile();
            }));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            scenario.onActivity(activity -> {
                var p = page(activity);
                assign(p, "expiresAt", SystemClock.elapsedRealtime() - 1);
                invoke(p, "tick");
                assertNull(field(p, "token"));
            });
            finish.countDown();
            await(scenario, "确认过期后未退出原登录", p -> revoked.get() == 1);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> {
                var p = page(activity);
                assertNull(field(p, "profile"));
                assertNull(find(root(activity), "一川"));
                assertEquals(0L, field(p, "confirmedExpiresAt"));
                action(root(activity), "设备码或登录已失效，请重新获取设备码。");
            });
            assertEquals(1, revoked.get());
        } finally {
            finish.countDown();
        }
    }

    @Test public void firstReadRateLimitSurvivesResumeAndBackgroundExpiryDoesNotSend() {
        AtomicInteger calls = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> waiting(activity, (url, payload, token) -> {
                calls.incrementAndGet();
                if (url.endsWith("/poll")) return accepted(604800).put("confirmWithin", 120);
                assertTrue(url.endsWith("/me"));
                throw new MobileAccountClient.Failure(429, "90");
            }));
            await(scenario, "首次读取没有记录限流时间", p -> (long) field(p, "retryAt") > 0);
            scenario.onActivity(activity -> {
                var p = page(activity);
                p.foreground(false);
                p.foreground(true);
                invoke(p, "tick");
                assertTrue((long) field(p, "nextCheck") - SystemClock.elapsedRealtime() > 80000L);
                p.foreground(false);
                assign(p, "expiresAt", SystemClock.elapsedRealtime() - 1);
                invoke(p, "tick");
                assertNull(field(p, "token"));
                assertNull(field(p, "profile"));
                p.foreground(true);
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertEquals(2, calls.get());
        }
    }

    @Test public void malformedReceiptWindowIsRevokedWithoutReadingProfile() {
        AtomicInteger revoked = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> waiting(activity, (url, payload, token) -> {
                if (url.endsWith("/poll")) return accepted(30).put("confirmWithin", 120);
                assertTrue(url.endsWith("/logout"));
                assertEquals(ISSUED, token);
                revoked.incrementAndGet();
                return new org.json.JSONObject();
            }));
            await(scenario, "异常确认期限未被拒绝", p -> revoked.get() == 1);
            scenario.onActivity(activity -> {
                assertNull(field(page(activity), "profile"));
                assertNull(field(page(activity), "token"));
            });
        }
    }

    @Test public void profileRenameRefreshesOnlyTheSignedInDeviceAndDoesNotPersist() {
        AtomicInteger profiles = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> waiting(activity, (url, payload, token) -> {
                if (url.endsWith("/poll")) return accepted(300);
                if (url.endsWith("/logout")) return new org.json.JSONObject();
                assertTrue(url.endsWith("/me"));
                int index = profiles.incrementAndGet();
                return testProfile().put("deviceLabel", index == 1 ? "书房平板" : "书房平板 🌟");
            }));
            await(scenario, "首次资料未显示", p -> field(p, "profile") != null);
            scenario.onActivity(activity -> {
                assertNotNull(find(root(activity), "书房平板"));
                assertTrue(account.getAll().isEmpty());
                page(activity).foreground(true);
            });
            await(scenario, "未刷新已登记的名称", p -> {
                var value = (MobileAccountClient.Profile) field(p, "profile");
                return value != null && "书房平板 🌟".equals(value.deviceLabel());
            });
            scenario.onActivity(activity -> {
                assertNull(find(root(activity), "书房平板"));
                assertNotNull(find(root(activity), "书房平板 🌟"));
                assertTrue(account.getAll().isEmpty());
                assertTrue(action(root(activity), "退出登录").performClick());
                assertNull(find(root(activity), "书房平板 🌟"));
                assertNull(field(page(activity), "profile"));
            });
        }
    }

    @Test public void updatedProfileMustKeepTheOriginalAccountNumber() {
        AtomicInteger reads = new AtomicInteger(), revoked = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> waiting(activity, (url, payload, token) -> {
                if (url.endsWith("/poll")) return accepted(604800).put("confirmWithin", 120);
                assertEquals(ISSUED, token);
                if (url.endsWith("/logout")) {
                    revoked.incrementAndGet();
                    return new org.json.JSONObject();
                }
                if (reads.incrementAndGet() == 1) return testProfile();
                return testProfile().put("userId", "ABCD2345EG").put("nickname", "不应显示");
            }));
            await(scenario, "登录未完成", p -> field(p, "profile") != null);
            scenario.onActivity(activity -> {
                var p = page(activity);
                assertNotNull(find(root(activity), "一川"));
                assign(p, "nextCheck", 0L);
                invoke(p, "tick");
            });
            await(scenario, "账号变化时未停止使用令牌", p -> revoked.get() == 1);
            scenario.onActivity(activity -> {
                assertNull(find(root(activity), "不应显示"));
                assertNull(find(root(activity), "一川"));
                assertNull(field(page(activity), "token"));
                assertNull(field(page(activity), "profile"));
                assertTrue(account.getAll().isEmpty());
            });
            assertEquals(2, reads.get());
        }
    }

    @Test public void detachedPageExpiresLocallyWithoutAnyMoreRequests() {
        AtomicInteger calls = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> waiting(activity, (url, payload, token) -> {
                calls.incrementAndGet();
                if (url.endsWith("/poll")) return accepted(300);
                assertTrue(url.endsWith("/me"));
                assertEquals(ISSUED, token);
                return testProfile();
            }));
            await(scenario, "未显示账号资料", p -> field(p, "profile") != null);
            scenario.onActivity(activity -> {
                AccountPage page = page(activity);
                assertNotNull(find(root(activity), "一川"));
                assign(page, "expiresAt", SystemClock.elapsedRealtime() + 350L);
                page.foreground(false);
                page.detach();
            });
            await(scenario, "离开页面后未按时清理登录资料", p -> field(p, "token") == null);
            scenario.onActivity(activity -> {
                AccountPage page = page(activity);
                assertNull(field(page, "profile"));
                page.foreground(true);
                page.show();
                invoke(page, "tick");
                assertNotNull(field(page, "mailAddress"));
                assertNull(field(page, "address"));
                assertNull(find(root(activity), "一川"));
            });
            assertEquals(2, calls.get());
        }
    }

    @Test public void lateProfileAfterSleepCannotRestoreAnExpiredLogin() throws Exception {
        CountDownLatch started = new CountDownLatch(1), finish = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<ExecutorService> owner = new AtomicReference<>();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> waiting(activity, (url, payload, token) -> {
                calls.incrementAndGet();
                if (url.endsWith("/poll")) return accepted(300);
                assertTrue(url.endsWith("/me"));
                started.countDown();
                try { assertTrue(finish.await(8, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return testProfile();
            }));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            scenario.onActivity(activity -> {
                AccountPage page = page(activity);
                owner.set((ExecutorService) field(page, "worker"));
                page.foreground(false);
                assign(page, "expiresAt", SystemClock.elapsedRealtime() - 1);
                page.foreground(true);
                assertNull(field(page, "token"));
                assertNull(field(page, "profile"));
            });
            finish.countDown();
            owner.get().submit(() -> {}).get(5, TimeUnit.SECONDS);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> {
                assertNull(field(page(activity), "profile"));
                assertNull(find(root(activity), "一川"));
                action(root(activity), "设备码或登录已失效，请重新获取设备码。");
            });
            assertEquals(2, calls.get());
        } finally {
            finish.countDown();
        }
    }

    @Test public void lateAcceptedPollIsRevokedWhenCodeExpiresDuringTheRequest() {
        AtomicInteger revoked = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> {
                AccountPage page = waiting(activity, (url, payload, token) -> {
                    if (url.endsWith("/poll")) return accepted(604800);
                    assertTrue(url.endsWith("/logout"));
                    assertEquals(ISSUED, token);
                    revoked.incrementAndGet();
                    return new org.json.JSONObject();
                });
                // 当前主线程回调结束前，工作线程发回的结果尚不能写入页面。
                assign(page, "expiresAt", SystemClock.elapsedRealtime() - 1);
            });
            await(scenario, "迟到的登录凭据没有撤销", p -> revoked.get() == 1);
            scenario.onActivity(activity -> {
                assertNull(field(page(activity), "token"));
                assertNull(field(page(activity), "challenge"));
                assertNull(field(page(activity), "profile"));
            });
        }
    }

    @Test public void oldPollCannotReuseNewConsentEvenWhenTransportIgnoresInterrupt() throws Exception {
        CountDownLatch started = new CountDownLatch(1), finish = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<ExecutorService> original = new AtomicReference<>();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> {
                AccountPage page = waiting(activity, (url, payload, token) -> {
                    calls.incrementAndGet();
                    started.countDown();
                    long until = SystemClock.elapsedRealtime() + 10000;
                    while (finish.getCount() > 0 && SystemClock.elapsedRealtime() < until) {
                        try { finish.await(100, TimeUnit.MILLISECONDS); }
                        catch (InterruptedException ignored) { /* 模拟已经收到服务端响应的连接。 */ }
                    }
                    return accepted(604800);
                });
                original.set((ExecutorService) field(page, "worker"));
            });
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                scenario.onActivity(activity -> {
                    settings.edit().putBoolean("networkConsent", false).apply();
                    page(activity).withdraw();
                    settings.edit().putBoolean("networkConsent", true).apply();
                    assertNull(field(page(activity), "api"));
                });
            } finally {
                finish.countDown();
            }
            assertTrue(original.get().awaitTermination(5, TimeUnit.SECONDS));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            AtomicReference<ExecutorService> replacement = new AtomicReference<>();
            scenario.onActivity(activity -> {
                AccountPage page = page(activity);
                assertNull(field(page, "token"));
                assertNull(field(page, "challenge"));
                assertFalse((boolean) field(page, "busy"));
                replacement.set((ExecutorService) field(page, "worker"));
            });
            replacement.get().submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertEquals(1, calls.get());
        } finally {
            finish.countDown();
        }
    }

    @Test public void optionalDeviceNameIsLocalUntilTheAddressAndNameAreValid() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> {
                AccountPage page = page(activity);
                EditText address = (EditText) field(page, "address");
                EditText name = (EditText) field(page, "deviceName");
                assertFalse(name.isSaveEnabled());
                assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO, name.getImportantForAutofill());
                assertEquals(EditorInfo.IME_ACTION_GO, name.getImeOptions() & EditorInfo.IME_MASK_ACTION);
                address.setText("https://example.test");
                for (String invalid : new String[]{"　", "别\u202e名", "abcdefghijklmnopqrstuvwxyz"}) {
                    name.setText(invalid);
                    name.onEditorAction(EditorInfo.IME_ACTION_GO);
                    assertNotNull(name.getError());
                    assertNull(field(page, "api"));
                    assertFalse(activity.hasNetworkConsent());
                    assertTrue(account.getAll().isEmpty());
                }
                name.setText("测试名称");
                address.append("1");
                assertEquals("", name.getText().toString());
                name.setText("临时名称");
                invoke(activity, "navigateBack");
                assertNull(field(page, "deviceName"));
                assertEquals("", field(page, "deviceDraft"));
                assertTrue(account.getAll().isEmpty());
            });
        }
    }

    @Test public void declinesNetworkAndRejectsCleartextWithoutPersistingAnything() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> {
                EditText input = (EditText) field(page(activity), "address");
                assertFalse(input.isSaveEnabled());
                assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO, input.getImportantForAutofill());
                assertEquals(EditorInfo.IME_ACTION_GO, input.getImeOptions() & EditorInfo.IME_MASK_ACTION);
                input.setText("http://example.test");
                input.onEditorAction(EditorInfo.IME_ACTION_GO);
                assertNotNull(((EditText) field(page(activity), "address")).getError());
                assertNull(field(page(activity), "api"));
                start(activity, "https://127.0.0.1:1");
                Dialog dialog = (Dialog) field(activity, "privacyDialog");
                assertNotNull(dialog);
                action(dialog.getWindow().getDecorView(), "暂不同意").performClick();
                assertFalse(activity.hasNetworkConsent());
                assertNull(field(page(activity), "api"));
                assertNull(field(page(activity), "challenge"));
                assertNull(field(page(activity), "token"));
                assertFalse(account.contains("origin"));
                assertFalse(account.contains("installation"));
                invoke(activity, "navigateBack");
                assertEquals("settings", field(activity, "page"));
                assertNull(field(page(activity), "screen"));
            });
        }
    }

    private static void notifyHost(String key, String value) {
        Bundle data = new Bundle();
        data.putString(key, value);
        InstrumentationRegistry.getInstrumentation().sendStatus(2, data);
    }

    private static void submitChallenge(AccountPage page) {
        var challenge = (MobileAccountClient.Challenge) field(page, "challenge");
        assertNotNull(challenge);
        notifyHost("qlmDeviceCode", challenge.code());
    }

    private void capture(String stage) throws Exception {
        if (!"1".equals(InstrumentationRegistry.getArguments().getString("qlmScreenshots"))) return;
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.waitForIdleSync();
        SystemClock.sleep(420);
        Bitmap image = instrumentation.getUiAutomation().takeScreenshot();
        assertNotNull(image);
        try (FileOutputStream output = context.openFileOutput("qa-account-" + stage + ".png", Context.MODE_PRIVATE)) {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, output));
        } finally {
            image.recycle();
        }
    }

    @Test public void localHomeAndSettingsExposeAccountWithoutConnecting() throws Exception {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            openFromLocalHome(scenario);
        }
    }

    private void openFromLocalHome(ActivityScenario<MainActivity> scenario) throws Exception {
        scenario.onActivity(activity -> {
            Dialog dialog = (Dialog) field(activity, "privacyDialog");
            assertNotNull(dialog);
            action(dialog.getWindow().getDecorView(), "暂不同意").performClick();
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(activity -> {
            assertEquals("home", field(activity, "page"));
            assertFalse(settings.getBoolean("networkConsent", true));
            assertNotNull(command(root(activity), "快速连接"));
            assertNotNull(command(root(activity), "添加设备"));
            TextView status = action(root(activity), DeviceCode.hasPreset(NativeSession.publicServerPreset()) ? "启用设备码" : "设置连接服务");
            assertTrue(status.isClickable() && status.isFocusable());
            assertTrue(status.getHeight() >= Math.round(48 * activity.getResources().getDisplayMetrics().density));
            assertTrue(command(root(activity), "连接").getHeight() >= Math.round(
                    48 * activity.getResources().getDisplayMetrics().density));
            TextView title = action(root(activity), "我的设备");
            assertNotNull(title.getLayout());
            if (L10n.tr("我的设备").equals("我的设备")
                    && activity.getResources().getConfiguration().fontScale <= 1.3f) {
                assertEquals(1, title.getLineCount());
                assertEquals(0, title.getLayout().getEllipsisCount(0));
            }
            if ("1".equals(InstrumentationRegistry.getArguments().getString("qlmScreenshots"))) {
                // 只允许专用模拟器的空白首页进入预览，阻止历史地址或设备漏入交付包。
                assertTrue(((EditText) field(activity, "remote")).getText().toString().isEmpty());
                assertNotNull(action(root(activity), "还没有连接记录"));
                assertNotNull(action(root(activity), "体验指南"));
            }
        });
        capture("home");
        scenario.onActivity(activity -> {
            View watch = command(root(activity), "仅观看");
            View control = command(root(activity), "远程控制");
            assertTrue(control.isSelected());
            assertTrue(watch.performClick());
            assertTrue(watch.isSelected());
            assertFalse(control.isSelected());
            assertEquals(true, field(activity, "connectViewOnly"));
            var editor = (EditText) field(activity, "remote");
            editor.setText("123456789");
            View entry = command(root(activity), "登录账号");
            if (entry == null) entry = action(root(activity), "登录账号");
            assertTrue(entry.performClick());
            assertEquals("account", field(activity, "page"));
            assertFalse(activity.hasNetworkConsent());
        });
        capture("login");
        scenario.onActivity(activity -> {
            invoke(activity, "navigateBack");
            assertTrue(command(root(activity), "仅观看").isSelected());
            assertEquals("123 456 789", ((EditText) field(activity, "remote")).getText().toString());
            invoke(activity, "settings");
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(activity -> {
            View item = (View) action(root(activity), "账号中心").getParent();
            assertTrue(item.isClickable());
            assertTrue(item.isFocusable());
            assertTrue(item.getHeight() >= Math.round(48 * activity.getResources().getDisplayMetrics().density));
            assertTrue(item.performClick());
            assertEquals("account", field(activity, "page"));
            assertFalse(settings.getBoolean("networkConsent", true));
            assertNotNull(field(page(activity), "mailAddress"));
            assertNull(field(page(activity), "address"));
        });
    }

    @Test public void shortWindowHidesArtworkAndPlatformNamesStayVisible() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                MobileUi ui = new MobileUi(activity);
                android.widget.LinearLayout message = ui.column();
                message.addView(ui.text(L10n.tr("还没有连接记录"), 17, true));
                var empty = ui.new EmptyHistory(message);
                int exact = View.MeasureSpec.EXACTLY;
                int width = View.MeasureSpec.makeMeasureSpec(ui.dp(280), exact);
                for (int height : new int[]{380, 116, 410}) {
                    empty.measure(width, View.MeasureSpec.makeMeasureSpec(ui.dp(height), exact));
                    empty.layout(0, 0, ui.dp(280), ui.dp(height));
                    View art = empty.getChildAt(0);
                    assertEquals(height > 200, art.getHeight() > 0);
                    assertTrue(message.getBottom() <= art.getTop());
                }
                TextView title = ui.text("远程桌面", 19, true);
                android.widget.Switch toggle = new android.widget.Switch(activity);
                toggle.setText("仅观看");
                toggle.setChecked(true);
                LinearLayout header = ui.connectionHeader(title, toggle);
                for (int available : new int[]{410, 146, 410}) {
                    header.measure(View.MeasureSpec.makeMeasureSpec(ui.dp(available), exact),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                    header.layout(0, 0, ui.dp(available), header.getMeasuredHeight());
                    assertEquals(available == 146, header.getOrientation() == LinearLayout.VERTICAL);
                    assertTrue(toggle.isChecked() && toggle.getHeight() >= ui.dp(48));
                    assertTrue(toggle.getRight() <= header.getRight());
                }
                for (String platform : new String[]{"windows", "macos", "linux", "other"}) {
                    var preview = new android.widget.FrameLayout(activity);
                    var row = ui.platformLabel(preview, platform);
                    for (int cardWidth : new int[]{230, 145, 230}) {
                        int h = ui.dp(cardWidth) * 9 / 16;
                        preview.measure(View.MeasureSpec.makeMeasureSpec(ui.dp(cardWidth), exact),
                                View.MeasureSpec.makeMeasureSpec(h, exact));
                        preview.layout(0, 0, ui.dp(cardWidth), h);
                        TextView name = (TextView) row.getChildAt(1);
                        View icon = row.getChildAt(0);
                        assertTrue(name.getLayout().getLineCount() >= 1);
                        for (int line = 0; line < name.getLayout().getLineCount(); line++) {
                            assertEquals(platform, 0, name.getLayout().getEllipsisCount(line));
                        }
                        if (row.getOrientation() == LinearLayout.VERTICAL) {
                            assertTrue(icon.getBottom() <= name.getTop());
                        } else {
                            assertEquals(1, name.getLayout().getLineCount());
                            assertTrue(icon.getRight() <= name.getLeft() || name.getRight() <= icon.getLeft());
                        }
                        assertTrue(name.getLeft() >= 0 && name.getRight() <= preview.getRight());
                        assertTrue(icon.getTop() >= 0 && name.getBottom() <= preview.getBottom());
                    }
                }
            });
        }
    }

    @Test public void brandAndAccountControlsFit() throws Exception {
        var icon = context.getDrawable(cn.crossdesk.mobile.R.mipmap.ic_launcher);
        assertTrue(icon instanceof android.graphics.drawable.AdaptiveIconDrawable);
        var adaptive = (android.graphics.drawable.AdaptiveIconDrawable) icon;
        assertNotNull(adaptive.getForeground());
        assertNotNull(adaptive.getBackground());
        if (android.os.Build.VERSION.SDK_INT >= 33) assertNotNull(adaptive.getMonochrome());
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> {
                float density = activity.getResources().getDisplayMetrics().density;
                int touch = Math.round(48 * density);
                View screen = root(activity);
                for (String key : new String[]{"address","deviceName"}) {
                    EditText input = (EditText) field(page(activity), key);
                    assertTrue(input.getHeight() >= touch);
                    assertFalse(input.getContentDescription().toString().isEmpty());
                    assertTrue(input.getBackground().isStateful());
                }
                for (String label : new String[]{"检查服务","获取设备码","打开账号中心"}) {
                    TextView item = action(screen, label);
                    assertTrue(label, item.getHeight() >= touch);
                    assertTrue(label, item.getWidth() >= touch);
                    assertTrue(label, item.isFocusable() && item.isClickable());
                }
                // 图片不得按原始像素撑大滚动区域，首个标题须保留可读尺寸。
                TextView title = find(screen, activity.getString(cn.crossdesk.mobile.R.string.app_name));
                assertNotNull(title);
                assertTrue(title.getMeasuredHeight() > 0);
                assertTrue(title.getLayout().getEllipsisCount(0) == 0);
            });
        }
    }

    @Test public void isolatedDeviceFlow() throws Exception {
        Bundle args = InstrumentationRegistry.getArguments();
        String origin = args.getString("qlmOrigin");
        assumeTrue("此项由账号服务的临时 HTTPS 联测启动", origin != null);
        assertTrue(origin.matches("https://127\\.0\\.0\\.1:[1-9][0-9]{1,4}"));
        var original = HttpsURLConnection.getDefaultSSLSocketFactory();
        var trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null, null);
        byte[] bytes = Base64.decode(args.getString("qlmCertificate"), Base64.URL_SAFE | Base64.NO_WRAP);
        var certificate = CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(bytes));
        trust.setCertificateEntry("temporary-loopback", certificate);
        var factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(trust);
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, factory.getTrustManagers(), null);
        HttpsURLConnection.setDefaultSSLSocketFactory(ssl.getSocketFactory());
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            openFromLocalHome(scenario);
            capture("intro");
            scenario.onActivity(activity -> {
                showAdvanced(activity);
                EditText address = (EditText) field(page(activity), "address");
                address.setText(origin);
                ((EditText) field(page(activity), "deviceName")).setText("客厅平板");
                assertTrue(action(root(activity), "检查服务").performClick());
                assertFalse(activity.hasNetworkConsent());
                assertNull(field(page(activity), "api"));
                assertTrue(account.getAll().isEmpty());
            });
            scenario.onActivity(activity -> {
                Dialog dialog = (Dialog) field(activity, "privacyDialog");
                assertNotNull(dialog);
                View decor = dialog.getWindow().getDecorView();
                action(decor, "我已阅读并同意《隐私政策》").performClick();
                action(decor, "同意并继续").performClick();
            });
            await(scenario, "同意后未能读取登录方式", p -> field(p, "checked") != null);
            scenario.onActivity(activity -> {
                assertEquals(MobileAccountClient.LoginMethods.EMAIL, field(page(activity), "checked"));
                assertEquals("客厅平板", ((EditText) field(page(activity), "deviceName")).getText().toString());
                assertNull(field(page(activity), "challenge"));
                assertNull(field(page(activity), "token"));
                assertTrue(account.getAll().isEmpty());
                TextView methods = action(root(activity), "支持邮箱登录");
                assertEquals(View.VISIBLE, methods.getVisibility());
                assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, methods.getAccessibilityLiveRegion());
            });
            capture("checked");
            scenario.onActivity(activity -> {
                TextView methods = action(root(activity), "支持邮箱登录");
                EditText address = (EditText) field(page(activity), "address");
                address.append("1");
                assertNull(field(page(activity), "checked"));
                assertEquals(View.GONE, methods.getVisibility());
                assertEquals("", ((EditText) field(page(activity), "deviceName")).getText().toString());
                assertTrue(account.getAll().isEmpty());
                start(activity, origin);
            });
            await(scenario, "点击同意后未获得设备码", p -> field(p, "challenge") != null);
            scenario.onActivity(activity -> {
                assertEquals("Android", field(page(activity), "deviceDraft"));
                assertTrue(action(root(activity), "取消").performClick());
                assertNull(field(page(activity), "challenge"));
                showAdvanced(activity);
                EditText name = (EditText) field(page(activity), "deviceName");
                assertEquals("", name.getText().toString());
                name.setText("  客厅平板 🌟  ");
                name.onEditorAction(EditorInfo.IME_ACTION_GO);
            });
            await(scenario, "重新申请设备码失败", p -> field(p, "challenge") != null);
            scenario.onActivity(activity -> assertNotNull(find(root(activity), "客厅平板 🌟")));
            capture("pending");
            scenario.moveToState(Lifecycle.State.CREATED);
            scenario.onActivity(activity -> {
                assertEquals(false, field(page(activity), "foreground"));
                submitChallenge(page(activity));
            });
            SystemClock.sleep(4800);
            scenario.onActivity(activity -> {
                assertNull(field(page(activity), "token"));
                assertNotNull(field(page(activity), "challenge"));
            });
            scenario.moveToState(Lifecycle.State.RESUMED);
            await(scenario, "返回前台后未显示登录账号", p -> field(p, "profile") != null);
            scenario.onActivity(activity -> {
                var profile = (MobileAccountClient.Profile) field(page(activity), "profile");
                assertEquals("一川", profile.nickname());
                assertEquals("客厅平板 🌟", profile.deviceLabel());
                assertNotNull(find(root(activity), "客厅平板 🌟"));
                assertTrue(account.contains("origin"));
                assertTrue(account.contains("installation"));
                assertEquals(2, account.getAll().size());
                assertEquals("", field(page(activity), "deviceDraft"));
                assertNull(field(page(activity), "challenge"));
                assertNotNull(action(root(activity), "退出登录"));
            });
            notifyHost("qlmRename", "yes");
            SystemClock.sleep(850);
            scenario.onActivity(activity -> page(activity).foreground(true));
            await(scenario, "网页改名没有回到同一台设备", p -> {
                var value = (MobileAccountClient.Profile) field(p, "profile");
                return value != null && "客厅平板 · 家庭".equals(value.deviceLabel());
            });
            scenario.onActivity(activity -> {
                assertNotNull(find(root(activity), "客厅平板 · 家庭"));
                assertNull(find(root(activity), "客厅平板 🌟"));
                assertEquals(2, account.getAll().size());
            });
            capture("signed");
            notifyHost("qlmRemove", "yes");
            SystemClock.sleep(800);
            scenario.onActivity(activity -> page(activity).foreground(true));
            await(scenario, "服务端移除后客户端仍显示登录", p -> field(p, "token") == null);
            scenario.onActivity(activity -> {
                assertNull(field(page(activity), "profile"));
                assertNotNull(action(root(activity), "设备码或登录已失效，请重新获取设备码。"));
            });
            capture("revoked");
            scenario.onActivity(activity -> start(activity, origin));
            await(scenario, "撤回授权前测试码未出现", p -> field(p, "challenge") != null);
            scenario.onActivity(activity -> {
                settings.edit().putBoolean("networkConsent", false).commit();
                page(activity).withdraw();
                assertTrue(account.getAll().isEmpty());
                assertNull(field(page(activity), "api"));
                assertNull(field(page(activity), "token"));
                assertNull(field(page(activity), "challenge"));
                assertNull(field(page(activity), "address"));
                assertEquals("", ((EditText) field(page(activity), "mailAddress")).getText().toString());
                showAdvanced(activity);
                assertEquals(MobileAccountClient.OFFICIAL, ((EditText) field(page(activity), "address")).getText().toString());
            });
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(original);
        }
    }
}
