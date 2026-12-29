package cn.crossdesk.mobile;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Base64;
import android.view.KeyEvent;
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
        if (found == null && command(root, label) instanceof TextView item) found = item;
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
        View link = TestViews.clickableRow(action(root(activity), "账号中心"));
        assertTrue(link.performClick());
        assertEquals("account", field(activity, "page"));
        showAdvanced(activity);
    }

    private static void showAdvanced(MainActivity activity) {
        if (field(page(activity), "deviceName") == null) {
            assertNotNull(field(page(activity), "mailAddress"));
            assertTrue(action(root(activity), "设备码登录").performClick());
        }
        assertNull(find(root(activity), L10n.tr("账号服务地址")));
        assertNull(find(root(activity), L10n.tr("检查服务")));
        assertNotNull(field(page(activity), "deviceName"));
    }

    private static void start(MainActivity activity, String origin) {
        showAdvanced(activity);
        // 只在隔离联测中替换请求实例，正式界面不提供站点输入框。
        assertTrue(origin.startsWith("https://127.0.0.1:"));
        assign(page(activity), "api", new MobileAccountClient(origin));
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
                assertTrue(action(root(activity), "登录账号").performClick());
                assertTrue(action(root(activity), "验证码登录").performClick());
                var page = page(activity);
                assertNull(find(root(activity), L10n.tr("账号服务地址")));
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
                assertTrue(action(root(activity), "密码登录").performClick());
                assertEquals("87654321", ((EditText) field(page, "mailAddress")).getText().toString());
                var secret = (EditText) field(page, "password");
                assertEquals("", secret.getText().toString());
                secret.setText("local-password");
                command(root(activity), "显示密码").performClick();
                invoke(activity, "navigateBack");
                assertEquals("", secret.getText().toString());
                assertEquals("home", field(activity, "page"));
                assertNull(field(page, "mailAddress"));
                assertTrue(account.getAll().isEmpty());
            });
        }
    }

    private static void confirmSignOut(MainActivity activity) {
        assertTrue(action(root(activity), "退出登录").performClick());
        var dialog = (android.app.AlertDialog) field(page(activity), "exitDialog");
        assertTrue(dialog.isShowing());
        assertTrue(page(activity).hasProfile());
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
    }

    private static final String RECOVERY_EMAIL = "reader@qianlimu.test";
    private static final String RECOVERY_ID = "x".repeat(41) + "_-";

    private static org.json.JSONObject receipt() throws org.json.JSONException {
        return new org.json.JSONObject().put("challenge", RECOVERY_ID).put("expiresIn", 300).put("retryAfter", 60);
    }

    private static EditText input(Object form, String name) { return (EditText) field(form, name); }

    private void openRecovery(ActivityScenario<MainActivity> scenario, MobileAccountClient.Transport transport) {
        scenario.onActivity(activity -> {
            var dialog = (Dialog) field(activity, "privacyDialog");
            action(dialog.getWindow().getDecorView(), "暂不同意").performClick();
            action(root(activity), "登录账号").performClick();
            var account = page(activity);
            input(account, "mailAddress").setText(RECOVERY_EMAIL);
            var oldPassword = input(account, "password");
            oldPassword.setText("sample-password");
            assign(account, "api", new MobileAccountClient("https://example.test", transport));
            action(root(activity), "忘记密码？").performClick();
            assertFalse(activity.hasNetworkConsent());
            assertEquals("", oldPassword.getText().toString());
            assertEquals(RECOVERY_EMAIL, input(field(account, "recovery"), "address").getText().toString());
            assertNull(find(root(activity), L10n.tr("登录 / 注册")));
            settings.edit().putBoolean("networkConsent", true).apply();
        });
    }

    private static void fillRecovery(Object form) {
        input(form, "code").setText("０１２-３４５");
        input(form, "next").setText("example-new");
        input(form, "confirm").setText("example-new");
    }

    @Test public void recoveryUsesOneAnonymousEmailAndRequiresExplicitPasswordLogin() throws Exception {
        var sends = new AtomicInteger();
        var resets = new AtomicInteger();
        var original = new AtomicReference<>();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            openRecovery(scenario, (url, body, token) -> {
                assertNull(token);
                assertEquals(RECOVERY_EMAIL, body.getString("email"));
                if (url.endsWith("/password/recovery/request")) {
                    assertEquals(1, body.length());
                    sends.incrementAndGet();
                    return receipt();
                }
                assertTrue(url.endsWith("/password/recovery/reset"));
                assertEquals(4, body.length());
                assertEquals("012345", body.getString("code"));
                assertEquals(RECOVERY_ID, body.getString("challenge"));
                assertEquals("example-new", body.getString("newPassword"));
                resets.incrementAndGet();
                return new org.json.JSONObject().put("reset", true);
            });
            capture("recovery");
            scenario.onActivity(activity -> {
                assertEquals(0, sends.get());
                var form = field(page(activity), "recovery");
                assertFalse(((View) field(form, "submit")).isEnabled());
                invoke(form, "submit");
                invoke(form, "request");
                invoke(form, "request");
            });
            await(scenario, "未收到找回回执", p -> sends.get() == 1 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                var form = field(page(activity), "recovery");
                original.set(form);
                assertFalse(((View) field(form, "send")).isEnabled());
                fillRecovery(form);
                input(form, "confirm").setText("mismatch");
                invoke(form, "submit");
                assertNotNull(input(form, "confirm").getError());
                assertEquals(0, resets.get());
                input(form, "confirm").setText("example-new");
                assertNull(input(form, "confirm").getError());
                activity.hideKeyboard();
            });
            capture("recovery-filled");
            scenario.onActivity(activity -> {
                var form = field(page(activity), "recovery");
                ((TextView) field(form, "submit")).performClick();
                invoke(form, "submit");
            });
            await(scenario, "重置后未关闭找回页面", p -> resets.get() == 1 && field(p, "recovery") == null);
            scenario.onActivity(activity -> {
                var account = page(activity);
                assertEquals(RECOVERY_EMAIL, input(account, "mailAddress").getText().toString());
                assertEquals("", input(account, "password").getText().toString());
                for (var name : new String[]{"code", "next", "confirm"})
                    assertEquals("", input(original.get(), name).getText().toString());
                assertNull(field(account, "token"));
                assertFalse(account.hasProfile());
                action(root(activity), "密码已重置，请使用新密码登录。");
                assertEquals(1, sends.get());
                assertEquals(1, resets.get());
            });
            capture("recovery-success");
        }
    }

    @Test public void recoveryIsolatesMailboxesLoginCodesAndExpiredReceipts() throws Exception {
        var sends = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            openRecovery(scenario, (url, body, token) -> {
                assertNull(token);
                if (url.endsWith("/email/request")) return new org.json.JSONObject().put("agreement", "qa")
                        .put("expiresIn", 300).put("retryAfter", 60);
                assertTrue(url.endsWith("/password/recovery/request"));
                sends.incrementAndGet();
                return receipt();
            });
            scenario.onActivity(activity -> action(root(activity), "获取验证码").performClick());
            await(scenario, "找回回执未到", p -> sends.get() == 1 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                var account = page(activity);
                var form = field(account, "recovery");
                fillRecovery(form);
                input(form, "address").setText("12345678");
                for (var key : new String[]{"code", "next", "confirm"})
                    assertEquals("", input(form, key).getText().toString());
                assertFalse(((View) field(form, "submit")).isEnabled());
                assertTrue(((View) field(form, "send")).isEnabled());
                input(form, "address").setText(RECOVERY_EMAIL.toUpperCase(java.util.Locale.ROOT));
                assertTrue(((View) field(form, "submit")).isEnabled());
                assertFalse(((View) field(form, "send")).isEnabled());
                invoke(activity, "navigateBack");
                action(root(activity), "验证码登录").performClick();
                assertNull(field(account, "mailChallenge"));
                assertFalse(((View) field(account, "sendCode")).isEnabled());
                input(account, "mailAddress").setText("12345678");
                action(root(activity), "获取验证码").performClick();
            });
            await(scenario, "邮箱登录回执未到", p -> field(p, "mailChallenge") != null);
            scenario.onActivity(activity -> {
                var account = page(activity);
                action(root(activity), "密码登录").performClick();
                action(root(activity), "忘记密码？").performClick();
                var form = field(account, "recovery");
                assertFalse(((View) field(form, "send")).isEnabled());
                assertFalse(((View) field(form, "submit")).isEnabled());
                input(form, "address").setText(RECOVERY_EMAIL);
                fillRecovery(form);
                @SuppressWarnings("unchecked")
                var receipts = (Map<String, AccountPage.RecoveryReceipt>) field(account, "resetReceipts");
                var issued = receipts.get(RECOVERY_EMAIL);
                receipts.put(RECOVERY_EMAIL, new AccountPage.RecoveryReceipt(issued.challenge(), issued.retryAt(),
                        SystemClock.elapsedRealtime() - 1, 0));
                invoke(form, "submit");
                assertFalse(((View) field(form, "submit")).isEnabled());
                assertEquals("", input(form, "code").getText().toString());
                action(root(activity), "请为这个邮箱重新获取验证码");
                assertEquals(1, sends.get());
            });
        }
    }

    @Test public void unsupportedOrAmbiguousRecoveryNeverFallsBackOrRetries() throws Exception {
        var sends = new AtomicInteger();
        var resets = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            openRecovery(scenario, (url, body, token) -> {
                assertNull(token);
                if (url.endsWith("/password/recovery/request")) {
                    if (sends.incrementAndGet() == 1) throw new MobileAccountClient.Failure(404);
                    return receipt();
                }
                assertTrue(url.endsWith("/password/recovery/reset"));
                if (resets.incrementAndGet() == 1) throw MobileAccountClient.Failure.mail(400, "",
                        new org.json.JSONObject().put("error", "invalid_code"));
                throw new java.net.SocketTimeoutException();
            });
            scenario.onActivity(activity -> action(root(activity), "获取验证码").performClick());
            await(scenario, "没有提示旧服务", p -> sends.get() == 1 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                action(root(activity), "当前服务暂不支持此操作。");
                action(root(activity), "获取验证码").performClick();
            });
            await(scenario, "未收到回执", p -> sends.get() == 2 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                var form = field(page(activity), "recovery");
                fillRecovery(form);
                invoke(form, "submit");
            });
            await(scenario, "无效码未处理", p -> resets.get() == 1 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                var form = field(page(activity), "recovery");
                assertEquals("", input(form, "code").getText().toString());
                input(form, "code").setText("654321");
                invoke(form, "submit");
            });
            await(scenario, "未处理超时", p -> field(p, "recovery") == null);
            scenario.onActivity(activity -> {
                action(root(activity), "未能确认重置结果，请先尝试用新密码登录。");
                action(root(activity), "忘记密码？").performClick();
                var form = field(page(activity), "recovery");
                assertFalse(((View) field(form, "submit")).isEnabled());
                assertFalse(((View) field(form, "send")).isEnabled());
                assertEquals(2, sends.get());
                assertEquals(2, resets.get());
                assertNull(field(page(activity), "token"));
            });
        }
    }

    @Test public void resetRateLimitBlocksRetriesSeparatelyFromMailDelivery() throws Exception {
        var resets = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            openRecovery(scenario, (url, body, token) -> {
                assertNull(token);
                if (url.endsWith("/password/recovery/request")) return receipt();
                assertTrue(url.endsWith("/password/recovery/reset"));
                if (resets.incrementAndGet() == 1) throw new MobileAccountClient.Failure(429, "30");
                return new org.json.JSONObject().put("reset", true);
            });
            scenario.onActivity(activity -> action(root(activity), "获取验证码").performClick());
            await(scenario, "找回回执未到", p -> !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                var form = field(page(activity), "recovery");
                assertFalse(((View) field(form, "send")).isEnabled());
                assertTrue(((View) field(form, "submit")).isEnabled());
                fillRecovery(form);
                invoke(form, "submit");
            });
            await(scenario, "重置限流未处理", p -> resets.get() == 1 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                var account = page(activity);
                var form = field(account, "recovery");
                action(root(activity), "请求过于频繁，请稍后再试。");
                assertFalse(((View) field(form, "submit")).isEnabled());
                fillRecovery(form);
                input(form, "confirm").onEditorAction(EditorInfo.IME_ACTION_DONE);
                invoke(form, "submit");
                assertFalse((boolean) field(account, "busy"));
                invoke(activity, "navigateBack");
                action(root(activity), "忘记密码？").performClick();
                form = field(account, "recovery");
                assertFalse(((View) field(form, "submit")).isEnabled());
                @SuppressWarnings("unchecked")
                var receipts = (Map<String, AccountPage.RecoveryReceipt>) field(account, "resetReceipts");
                var issued = receipts.get(RECOVERY_EMAIL);
                assertTrue(issued.blockedUntil() > SystemClock.elapsedRealtime());
                assertTrue(issued.blockedUntil() < issued.retryAt());
                // 只推进重置限流，发信的 60 秒仍未结束。
                receipts.put(RECOVERY_EMAIL, new AccountPage.RecoveryReceipt(issued.challenge(), issued.retryAt(),
                        issued.expiresAt(), SystemClock.elapsedRealtime() - 1));
                invoke(form, "update");
                assertFalse(((View) field(form, "send")).isEnabled());
                assertTrue(((View) field(form, "submit")).isEnabled());
                assertEquals(1, resets.get());
                fillRecovery(form);
                invoke(form, "submit");
            });
            await(scenario, "重置限流结束后未恢复", p -> resets.get() == 2 && field(p, "recovery") == null);
        }
    }

    @Test public void leavingRecoveryRejectsLateReceiptAndRespectsRateLimits() throws Exception {
        var sends = new AtomicInteger();
        var release = new CountDownLatch(1);
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            openRecovery(scenario, (url, body, token) -> {
                assertTrue(url.endsWith("/password/recovery/request"));
                int pass = sends.incrementAndGet();
                if (pass == 1) {
                    try { assertTrue(release.await(8, TimeUnit.SECONDS)); }
                    catch (InterruptedException e) { throw new java.io.IOException(e); }
                    return receipt();
                }
                throw new MobileAccountClient.Failure(429, "90");
            });
            scenario.onActivity(activity -> {
                action(root(activity), "获取验证码").performClick();
                invoke(activity, "navigateBack");
                action(root(activity), "忘记密码？").performClick();
                var form = field(page(activity), "recovery");
                assertFalse(((View) field(form, "send")).isEnabled());
                input(form, "address").setText("12345678");
                action(root(activity), "获取验证码").performClick();
                release.countDown();
            });
            await(scenario, "限流未处理", p -> sends.get() == 2 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                var form = field(page(activity), "recovery");
                action(root(activity), "请求过于频繁，请稍后再试。");
                invoke(form, "request");
                assertFalse(((View) field(form, "send")).isEnabled());
                input(form, "address").setText(RECOVERY_EMAIL);
                assertFalse(((View) field(form, "submit")).isEnabled());
                assertEquals(2, sends.get());
            });
        } finally {
            release.countDown();
        }
    }

    @Test public void passwordChangeRespectsLoginCooldown() throws Exception {
        var requests = new AtomicInteger();
        var originalDeadline = new AtomicReference<Long>();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                var dialog = (Dialog) field(activity, "privacyDialog");
                action(dialog.getWindow().getDecorView(), "暂不同意").performClick();
                assertTrue(action(root(activity), "登录账号").performClick());
                var account = page(activity);
                ((EditText) field(account, "mailAddress")).setText("12345678");
                var oldPassword = (EditText) field(account, "password");
                oldPassword.setText("sample-password");
                assertTrue(action(root(activity), "验证码登录").performClick());
                assertEquals("", oldPassword.getText().toString());
                assertEquals("12345678", ((EditText) field(account, "mailAddress")).getText().toString());
                assertFalse(activity.hasNetworkConsent());
                settings.edit().putBoolean("networkConsent", true).apply();
                assign(account, "api", new MobileAccountClient("https://example.test", (url, body, token) -> {
                    if (url.endsWith("/email/request")) return new org.json.JSONObject().put("agreement", "qa")
                            .put("expiresIn", 300).put("retryAfter", 60);
                    if (url.endsWith("/email/login")) {
                        assertEquals("123456", body.getString("code"));
                        return accepted(604800).put("confirmWithin", 120);
                    }
                    assertEquals(ISSUED, token);
                    if (url.endsWith("/me")) return testProfile().put("passwordSet", true);
                    if (url.endsWith("/computers")) return new org.json.JSONObject()
                            .put("serverTime", 10000L).put("computers", new org.json.JSONArray());
                    assertTrue(url.endsWith("/password/request"));
                    requests.incrementAndGet();
                    return new org.json.JSONObject().put("retryAfter", 60);
                }));
                action(root(activity), "获取验证码").performClick();
            });
            await(scenario, "没有登录验证码回执", p -> field(p, "mailChallenge") != null);
            scenario.onActivity(activity -> {
                var account = page(activity);
                originalDeadline.set((long) field(account, "resendAfter"));
                ((EditText) field(account, "verificationCode")).setText("123456");
                ((android.widget.CheckBox) field(account, "agreed")).setChecked(true);
                action(root(activity), "登录 / 注册").performClick();
            });
            await(scenario, "验证码登录未完成", p -> p.hasProfile() && field(p, "computers") != null);
            scenario.onActivity(activity -> {
                var account = page(activity);
                assertNull(field(account, "editor"));
                command(root(activity), "修改密码").performClick();
                action(root(activity), "验证码验证").performClick();
                assertEquals(originalDeadline.get(), field(account, "passwordRetryAt"));
                var editor = field(account, "editor");
                assertEquals("", ((EditText) field(editor, "code")).getText().toString());
                assertTrue(((View) field(editor, "code")).isShown());
                assertFalse(((View) field(editor, "current")).isShown());
                assertFalse(((TextView) field(editor, "send")).isEnabled());
                assertTrue(((TextView) field(editor, "cooldown")).isShown());
                invoke(editor, "request");
                assertFalse((boolean) field(editor, "submitting"));
                assertEquals(0, requests.get());
            });
            capture("change-by-code");
            scenario.onActivity(activity -> {
                var account = page(activity);
                var editor = field(account, "editor");
                assign(account, "passwordRetryAt", SystemClock.elapsedRealtime() - 1);
                invoke(editor, "updateCode");
                assertFalse(((TextView) field(editor, "cooldown")).isShown());
                assertTrue(action(root(activity), "获取验证码").performClick());
            });
            await(scenario, "冷却结束后未发出改密验证码", p -> requests.get() == 1 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                invoke(activity, "navigateBack");
                assertTrue(action(root(activity), "退出登录").performClick());
                var dialog = (android.app.AlertDialog) field(page(activity), "exitDialog");
                dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick();
            });
            await(scenario, "取消退出后弹窗未关闭", p -> field(p, "exitDialog") == null);
            scenario.onActivity(activity -> assertTrue(page(activity).hasProfile()));
        }
    }

    @Test public void deviceSearchHintsAdaptToAccountWidthWithoutChangingSpokenLabel() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            var ui = new MobileUi(context);
            for (boolean computers : new boolean[]{false, true}) {
                var filter = new AccountDeviceFilter(ui, computers, () -> {});
                filter.showFor(4);
                var input = (EditText) field(filter, "search");
                for (int width : new int[]{260, 720, 280}) {
                    filter.view.measure(View.MeasureSpec.makeMeasureSpec(ui.dp(width), View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                    filter.view.layout(0, 0, filter.view.getMeasuredWidth(), filter.view.getMeasuredHeight());
                    checkDeviceSearchHint(input);
                    assertTrue(input.getHeight() >= ui.dp(48));
                }
            }
        });
    }

    private static void checkDeviceSearchHint(EditText input) {
        String full = L10n.tr("搜索设备");
        assertEquals(full, input.getContentDescription().toString());
        int width = input.getWidth() - input.getCompoundPaddingLeft() - input.getCompoundPaddingRight();
        assertTrue(width > 0);
        String expected = android.text.Layout.getDesiredWidth(full, input.getPaint()) <= width
                ? full : L10n.tr("搜索");
        assertEquals(expected, input.getHint().toString());
        assertTrue("当前提示要能整行读完", android.text.Layout.getDesiredWidth(expected, input.getPaint()) <= width);
    }

    private static org.json.JSONObject sampleDirectory(int count) throws org.json.JSONException {
        String[] labels = {"书房主机", "书房备用", "工作室", "客厅小主机"};
        String[] systems = {"windows", "windows", "macos", "linux"};
        String[] states = {"online", "unverified", "online", "paused"};
        long now = System.currentTimeMillis();
        var data = new org.json.JSONArray();
        for (int i = 0; i < count; ++i) {
            data.put(new org.json.JSONObject().put("id", "12345678-1234-1234-1234-123456789ab" + i)
                    .put("platform", systems[i]).put("label", labels[i]).put("state", states[i])
                    .put("self", false).put("reportedAt", now - 1000L).put("validUntil", now + 60000L));
        }
        return new org.json.JSONObject().put("serverTime", now).put("computers", data);
    }

    @Test public void profileAvatarChoicesReflowWithTheAvailableWidth() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            var ui = new MobileUi(context);
            var preview = AccountAvatar.view(ui, "avatar-1");
            var photo = ui.action(L10n.tr("选择图片"), MobileUi.accent(), () -> {});
            var picker = AccountAvatar.picker(ui, preview, photo);
            var grid = AccountAvatar.presets(ui);
            for (int i = 0; i < AccountAvatar.PRESET_COUNT; i++) grid.addView(ui.column());
            int free = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
            for (int direction : new int[]{View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL}) {
                grid.setLayoutDirection(direction);
                picker.setLayoutDirection(direction);
                for (int width : new int[]{270, 440, 130, 270}) {
                    int exact = View.MeasureSpec.makeMeasureSpec(ui.dp(width), View.MeasureSpec.EXACTLY);
                    grid.measure(exact, free);
                    grid.layout(0, 0, grid.getMeasuredWidth(), grid.getMeasuredHeight());
                    int columns = width == 440 ? 6 : width == 130 ? 2 : 3;
                    assertEquals((6 / columns) * ui.dp(48), grid.getHeight());
                    assertEquals(direction == View.LAYOUT_DIRECTION_RTL,
                            grid.getChildAt(0).getLeft() > grid.getChildAt(1).getLeft());
                    picker.measure(exact, free);
                    picker.layout(0, 0, picker.getMeasuredWidth(), picker.getMeasuredHeight());
                    assertEquals(width == 270 ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL, picker.getOrientation());
                    assertTrue(photo.getLeft() >= 0 && photo.getRight() <= picker.getWidth());
                    assertTrue(preview.getWidth() >= ui.dp(48));
                    assertTrue(photo.getHeight() >= ui.dp(48));
                    assertEquals(0, photo.getLayout().getEllipsisCount(photo.getLineCount() - 1));
                }
            }
        });
    }

    @Test public void profileExplainsInvalidFieldsAndKeepsAllAvatarChoicesReachable() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> waiting(activity, (url, body, token) -> {
                if (url.endsWith("/poll")) return accepted(300);
                assertFalse("未提交不能写入资料", url.endsWith("/profile"));
                return testProfile().put("deviceLabel", "随身平板").put("avatar", "avatar-1");
            }));
            await(scenario, "尚未进入个人中心", p -> field(p, "computers") != null && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> action(root(activity), "编辑资料").performClick());
            capture("profile-options");
            scenario.onActivity(activity -> {
                var editor = field(page(activity), "editor");
                var choices = (ViewGroup) field(editor, "presets");
                assertEquals(6, choices.getChildCount());
                int minimum = new MobileUi(activity).dp(48);
                for (int i = 0; i < choices.getChildCount(); ++i) {
                    View tile = choices.getChildAt(i);
                    assertTrue("头像选项至少 48 dp，实测宽度 " + tile.getWidth() + " px",
                            tile.getHeight() >= minimum && tile.getWidth() >= minimum);
                    assertTrue(tile.isFocusable() && tile.isClickable());
                    assertTrue(tile.getLeft() >= 0 && tile.getRight() <= choices.getWidth());
                    assertTrue(tile.getTop() >= 0 && tile.getBottom() <= choices.getHeight());
                    android.graphics.Rect rect = new android.graphics.Rect();
                    tile.getHitRect(rect);
                    for (int j = 0; j < i; ++j) {
                        android.graphics.Rect other = new android.graphics.Rect();
                        choices.getChildAt(j).getHitRect(other);
                        assertFalse("头像点击区域不能重叠", android.graphics.Rect.intersects(rect, other));
                    }
                    assertTrue(tile.performClick());
                    assertTrue(tile.isSelected());
                }
                var name = input(editor, "nickname");
                var label = input(editor, "label");
                var save = action(root(activity), "保存修改");
                assertTrue(save.isEnabled());
                String limit = L10n.format("请输入 1 至 {0} 个可显示字符。", 24);
                name.setText("   ");
                label.requestFocus();
                label.setText("1234567890123456789012345");
                assertFalse(save.isEnabled());
                assertTrue(action(root(activity), "此项不能为空。").isShown());
                assertTrue(find(root(activity), limit).isShown());
                name.setText("星光🌟");
                assertTrue(find(root(activity), "3 / 24").isShown());
                assertFalse(save.isEnabled());
            });
            capture("profile-invalid");
            scenario.onActivity(activity -> {
                var editor = field(page(activity), "editor");
                var label = input(editor, "label");
                var hint = find(root(activity), L10n.format("请输入 1 至 {0} 个可显示字符。", 24));
                if (label.hasFocus() && root(activity).getHeight() >= new MobileUi(activity).dp(440)) {
                    var visible = new android.graphics.Rect();
                    assertTrue("当前错误提示没有移到可见区域", hint.getGlobalVisibleRect(visible));
                    assertEquals(hint.getHeight(), visible.height());
                }
                label.setText("书房" + (char)0x200B);
                assertFalse(action(root(activity), "保存修改").isEnabled());
                assertTrue(hint.isShown());
                label.setText("书房电脑");
                assertFalse(hint.isShown());
                assertTrue(action(root(activity), "保存修改").isEnabled());
                // 放弃草稿后，滞留的头像点击不能改变已退出的编辑器。
                var previous = field(editor, "avatar");
                var oldCell = ((ViewGroup) field(editor, "presets")).getChildAt(1);
                invoke(activity, "navigateBack");
                var dialog = (Dialog) field(editor, "discardDialog");
                action(dialog.getWindow().getDecorView(), "放弃修改").performClick();
                oldCell.performClick();
                assertEquals(previous, field(editor, "avatar"));
                assertNull(field(page(activity), "editor"));
            });
        }
    }

    @Test public void leavingProfileProtectsOnlyUnsavedChangesAndExpiresWithAccount() throws Exception {
        var writes = new AtomicInteger();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> waiting(activity, (url, body, token) -> {
                if (url.endsWith("/poll")) return accepted(300);
                assertEquals(ISSUED, token);
                if (url.endsWith("/profile")) writes.incrementAndGet();
                return testProfile().put("deviceLabel", "随身平板").put("avatar", "avatar-1");
            }));
            await(scenario, "尚未进入个人中心", p -> field(p, "computers") != null && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                var page = page(activity);
                action(root(activity), "编辑资料").performClick();
                var draft = field(page, "editor");
                var name = (EditText) field(draft, "nickname");
                name.setText("临时修改");
                name.setText(" 一川 ");
                invoke(activity, "navigateBack");
                assertNull("和保存时一样忽略首尾空格", field(page, "editor"));
                action(root(activity), "编辑资料").performClick();
                var editor = field(page, "editor");
                ((EditText) field(editor, "nickname")).setText("北辰");
                ((EditText) field(editor, "label")).setText("测试平板");
                ((LinearLayout) field(editor, "presets")).getChildAt(3).performClick();
                invoke(activity, "navigateBack");
                var dialog = (Dialog) field(editor, "discardDialog");
                assertTrue(dialog.isShowing());
                invoke(activity, "navigateBack");
                assertSame("连续返回不能叠出多个确认框", dialog, field(editor, "discardDialog"));
                invoke(editor, "submit");
                assertFalse((boolean) field(editor, "submitting"));
            });
            capture("profile-discard");
            scenario.onActivity(activity -> {
                var page = page(activity);
                var editor = field(page, "editor");
                var dialog = (Dialog) field(editor, "discardDialog");
                var content = dialog.getWindow().getDecorView();
                var title = action(content, "放弃修改？");
                var discard = action(content, "放弃修改");
                var keep = action(content, "继续编辑");
                var labels = String.join(" · ", L10n.tr("昵称"), L10n.tr("设备名称"), L10n.tr("更换头像"));
                assertNotNull(find(content, labels));
                assertNull(find(content, "测试平板"));
                for (TextView text : new TextView[]{title, discard, keep}) {
                    var layout = text.getLayout();
                    assertNotNull(layout);
                    assertEquals(text.length(), layout.getLineEnd(layout.getLineCount() - 1));
                    assertEquals(0, layout.getEllipsisCount(layout.getLineCount() - 1));
                    assertTrue(layout.getHeight() + text.getPaddingTop() + text.getPaddingBottom() <= text.getHeight() + 1);
                }
                var visible = new android.graphics.Rect();
                assertTrue(keep.getGlobalVisibleRect(visible));
                assertEquals("始终能看到继续编辑", keep.getHeight(), visible.height());
                keep.performClick();
                assertFalse(dialog.isShowing());
                assertSame(editor, field(page, "editor"));
                assertEquals("北辰", ((EditText) field(editor, "nickname")).getText().toString());
                assertEquals("测试平板", ((EditText) field(editor, "label")).getText().toString());
                assertEquals("avatar-4", field(editor, "avatar"));
                invoke(activity, "navigateBack");
                var other = (Dialog) field(editor, "discardDialog");
                discard.performClick();
                assertSame("已取消的确认框失效", other, field(editor, "discardDialog"));
                page.foreground(false);
                assertFalse(other.isShowing());
                page.foreground(true);
                assertSame(editor, field(page, "editor"));
                invoke(activity, "navigateBack");
                var current = (Dialog) field(editor, "discardDialog");
                action(current.getWindow().getDecorView(), "放弃修改").performClick();
                assertNull(field(page, "editor"));
                assertEquals("一川", page.profileTitle());
                assertEquals("随身平板", page.profileDetail());
                assertEquals("avatar-1", page.profileAvatar());
                action(root(activity), "编辑资料").performClick();
                var second = field(page, "editor");
                ((LinearLayout) field(second, "presets")).getChildAt(5).performClick();
                invoke(activity, "navigateBack");
                var last = (Dialog) field(second, "discardDialog");
                assertNotNull(find(last.getWindow().getDecorView(), L10n.tr("更换头像")));
                assign(page, "expiresAt", SystemClock.elapsedRealtime() - 1);
                invoke(page, "tick");
                assertFalse(last.isShowing());
                assertNull(field(page, "editor"));
                assertFalse(page.hasProfile());
                assertEquals(0, writes.get());
            });
        }
    }

    @Test public void passwordAndProfileFormsSubmitOnlyExplicitChanges() throws Exception {
        var changes = new AtomicInteger();
        var profile = new AtomicReference<>(testProfile().put("passwordSet", false)
                .put("deviceLabel", "随身平板").put("avatar", "avatar-1"));
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                var dialog = (Dialog) field(activity, "privacyDialog");
                action(dialog.getWindow().getDecorView(), "暂不同意").performClick();
                assertTrue(action(root(activity), "登录账号").performClick());
                var page = page(activity);
                assertNull(find(root(activity), L10n.tr("账号服务地址")));
                assertNull(field(page, "verificationCode"));
                var mail = (EditText) field(page, "mailAddress");
                var password = (EditText) field(page, "password");
                assertFalse(password.isSaveEnabled());
                assertTrue(password.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod);
                mail.setText("12345678");
                password.setText("short");
                action(root(activity), "登录").performClick();
                action(root(activity), "密码需为 8 至 64 个字符。");
                command(root(activity), "显示密码").performClick();
                assertNull(password.getTransformationMethod());
                command(root(activity), "隐藏密码").performClick();
                assertTrue(password.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod);
                assertFalse(activity.hasNetworkConsent());
                settings.edit().putBoolean("networkConsent", true).apply();
                assign(page, "api", new MobileAccountClient("https://example.test", (url, body, token) -> {
                    if (url.endsWith("/password/login")) {
                        assertNull(token);
                        assertEquals("12345678@qq.com", body.getString("email"));
                        assertEquals("1234 密码 ab", body.getString("password"));
                        assertEquals("android", body.getString("platform"));
                        assertEquals("Android", body.getString("label"));
                        assertFalse(body.has("code"));
                        return accepted(604800).put("confirmWithin", 120);
                    }
                    assertEquals(ISSUED, token);
                    if (url.endsWith("/me")) return profile.get();
                    if (url.endsWith("/computers")) return sampleDirectory(4);
                    if (url.endsWith("/profile")) {
                        assertEquals("一川", body.getString("expectedNickname"));
                        assertEquals("随身平板", body.getString("expectedDeviceLabel"));
                        assertEquals("avatar-4", body.getString("avatar"));
                        assertEquals("北辰", body.getString("nickname"));
                        assertEquals("阅读平板", body.getString("deviceLabel"));
                        profile.set(testProfile().put("nickname", "北辰").put("passwordSet", false)
                                .put("avatar", "avatar-4").put("deviceLabel", "阅读平板"));
                        return profile.get();
                    }
                    if (url.endsWith("/password/request")) {
                        assertEquals(0, body.length());
                        return new org.json.JSONObject().put("retryAfter", 60);
                    }
                    if (url.endsWith("/password/change")) {
                        int count = changes.incrementAndGet();
                        assertEquals(count == 1 ? "012345" : "", body.getString("code"));
                        assertEquals(count == 1 ? "" : "new-password", body.getString("currentPassword"));
                        assertEquals(count == 1 ? "new-password" : "new-password-2", body.getString("newPassword"));
                        return profile.get().put("passwordSet", true);
                    }
                    assertTrue(url.endsWith("/logout"));
                    return new org.json.JSONObject();
                }));
                password.setText("1234 密码 ab");
                action(root(activity), "登录").performClick();
            });
            await(scenario, "密码登录未完成", p -> p.hasProfile() && field(p, "computers") != null);
            capture("personal");
            scenario.onActivity(activity -> {
                invoke(activity, "navigateBack");
                assertTrue(command(root(activity), "个人页签").performClick());
                assertTrue(action(root(activity), "编辑资料").isClickable());
                assertTrue(action(root(activity), "设置密码").isClickable());
            });
            capture("profile-signed");
            scenario.onActivity(activity -> {
                assertTrue(action(root(activity), "我的电脑").performClick());
                assertEquals("account", field(activity, "page"));
                assertNull(find(root(activity), L10n.tr("编辑资料")));
                assertNull(find(root(activity), L10n.tr("退出登录")));
            });
            await(scenario, "快捷入口没有展示电脑", p -> field(p, "computers") != null && !(boolean) field(p, "busy"));
            capture("profile-computers");
            scenario.onActivity(activity -> {
                assertNotNull(find(root(activity), L10n.tr("我的电脑")));
                assertNotNull(find(root(activity), L10n.tr("在线") + "  2 / 4"));
                assertNotNull(find(root(activity), "书房主机"));
                assertNull(field(activity, "session"));
                assertNull(field(page(activity), "editor"));
                invoke(activity, "navigateBack");
                assertNull(field(page(activity), "directory"));
                assertTrue(command(root(activity), "个人页签").isSelected());
                action(root(activity), "编辑资料").performClick();
                assertNotNull(field(page(activity), "editor"));
                invoke(activity, "navigateBack");
                assertEquals("home", field(activity, "page"));
                assertTrue(command(root(activity), "个人页签").isSelected());
                assertTrue(command(root(activity), "账号中心").performClick());
                action(root(activity), "编辑资料").performClick();
                var editor = field(page(activity), "editor");
                var name = (EditText) field(editor, "nickname");
                var save = action(root(activity), "保存修改");
                assertFalse(save.isEnabled());
                invoke(editor, "submit");
                assertFalse((boolean) field(editor, "submitting"));
                name.setText("一川🌟");
                assertTrue(save.isEnabled());
                assertNotNull(find(root(activity), "3 / 24"));
                name.setText("1234567890123456789012345");
                assertFalse(save.isEnabled());
                assertNotNull(find(root(activity), "25 / 24"));
                name.setText("一川");
                assertFalse(save.isEnabled());
                ((LinearLayout) field(editor, "presets")).getChildAt(3).performClick();
                assertTrue(save.isEnabled());
                name.setText("北辰");
                ((EditText) field(editor, "label")).setText("阅读平板");
                ((LinearLayout) field(editor, "presets")).getChildAt(3).performClick();
                invoke(page(activity), "tick");
                assertSame(editor, field(page(activity), "editor"));
            });
            capture("edit");
            scenario.onActivity(activity -> action(root(activity), "保存修改").performClick());
            await(scenario, "资料未保存", p -> field(p, "editor") == null && p.profileTitle().equals("北辰"));
            scenario.onActivity(activity -> {
                assertEquals("avatar-4", page(activity).profileAvatar());
                assertEquals("阅读平板", page(activity).profileDetail());
                command(root(activity), "设置密码").performClick();
                assertNull(field(field(page(activity), "editor"), "current"));
                action(root(activity), "获取验证码").performClick();
            });
            await(scenario, "未进入验证码冷却", p -> (long) field(p, "passwordRetryAt") > SystemClock.elapsedRealtime());
            capture("set-password");
            scenario.onActivity(activity -> {
                var editor = field(page(activity), "editor");
                EditText verify = (EditText) field(editor, "code");
                verify.setText("验证码 012345");
                assertEquals("", verify.getText().toString());
                verify.setText("０１２-３４５");
                assertEquals("012345", verify.getText().toString());
                ((EditText) field(editor, "next")).setText("new-password");
                ((EditText) field(editor, "confirm")).setText("mismatch");
                action(root(activity), "保存修改").performClick();
                action(root(activity), "两次输入的密码不一致");
                assertEquals(0, changes.get());
                ((EditText) field(editor, "confirm")).setText("new-password");
                action(root(activity), "保存修改").performClick();
            });
            await(scenario, "首次设置密码未完成", p -> changes.get() == 1 && field(p, "editor") == null);
            scenario.onActivity(activity -> command(root(activity), "修改密码").performClick());
            if ("1".equals(InstrumentationRegistry.getArguments().getString("qlmScreenshots")))
                SystemClock.sleep(3500);
            capture("change-password");
            scenario.onActivity(activity -> {
                var editor = field(page(activity), "editor");
                ((EditText) field(editor, "current")).setText("new-password");
                ((EditText) field(editor, "next")).setText("new-password-2");
                ((EditText) field(editor, "confirm")).setText("new-password-2");
                action(root(activity), "保存修改").performClick();
            });
            await(scenario, "修改密码未完成", p -> changes.get() == 2 && field(p, "editor") == null);
            scenario.onActivity(activity -> {
                assertEquals(2, account.getAll().size());
                assertTrue(account.contains("origin") && account.contains("installation"));
                assertTrue(page(activity).hasProfile());
                confirmSignOut(activity);
            });
            await(scenario, "未清除个人资料", p -> !p.hasProfile());
            scenario.onActivity(activity -> {
                assertEquals("", page(activity).profileAvatar());
                assertNull(field(page(activity), "editor"));
            });
        }
    }

    private static final String THIS_SESSION = "a2a944ae-1d5f-47c1-b3f2-18382018f907";
    private static final String LAPTOP_SESSION = "b3e1e932-b181-4bcc-998d-0ba4b66751fe";

    private static org.json.JSONObject sessions(String laptop) throws org.json.JSONException {
        long now = System.currentTimeMillis();
        var rows = new org.json.JSONArray();
        rows.put(new org.json.JSONObject().put("id", THIS_SESSION).put("label", "随身平板")
                .put("platform", "android").put("current", true).put("seenAt", now));
        if (laptop != null) rows.put(new org.json.JSONObject().put("id", LAPTOP_SESSION)
                .put("label", laptop).put("platform", "windows").put("current", false).put("seenAt", now - 264000));
        rows.put(new org.json.JSONObject().put("id", "e3d8c606-9442-4e24-a7fd-8404cacb0ff5")
                .put("label", "工作室 MacBook").put("platform", "macos").put("current", false).put("seenAt", now - 3600000));
        return new org.json.JSONObject().put("serverTime", now).put("sessions", rows);
    }

    private static android.app.AlertDialog deviceDialog(MainActivity activity) {
        return (android.app.AlertDialog) field(field(page(activity), "loginDevices"), "dialog");
    }

    private void openLoginDevices(ActivityScenario<MainActivity> scenario, MobileAccountClient.Transport transport) {
        scenario.onActivity(AccountPageTest::enter);
        scenario.onActivity(activity -> waiting(activity, (url, body, token) -> {
            if (url.endsWith("/poll")) return accepted(300);
            assertEquals(ISSUED, token);
            if (url.endsWith("/me")) return testProfile().put("deviceLabel", "随身平板")
                    .put("avatar", "avatar-1").put("passwordSet", true);
            return transport.request(url, body, token);
        }));
        await(scenario, "原登录未确认", p -> field(p, "computers") != null);
        scenario.onActivity(activity -> {
            assertNull(field(page(activity), "loginDevices"));
            assertTrue(command(root(activity), "登录设备").performClick());
        });
    }

    private static boolean findDevices(MainActivity activity) {
        return activity.dispatchKeyShortcutEvent(new KeyEvent(0, 0, KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_F, 0, KeyEvent.META_CTRL_ON));
    }

    private static void checkSearchKeys(MainActivity activity, EditText search) {
        assertTrue(findDevices(activity));
        assertTrue(search.hasFocus());
        assertEquals(0, search.getSelectionStart());
        assertEquals(search.length(), search.getSelectionEnd());
        assertTrue(activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)));
        assertEquals("", search.getText().toString());
        assertSame(search, activity.getCurrentFocus());
    }

    @Test public void sessionSearchPreservesCurrentDeviceAndInvalidatesHiddenConfirmation() throws Exception {
        var reads = new AtomicInteger();
        var writes = new AtomicInteger();
        var input = new AtomicReference<EditText>();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            openLoginDevices(scenario, (url, body, token) -> {
                if (!url.endsWith("/sessions")) writes.incrementAndGet();
                else reads.incrementAndGet();
                var result = sessions("书房电脑");
                result.getJSONArray("sessions").put(new org.json.JSONObject()
                        .put("id", "c084edc1-1234-4111-8222-cc9362cd5031").put("label", "书房电脑")
                        .put("platform", "linux").put("current", false)
                        .put("seenAt", result.getLong("serverTime") - 4200000L));
                return result;
            });
            await(scenario, "未读到登录设备", p -> reads.get() == 1 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                Object sessions = field(page(activity), "loginDevices");
                var filter = (AccountDeviceFilter) field(sessions, "filter");
                var search = (EditText) field(filter, "search");
                input.set(search);
                assertEquals(View.VISIBLE, filter.view.getVisibility());
                search.setShowSoftInputOnFocus(false);
                assertTrue(search.requestFocus());
                search.setText("书房 WINDOWS");
                checkSearchKeys(activity, search);
                search.setText("书房 WINDOWS");
                assertNull(find(root(activity), "Linux"));
                assertTrue(action(root(activity), "退出登录").performClick());
                var obsolete = deviceDialog(activity);
                assertTrue(obsolete.isShowing());
                assertNull(page(activity).activeDeviceFilter());
                search.setText("书房 Ｌｉｎｕｘ");
                assertFalse(obsolete.isShowing());
                obsolete.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
                assertNull(find(root(activity), "Windows"));
                assertNotNull(find(root(activity), "Linux"));
                assertTrue(action(root(activity), "刷新").performClick());
            });
            await(scenario, "登录设备刷新未完成", p -> reads.get() == 2 && !(boolean) field(p, "busy"));
            capture("sessions-search");
            scenario.onActivity(activity -> {
                assertEquals(0, writes.get());
                assertTrue(input.get().hasFocus());
                assertNotNull(find(root(activity), "Linux"));
                assertNull(find(root(activity), "Windows"));
                input.get().setText(THIS_SESSION);
                assertNull(find(root(activity), L10n.tr("退出登录")));
                assertTrue(action(root(activity), "清除筛选").performClick());
                assertNotNull(action(root(activity), "当前设备"));
                assertNull(command(root(activity), "退出登录 随身平板 Android"));
                input.get().setText("书房");
                invoke(activity, "navigateBack");
                assertEquals(0, input.get().length());
                assertEquals(0, writes.get());
            });
        }
    }

    @Test public void loginDevicesOnlyRevokeTheConfirmedOtherSession() throws Exception {
        var reads = new AtomicInteger();
        var writes = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            openLoginDevices(scenario, (url, body, token) -> {
                if (url.endsWith("/sessions")) {
                    assertNull(body);
                    reads.incrementAndGet();
                    return sessions("书房电脑");
                }
                assertTrue(url.endsWith("/sessions/revoke"));
                writes.incrementAndGet();
                assertEquals(2, body.length());
                assertEquals(LAPTOP_SESSION, body.getString("id"));
                assertEquals("书房电脑", body.getString("expectedLabel"));
                return sessions(null);
            });
            await(scenario, "设备未显示", p -> reads.get() == 1 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                View root = root(activity);
                assertNotNull(action(root, "当前设备"));
                assertNotNull(find(root, "随身平板"));
                assertNotNull(find(root, "Android"));
                assertNotNull(find(root, "Windows"));
                assertNotNull(find(root, "macOS"));
                assertTrue(containsText(root, L10n.tr("最近活动")));
                assertNull(command(root, "退出登录 随身平板 Android"));
                assertNull(find(root, THIS_SESSION));
                assertNull(find(root, LAPTOP_SESSION));
                assertTrue(action(root, "刷新").performClick());
            });
            await(scenario, "手动刷新未完成", p -> reads.get() == 2 && !(boolean) field(p, "busy"));
            capture("sessions");
            scenario.onActivity(activity -> {
                assertTrue(action(root(activity), "退出登录").performClick());
                var dialog = deviceDialog(activity);
                assertTrue(dialog.isShowing());
                assertEquals(0, writes.get());
                dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick();
            });
            await(scenario, "取消应关闭确认框", p -> field(field(p, "loginDevices"), "dialog") == null);
            scenario.onActivity(activity -> {
                assertEquals(0, writes.get());
                assertTrue(action(root(activity), "退出登录").performClick());
                assertTrue(deviceDialog(activity).isShowing());
            });
            capture("sessions-confirm");
            scenario.onActivity(activity -> {
                var button = deviceDialog(activity).getButton(android.app.AlertDialog.BUTTON_POSITIVE);
                button.performClick();
                button.performClick();
            });
            await(scenario, "单台退出未完成", p -> writes.get() == 1 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                assertTrue(page(activity).hasProfile());
                assertNull(find(root(activity), "书房电脑"));
                assertNotNull(find(root(activity), "工作室 MacBook"));
                assertNotNull(action(root(activity), "当前设备"));
                assertNotNull(action(root(activity), "已退出该设备上的账号。"));
                assertEquals(2, reads.get());
                assertEquals(1, writes.get());
            });
            capture("sessions-revoked");
            scenario.onActivity(activity -> {
                invoke(activity, "navigateBack");
                assertNull(field(page(activity), "loginDevices"));
                assertTrue(page(activity).hasProfile());
                assertNotNull(command(root(activity), "登录设备"));
            });
            await(scenario, "个人中心未恢复", p -> field(p, "computers") != null && !(boolean) field(p, "busy"));
            capture("sessions-personal");
        }
    }

    @Test public void uncertainDeviceLogoutOnlyReadsAndUnsupportedServiceKeepsProfile() {
        var reads = new AtomicInteger();
        var writes = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            openLoginDevices(scenario, (url, body, token) -> {
                if (url.endsWith("/sessions")) {
                    assertNull(body);
                    return switch (reads.incrementAndGet()) {
                        case 1 -> sessions("书房电脑");
                        case 2 -> sessions("已改名");
                        case 3 -> throw new MobileAccountClient.Failure(503);
                        case 4 -> sessions(null);
                        case 5 -> throw new MobileAccountClient.Failure(404);
                        case 6 -> throw new MobileAccountClient.Failure(401);
                        default -> throw new AssertionError("出现多余的读请求");
                    };
                }
                assertTrue(url.endsWith("/sessions/revoke"));
                assertEquals(LAPTOP_SESSION, body.getString("id"));
                if (writes.incrementAndGet() == 1) {
                    assertEquals("书房电脑", body.getString("expectedLabel"));
                    throw new MobileAccountClient.Failure(409);
                }
                assertEquals("已改名", body.getString("expectedLabel"));
                throw new java.net.SocketTimeoutException();
            });
            await(scenario, "设备尚未显示", p -> reads.get() == 1 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                action(root(activity), "退出登录").performClick();
                deviceDialog(activity).getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            });
            await(scenario, "冲突后未自动重读", p -> reads.get() == 2 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                assertEquals(1, writes.get());
                assertNotNull(find(root(activity), "已改名"));
                assertNotNull(action(root(activity), "设备状态已变化，请核对最新列表。"));
                action(root(activity), "退出登录").performClick();
                deviceDialog(activity).getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            });
            await(scenario, "超时后未重读", p -> reads.get() == 3 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                assertEquals(2, writes.get());
                assertNull(find(root(activity), L10n.tr("退出登录")));
                assertTrue(containsText(root(activity), L10n.tr("未能确认退出结果，请核对设备列表。")));
                action(root(activity), "刷新").performClick();
            });
            await(scenario, "刷新未恢复", p -> reads.get() == 4 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                assertEquals(2, writes.get());
                assertNull(find(root(activity), "已改名"));
                assertNotNull(action(root(activity), "未能确认退出结果，请核对设备列表。"));
                action(root(activity), "刷新").performClick();
            });
            await(scenario, "未处理旧服务", p -> reads.get() == 5 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                assertTrue(page(activity).hasProfile());
                assertNotNull(action(root(activity), "当前服务暂不支持此操作。"));
                action(root(activity), "刷新").performClick();
            });
            await(scenario, "401 后仍保留登录", p -> field(p, "token") == null);
            scenario.onActivity(activity -> {
                assertNull(field(page(activity), "loginDevices"));
                assertNotNull(field(page(activity), "password"));
                assertEquals(2, writes.get());
            });
        }
    }

    @Test public void leavingDeviceListIgnoresLateRepliesAndClosesOldDialogs() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var reads = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            openLoginDevices(scenario, (url, body, token) -> {
                assertTrue(url.endsWith("/sessions"));
                if (reads.incrementAndGet() == 1) return sessions("书房电脑");
                started.countDown();
                try { assertTrue(release.await(8, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new java.io.IOException(e); }
                return sessions("旧页面设备");
            });
            await(scenario, "设备尚未显示", p -> reads.get() == 1 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                action(root(activity), "退出登录").performClick();
                var dialog = deviceDialog(activity);
                page(activity).foreground(false);
                assertFalse(dialog.isShowing());
                page(activity).foreground(true);
            });
            assertTrue(started.await(8, TimeUnit.SECONDS));
            scenario.onActivity(activity -> {
                invoke(activity, "navigateBack");
                release.countDown();
                assertNull(field(page(activity), "loginDevices"));
            });
            await(scenario, "返回后个人中心未恢复", p -> field(p, "computers") != null && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                assertNull(find(root(activity), "旧页面设备"));
                assertTrue(page(activity).hasProfile());
                assertNotNull(command(root(activity), "登录设备"));
            });
        } finally { release.countDown(); }
    }

    @Test public void expiringDuringSettingsClearsPreviousAccountName() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> waiting(activity, (url, body, token) -> {
                if (url.endsWith("/poll")) return accepted(300);
                assertTrue(url.endsWith("/me"));
                return testProfile();
            }));
            await(scenario, "账号资料未显示", p -> p.hasProfile());
            scenario.onActivity(activity -> {
                invoke(activity, "navigateBack");
                assertEquals("settings", field(activity, "page"));
                assertNotNull(find(root(activity), "一川"));
                var account = page(activity);
                assign(account, "expiresAt", SystemClock.elapsedRealtime() - 1);
                invoke(account, "tick");
                assertNull(find(root(activity), "一川"));
                assertNotNull(find(root(activity), L10n.tr("登录账号")));
                assertFalse(account.hasProfile());
            });
        }
    }

    @Test public void selectingAccountComputerRespectsWatchModeAndLeavesTheCodeDraftIntact() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                var privacy = (Dialog) field(activity, "privacyDialog");
                action(privacy.getWindow().getDecorView(), "暂不同意").performClick();
                ((EditText) field(activity, "remote")).setText("123456789");
                assertTrue(command(root(activity), "添加设备").performClick());
                View sheet = ((Dialog) field(activity, "quickSheet")).getWindow().getDecorView();
                var watch = (android.widget.RadioButton) action(sheet, "仅观看");
                watch.performClick();
                assertTrue(watch.isChecked());
                action(sheet, "我的电脑").performClick();
                assertEquals("account", field(activity, "page"));
                assertEquals(true, field(activity, "connectViewOnly"));
                invoke(activity, "navigateBack");
                assertTrue(command(root(activity), "仅观看").isSelected());
                assertEquals("123 456 789", ((EditText) field(activity, "remote")).getText().toString());
                assertNull(field(activity, "session"));
                assertNull(field(activity, "signaling"));
            });
        }
    }

    @Test public void previousLogoutFailureCannotDestroyTheNextLoginForm() throws Exception {
        var release = new CountDownLatch(1);
        var nextLogin = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> waiting(activity, (url, body, token) -> {
                if (url.endsWith("/poll")) return accepted(300);
                if (url.endsWith("/me")) return testProfile();
                if (url.endsWith("/logout")) {
                    assertEquals(ISSUED, token);
                    try { assertTrue(release.await(8, TimeUnit.SECONDS)); }
                    catch (InterruptedException e) { throw new java.io.IOException(e); }
                    throw new MobileAccountClient.Failure(503);
                }
                assertTrue(url.endsWith("/password/login"));
                assertNull(token);
                nextLogin.incrementAndGet();
                throw new MobileAccountClient.Failure(400);
            }));
            await(scenario, "原账号尚未登录", p -> field(p, "computers") != null);
            scenario.onActivity(activity -> {
                var account = page(activity);
                invoke(account, "signOut");
                ((EditText) field(account, "mailAddress")).setText("87654321");
                ((EditText) field(account, "password")).setText("second-login");
                assertTrue(action(root(activity), "登录").performClick());
                assertTrue((boolean) field(account, "busy"));
                release.countDown();
            });
            await(scenario, "新登录未处理完", p -> nextLogin.get() == 1 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                var account = page(activity);
                assertFalse(account.hasProfile());
                assertEquals("87654321", ((EditText) field(account, "mailAddress")).getText().toString());
                assertEquals("", ((EditText) field(account, "password")).getText().toString());
                assertTrue(action(root(activity), "登录").isEnabled());
                assertTrue(action(root(activity), "账号或密码错误").isShown());
            });
        } finally { release.countDown(); }
    }

    @Test public void conflictingAvatarRefreshesBeforeSavingOnlyTheLocalDeviceDraft() throws Exception {
        String oldRevision = "a".repeat(64), latestRevision = "b".repeat(64);
        var data = new AtomicReference<>(testProfile().put("avatar", "avatar-1")
                .put("avatarRevision", oldRevision).put("deviceLabel", "随身平板"));
        var writes = new AtomicInteger();
        var failRefresh = new AtomicBoolean();
        var releaseSave = new CountDownLatch(1);
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> waiting(activity, (url, body, token) -> {
                if (url.endsWith("/poll")) return accepted(300);
                assertEquals(ISSUED, token);
                if (url.endsWith("/me")) {
                    if (failRefresh.getAndSet(false)) throw new MobileAccountClient.Failure(503);
                    return data.get();
                }
                assertTrue(url.endsWith("/profile"));
                assertEquals("通勤平板", body.getString("deviceLabel"));
                if (writes.incrementAndGet() == 1) {
                    assertEquals("avatar-4", body.getString("avatar"));
                    assertEquals(oldRevision, body.getString("expectedAvatarRevision"));
                    data.set(testProfile().put("nickname", "新昵称").put("avatar", "avatar-6")
                            .put("avatarRevision", latestRevision).put("deviceLabel", "随身平板"));
                    failRefresh.set(true);
                    throw MobileAccountClient.Failure.mail(409, null,
                            new org.json.JSONObject().put("error", "profile_changed"));
                }
                assertFalse(body.has("avatar"));
                assertFalse(body.has("expectedAvatarRevision"));
                assertEquals("新昵称", body.getString("nickname"));
                assertEquals("新昵称", body.getString("expectedNickname"));
                assertEquals("随身平板", body.getString("expectedDeviceLabel"));
                try { assertTrue(releaseSave.await(8, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new java.io.IOException(e); }
                return data.get().put("deviceLabel", "通勤平板");
            }));
            await(scenario, "等待账号资料", p -> field(p, "computers") != null);
            scenario.onActivity(activity -> {
                invoke(activity, "navigateBack");
                invoke(activity, "navigateBack");
                assertTrue(command(root(activity), "个人页签").performClick());
                action(root(activity), "编辑资料").performClick();
                Object editor = field(page(activity), "editor");
                ((EditText) field(editor, "label")).setText("通勤平板");
                ((LinearLayout) field(editor, "presets")).getChildAt(3).performClick();
                action(root(activity), "保存修改").performClick();
            });
            await(scenario, "冲突后未进入刷新状态", p -> writes.get() == 1 && !(boolean) field(p, "busy")
                    && field(p, "editor") != null && (boolean) field(field(p, "editor"), "needsRefresh"));
            scenario.onActivity(activity -> {
                assertEquals(1, writes.get());
                assertTrue(action(root(activity), "刷新").performClick());
            });
            await(scenario, "未获取其他设备刚保存的头像", p -> p.profileAvatar().equals("avatar-6"));
            scenario.onActivity(activity -> {
                Object editor = field(page(activity), "editor");
                assertEquals("新昵称", ((EditText) field(editor, "nickname")).getText().toString());
                assertEquals("通勤平板", ((EditText) field(editor, "label")).getText().toString());
                assertEquals("avatar-6", field(editor, "avatar"));
                assertEquals(1, writes.get());
                assertTrue(action(root(activity), "保存修改").performClick());
                // 模拟点击保存后立即返回，成功回执仍应更新同一账号的个人页。
                invoke(activity, "navigateBack");
                assertEquals("home", field(activity, "page"));
                releaseSave.countDown();
            });
            await(scenario, "保存完成后个人页仍显示旧设备名", p -> "通勤平板".equals(p.profileDetail()));
            scenario.onActivity(activity -> {
                assertNotNull(find(root(activity), "通勤平板"));
                assertNotNull(find(root(activity), "新昵称"));
                assertEquals(2, writes.get());
            });
        } finally { releaseSave.countDown(); }
    }

    @Test public void tappingDuringDirectoryRefreshRechecksTargetBeforeResolution() {
        String preset = NativeSession.publicServerPreset();
        assumeTrue(DeviceCode.hasPreset(preset));
        var reads = new AtomicInteger();
        var resolved = new AtomicInteger();
        String device = "12345678-1234-1234-1234-123456789abc";
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> waiting(activity, (url, body, token) -> {
                if (url.endsWith("/poll")) return accepted(300);
                return testProfile();
            }));
            await(scenario, "等待设备列表", p -> field(p, "computers") != null);
            scenario.onActivity(activity -> {
                int split = preset.indexOf(':');
                assign(activity, "host", preset.substring(0, split));
                assign(activity, "port", Integer.parseInt(preset.substring(split + 1)));
                assign(activity, "localIdentity", "123456789");
                var account = page(activity);
                assign(account, "api", new MobileAccountClient("https://example.test", (url, body, token) -> {
                    assertEquals(ISSUED, token);
                    if (url.endsWith("/computers/resolve")) {
                        assertEquals(device, body.getString("id"));
                        resolved.incrementAndGet();
                        return new org.json.JSONObject().put("peer", "123456789");
                    }
                    assertTrue(url.endsWith("/computers"));
                    int number = reads.incrementAndGet();
                    var row = new org.json.JSONObject().put("id", device).put("label", number < 2 ? "书房" : "已改名")
                            .put("platform", "windows").put("state", "online").put("self", false)
                            .put("validUntil", 60000).put("reportedAt", 10000);
                    return new org.json.JSONObject().put("serverTime", 10000)
                            .put("computers", new org.json.JSONArray().put(row));
                }));
                assign(account, "computers", java.util.Collections.singletonList(
                        new MobileAccountClient.Computer(device, "书房", "windows", "online", 15000L, 0L)));
                assign(account, "directoryReadAt", SystemClock.elapsedRealtime());
                invoke(account, "render");
                invoke(account, "refreshComputers");
                assertTrue(action(root(activity), "连接").performClick());
            });
            await(scenario, "刷新过程中点击连接被丢弃", p -> resolved.get() == 1 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                assertNull(field(activity, "passwordDialog"));
                assertEquals("account", field(activity, "page"));
                invoke(page(activity), "refreshComputers");
                assertTrue(action(root(activity), "连接").performClick());
            });
            await(scenario, "新列表未生效", p -> reads.get() == 2 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                assertNotNull(find(root(activity), "已改名"));
                assertEquals(1, resolved.get());
                assertNull(field(activity, "passwordDialog"));
                assign(activity, "host", "");
                assign(activity, "localIdentity", "");
            });
        }
    }

    private void openTestDirectory(ActivityScenario<MainActivity> scenario) {
        scenario.onActivity(AccountPageTest::enter);
        scenario.onActivity(activity -> waiting(activity, (url, body, token) -> {
            if (url.endsWith("/poll")) return accepted(300);
            assertTrue(url.endsWith("/me"));
            return testProfile();
        }));
        await(scenario, "账号与目录未就绪", p -> field(p, "computers") != null && !(boolean) field(p, "busy"));
    }

    @Test public void accountFiltersSurviveSyncAndDisappearWithTheSession() throws Exception {
        var reads = new AtomicInteger();
        var input = new AtomicReference<EditText>();
        var button = new AtomicReference<TextView>();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            openTestDirectory(scenario);
            scenario.onActivity(activity -> {
                var page = page(activity);
                assign(page, "api", new MobileAccountClient("https://example.test", (url, body, token) -> {
                    if (url.endsWith("/logout")) return new org.json.JSONObject();
                    assertTrue(url.endsWith("/computers"));
                    assertEquals(ISSUED, token);
                    int count = reads.incrementAndGet() == 1 ? 4 : 2;
                    return sampleDirectory(count);
                }));
                invoke(page, "refreshComputers");
            });
            await(scenario, "首次同步失败", p -> reads.get() == 1 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                var directory = (AccountComputerList) field(page(activity), "directory");
                var filter = (AccountDeviceFilter) field(directory, "filter");
                var search = (EditText) field(filter, "search");
                input.set(search);
                assertEquals(View.VISIBLE, filter.view.getVisibility());
                assertFalse(search.isSaveEnabled());
                assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO, search.getImportantForAutofill());
                assertNotNull(find(directory.view, "工作室"));
                search.setShowSoftInputOnFocus(false);
                assertTrue(search.requestFocus());
                search.setText("书房 Ｗｉｎ");
                search.setSelection(2);
                assertNotNull(find(directory.view, "书房备用"));
                assertNull(find(directory.view, "工作室"));
                action(directory.view, "只看在线").performClick();
                assertTrue(filter.onlyOnline());
                assertNull(find(directory.view, "书房备用"));
                button.set(action(directory.view, "连接"));
                assertTrue(action(directory.view, "刷新").performClick());
            });
            await(scenario, "查询期间未完成同步", p -> reads.get() == 2 && !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> {
                var directory = (AccountComputerList) field(page(activity), "directory");
                var filter = (AccountDeviceFilter) field(directory, "filter");
                assertSame(input.get(), field(filter, "search"));
                assertTrue(input.get().hasFocus());
                assertEquals(2, input.get().getSelectionStart());
                assertTrue(filter.onlyOnline());
                assertSame(button.get(), action(directory.view, "连接"));
                assertNull(find(directory.view, "书房备用"));
                assertNotNull(find(directory.view, "书房主机"));
                if (directory.view.getParent() instanceof View screen
                        && screen.getParent() instanceof android.widget.ScrollView scroll)
                    scroll.scrollTo(0, directory.view.getTop());
            });
            capture("computers");
            scenario.onActivity(activity -> {
                checkSearchKeys(activity, input.get());
                var directory = (AccountComputerList) field(page(activity), "directory");
                assertTrue(directory.deviceFilter().onlyOnline());
                assertNull(find(directory.view, "书房备用"));
                input.get().setText("12345678-1234");
                assertNull(find(root(activity), L10n.tr("连接")));
                assertTrue(action(root(activity), "清除筛选").performClick());
                assertNotNull(find(root(activity), "书房备用"));
                input.get().setText("书房");
                assertEquals(2, reads.get());
                confirmSignOut(activity);
            });
            await(scenario, "账号未退出", p -> !p.hasProfile());
            scenario.onActivity(activity -> {
                assertNull(field(page(activity), "directory"));
                assertEquals(0, input.get().length());
                assertNull(find(root(activity), "书房主机"));
            });
        }
    }

    @Test public void expiringComputerLosesConnectWhileDirectoryIsStillLoading() throws Exception {
        var release = new CountDownLatch(1);
        var reads = new AtomicInteger();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            openTestDirectory(scenario);
            scenario.onActivity(activity -> {
                var page = page(activity);
                assign(page, "api", new MobileAccountClient("https://example.test", (url, body, token) -> {
                    assertTrue(url.endsWith("/computers"));
                    reads.incrementAndGet();
                    try { assertTrue(release.await(12, TimeUnit.SECONDS)); }
                    catch (InterruptedException e) { throw new java.io.IOException(e); }
                    return new org.json.JSONObject().put("serverTime", 10000L)
                            .put("computers", new org.json.JSONArray());
                }));
                assign(page, "computers", java.util.Collections.singletonList(
                        new MobileAccountClient.Computer("a", "短期在线", "windows", "online", 1200L, 0L)));
                assign(page, "directoryReadAt", SystemClock.elapsedRealtime());
                invoke(page, "render");
                assertNotNull(action(root(activity), "连接"));
                invoke(page, "refreshComputers");
            });
            try {
                await(scenario, "在途期间未撤下过期按钮", p -> reads.get() == 1 && (boolean) field(p, "busy")
                        && ((AccountComputerList) field(p, "directory")).nextExpiry() == Long.MAX_VALUE);
                scenario.onActivity(activity -> {
                    assertNull(find(root(activity), L10n.tr("连接")));
                    assertNotNull(find(root(activity), "Windows  ·  " + L10n.tr("等待刷新")));
                    assertFalse(action(root(activity), "刷新").isEnabled());
                    assertEquals(1, reads.get());
                });
            } finally { release.countDown(); }
            await(scenario, "刷新未完成", p -> !(boolean) field(p, "busy"));
            scenario.onActivity(activity -> assertTrue(action(root(activity), "刷新").isEnabled()));
        } finally { release.countDown(); }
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
                confirmSignOut(activity);
            });
            await(scenario, "未清除目录", p -> !p.hasProfile());
            scenario.onActivity(activity -> {
                var page = page(activity);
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
                assertNull(find(root(activity), L10n.tr("账号服务地址")));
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
                assertNull(find(root(activity), L10n.tr("账号服务地址")));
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
                confirmSignOut(activity);
            });
            await(scenario, "未清除设备信息", p -> !p.hasProfile());
            scenario.onActivity(activity -> {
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
                assertNull(find(root(activity), L10n.tr("账号服务地址")));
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

    @Test public void optionalDeviceNameIsValidatedBeforeNetworkConsent() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(AccountPageTest::enter);
            scenario.onActivity(activity -> {
                AccountPage page = page(activity);
                EditText name = (EditText) field(page, "deviceName");
                assertFalse(name.isSaveEnabled());
                assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO, name.getImportantForAutofill());
                assertEquals(EditorInfo.IME_ACTION_GO, name.getImeOptions() & EditorInfo.IME_MASK_ACTION);
                for (String invalid : new String[]{"　", "别\u202e名", "abcdefghijklmnopqrstuvwxyz"}) {
                    name.setText(invalid);
                    name.onEditorAction(EditorInfo.IME_ACTION_GO);
                    assertNotNull(name.getError());
                    assertNull(field(page, "api"));
                    assertFalse(activity.hasNetworkConsent());
                    assertTrue(account.getAll().isEmpty());
                }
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
                assertThrows(IllegalArgumentException.class, () -> new MobileAccountClient("http://example.test"));
                assertNull(find(root(activity), L10n.tr("账号服务地址")));
                assertNull(field(page(activity), "api"));
                assertTrue(action(root(activity), "获取设备码").performClick());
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
            var homeEntry = (EditText) field(activity, "remote");
            if (L10n.tr("设备码").equals("设备码") && activity.getResources().getConfiguration().fontScale <= 1.15f
                    && activity.getResources().getConfiguration().screenWidthDp >= 320) {
                int width = homeEntry.getWidth() - homeEntry.getCompoundPaddingLeft() - homeEntry.getCompoundPaddingRight();
                assertTrue("设备码提示应完整显示", android.text.Layout.getDesiredWidth(homeEntry.getHint(), homeEntry.getPaint()) <= width);
            }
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
            assertTrue(action(root(activity), "验证码注册").performClick());
            assertTrue(action(root(activity), "验证码登录").isSelected());
            assertTrue(action(root(activity), "登录 / 注册").isClickable());
            assertFalse(activity.hasNetworkConsent());
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        capture("otp");
        scenario.onActivity(activity -> {
            var page = page(activity);
            var code = (EditText) field(page, "verificationCode");
            var send = (TextView) field(page, "sendCode");
            int gap = Math.round(activity.getResources().getDisplayMetrics().density * 10);
            if (((LinearLayout) code.getParent()).getOrientation() == LinearLayout.VERTICAL) {
                assertTrue(code.getBottom() + gap <= send.getTop());
                assertEquals(code.getWidth(), send.getWidth());
            } else {
                assertTrue(code.getRight() + gap <= send.getLeft() || send.getRight() + gap <= code.getLeft());
            }
            assertTrue(code.getWidth() - code.getPaddingStart() - code.getPaddingEnd()
                    >= code.getPaint().measureText("000000"));
            assertTrue(action(root(activity), "设备码登录").performClick());
            assertTrue(action(root(activity), "获取设备码").isClickable());
            assertFalse(activity.hasNetworkConsent());
        });
        capture("device-login");
        scenario.onActivity(activity -> {
            invoke(activity, "navigateBack");
            assertTrue(command(root(activity), "仅观看").isSelected());
            assertEquals("123 456 789", ((EditText) field(activity, "remote")).getText().toString());
            invoke(activity, "settings");
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        capture("settings");
        scenario.onActivity(activity -> {
            View item = TestViews.clickableRow(action(root(activity), "账号中心"));
            assertTrue(item.isClickable());
            assertTrue(item.isFocusable());
            assertTrue(item.getHeight() >= Math.round(48 * activity.getResources().getDisplayMetrics().density));
            assertTrue(item.performClick());
            assertEquals("account", field(activity, "page"));
            assertFalse(settings.getBoolean("networkConsent", true));
            assertNotNull(field(page(activity), "mailAddress"));
            assertNull(find(root(activity), L10n.tr("账号服务地址")));
        });
    }

    @Test public void emptyStateFitsNarrowWindowAndPlatformNamesStayVisible() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                MobileUi ui = new MobileUi(activity);
                var empty = ui.column();
                new WorkspaceViews(ui).empty(empty, "还没有连接记录", "成功连接后，这里会显示最近的远程设备。");
                int exact = View.MeasureSpec.EXACTLY;
                int width = View.MeasureSpec.makeMeasureSpec(ui.dp(280), exact);
                empty.measure(width, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                empty.layout(0, 0, ui.dp(280), empty.getMeasuredHeight());
                var panel = (LinearLayout) empty.getChildAt(0);
                assertEquals(3, panel.getChildCount());
                assertTrue(panel.getChildAt(0).getBottom() <= panel.getChildAt(1).getTop());
                assertTrue(panel.getChildAt(2).getBottom() <= panel.getHeight());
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

    @Test public void settingsKeepLongTitlesAndValuesReadableInBothDirections() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                var ui = new MobileUi(activity);
                for (int direction : new int[]{View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL}) {
                    var label = ui.text("Datenschutz und Autorisierung", 16, false);
                    var summary = ui.text("Nicht autorisiert", 14, false);
                    var row = ui.valueRow(label, summary, ui.icon("next", MobileUi.SECONDARY), 16);
                    var holder = row.view();
                    holder.setLayoutDirection(direction);
                    int width = ui.dp(244);
                    holder.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                    holder.layout(0, 0, width, holder.getMeasuredHeight());
                    var labels = (LinearLayout) label.getParent();
                    assertEquals(LinearLayout.VERTICAL, labels.getOrientation());
                    assertTrue(label.getBottom() < summary.getTop());
                    assertTrue(row.arrow().getLeft() >= labels.getRight() || row.arrow().getRight() <= labels.getLeft());
                    assertEquals(direction == View.LAYOUT_DIRECTION_RTL, row.arrow().getLeft() < labels.getLeft());
                    for (TextView text : new TextView[]{label, summary}) {
                        assertTrue(text.getWidth() > 0);
                        for (int i = 0; i < text.getLayout().getLineCount(); ++i)
                            assertEquals(0, text.getLayout().getEllipsisCount(i));
                    }
                    label.setText("A");
                    summary.setText("B");
                    holder.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                    holder.layout(0, 0, width, holder.getMeasuredHeight());
                    assertEquals("标签变短应恢复并排，方向 " + direction + "，可用宽 " + labels.getWidth()
                            + "，标题宽 " + label.getWidth() + "，摘要宽 " + summary.getWidth(),
                            LinearLayout.HORIZONTAL, labels.getOrientation());
                    assertTrue(label.getRight() <= summary.getLeft() || summary.getRight() <= label.getLeft());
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
                for (String key : new String[]{"deviceName"}) {
                    EditText input = (EditText) field(page(activity), key);
                    assertTrue(input.getHeight() >= touch);
                    assertFalse(input.getContentDescription().toString().isEmpty());
                    assertTrue(input.getBackground().isStateful());
                }
                for (String label : new String[]{"获取设备码", "密码登录", "验证码登录", "设备码登录"}) {
                    TextView item = action(screen, label);
                    assertTrue(label, item.getHeight() >= touch);
                    assertTrue(label, item.getWidth() >= touch);
                    assertTrue(label, item.isFocusable() && item.isClickable());
                    if (!label.equals("获取设备码")) {
                        assertSame(item, command(screen, label));
                        var tabs = (LinearLayout) item.getParent();
                        assertNotNull(label, item.getLayout());
                        if (tabs.getOrientation() == LinearLayout.HORIZONTAL)
                            assertEquals(label, 1, item.getLayout().getLineCount());
                        for (int i = 0; i < item.getLayout().getLineCount(); i++)
                            assertEquals(label, 0, item.getLayout().getEllipsisCount(i));
                    }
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
            scenario.onActivity(activity -> action(root(activity), "验证码登录").performClick());
            // 沿用联测输出文件名，换成登录方式切换后的空白验证码表单。
            capture("checked");
            scenario.onActivity(activity -> {
                showAdvanced(activity);
                start(activity, origin);
                assertFalse(activity.hasNetworkConsent());
                assertNull(field(page(activity), "challenge"));
                assertTrue(account.getAll().isEmpty());
            });
            scenario.onActivity(activity -> {
                Dialog dialog = (Dialog) field(activity, "privacyDialog");
                assertNotNull(dialog);
                View decor = dialog.getWindow().getDecorView();
                action(decor, "我已阅读并同意《隐私政策》").performClick();
                action(decor, "同意并继续").performClick();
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
                assertNull(find(root(activity), L10n.tr("账号服务地址")));
                assertEquals("", ((EditText) field(page(activity), "mailAddress")).getText().toString());
                showAdvanced(activity);
                assertNull(find(root(activity), L10n.tr("账号服务地址")));
            });
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(original);
        }
    }
}
