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
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** 只有用户选择登录才会发起请求。手机只作为控制端，保留浏览器设备码登录。 */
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
    private Runnable pageBack;
    private EditText mailAddress, verificationCode;
    private TextView sendCode, loginAction, mailFeedback, options;
    private CheckBox agreed;
    // 投递回执只在当前表单有效。切换账号服务或退出后清空，不保存邮箱验证码。
    private record Receipt(MobileAccountClient.MailChallenge challenge, String installation,
                           long retryAt, long expiresAt) {}
    private final java.util.Map<String, Receipt> receipts = new java.util.HashMap<>();
    private long mailLimit;
    private boolean mailSubmitting;
    private String mailError = "";
    private boolean advanced;
    private String mailDraft = "", installDraft = "", serverDraft = "";
    private MobileAccountClient.MailChallenge mailChallenge;
    private long resendAfter, codeUntil, directoryAt, directoryReadAt;
    private List<MobileAccountClient.Computer> computers;
    private boolean directoryRequest, emailRequest;
    private final Runnable sendTimer = this::updateSendButton;

    AccountPage(MainActivity host, MobileUi ui, Runnable back, Consumer<Runnable> withConsent) {
        this.host = host;
        this.ui = ui;
        this.back = back;
        this.withConsent = withConsent;
        preferences = host.getSharedPreferences("qianlimu-account", Context.MODE_PRIVATE);
    }

    boolean hasProfile() {
        return !destroyed && profile != null && token != null && SystemClock.elapsedRealtime() < expiresAt;
    }

    String profileTitle() { return hasProfile() ? profile.nickname() : L10n.tr("登录账号"); }

    void show() { showFromHome(back); }

    void showFromHome(Runnable returnTo) {
        pageBack = returnTo;
        screen = host.formPage("account", L10n.tr("账号中心"), this::leave);
        directoryAt = 0;
        computers = null;
        if (expireIfNeeded()) return;
        nextCheck = retryAt;
        render();
        schedule();
    }

    private void render() {
        if (screen == null || destroyed) return;
        main.removeCallbacks(sendTimer);
        mailAddress = verificationCode = null;
        sendCode = loginAction = mailFeedback = options = null;
        agreed = null;
        screen.removeAllViews();
        LinearLayout header = ui.column();
        screen.addView(header, ui.size(-1, -2));
        boolean compact = profile == null && token == null && challenge == null && !advanced;
        if (!compact) ui.card(header, 15);
        LinearLayout heading = ui.row();
        heading.addView(ui.brand(), ui.size(38, 38));
        LinearLayout identity = ui.column();
        identity.setPadding(ui.dp(13), 0, 0, 0);
        String title = profile != null ? profile.nickname() : challenge != null
                ? L10n.tr("设备码") : advanced ? ui.context.getString(R.string.app_name) : L10n.tr("邮箱登录");
        TextView name = ui.text(title, compact ? 24 : 20, true);
        if (android.os.Build.VERSION.SDK_INT >= 28) name.setAccessibilityHeading(true);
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
            expiry.setTextColor(MobileUi.SECONDARY);
            expiry.setPadding(0, ui.dp(3), 0, 0);
            expiry.setSaveEnabled(false);
            identity.addView(expiry);
        }
        heading.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
        int inset = compact ? 0 : ui.dp(17);
        heading.setPadding(inset, ui.dp(compact ? 9 : 18), inset, 0);
        header.addView(heading, ui.size(-1, -2));
        LinearLayout card = ui.column();
        card.setPadding(inset, ui.dp(12), inset, ui.dp(compact ? 8 : 16));
        header.addView(card, ui.size(-1, -2));
        TextView intro = ui.text(profile != null ? L10n.tr("已登录千里目。账号登录不会授予远程控制权限。")
                : token != null ? L10n.tr("正在确认登录…")
                : challenge == null ? L10n.tr("首次登录自动注册。登录后可以查看我的电脑，使用设备码连接无需登录。")
                : L10n.tr("在浏览器中输入设备码，核对后确认登录。请勿转发。"), 14, false);
        intro.setTextColor(MobileUi.SECONDARY);
        intro.setGravity(Gravity.START);
        intro.setLayoutParams(ui.size(-1, -2));
        if (android.os.Build.VERSION.SDK_INT >= 29)
            intro.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_HIGH_QUALITY);
        intro.setLineSpacing(ui.dp(5), 1);
        card.addView(intro);
        if (profile != null && !profile.deviceLabel().isEmpty()) {
            ui.gap(card, 14);
            LinearLayout registered = ui.column();
            registered.setBackground(ui.background(MobileUi.SOFT_BLUE, 10));
            registered.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
            TextView deviceTitle = ui.text(L10n.tr("设备名称"), 13, false);
            deviceTitle.setTextColor(MobileUi.SECONDARY);
            registered.addView(deviceTitle);
            TextView registeredName = ui.text(profile.deviceLabel(), 16, true);
            registeredName.setTextColor(MobileUi.INK);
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
            codeBox.setBackground(ui.background(MobileUi.SOFT_BLUE, 12));
            codeBox.setPadding(ui.dp(10), ui.dp(11), ui.dp(10), ui.dp(15));
            TextView code = ui.text(challenge.code(), 28, true);
            code.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            code.setContentDescription(L10n.tr("设备码") + " " + challenge.code().replace("-", " ").replaceAll(".", "$0 "));
            code.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            code.setSaveEnabled(false);
            code.setGravity(Gravity.CENTER);
            code.setTextColor(MobileUi.BLUE);
            code.setLetterSpacing(0.09f);
            code.setTextDirection(View.TEXT_DIRECTION_LTR);
            code.setSingleLine();
            code.setAutoSizeTextTypeUniformWithConfiguration(14, 28, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            codeBox.addView(code, ui.size(-1, 46));
            detail = ui.text("", 13, false);
            detail.setGravity(Gravity.CENTER);
            detail.setTextColor(MobileUi.SECONDARY);
            codeBox.addView(detail, ui.size(-1, -2));
            if (!deviceDraft.isEmpty()) {
                TextView requestName = ui.text(deviceDraft, 14, true);
                requestName.setGravity(Gravity.CENTER);
                requestName.setTextColor(MobileUi.INK);
                requestName.setPadding(0, ui.dp(8), 0, 0);
                codeBox.addView(requestName, ui.size(-1, -2));
            }
            card.addView(codeBox, ui.size(-1, -2));
            showTime();
        } else if (confirmedExpiresAt != 0) {
            detail = ui.text("", 13, true);
            detail.setPadding(0, ui.dp(10), 0, 0);
            detail.setTextColor(MobileUi.INK);
            card.addView(detail, ui.size(-1, -2));
            showTime();
        }

        address = deviceName = null;
        if (profile != null) {
            renderComputers();
            screen.addView(ui.action(L10n.tr("在网页管理账号"), MobileUi.BLUE, this::browser));
            screen.addView(ui.action(L10n.tr("退出登录"), MobileUi.RED, this::signOut));
        } else if (challenge != null || token != null) {
            if (challenge != null) {
                ui.gap(screen, 16);
                screen.addView(ui.primary(L10n.tr("前往浏览器确认"), this::browser), ui.size(-1, 50));
            }
            screen.addView(ui.action(L10n.tr("取消"), MobileUi.RED, this::signOut));
        } else if (busy) {
            screen.addView(ui.action(L10n.tr("正在连接账号服务…"), MobileUi.SECONDARY, () -> {}));
        } else {
            renderMailForm();
        }
        if (!note.isEmpty()) {
            ui.gap(screen, 12);
            TextView alert = ui.text(note, 14, false);
            alert.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            alert.setTextColor(MobileUi.AMBER);
            alert.setBackground(ui.background(MobileUi.SOFT_AMBER, 10));
            alert.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
            alert.setLineSpacing(ui.dp(3), 1);
            screen.addView(alert, ui.size(-1, -2));
        }
    }

    private String selectedOrigin() {
        if (!serverDraft.isEmpty()) return serverDraft;
        String saved = api != null ? api.origin() : preferences.getString("origin", "");
        return saved == null || saved.isEmpty() ? MobileAccountClient.OFFICIAL : saved;
    }

    private void renderAdvanced() {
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
        String server = selectedOrigin();
        if (token == null && challenge == null && !busy) {
            address = inputField(label, server, "https://", InputType.TYPE_TEXT_VARIATION_URI);
            address.setFilters(new InputFilter[]{new InputFilter.LengthFilter(270)});
            address.setTextDirection(View.TEXT_DIRECTION_LTR);
            final TextView methods = checked == null ? null : ui.text(methodText(checked), 14, false);
            if (methods != null) {
                methods.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
                boolean notice = checked == MobileAccountClient.LoginMethods.PREVIEW
                        || checked == MobileAccountClient.LoginMethods.DISABLED;
                methods.setTextColor(notice ? MobileUi.AMBER : MobileUi.BLUE);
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
                    clearMail();
                    if (mailAddress != null) mailAddress.setText("");
                    if (verificationCode != null) verificationCode.setText("");
                    if (agreed != null) agreed.setChecked(false);
                }
            });

        }
        ui.gap(screen, 16);
        screen.addView(ui.primary(L10n.tr("获取设备码"), this::start), ui.size(-1, 50));
        screen.addView(ui.action(L10n.tr("打开账号中心"), MobileUi.BLUE, () -> begin(Action.OPEN)));
        screen.addView(ui.action(L10n.tr("使用此服务登录"), MobileUi.BLUE, () -> {
            try {
                serverDraft = MobileAccountClient.checkedOrigin(address.getText().toString());
                deviceDraft = MobileAccountClient.checkedLabel(deviceName.getText().toString());
            } catch (IllegalArgumentException bad) {
                address.setError(L10n.tr("账号服务地址无效，请使用可信的 HTTPS 地址。"));
                return;
            } catch (MobileAccountClient.Failure invalid) {
                deviceName.setError(L10n.tr("设备名称可留空，填写时请使用 1 至 24 个可显示字符。"));
                return;
            }
            advanced = false;
            note = "";
            render();
        }));
        screen.addView(ui.action(L10n.tr("使用千里目官方服务"), MobileUi.SECONDARY, () -> {
            serverDraft = MobileAccountClient.OFFICIAL;
            deviceDraft = "";
            note = "";
            advanced = false;
            clearMail();
            render();
        }));
    }

    private TextView fieldTitle(String title) {
        TextView view = ui.text(L10n.tr(title), 14, true);
        view.setPadding(ui.dp(4), ui.dp(16), 0, ui.dp(9));
        screen.addView(view);
        return view;
    }

    private void renderMailForm() {
        if (advanced) { renderAdvanced(); return; }
        var server = selectedOrigin();
        if (!server.equals(MobileAccountClient.OFFICIAL)) {
            var target = ui.text(L10n.tr("自定义服务") + "  " + server, 13, true);
            target.setTextColor(MobileUi.AMBER);
            target.setPadding(0, ui.dp(10), 0, 0);
            screen.addView(target);
        }
        mailAddress = inputField(fieldTitle("邮箱地址"), mailDraft, L10n.tr("邮箱地址或 QQ 号"),
                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        mailAddress.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_YES);
        mailAddress.setAutofillHints(View.AUTOFILL_HINT_EMAIL_ADDRESS);
        mailAddress.setTextDirection(View.TEXT_DIRECTION_LTR);
        mailAddress.setImeOptions(EditorInfo.IME_ACTION_NEXT | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        mailAddress.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_NEXT && action != EditorInfo.IME_ACTION_GO) return false;
            // 软键盘下一步只移动焦点，发信始终由用户显式点击。
            if (mailChallenge != null || !sendCode.isEnabled()) verificationCode.requestFocus();
            else {
                sendCode.setFocusableInTouchMode(true);
                sendCode.requestFocus();
            }
            return true;
        });
        verificationCode = inputField(fieldTitle("邮箱验证码"), "", L10n.tr("6 位验证码"), InputType.TYPE_TEXT_VARIATION_NORMAL);
        verificationCode.setRawInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        verificationCode.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        verificationCode.setTextDirection(View.TEXT_DIRECTION_LTR);
        verificationCode.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_YES);
        verificationCode.setAutofillHints("emailOTPCode");
        EditText codeInput = verificationCode;
        codeInput.setFilters(new InputFilter[]{(source, start, end, dest, left, right) -> {
            if (start == end) return null;
            String incoming = MobileAccountClient.normalDigits(source.subSequence(start, end).toString());
            if (incoming.length() > 1) incoming = incoming.trim();
            if (incoming.matches("[0-9]{3}[ -][0-9]{3}"))
                incoming = incoming.substring(0, 3) + incoming.substring(4);
            if (!incoming.matches("[0-9]+") || incoming.length() + dest.length() - (right - left) > 6) {
                codeInput.setError(L10n.tr("请输入 6 位验证码"));
                return dest.subSequence(left, right);
            }
            return incoming;
        }});
        verificationCode.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_GO) return false;
            email(true);
            return true;
        });
        screen.removeView(verificationCode);
        var codeRow = ui.row();
        codeRow.addView(verificationCode, new LinearLayout.LayoutParams(0, -2, 1));
        sendCode = ui.action("", MobileUi.BLUE, () -> email(false));
        sendCode.setTextSize(14);
        sendCode.setSingleLine(false);
        sendCode.setMaxLines(2);
        sendCode.setBackground(ui.background(MobileUi.SOFT_BLUE, 10));
        sendCode.setMinHeight(ui.dp(52));
        var params = ui.size(113, -2);
        params.setMarginStart(ui.dp(10));
        codeRow.addView(sendCode, params);
        screen.addView(codeRow, ui.size(-1, -2));
        mailFeedback = ui.text("", 13, false);
        mailFeedback.setSaveEnabled(false);
        mailFeedback.setPadding(ui.dp(3), ui.dp(9), 0, 0);
        mailFeedback.setLineSpacing(ui.dp(3), 1);
        screen.addView(mailFeedback, ui.size(-1, -2));
        mailAddress.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) {
                if (mailAddress == null || mailAddress.getText() != text || busy) return;
                mailDraft = text.toString();
                verificationCode.setText("");
                verificationCode.setError(null);
                mailAddress.setError(null);
                mailError = "";
                if (agreed != null) agreed.setChecked(false);
                String key = "";
                try { key = MobileAccountClient.mailbox(mailDraft); }
                catch (MobileAccountClient.Failure ignored) { /* 输入期间不弹出格式错误。 */ }
                restoreReceipt(key);
                updateSendButton();
            }
        });
        ui.gap(screen, 8);
        var legal = ui.row();
        agreed = new CheckBox(host);
        agreed.setSaveEnabled(false);
        agreed.setText(L10n.tr("我已阅读并同意"));
        agreed.setTextSize(13);
        agreed.setOnCheckedChangeListener((button, checked) -> {
            if (checked && button == agreed) {
                button.setError(null);
                if (mailError.equals(L10n.tr("请先阅读并同意协议"))) {
                    mailError = "";
                    updateSendButton();
                }
            }
        });
        agreed.setTextColor(MobileUi.SECONDARY);
        agreed.setMinHeight(ui.dp(48));
        legal.addView(agreed, new LinearLayout.LayoutParams(0, -2, 1.6f));
        for (String doc : new String[]{"terms","privacy"}) {
            var link = ui.action(L10n.tr(doc.equals("terms") ? "用户协议" : "隐私政策"), MobileUi.BLUE,
                    () -> withConsent.accept(() -> openInBrowser(server + "/" + doc + "/")));
            link.setTextSize(13);
            legal.addView(link, new LinearLayout.LayoutParams(0, -2, 1));
        }
        screen.addView(legal, ui.size(-1,-2));
        ui.gap(screen, 8);
        loginAction = ui.primary(L10n.tr("登录 / 注册"), () -> email(true));
        screen.addView(loginAction, ui.size(-1, 52));
        ui.gap(screen, 8);
        options = ui.action(L10n.tr("设备码登录与服务设置"), MobileUi.SECONDARY, () -> {
            clearMail();
            advanced = true;
            note = "";
            render();
        });
        options.setTextSize(14);
        screen.addView(options, ui.size(-1, -2));
        updateSendButton();
    }

    private void restoreReceipt(String key) {
        long now = SystemClock.elapsedRealtime();
        receipts.values().removeIf(receipt -> receipt.retryAt() <= now && receipt.expiresAt() <= now);
        Receipt receipt = receipts.get(key);
        resendAfter = Math.max(mailLimit, receipt == null ? 0 : receipt.retryAt());
        mailChallenge = receipt == null || receipt.expiresAt() <= now ? null : receipt.challenge();
        codeUntil = mailChallenge == null ? 0 : receipt.expiresAt();
        if (receipt != null && receipt.challenge() != null) installDraft = receipt.installation();
    }

    private void setMailBusy(boolean sending, boolean login) {
        if (screen == null || mailAddress == null) return;
        mailAddress.setEnabled(!sending);
        verificationCode.setEnabled(!sending);
        agreed.setEnabled(!sending);
        options.setEnabled(!sending);
        loginAction.setEnabled(!sending);
        loginAction.setAlpha(sending ? .72f : 1f);
        loginAction.setText(L10n.tr(sending && login ? "正在确认登录…" : "登录 / 注册"));
        updateSendButton();
    }

    private void clearMail() {
        main.removeCallbacks(sendTimer);
        mailChallenge = null;
        mailDraft = installDraft = "";
        receipts.clear();
        mailError = "";
        mailLimit = codeUntil = resendAfter = 0;
        mailSubmitting = false;
    }

    private void updateSendButton() {
        main.removeCallbacks(sendTimer);
        if (sendCode == null || screen == null || !foreground || destroyed) return;
        long now = SystemClock.elapsedRealtime();
        if (mailChallenge != null && codeUntil <= now && !busy) {
            mailChallenge = null;
            verificationCode.setText("");
            mailError = L10n.tr("请为这个邮箱重新获取验证码");
        }
        long seconds = Math.max(0L, (Math.max(resendAfter, mailLimit) - now + 999) / 1000);
        if (mailLimit > 0 && now >= mailLimit && mailError.equals(L10n.tr("请求过于频繁，请稍后再试。")))
            mailError = "";
        sendCode.setEnabled(seconds == 0 && !busy);
        sendCode.setText(seconds == 0 ? L10n.tr(mailChallenge == null ? "获取验证码" : "重新发送") : seconds + " s");
        sendCode.setTextColor(sendCode.isEnabled() ? MobileUi.BLUE : MobileUi.SECONDARY);
        long left = Math.max(0L, (codeUntil - now + 999) / 1000);
        String status = busy ? L10n.tr("正在连接账号服务…") : !mailError.isEmpty() ? mailError
                : mailChallenge == null ? "" : String.format(Locale.ROOT, "%s  %02d:%02d",
                L10n.tr("有效时间"), left / 60, left % 60);
        mailFeedback.setAccessibilityLiveRegion(!busy && mailError.isEmpty() ?
                View.ACCESSIBILITY_LIVE_REGION_NONE : View.ACCESSIBILITY_LIVE_REGION_POLITE);
        mailFeedback.setTextColor(!mailError.isEmpty() ? MobileUi.RED : busy ? MobileUi.SECONDARY : MobileUi.GREEN);
        mailFeedback.setText(status);
        mailFeedback.setVisibility(status.isEmpty() ? View.GONE : View.VISIBLE);
        if (seconds > 0 || left > 0) main.postDelayed(sendTimer, 1000);
    }

    private void email(boolean login) {
        if (destroyed || busy || mailAddress == null || !foreground) return;
        long now = SystemClock.elapsedRealtime();
        if (!login && now < Math.max(resendAfter, mailLimit)) return;
        final String addressValue;
        try {
            addressValue = MobileAccountClient.mailbox(mailAddress.getText().toString());
        } catch (MobileAccountClient.Failure invalid) {
            mailAddress.requestFocus();
            mailAddress.setError(L10n.tr("请输入有效的邮箱地址或 QQ 号。"));
            return;
        }
        final String code = verificationCode.getText().toString();
        var sent = mailChallenge;
        if (login) {
            if (sent == null || !sent.email().equals(addressValue) || now >= codeUntil) {
                mailAddress.requestFocus();
                mailAddress.setError(L10n.tr("请为这个邮箱重新获取验证码"));
                return;
            }
            if (!code.matches("[0-9]{6}")) {
                verificationCode.requestFocus();
                verificationCode.setError(L10n.tr("请输入 6 位验证码"));
                return;
            }
            if (!agreed.isChecked()) {
                agreed.setError(L10n.tr("请先阅读并同意协议"));
                mailError = L10n.tr("请先阅读并同意协议");
                updateSendButton();
                return;
            }
        }
        int current = generation;
        var original = mailAddress;
        String raw = original.getText().toString();
        String origin = selectedOrigin();
        withConsent.accept(() -> {
            if (current != generation || destroyed || !foreground || busy || !host.hasNetworkConsent()
                    || original != mailAddress || !raw.contentEquals(mailAddress.getText())
                    || !origin.equals(selectedOrigin()) || login && (!agreed.isChecked()
                    || !code.contentEquals(verificationCode.getText()))) return;
            var client = new MobileAccountClient(origin);
            api = client;
            mailDraft = addressValue;
            note = "";
            long start = SystemClock.elapsedRealtime();
            if (login && (sent != mailChallenge || start >= codeUntil)) { updateSendButton(); return; }
            if (!login && start < Math.max(resendAfter, mailLimit)) return;
            mailError = "";
            mailAddress.setError(null);
            verificationCode.setError(null);
            emailRequest = true;
            mailSubmitting = login;
            if (!login) {
                agreed.setChecked(false);
                receipts.remove(addressValue);
                mailChallenge = null;
                codeUntil = 0;
                verificationCode.setText("");
                String saved = origin.equals(preferences.getString("origin", "")) ? preferences.getString("installation", "") : "";
                String install = saved != null && !saved.isEmpty() ? saved :
                        !installDraft.isEmpty() ? installDraft : UUID.randomUUID().toString();
                perform(() -> client.requestCode(addressValue, install), value -> {
                    installDraft = install;
                    mailChallenge = value;
                    codeUntil = start + value.expiresIn() * 1000L;
                    resendAfter = start + value.retryAfter() * 1000L;
                    receipts.put(value.email(), new Receipt(value, install, resendAfter, codeUntil));
                    setMailBusy(false, false);
                    if (foreground && verificationCode != null) verificationCode.requestFocus();
                }, ignored -> {});
            } else {
                String install = installDraft, name = deviceDraft;
                perform(() -> client.login(sent, install, name, code, true), result -> {
                    preferences.edit().putString("origin", origin).putString("installation", install).apply();
                    clearMail();
                    acceptGrant(result, start);
                }, stale -> revoke(client, stale.token()));
            }
            setMailBusy(true, login);
        });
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
        detail.setText(String.format(Locale.ROOT, "%s  %02d:%02d", L10n.tr("有效时间"), left / 60, left % 60));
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

    private void acceptGrant(MobileAccountClient.Grant value, long now) {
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
    }

    private void renderComputers() {
        var row = ui.row();
        row.addView(ui.text(L10n.tr("我的电脑"), 18, true), new LinearLayout.LayoutParams(0, -2, 1));
        var refresh = ui.action(L10n.tr("刷新"), MobileUi.BLUE, this::refreshComputers);
        refresh.setTextSize(14);
        row.addView(refresh, ui.size(66, 48));
        screen.addView(row, ui.size(-1, -2));
        if (computers == null || computers.isEmpty()) {
            String info = computers == null ? (note.isEmpty() ? "正在同步电脑…" : "暂时无法查看电脑，请刷新重试。")
                    : "在电脑端用同一邮箱登录，选择「加入我的电脑」。手机仅作控制端。";
            var empty = ui.text(L10n.tr(info), 14, false);
            empty.setTextColor(MobileUi.SECONDARY);
            empty.setPadding(ui.dp(16),ui.dp(18),ui.dp(16),ui.dp(18));
            empty.setLineSpacing(ui.dp(4),1);
            ui.card(empty, 12);
            screen.addView(empty, ui.size(-1, -2));
            return;
        }
        for (var computer : computers) {
            var item = ui.row();
            ui.card(item, 14);
            item.setPadding(ui.dp(14),ui.dp(10),ui.dp(8),ui.dp(10));
            boolean online = fresh(computer);
            item.addView(ui.icon("display", online ? MobileUi.BLUE : MobileUi.SECONDARY), ui.size(24, 24));
            var names = ui.column();
            names.setPadding(ui.dp(12),0,ui.dp(6),0);
            var name = ui.text(computer.label(),16,true);
            name.setSingleLine();
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setSaveEnabled(false);
            names.addView(name, ui.size(-1,-2));
            String state = switch (computer.state()) {
                case "online" -> online ? "在线" : "等待刷新";
                case "lan" -> "未启用设备码";
                case "paused" -> "已暂停协助";
                case "connecting" -> "正在连接";
                case "unverified" -> "在线状态待核验";
                default -> "离线";
            };
            String platform = switch (computer.platform()) {
                case "windows" -> "Windows";
                case "macos" -> "macOS";
                default -> "Linux";
            };
            var status = ui.text(platform + "  ·  " + L10n.tr(state),13,false);
            status.setTextColor(online ? MobileUi.GREEN : MobileUi.SECONDARY);
            status.setPadding(0,ui.dp(5),0,0);
            names.addView(status);
            if (computer.reportedAt() > 0) {
                var date = new java.util.Date(computer.reportedAt());
                var update = ui.text(L10n.tr("上次更新") + "  "
                        + android.text.format.DateFormat.getDateFormat(host).format(date) + " "
                        + android.text.format.DateFormat.getTimeFormat(host).format(date), 12, false);
                update.setPadding(0,ui.dp(3),0,0);
                update.setTextColor(MobileUi.SECONDARY);
                update.setSaveEnabled(false);
                names.addView(update, ui.size(-1,-2));
            }
            item.addView(names, new LinearLayout.LayoutParams(0,-2,1));
            if (online) {
                var connect = ui.primary(L10n.tr("连接"), () -> resolve(computer));
                connect.setContentDescription(L10n.tr("连接") + " " + computer.label());
                item.addView(connect, ui.size(76,48));
            }
            screen.addView(item, ui.size(-1,-2));
            ui.gap(screen,8);
        }
    }

    private void refreshComputers() {
        if (busy || token == null || profile == null || screen == null || !foreground || !host.hasNetworkConsent()
                || expireIfNeeded() || SystemClock.elapsedRealtime() < retryAt) return;
        String current = token;
        var client = api;
        directoryRequest = true;
        long start = SystemClock.elapsedRealtime();
        perform(() -> client.computers(current), list -> {
            directoryReadAt = start;
            directoryAt = start + 15000;
            for (var computer : list)
                if (computer.available()) directoryAt = Math.min(directoryAt, start + computer.validForMs());
            computers = list;
            note = "";
            render();
        }, ignored -> {});
    }

    private boolean fresh(MobileAccountClient.Computer computer) {
        return computer.available() && SystemClock.elapsedRealtime() - directoryReadAt < computer.validForMs();
    }

    private void resolve(MobileAccountClient.Computer computer) {
        if (busy || !foreground || token == null || profile == null || !host.hasNetworkConsent() || expireIfNeeded()) return;
        if (computers == null || !computers.contains(computer) || !fresh(computer)) {
            refreshComputers();
            return;
        }
        if (!host.accountNetworkReady()) {
            host.enableAccountNetwork(() -> resolve(computer));
            return;
        }
        String current = token;
        var client = api;
        directoryRequest = true;
        perform(() -> client.resolve(current, computer), peer -> {
            if (!foreground || screen == null || !current.equals(token) || expireIfNeeded()
                    || !host.accountNetworkReady()) return;
            // 弱网下解析结果可能晚于在线凭据到期。先刷新目录，让用户重新确认目标。
            if (computers == null || !computers.contains(computer) || !fresh(computer)) {
                refreshComputers();
                return;
            }
            host.connectAccountComputer(peer);
        }, ignored -> {});
    }

    private void schedule() {
        main.removeCallbacks(timer);
        if (destroyed || (challenge == null && token == null)) return;
        long now = SystemClock.elapsedRealtime();
        long delay = Math.max(0, expiresAt - now);
        // 后台、离开账号页或请求在途时只保留本地到期清理，不继续发起网络请求。
        if (foreground && screen != null) {
            if (challenge != null || confirmedExpiresAt != 0) delay = Math.min(delay, 500);
            if (!busy) delay = Math.min(delay, Math.max(200, nextCheck - now));
            if (!busy && profile != null) delay = Math.min(delay, Math.max(200, Math.max(directoryAt, retryAt) - now));
        }
        main.postDelayed(timer, delay);
    }

    private void tick() {
        if (destroyed || expireIfNeeded() || !foreground || screen == null || !host.hasNetworkConsent()) return;
        long now = SystemClock.elapsedRealtime();
        if (challenge != null || confirmedExpiresAt != 0) showTime();
        if (!busy && profile != null && now >= Math.max(directoryAt, retryAt) && now < nextCheck) {
            refreshComputers();
            return;
        }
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
                    acceptGrant(value, now);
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
        boolean listing = directoryRequest, mailing = emailRequest;
        directoryRequest = emailRequest = false;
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
                var issue = e instanceof MobileAccountClient.Failure f ? f.mailIssue : MobileAccountClient.MailIssue.NONE;
                boolean timeout = e instanceof java.net.SocketTimeoutException;
                main.post(() -> {
                    if (destroyed || owner != worker) return;
                    // 错误响应里可能已有服务端签发的会话。只能在原授权仍生效时向原站点撤销。
                    if (discard != null) {
                        if (sequence == generation && !expireIfNeeded())
                            invalidate(L10n.tr("无法连接账号服务。请检查网络或稍后重试，也可以直接使用设备码连接。"));
                        if (host.hasNetworkConsent()) revoke(source, discard);
                        return;
                    }
                    if (sequence != generation || expireIfNeeded()) return;
                    busy = false;
                    if (listing && code != 401 && code != 403) {
                        computers = null;
                        retryAt = retry > 0 ? SystemClock.elapsedRealtime() + retry * 1000L : 0;
                        directoryAt = SystemClock.elapsedRealtime() + (code == 409 ? 3000 : 20000);
                        note = L10n.tr(code == 409 || code == 404 ? "电脑状态已变化，请刷新后重试。" : "未能同步电脑，稍后将自动重试。");
                        render();
                        schedule();
                    } else if (mailing) {
                        if (!mailSubmitting && issue == MobileAccountClient.MailIssue.DELIVERY_FAILED && retry > 0) {
                            // 投递失败只限制该地址，不生成可用于登录的验证码回执。
                            resendAfter = SystemClock.elapsedRealtime() + retry * 1000L;
                            receipts.put(mailDraft, new Receipt(null, "", resendAfter, 0));
                        } else if (code == 429 && retry > 0) {
                            mailLimit = Math.max(mailLimit, SystemClock.elapsedRealtime() + retry * 1000L);
                        }
                        mailError = L10n.tr(switch (code) {
                            case 400 -> mailSubmitting ? "请核对邮箱和验证码，过期后请重新获取。"
                                    : issue == MobileAccountClient.MailIssue.QQ_ONLY ? "此服务仅支持 QQ 邮箱，请输入 QQ 号或 QQ 邮箱。"
                                    : "请核对邮箱地址和当前服务支持的邮箱类型。";
                            case 503 -> issue == MobileAccountClient.MailIssue.DELIVERY_FAILED
                                    ? "验证码邮件投递失败，请稍后重新获取。" : "无法连接账号服务，请检查网络后重试。";
                            case 408, 502, 504, 524 -> mailSubmitting ? "无法连接账号服务，请检查网络后重试。"
                                    : "无法确认验证码是否发出，请稍后重试。";
                            case 409 -> "设备数量已达上限。请先在账号中心移除不用的设备。";
                            case 429 -> "请求过于频繁，请稍后再试。";
                            case 404 -> "当前站点尚未开通客户端邮箱登录，可试用设备码登录。";
                            default -> !mailSubmitting && (timeout || malformed)
                                    ? "无法确认验证码是否发出，请稍后重试。" : "无法连接账号服务，请检查网络后重试。";
                        });
                        setMailBusy(false, mailSubmitting);
                        if (mailSubmitting && verificationCode != null) {
                            verificationCode.setText("");
                            if (foreground) verificationCode.requestFocus();
                        }
                    } else if (malformed && (challenge != null || token != null)) {
                        String oldToken = token;
                        var pending = challenge;
                        invalidate(L10n.tr("无法连接账号服务。请检查网络或稍后重试，也可以直接使用设备码连接。"));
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
                                ? L10n.tr("无法连接账号服务。请检查网络或稍后重试，也可以直接使用设备码连接。")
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
        host.refreshAccountEntry();
        computers = null;
        directoryAt = directoryReadAt = 0;
        clearMail();
        advanced = false;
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
        pageBack.run();
    }

    void detach() {
        if (screen == null) return;
        screen = null;
        clearMail();
        mailAddress = verificationCode = null;
        agreed = null;
        sendCode = loginAction = mailFeedback = options = null;
        computers = null;
        advanced = false;
        serverDraft = "";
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
        if (value && challenge == null) nextCheck = directoryAt = retryAt;
        updateSendButton();
        schedule();
    }

    void withdraw() {
        // 丢弃排队中的请求和旧页面的回调。撤回之后不再向原站点发送清理请求。
        worker.shutdownNow();
        if (!destroyed) worker = Executors.newSingleThreadExecutor();
        preferences.edit().clear().apply();
        serverDraft = "";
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
