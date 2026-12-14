package cn.crossdesk.mobile;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** 只在用户主动进入并确认后联网。验证码和微信授权由系统浏览器处理。 */
final class AccountPage {
    private enum Action { START, CHECK, OPEN }

    private final MainActivity host;
    private final MobileUi ui;
    private final SharedPreferences preferences;
    private final Runnable back;
    private final Consumer<Runnable> withConsent;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable timer = this::tick;
    private LinearLayout screen;
    private TextView detail;
    private EditText address;
    private EditText deviceName;
    private String deviceDraft = "";
    private MobileAccountClient api;
    private MobileAccountClient.Profile profile;
    private MobileAccountClient.LoginMethods checked;
    private MobileAccountClient.Challenge challenge;
    private String token;
    private long expiresAt, nextCheck, retryAt;
    // 首次资料核对前只使用确认期限，成功后切换到从领取请求开始计算的固定会话期限。
    private long confirmedExpiresAt;
    private int firstReadDelay = 5;
    private int generation;
    private boolean foreground = true, destroyed, busy;
    private String note = "";

    AccountPage(MainActivity host, MobileUi ui, Runnable back, Consumer<Runnable> withConsent) {
        this.host = host;
        this.ui = ui;
        this.back = back;
        this.withConsent = withConsent;
        preferences = host.getSharedPreferences("qianlimu-account", Context.MODE_PRIVATE);
    }

    void show() {
        screen = host.formPage("account", L10n.tr("账号中心"), this::leave);
        if (expireIfNeeded()) return;
        nextCheck = retryAt;
        render();
        schedule();
    }

    private void render() {
        if (screen == null || destroyed) return;
        screen.removeAllViews();
        LinearLayout header = host.section(screen, "");
        ui.card(header, 17);
        LinearLayout heading = ui.row();
        heading.addView(ui.brand(), ui.size(42, 42));
        LinearLayout identity = ui.column();
        identity.setPadding(ui.dp(13), 0, 0, 0);
        String title = profile != null ? profile.nickname() : challenge != null
                ? L10n.tr("设备码") : host.getString(R.string.app_name);
        TextView name = ui.text(title, 20, true);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        identity.addView(name);
        if (profile != null) {
            TextView id = ui.text("ID   " + profile.userId(), 13, false);
            id.setTextColor(MobileUi.SECONDARY);
            id.setTextDirection(View.TEXT_DIRECTION_LTR);
            identity.addView(id);
            // 仅用系统时间展示本地日期。会话有效性仍由包含休眠时间的单调时钟判断。
            long left = Math.max(0L, expiresAt - SystemClock.elapsedRealtime());
            var end = new java.util.Date(System.currentTimeMillis() + left);
            var expiry = ui.text(L10n.tr("登录有效至") + "  "
                    + android.text.format.DateFormat.getDateFormat(host).format(end) + " "
                    + android.text.format.DateFormat.getTimeFormat(host).format(end), 12, false);
            expiry.setTextColor(0xFF3A567D);
            expiry.setPadding(0, ui.dp(3), 0, 0);
            expiry.setSaveEnabled(false);
            identity.addView(expiry);
        }
        heading.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(ui.illustratedHeading(heading), ui.size(-1, -2));
        LinearLayout card = ui.column();
        card.setPadding(ui.dp(18), ui.dp(14), ui.dp(18), ui.dp(16));
        header.addView(card, ui.size(-1, -2));
        TextView intro = ui.text(profile != null ? L10n.tr("已登录千里目。账号登录不会授予远程控制权限。")
                : token != null ? L10n.tr("正在确认登录…")
                : challenge == null ? L10n.tr("登录后可以管理设备。局域网直连无需登录。")
                : L10n.tr("在浏览器中输入设备码，核对后确认登录。请勿转发。"), 14, false);
        intro.setTextColor(MobileUi.SECONDARY);
        intro.setGravity(Gravity.START);
        intro.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_BALANCED);
        intro.setLineSpacing(ui.dp(5), 1);
        card.addView(intro);
        if (profile != null && !profile.deviceLabel().isEmpty()) {
            ui.gap(card, 14);
            LinearLayout registered = ui.column();
            registered.setBackground(ui.background(0xFFEEF4FF, 10));
            registered.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
            TextView deviceTitle = ui.text(L10n.tr("设备名称"), 13, false);
            deviceTitle.setTextColor(0xFF465F86);
            registered.addView(deviceTitle);
            TextView registeredName = ui.text(profile.deviceLabel(), 16, true);
            registeredName.setTextColor(0xFF254B83);
            registeredName.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
            registeredName.setSaveEnabled(false);
            registeredName.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            registeredName.setPadding(0, ui.dp(3), 0, 0);
            registered.addView(registeredName, ui.size(-1, -2));
            card.addView(registered, ui.size(-1, -2));
        }
        detail = null;
        if (challenge != null) {
            ui.gap(card, 18);
            LinearLayout codeBox = ui.column();
            codeBox.setBackground(ui.background(0xFFEEF4FF, 12));
            codeBox.setPadding(ui.dp(10), ui.dp(11), ui.dp(10), ui.dp(15));
            TextView code = ui.text(challenge.code(), 28, true);
            code.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            code.setContentDescription(L10n.tr("设备码") + " " + challenge.code().replace("-", " ").replaceAll(".", "$0 "));
            code.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            code.setSaveEnabled(false);
            code.setGravity(Gravity.CENTER);
            code.setTextColor(0xFF124DBD);
            code.setLetterSpacing(0.09f);
            code.setTextDirection(View.TEXT_DIRECTION_LTR);
            code.setSingleLine();
            code.setAutoSizeTextTypeUniformWithConfiguration(14, 28, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            codeBox.addView(code, ui.size(-1, 46));
            detail = ui.text("", 13, false);
            detail.setGravity(Gravity.CENTER);
            detail.setTextColor(0xFF3A567D);
            codeBox.addView(detail, ui.size(-1, -2));
            if (!deviceDraft.isEmpty()) {
                TextView requestName = ui.text(deviceDraft, 14, true);
                requestName.setGravity(Gravity.CENTER);
                requestName.setTextColor(0xFF254B83);
                requestName.setPadding(0, ui.dp(8), 0, 0);
                codeBox.addView(requestName, ui.size(-1, -2));
            }
            card.addView(codeBox, ui.size(-1, -2));
            showTime();
        } else if (confirmedExpiresAt != 0) {
            detail = ui.text("", 13, true);
            detail.setPadding(0, ui.dp(10), 0, 0);
            detail.setTextColor(0xFF254B83);
            card.addView(detail, ui.size(-1, -2));
            showTime();
        }

        TextView label = ui.text(L10n.tr("账号服务地址"), 14, true);
        if (token == null && challenge == null && !busy) {
            ui.gap(screen, 10);
            LinearLayout line = ui.row();
            label.setPadding(ui.dp(4), 0, ui.dp(4), 0);
            line.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            TextView check = ui.action(L10n.tr("检查服务"), MobileUi.BLUE, () -> begin(Action.CHECK));
            check.setTextSize(14);
            check.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            check.setPadding(ui.dp(4), 0, ui.dp(4), 0);
            line.addView(check, new LinearLayout.LayoutParams(0, -2, 1));
            screen.addView(line, ui.size(-1, -2));
        } else {
            label.setPadding(ui.dp(4), ui.dp(22), 0, ui.dp(9));
            screen.addView(label);
        }
        String server = api == null ? preferences.getString("origin", "") : api.origin();
        if (token == null && challenge == null && !busy) {
            address = inputField(label, server, "https://", InputType.TYPE_TEXT_VARIATION_URI);
            address.setFilters(new InputFilter[]{new InputFilter.LengthFilter(270)});
            address.setTextDirection(View.TEXT_DIRECTION_LTR);
            final TextView methods = checked == null ? null : ui.text(methodText(checked), 14, false);
            if (methods != null) {
                methods.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
                boolean notice = checked == MobileAccountClient.LoginMethods.PREVIEW
                        || checked == MobileAccountClient.LoginMethods.DISABLED;
                methods.setTextColor(notice ? 0xFF924718 : 0xFF184AC6);
                methods.setPadding(ui.dp(4), ui.dp(10), ui.dp(4), 0);
                screen.addView(methods, ui.size(-1, -2));
            }
            TextView nameLabel = ui.text(L10n.tr("设备名称（可选）"), 14, true);
            nameLabel.setPadding(ui.dp(4), ui.dp(16), 0, ui.dp(9));
            screen.addView(nameLabel);
            deviceName = inputField(nameLabel, deviceDraft, L10n.tr("留空使用平台名称"), InputType.TYPE_TEXT_VARIATION_NORMAL);
            final EditText source = address;
            address.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable value) {
                    if (address != source) return;
                    checked = null;
                    if (methods != null) methods.setVisibility(View.GONE);
                    // 编辑服务地址时禁止把为原站点填写的名称发给新站点。
                    deviceDraft = "";
                    deviceName.setText("");
                }
            });
        } else {
            address = deviceName = null;
            TextView current = ui.text(server, 15, true);
            current.setTextDirection(View.TEXT_DIRECTION_LTR);
            current.setTextColor(MobileUi.SECONDARY);
            current.setPadding(ui.dp(14), ui.dp(13), ui.dp(14), ui.dp(13));
            ui.card(current, 12);
            screen.addView(current, ui.size(-1, -2));
        }
        ui.gap(screen, 20);
        if (token == null && challenge == null) {
            TextView start = ui.primary(L10n.tr(busy ? "正在连接账号服务…" : "获取设备码"), this::start);
            start.setEnabled(!busy);
            start.setAlpha(busy ? .72f : 1f);
            screen.addView(start, ui.size(-1, 50));
            if (!busy) screen.addView(ui.action(L10n.tr("打开账号中心"), MobileUi.BLUE, () -> begin(Action.OPEN)));
        } else {
            screen.addView(ui.primary(L10n.tr(challenge == null ? "打开账号中心" : "前往浏览器确认"), this::browser),
                    ui.size(-1, 50));
            screen.addView(ui.action(L10n.tr(challenge == null ? "退出登录" : "取消"), MobileUi.RED, this::signOut));
        }
        if (!note.isEmpty()) {
            ui.gap(screen, 12);
            TextView alert = ui.text(note, 14, false);
            alert.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            alert.setTextColor(0xFF924718);
            alert.setBackground(ui.background(0xFFFFF4E3, 10));
            alert.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
            alert.setLineSpacing(ui.dp(3), 1);
            screen.addView(alert, ui.size(-1, -2));
        }
    }

    private EditText inputField(TextView title, String value, String hint, int variation) {
        EditText field = new EditText(host);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | variation | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setSaveEnabled(false);
        field.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setOnEditorActionListener((input, action, event) -> {
            if (action != EditorInfo.IME_ACTION_GO) return false;
            start();
            return true;
        });
        field.setContentDescription(title.getText());
        field.setText(value);
        field.setHint(hint);
        field.setTextSize(16);
        field.setTextColor(MobileUi.INK);
        field.setHintTextColor(MobileUi.SECONDARY);
        ui.accountInput(field);
        field.setPadding(ui.dp(15), ui.dp(11), ui.dp(15), ui.dp(11));
        field.setMinHeight(ui.dp(52));
        screen.addView(field, ui.size(-1, -2));
        return field;
    }

    private static String methodText(MobileAccountClient.LoginMethods methods) {
        // 只展示客户端翻译过的固定提示，服务端文本不能冒充本机通知。
        return switch (methods) {
            case PREVIEW -> L10n.tr("仅测试信箱，不发送真实邮件");
            case EMAIL -> L10n.tr("支持邮箱登录");
            case QQ -> L10n.tr("支持 QQ 邮箱登录");
            case WECHAT -> L10n.tr("支持微信登录");
            case EMAIL_WECHAT -> L10n.tr("支持邮箱和微信登录");
            case QQ_WECHAT -> L10n.tr("支持 QQ 邮箱和微信登录");
            case DISABLED -> L10n.tr("账号服务暂未开通登录。");
        };
    }

    private void start() { begin(Action.START); }

    private void begin(Action action) {
        if (busy || address == null || deviceName == null) return;
        final String rawOrigin = address.getText().toString();
        final String rawLabel = deviceName.getText().toString();
        String origin;
        try {
            origin = MobileAccountClient.checkedOrigin(rawOrigin);
        } catch (IllegalArgumentException bad) {
            address.setError(L10n.tr("账号服务地址无效，请使用可信的 HTTPS 地址。"));
            return;
        }
        final String label;
        try {
            label = action == Action.START ? MobileAccountClient.checkedLabel(rawLabel) : "";
        } catch (MobileAccountClient.Failure invalid) {
            deviceName.setError(L10n.tr("设备名称可留空，填写时请使用 1 至 24 个可显示字符。"));
            deviceName.requestFocus();
            return;
        }
        ((InputMethodManager)host.getSystemService(Context.INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(address.getWindowToken(), 0);
        final int current = generation;
        withConsent.accept(() -> {
            if (destroyed || current != generation || screen == null || busy || !host.hasNetworkConsent()
                    || address == null || deviceName == null || !rawOrigin.contentEquals(address.getText())
                    || !rawLabel.contentEquals(deviceName.getText())) return;
            MobileAccountClient client = new MobileAccountClient(origin);
            if (action == Action.OPEN) {
                openInBrowser(client.portal(false));
                return;
            }
            api = client;
            deviceDraft = rawLabel;
            note = "";
            checked = null;
            if (action == Action.CHECK) {
                perform(client::checkService, result -> {
                    checked = result;
                    render();
                }, ignored -> {});
                render();
                return;
            }
            String saved = preferences.getString("origin", "");
            String installation = preferences.getString("installation", "");
            if (!origin.equals(saved) || installation.isEmpty()) installation = UUID.randomUUID().toString();
            final String installId = installation;
            long requested = SystemClock.elapsedRealtime();
            perform(() -> client.start(installId, label), result -> {
                deviceDraft = label;
                challenge = result;
                expiresAt = requested + result.expiresIn() * 1000L;
                if (expireIfNeeded()) {
                    if (host.hasNetworkConsent()) cancelTicket(client, result.ticket());
                    return;
                }
                // 只保存已经正确响应的站点与随机安装标识，票据和会话令牌不会写入偏好。
                preferences.edit().putString("origin", origin).putString("installation", installId).apply();
                nextCheck = SystemClock.elapsedRealtime() + result.interval() * 1000L;
                render();
            }, stale -> cancelTicket(client, stale.ticket()));
            render();
        });
    }

    private void browser() {
        if (api == null || !host.hasNetworkConsent()) return;
        openInBrowser(api.portal(challenge != null));
    }

    private void openInBrowser(String url) {
        try {
            // 只有固定路径和用户确认的 HTTPS 域名进入浏览器，不附带令牌和设备码。
            host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException | SecurityException error) {
            Toast.makeText(host, L10n.tr("无法打开网页"), Toast.LENGTH_SHORT).show();
        }
    }

    private void showTime() {
        if (detail == null) return;
        long left = Math.max(0, (expiresAt - SystemClock.elapsedRealtime() + 999) / 1000);
        detail.setText(L10n.tr("有效时间") + "  " + String.format(Locale.ROOT, "%02d:%02d", left / 60, left % 60));
    }

    // 设备码和登录令牌不会同时有效。使用包含深度休眠的经过时间，禁止依据手机时区续期。
    private boolean expireIfNeeded() {
        long now = SystemClock.elapsedRealtime();
        if ((challenge == null && token == null) || now < expiresAt) return false;
        // 资料回包丢失时，服务器可能已经完成确认。仅在原页面和联网授权仍有效时尝试退出。
        String unconfirmed = confirmedExpiresAt > now && foreground && screen != null && host.hasNetworkConsent()
                ? token : null;
        invalidate(L10n.tr("设备码或登录已失效，请重新获取设备码。"));
        if (unconfirmed != null) revoke(api, unconfirmed);
        return true;
    }

    private void schedule() {
        main.removeCallbacks(timer);
        if (destroyed || (challenge == null && token == null)) return;
        long now = SystemClock.elapsedRealtime();
        long delay = Math.max(0, expiresAt - now);
        // 后台、离开账号页或请求在途时只保留本地到期清理，不继续发起网络请求。
        if (foreground && screen != null) {
            if (challenge != null || confirmedExpiresAt != 0) delay = Math.min(delay, 500);
            if (challenge == null && !busy) delay = Math.min(delay, Math.max(200, nextCheck - now));
        }
        main.postDelayed(timer, delay);
    }

    private void tick() {
        if (destroyed || expireIfNeeded() || !foreground || screen == null || !host.hasNetworkConsent()) return;
        long now = SystemClock.elapsedRealtime();
        if (challenge != null || confirmedExpiresAt != 0) showTime();
        // 网络请求尚在途中也要更新倒计时，但不能同时发起第二次领取。
        if (busy || now < nextCheck) {
            schedule();
            return;
        }
        MobileAccountClient client = api;
        if (challenge != null) {
            String ticket = challenge.ticket();
            int interval = challenge.interval();
            perform(() -> client.poll(ticket), value -> {
                if (value != null) {
                    challenge = null;
                    deviceDraft = "";
                    token = value.token();
                    confirmedExpiresAt = 0;
                    expiresAt = now + value.expiresIn() * 1000L;
                    firstReadDelay = 5;
                    if (value.confirmWithin() > 0) {
                        confirmedExpiresAt = expiresAt;
                        expiresAt = now + value.confirmWithin() * 1000L;
                    }
                    if (expireIfNeeded()) return;
                    nextCheck = 0;
                    note = "";
                    render();
                } else {
                    nextCheck = SystemClock.elapsedRealtime() + interval * 1000L;
                    if (!note.isEmpty()) {
                        note = "";
                        render();
                    }
                }
            }, stale -> { if (stale != null) revoke(client, stale.token()); });
            schedule();
        } else if (token != null) {
            String currentToken = token;
            perform(() -> client.me(currentToken), value -> {
                // 刷新允许更新本人昵称和设备名，禁止一份令牌悄悄切换到另一个账号。
                if (profile != null && !profile.userId().equals(value.userId())) {
                    invalidate(L10n.tr("设备码或登录已失效，请重新获取设备码。"));
                    if (host.hasNetworkConsent()) revoke(client, currentToken);
                    return;
                }
                boolean changed = !value.equals(profile) || !note.isEmpty();
                profile = value;
                if (confirmedExpiresAt != 0) {
                    expiresAt = confirmedExpiresAt;
                    confirmedExpiresAt = 0;
                }
                nextCheck = SystemClock.elapsedRealtime() + 60000;
                note = "";
                if (changed) render();
            }, ignored -> {});
            schedule();
        }
    }

    // 串行请求只回写发起时的页面。返回和撤回授权都会使过期结果失效。
    private <T> void perform(Callable<T> task, Consumer<T> success, Consumer<T> stale) {
        if (destroyed || busy) return;
        int sequence = generation;
        busy = true;
        ExecutorService owner = worker;
        MobileAccountClient source = api;
        owner.execute(() -> {
            try {
                T value = task.call();
                main.post(() -> {
                    if (sequence != generation || destroyed || expireIfNeeded()) {
                        // 已撤回并再次授权时，不允许之前的任务借用新授权访问旧站点。
                        if (!destroyed && owner == worker && host.hasNetworkConsent()) stale.accept(value);
                        return;
                    }
                    busy = false;
                    retryAt = 0;
                    success.accept(value);
                    schedule();
                });
            } catch (Exception e) {
                int code = e instanceof MobileAccountClient.Failure f ? f.status : 0;
                int retry = e instanceof MobileAccountClient.Failure f ? f.retryAfter : 0;
                String discard = e instanceof MobileAccountClient.Failure f ? f.discardToken : null;
                boolean malformed = e instanceof org.json.JSONException || (code == 0 && e instanceof MobileAccountClient.Failure);
                main.post(() -> {
                    if (destroyed || owner != worker) return;
                    // 错误响应里可能已有服务端签发的会话。只能在原授权仍生效时向原站点撤销。
                    if (discard != null) {
                        if (sequence == generation && !expireIfNeeded())
                            invalidate(L10n.tr("无法连接账号服务。请检查服务地址与启动状态，局域网直连仍可使用。"));
                        if (host.hasNetworkConsent()) revoke(source, discard);
                        return;
                    }
                    if (sequence != generation || expireIfNeeded()) return;
                    busy = false;
                    if (malformed && (challenge != null || token != null)) {
                        String oldToken = token;
                        var pending = challenge;
                        invalidate(L10n.tr("无法连接账号服务。请检查服务地址与启动状态，局域网直连仍可使用。"));
                        if (host.hasNetworkConsent()) {
                            if (pending != null) cancelTicket(api, pending.ticket());
                            if (oldToken != null) revoke(api, oldToken);
                        }
                    } else if (code == 409 && challenge != null) {
                        var pending = challenge;
                        invalidate(L10n.tr("设备数量已达上限。请先在账号中心移除不用的设备。"));
                        if (host.hasNetworkConsent()) cancelTicket(api, pending.ticket());
                    } else if ((challenge != null || token != null) && (code == 401 || code == 403 || code == 404)) {
                        invalidate(L10n.tr("设备码或登录已失效，请重新获取设备码。"));
                    } else {
                        if (code == 429) note = L10n.tr("请求过于频繁，请稍后再试。");
                        else if (code == 503) note = L10n.tr("账号服务暂未开通登录。");
                        else note = token == null
                                ? L10n.tr("无法连接账号服务。请检查服务地址与启动状态，局域网直连仍可使用。")
                                : L10n.tr("暂时无法确认登录状态，稍后将自动重试。");
                        long now = SystemClock.elapsedRealtime();
                        retryAt = retry > 0 ? now + retry * 1000L : 0;
                        int minDelay = token != null ? 60 : Math.max(5, challenge != null ? challenge.interval() : 0);
                        if (confirmedExpiresAt != 0) {
                            minDelay = firstReadDelay;
                            firstReadDelay = Math.min(firstReadDelay * 2, 30);
                        }
                        nextCheck = Math.max(retryAt, now + minDelay * 1000L);
                        render();
                        schedule();
                    }
                });
            }
        });
    }

    private void invalidate(String message) {
        generation++;
        busy = false;
        main.removeCallbacks(timer);
        challenge = null;
        retryAt = nextCheck = expiresAt = confirmedExpiresAt = 0;
        firstReadDelay = 5;
        token = null;
        profile = null;
        checked = null;
        deviceDraft = "";
        note = message;
        render();
    }

    private void cancelTicket(MobileAccountClient client, String ticket) {
        worker.execute(() -> { try { client.cancel(ticket); } catch (Exception ignored) {} });
    }

    private void revoke(MobileAccountClient client, String currentToken) {
        final int current = generation;
        worker.execute(() -> {
            try {
                client.logout(currentToken);
            } catch (Exception e) {
                if (e instanceof MobileAccountClient.Failure f && f.status == 401) return;
                main.post(() -> {
                    if (!destroyed && generation == current && token == null) {
                        note = L10n.tr("本机已退出。请在账号中心检查并撤销剩余会话。");
                        render();
                    }
                });
            }
        });
    }

    private void signOut() {
        if (expireIfNeeded()) return;
        String current = token;
        MobileAccountClient.Challenge pending = challenge;
        invalidate("");
        if (!host.hasNetworkConsent()) return;
        if (pending != null) cancelTicket(api, pending.ticket());
        if (current != null) revoke(api, current);
    }

    private void leave() {
        detach();
        back.run();
    }

    void detach() {
        if (screen == null) return;
        screen = null;
        address = deviceName = null;
        deviceDraft = "";
        detail = null;
        checked = null;
        generation++;
        busy = false;
        main.removeCallbacks(timer);
        if (challenge != null || confirmedExpiresAt != 0) signOut();
        else schedule();
    }

    void foreground(boolean value) {
        foreground = value;
        if (expireIfNeeded()) return;
        if (value && challenge == null) nextCheck = retryAt;
        schedule();
    }

    void withdraw() {
        // 丢弃排队中的请求和旧页面的回调。撤回之后不再向原站点发送清理请求。
        worker.shutdownNow();
        if (!destroyed) worker = Executors.newSingleThreadExecutor();
        preferences.edit().clear().apply();
        api = null;
        invalidate("");
    }

    void destroy() {
        destroyed = true;
        invalidate("");
        screen = null;
        main.removeCallbacksAndMessages(null);
        worker.shutdownNow();
    }
}
