package cn.crossdesk.mobile;

import android.app.AlertDialog;
import android.app.Dialog;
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
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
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
    private enum LoginMode { PASSWORD, EMAIL, DEVICE }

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
    private LoginMode mode = LoginMode.PASSWORD;
    private AccountEditor editor;
    private LoginDevicesPage loginDevices;
    private long passwordRetryAt;
    private EditText password;
    private LinearLayout loginModes;
    private boolean waitingAfterLogin;
    private RecoveryForm recovery;
    private AlertDialog exitDialog;
    private EditText deviceName;
    private String deviceDraft = "";
    private MobileAccountClient api;
    private MobileAccountClient.Profile profile;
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
    private TextView sendCode, loginAction, mailFeedback, forgot, register;
    private CheckBox agreed;
    // 投递回执只在当前表单有效。切换账号服务或退出后清空，不保存邮箱验证码。
    private record Receipt(MobileAccountClient.MailChallenge challenge, String installation,
                           long retryAt, long expiresAt) {}
    private final java.util.Map<String, Receipt> receipts = new java.util.HashMap<>();
    record RecoveryReceipt(MobileAccountClient.RecoveryChallenge challenge, long retryAt,
                                   long expiresAt, long blockedUntil) {}
    private final java.util.Map<String, RecoveryReceipt> resetReceipts = new java.util.HashMap<>();
    private long mailLimit;
    private boolean mailSubmitting;
    private String mailError = "";
    private String mailDraft = "", installDraft = "";
    private MobileAccountClient.MailChallenge mailChallenge;
    private long resendAfter, codeUntil, directoryAt, directoryReadAt;
    private List<MobileAccountClient.Computer> computers;
    private AccountComputerList directory;
    private boolean computersOnly;
    private boolean directoryRequest, emailRequest, resolving;
    private MobileAccountClient.Computer pendingComputer;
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

    String profileAvatar() { return hasProfile() ? profile.avatar() : ""; }

    String profileDetail() {
        if (!hasProfile()) return L10n.tr("登录后查看我的电脑");
        return profile.deviceLabel().isEmpty() ? "ID  " + profile.userId() : profile.deviceLabel();
    }

    String passwordTitle() {
        return L10n.tr(hasProfile() && profile.passwordSet() ? "修改密码" : "设置密码");
    }

    void openEditorFromHome(Runnable returnTo, boolean security) {
        showFromHome(returnTo);
        if (hasProfile()) {
            edit(security);
            if (editor != null) editor.fromHome = true;
        }
    }

    void show() { showFromHome(back); }

    void showFromHome(Runnable returnTo) { showFromHome(returnTo, false); }

    void openComputersFromHome(Runnable returnTo) { showFromHome(returnTo, hasProfile()); }

    private void showFromHome(Runnable returnTo, boolean showComputersOnly) {
        pageBack = returnTo;
        computersOnly = showComputersOnly;
        screen = host.formPage("account", L10n.tr("账号中心"), this::leave);
        directoryAt = 0;
        clearDirectory();
        computers = null;
        if (expireIfNeeded()) return;
        nextCheck = retryAt;
        render();
        schedule();
    }

    private void render() {
        if (screen == null || destroyed || editor != null || loginDevices != null || recovery != null) return;
        main.removeCallbacks(sendTimer);
        mailAddress = verificationCode = password = null;
        loginModes = null;
        sendCode = loginAction = mailFeedback = forgot = register = null;
        agreed = null;
        screen.removeAllViews();
        // 快捷入口和个人中心共用列表、过期检查及连接流程，返回键仍回到原来的页签。
        if (computersOnly && profile != null) {
            host.setFormTitle(L10n.tr("我的电脑"));
            renderNotice();
            renderComputers();
            return;
        }
        host.setFormTitle(L10n.tr(profile != null ? "个人中心" : "账号中心"));
        LinearLayout header = ui.column();
        screen.addView(header, ui.size(-1, -2));
        boolean compact = profile == null && token == null && challenge == null;
        if (!compact) ui.card(header, 15);
        LinearLayout heading = ui.row();
        if (profile == null) heading.addView(ui.brand(), ui.size(44, 44));
        else heading.addView(AccountAvatar.view(ui, profile.avatar()), ui.size(54, 54));
        LinearLayout identity = ui.column();
        identity.setPaddingRelative(ui.dp(13), 0, 0, 0);
        String title = profile != null ? profile.nickname() : challenge != null
                ? L10n.tr("设备码登录") : ui.context.getString(R.string.app_name);
        TextView name = ui.text(title, compact ? 24 : 20, true);
        if (android.os.Build.VERSION.SDK_INT >= 28) name.setAccessibilityHeading(true);
        name.setMaxLines(2);
        if (android.os.Build.VERSION.SDK_INT >= 29)
            name.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        identity.addView(name);
        View summary = heading;
        TextView expiry = null;
        heading.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
        if (profile != null) {
            TextView id = ui.text("ID  " + profile.userId(), 13, false);
            id.setTextColor(MobileUi.SECONDARY);
            id.setTextDirection(View.TEXT_DIRECTION_LTR);
            identity.addView(id);
            // 仅用系统时间展示本地日期。会话有效性仍由包含休眠时间的单调时钟判断。
            long left = Math.max(0L, expiresAt - SystemClock.elapsedRealtime());
            var end = new java.util.Date(System.currentTimeMillis() + left);
            expiry = ui.text(L10n.tr("登录有效至") + "  "
                    + android.text.format.DateFormat.getDateFormat(host).format(end) + " "
                    + android.text.format.DateFormat.getTimeFormat(host).format(end), 12, false);
            expiry.setTextColor(MobileUi.SECONDARY);
            expiry.setPadding(0, ui.dp(6), 0, ui.dp(12));
            expiry.setGravity(Gravity.CENTER);
            expiry.setSaveEnabled(false);
            var edit = ui.action(L10n.tr("编辑资料"), MobileUi.accent(), () -> edit(false));
            edit.setTextSize(14);
            edit.setPaddingRelative(ui.dp(6), 0, 0, 0);
            edit.setSingleLine(false);
            edit.setMaxLines(2);
            edit.setMinWidth(ui.dp(64));
            // 头像和内边距占 67dp，账号 ID 要能整行读完才并排放置编辑入口。
            summary = ui.actionRow(heading, edit, () -> ui.dp(67)
                    + (int) Math.ceil(android.text.Layout.getDesiredWidth(id.getText(), id.getPaint())), false);
        }
        int inset = compact ? 0 : ui.dp(17);
        summary.setPadding(inset, ui.dp(compact ? 9 : 18), inset, 0);
        header.addView(summary, ui.size(-1, -2));
        LinearLayout card = ui.column();
        card.setPadding(inset, ui.dp(12), inset, ui.dp(compact ? 8 : 16));
        header.addView(card, ui.size(-1, -2));
        if (profile != null) {
            if (!profile.deviceLabel().isEmpty()) {
                ui.divider(card);
                var label = ui.text(L10n.tr("设备名称"), 15, false);
                label.setTextColor(MobileUi.SECONDARY);
                label.setPaddingRelative(0, 0, ui.dp(12), 0);
                var value = ui.text(profile.deviceLabel(), 15, false);
                value.setMaxLines(2);
                value.setEllipsize(android.text.TextUtils.TruncateAt.END);
                value.setSaveEnabled(false);
                var device = ui.valueRow(label, value, ui.icon("next", MobileUi.SECONDARY), 18).view();
                device.setMinimumHeight(ui.dp(50));
                WorkspaceViews.command(device, L10n.tr("设备名称") + " " + profile.deviceLabel(), () -> edit(false));
                card.addView(device);
            }
            accountLink(card, passwordTitle(), () -> edit(true));
            accountLink(card, L10n.tr("登录设备"), this::showLoginDevices);
            card.setPadding(inset, ui.dp(14), inset, ui.dp(3));
        } else {
            String message = token != null ? "正在确认登录…"
                    : challenge != null || mode == LoginMode.DEVICE ? "在浏览器中输入设备码，核对后确认登录。请勿转发。"
                    : mode == LoginMode.EMAIL ? "首次登录自动注册。登录后可同步电脑，远程控制仍需单独验证。"
                    : "登录后查看我的电脑";
            var intro = ui.text(L10n.tr(message), 14, false);
            intro.setTextColor(MobileUi.SECONDARY);
            if (android.os.Build.VERSION.SDK_INT >= 29)
                intro.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
            intro.setLineSpacing(ui.dp(4), 1);
            card.addView(intro, ui.size(-1, -2));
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
            code.setTextColor(MobileUi.accent());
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

        deviceName = null;
        if (profile != null) {
            renderComputers();
            var manage = ui.action(L10n.tr("在网页管理账号"), MobileUi.accent(), this::browser);
            manage.setTextSize(14);
            screen.addView(manage);
            screen.addView(expiry, ui.size(-1, -2));
            var exit = ui.action(L10n.tr("退出登录"), MobileUi.RED, this::confirmExit);
            exit.setTextSize(15);
            ui.card(exit, 12);
            screen.addView(exit, ui.size(-1, -2));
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
        renderNotice();
    }

    private void renderNotice() {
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

    private void accountLink(LinearLayout card, String title, Runnable action) {
        ui.divider(card);
        var row = ui.row();
        row.setMinimumHeight(ui.dp(50));
        row.addView(ui.text(title, 15, false), new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(ui.icon("next", MobileUi.SECONDARY), ui.size(18, 18));
        WorkspaceViews.command(row, title, action);
        card.addView(row);
    }

    // 登录界面不再接受账号站点输入，也不读取旧版保留的自定义地址。
    private MobileAccountClient accountClient() {
        return api != null ? api : new MobileAccountClient(MobileAccountClient.OFFICIAL);
    }

    private void switchMode(LoginMode next) {
        if (busy || recovery != null || mode == next) return;
        host.hideKeyboard();
        if (mailAddress != null) mailDraft = mailAddress.getText().toString();
        if (password != null) password.setText("");
        if (verificationCode != null) verificationCode.setText("");
        mailError = note = "";
        mode = next;
        deviceDraft = "";
        render();
    }

    private void renderDeviceForm() {
        deviceName = inputField(fieldTitle("设备名称（可选）"), deviceDraft, L10n.tr("留空使用平台名称"),
                InputType.TYPE_TEXT_VARIATION_NORMAL);
        deviceName.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_GO) return false;
            start();
            return true;
        });
        ui.gap(screen, 20);
        screen.addView(ui.primary(L10n.tr("获取设备码"), this::start), ui.size(-1, 52));
    }

    private TextView fieldTitle(String title) {
        TextView view = ui.text(L10n.tr(title), 14, true);
        view.setPadding(ui.dp(4), ui.dp(16), 0, ui.dp(9));
        screen.addView(view);
        return view;
    }

    private void renderMailForm() {
        String[] titles = {L10n.tr("密码登录"), L10n.tr("验证码登录"), L10n.tr("设备码登录")};
        String[] brief = {L10n.tr("密码"), L10n.tr("验证码"), L10n.tr("设备码")};
        loginModes = new LinearLayout(host) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int available = MeasureSpec.getSize(widthSpec) - getPaddingStart() - getPaddingEnd();
                int slot = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED
                        ? Integer.MAX_VALUE : available / titles.length - ui.dp(6);
                boolean full = true;
                boolean stack = slot < ui.dp(42);
                for (int index = 0; index < titles.length; ++index) {
                    var paint = ((TextView) getChildAt(index)).getPaint();
                    float normal = android.text.Layout.getDesiredWidth(titles[index], paint);
                    float shorter = android.text.Layout.getDesiredWidth(brief[index], paint);
                    full &= normal <= slot;
                    stack |= Math.min(normal, shorter) > slot;
                }
                // 短标题仍放不下时改为整行，保留原来的可访问名称、选中项与键盘焦点。
                setOrientation(stack ? VERTICAL : HORIZONTAL);
                for (int index = 0; index < titles.length; ++index) {
                    var tab = (TextView) getChildAt(index);
                    String label = titles[index];
                    if (!full && !stack && android.text.Layout.getDesiredWidth(brief[index], tab.getPaint()) <= slot)
                        label = brief[index];
                    if (!label.contentEquals(tab.getText())) tab.setText(label);
                    var params = (LayoutParams) tab.getLayoutParams();
                    params.width = stack ? LayoutParams.MATCH_PARENT : 0;
                    params.weight = stack ? 0 : 1;
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        ui.card(loginModes, 12);
        loginModes.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        for (LoginMode item : LoginMode.values()) {
            boolean selected = mode == item;
            var tab = ui.action(titles[item.ordinal()], selected ? MobileUi.accent() : MobileUi.SECONDARY,
                    () -> switchMode(item));
            tab.setContentDescription(titles[item.ordinal()]);
            tab.setTextSize(14);
            tab.setSingleLine(false);
            tab.setMaxLines(2);
            tab.setSelected(selected);
            if (selected) tab.setBackground(ui.background(MobileUi.SOFT_BLUE, 9));
            else tab.setTypeface(Typeface.DEFAULT);
            loginModes.addView(tab, new LinearLayout.LayoutParams(0, -2, 1));
        }
        ui.gap(screen, 12);
        screen.addView(loginModes, ui.size(-1, -2));
        if (mode == LoginMode.DEVICE) { renderDeviceForm(); return; }
        var server = accountClient().origin();
        mailAddress = inputField(fieldTitle("邮箱地址"), mailDraft, L10n.tr("邮箱地址或 QQ 号"),
                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        ui.compactHint(mailAddress, L10n.tr("邮箱或 QQ"));
        mailAddress.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_YES);
        mailAddress.setAutofillHints(View.AUTOFILL_HINT_EMAIL_ADDRESS);
        mailAddress.setTextDirection(View.TEXT_DIRECTION_LTR);
        mailAddress.setImeOptions(EditorInfo.IME_ACTION_NEXT | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        mailAddress.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_NEXT && action != EditorInfo.IME_ACTION_GO) return false;
            // 软键盘下一步只移动焦点，发信始终由用户显式点击。
            if (password != null) password.requestFocus();
            else if (mailChallenge != null || !sendCode.isEnabled()) verificationCode.requestFocus();
            else {
                sendCode.setFocusableInTouchMode(true);
                sendCode.requestFocus();
            }
            return true;
        });
        if (mode == LoginMode.PASSWORD) {
            var title = ui.text(L10n.tr("账号密码"), 14, true);
            title.setPaddingRelative(ui.dp(4), 0, ui.dp(8), 0);
            forgot = ui.action(L10n.tr("忘记密码？"), MobileUi.accent(), this::openRecovery);
            forgot.setTextSize(14);
            forgot.setSingleLine(false);
            forgot.setMaxLines(2);
            screen.addView(ui.actionRow(title, forgot, () -> ui.dp(12) + (int) Math.ceil(
                    android.text.Layout.getDesiredWidth(title.getText(), title.getPaint())), false), ui.size(-1, -2));
            password = passwordField(title, "");
            password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_YES);
            password.setAutofillHints(View.AUTOFILL_HINT_PASSWORD);
            password.setOnEditorActionListener((v, action, event) -> {
                if (action != EditorInfo.IME_ACTION_GO) return false;
                passwordLogin();
                return true;
            });
            mailFeedback = ui.text("", 14, false);
            mailFeedback.setTextColor(MobileUi.RED);
            mailFeedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            mailFeedback.setVisibility(View.GONE);
            mailFeedback.setPadding(0, ui.dp(10), 0, 0);
            screen.addView(mailFeedback);
            ui.gap(screen, 22);
            loginAction = ui.primary(L10n.tr("登录"), this::passwordLogin);
            screen.addView(loginAction, ui.size(-1, 52));
            ui.gap(screen, 6);
            register = ui.action(L10n.tr("验证码注册"), MobileUi.accent(), () -> switchMode(LoginMode.EMAIL));
            register.setTextSize(14);
            screen.addView(register, ui.size(-1, -2));
            return;
        }
        String key = "";
        try { key = MobileAccountClient.mailbox(mailDraft); }
        catch (MobileAccountClient.Failure ignored) { /* 由登录和发码按钮触发校验。 */ }
        restoreReceipt(key);
        verificationCode = inputField(fieldTitle("邮箱验证码"), "", L10n.tr("6 位验证码"), InputType.TYPE_TEXT_VARIATION_NORMAL);
        prepareCodeInput(verificationCode);
        verificationCode.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_GO) return false;
            email(true);
            return true;
        });
        sendCode = attachCodeRow(verificationCode, () -> email(false));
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
        var links = ui.row();
        float linkWidth = 0;
        for (String doc : new String[]{"terms","privacy"}) {
            var link = ui.action(L10n.tr(doc.equals("terms") ? "用户协议" : "隐私政策"), MobileUi.accent(),
                    () -> withConsent.accept(() -> openInBrowser(server + "/" + doc + "/")));
            link.setTextSize(13);
            link.setSingleLine(false);
            link.setMaxLines(2);
            linkWidth = Math.max(linkWidth, android.text.Layout.getDesiredWidth(link.getText(), link.getPaint()));
            links.addView(link, new LinearLayout.LayoutParams(0, -2, 1));
        }
        // 根据译文和当前字号分行，不让隐私政策或用户协议入口被截断。
        var configuration = host.getResources().getConfiguration();
        float available = ui.dp(Math.min(configuration.screenWidthDp, 540) - 40);
        float checkWidth = android.text.Layout.getDesiredWidth(agreed.getText(), agreed.getPaint()) + ui.dp(42);
        boolean stack = checkWidth + linkWidth * 2 + ui.dp(16) > available;
        if (stack) legal.setOrientation(LinearLayout.VERTICAL);
        legal.addView(agreed, ui.size(stack ? -1 : -2, -2));
        legal.addView(links, stack ? ui.size(-1, -2) : new LinearLayout.LayoutParams(0, -2, 1));
        screen.addView(legal, ui.size(-1,-2));
        ui.gap(screen, 8);
        loginAction = ui.primary(L10n.tr("登录 / 注册"), () -> email(true));
        screen.addView(loginAction, ui.size(-1, 52));
        updateSendButton();
    }

    // 登录和改密都允许从邮件粘贴分组数字。带附加文本的剪贴板内容不能自动截取。
    private void prepareCodeInput(EditText codeInput) {
        codeInput.setRawInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        codeInput.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        codeInput.setTextDirection(View.TEXT_DIRECTION_LTR);
        codeInput.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_YES);
        codeInput.setAutofillHints("emailOTPCode");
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
    }

    private TextView attachCodeRow(EditText code, Runnable request) {
        screen.removeView(code);
        var send = ui.action("", MobileUi.accent(), request);
        send.setTextSize(14);
        send.setSingleLine(false);
        send.setMaxLines(2);
        send.setBackground(ui.background(MobileUi.SOFT_BLUE, 10));
        send.setMinHeight(ui.dp(52));
        send.setPaddingRelative(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6));
        // 同时为发送和重发预留宽度，倒计时期间输入框、焦点和光标位置保持不变。
        float widest = Math.max(android.text.Layout.getDesiredWidth(L10n.tr("获取验证码"), send.getPaint()),
                android.text.Layout.getDesiredWidth(L10n.tr("重新发送"), send.getPaint()));
        send.setMinWidth(Math.max(ui.dp(113), (int) Math.ceil(widest) + ui.dp(20)));
        var row = ui.actionRow(code, send, () -> code.getPaddingStart() + code.getPaddingEnd() + ui.dp(4)
                + (int) Math.ceil(Math.max(android.text.Layout.getDesiredWidth(code.getHint(), code.getPaint()),
                code.getPaint().measureText("000000"))), true, 10);
        screen.addView(row, ui.size(-1, -2));
        return send;
    }

    // 两种用途只共享同一邮箱的发信冷却，不共享验证码、回执或安装标识。
    private long mailRetryAt(String email) {
        var login = receipts.get(email);
        var reset = resetReceipts.get(email);
        return Math.max(mailLimit, Math.max(login == null ? 0 : login.retryAt(),
                reset == null ? 0 : reset.retryAt()));
    }

    private void openRecovery() {
        if (destroyed || !foreground || busy || password == null || recovery != null) return;
        generation++;
        host.hideKeyboard();
        mailDraft = mailAddress.getText().toString();
        password.setText("");
        main.removeCallbacks(sendTimer);
        mailAddress = verificationCode = password = null;
        sendCode = loginAction = mailFeedback = forgot = register = null;
        loginModes = null;
        agreed = null;
        mailChallenge = null;
        note = mailError = "";
        recovery = new RecoveryForm();
        recovery.show();
    }

    private void clearRecovery() {
        if (recovery == null) return;
        var form = recovery;
        recovery = null;
        main.removeCallbacks(form.timer);
        form.clearSensitive();
        generation++;
        busy = false;
    }

    private void finishRecovery(String notice, boolean success) {
        var form = recovery;
        if (form == null) return;
        mailDraft = form.address.getText().toString().trim();
        if (!notice.isEmpty()) {
            // 已提交或结果不明的回执不再接受重用。
            String email = form.activeEmail;
            resetReceipts.put(email, new RecoveryReceipt(null, mailRetryAt(email), 0, 0));
            receipts.remove(email);
        }
        clearRecovery();
        mode = LoginMode.PASSWORD;
        host.hideKeyboard();
        render();
        if (!notice.isEmpty()) {
            mailFeedback.setTextColor(success ? MobileUi.GREEN : MobileUi.AMBER);
            mailFeedback.setText(L10n.tr(notice));
            mailFeedback.setVisibility(View.VISIBLE);
        }
    }

    private final class RecoveryForm {
        private EditText address, code, next, confirm;
        private TextView send, submit, status;
        private String activeEmail = "", error = "";
        private boolean submitting;
        private final Runnable timer = this::update;

        void show() {
            host.setFormTitle(L10n.tr("找回密码"));
            screen.removeAllViews();
            var hint = ui.text(L10n.tr("使用已绑定邮箱的验证码重置密码，所有设备和网页将退出登录。"), 14, false);
            if (android.os.Build.VERSION.SDK_INT >= 29)
                hint.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
            hint.setTextColor(MobileUi.SECONDARY);
            hint.setLineSpacing(ui.dp(4), 1);
            screen.addView(hint);
            address = inputField(fieldTitle("邮箱地址"), mailDraft, L10n.tr("邮箱地址或 QQ 号"),
                    InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
            ui.compactHint(address, L10n.tr("邮箱或 QQ"));
            address.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_YES);
            address.setAutofillHints(View.AUTOFILL_HINT_EMAIL_ADDRESS);
            address.setTextDirection(View.TEXT_DIRECTION_LTR);
            address.setImeOptions(EditorInfo.IME_ACTION_NEXT | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            code = inputField(fieldTitle("邮箱验证码"), "", L10n.tr("6 位验证码"), InputType.TYPE_TEXT_VARIATION_NORMAL);
            prepareCodeInput(code);
            code.setImeOptions(EditorInfo.IME_ACTION_NEXT | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            send = attachCodeRow(code, this::request);
            status = ui.text("", 13, false);
            status.setPaddingRelative(ui.dp(3), ui.dp(8), 0, 0);
            status.setLineSpacing(ui.dp(3), 1);
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            screen.addView(status, ui.size(-1, -2));
            next = passwordField(fieldTitle("新密码"), L10n.tr("密码需为 8 至 64 个字符。"));
            next.setImeOptions(EditorInfo.IME_ACTION_NEXT | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            confirm = passwordField(fieldTitle("确认新密码"), "");
            confirm.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            confirm.setOnEditorActionListener((v, action, event) -> {
                if (action != EditorInfo.IME_ACTION_DONE) return false;
                submit();
                return true;
            });
            var corrections = new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable text) {
                    if (code.getError() != null && code.length() == 6) code.setError(null);
                    if (next.getError() != null && MobileAccountClient.validPassword(next.getText().toString()))
                        next.setError(null);
                    if (confirm.getError() != null && android.text.TextUtils.equals(next.getText(), confirm.getText()))
                        confirm.setError(null);
                }
            };
            code.addTextChangedListener(corrections);
            next.addTextChangedListener(corrections);
            confirm.addTextChangedListener(corrections);
            ui.gap(screen, 24);
            submit = ui.primary(L10n.tr("重置密码"), this::submit);
            screen.addView(submit, ui.size(-1, 52));
            address.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable text) {
                    if (recovery != RecoveryForm.this) return;
                    // 禁用的输入框仍可能被自动填充服务改写。更换邮箱后不再接收旧请求的回调。
                    if (busy) {
                        if (submitting) {
                            address.removeTextChangedListener(this);
                            address.setText(activeEmail);
                            finishRecovery("未能确认重置结果，请先尝试用新密码登录。", false);
                            return;
                        }
                        generation++;
                        busy = false;
                    }
                    clearSensitive();
                    selectAddress();
                }
            });
            selectAddress();
            screen.post(() -> {
                if (recovery == this && screen.getParent() instanceof android.widget.ScrollView scroll) scroll.scrollTo(0, 0);
            });
        }

        void selectAddress() {
            error = "";
            address.setError(null);
            try { activeEmail = MobileAccountClient.mailbox(address.getText().toString()); }
            catch (MobileAccountClient.Failure invalid) { activeEmail = ""; }
            update();
        }

        void clearSensitive() {
            for (var field : new EditText[]{code, next, confirm}) {
                field.setText("");
                field.setError(null);
            }
        }

        void update() {
            main.removeCallbacks(timer);
            if (recovery != this || destroyed) return;
            long now = SystemClock.elapsedRealtime();
            var receipt = resetReceipts.get(activeEmail);
            if (!busy && receipt != null && receipt.challenge() != null && now >= receipt.expiresAt()) {
                code.setText("");
                error = "请为这个邮箱重新获取验证码";
                receipt = new RecoveryReceipt(null, receipt.retryAt(), 0, 0);
                resetReceipts.put(activeEmail, receipt);
            }
            resetReceipts.values().removeIf(r -> r.expiresAt() <= now && r.retryAt() <= now && r.blockedUntil() <= now);
            boolean valid = receipt != null && receipt.challenge() != null && now < receipt.expiresAt();
            long seconds = Math.max(0, (mailRetryAt(activeEmail) - now + 999) / 1000);
            long blockedSeconds = receipt == null ? 0 : Math.max(0, (receipt.blockedUntil() - now + 999) / 1000);
            boolean blocked = blockedSeconds > 0;
            if (blocked) error = "请求过于频繁，请稍后再试。";
            else if ((valid || seconds == 0) && error.equals("请求过于频繁，请稍后再试。")) error = "";
            address.setEnabled(!busy);
            code.setEnabled(!busy && valid);
            next.setEnabled(!busy);
            confirm.setEnabled(!busy);
            send.setEnabled(!busy && seconds == 0);
            send.setText(seconds > 0 ? L10n.format("{0} 秒", seconds) : L10n.tr(valid ? "重新发送" : "获取验证码"));
            send.setTextColor(send.isEnabled() ? MobileUi.accent() : MobileUi.SECONDARY);
            submit.setEnabled(!busy && valid && !blocked);
            submit.setText(blocked
                    ? L10n.format("{0}（{1}）", L10n.tr("重置密码"), L10n.format("{0} 秒", blockedSeconds))
                    : L10n.tr("重置密码"));
            submit.setAlpha(submit.isEnabled() ? 1f : .55f);
            String message = busy ? "正在连接账号服务…" : !error.isEmpty() ? error
                    : valid ? "如果邮箱已绑定账号，请在 5 分钟内输入重置验证码。"
                    : seconds > 0 && receipts.containsKey(activeEmail) ? "请等倒计时结束后获取新验证码，登录验证码不能用于改密。" : "";
            status.setTextColor(busy || message.isEmpty() || (!valid && error.isEmpty()) ? MobileUi.SECONDARY
                    : error.isEmpty() ? MobileUi.GREEN : MobileUi.RED);
            String text = message.isEmpty() ? "" : L10n.tr(message);
            if (!text.contentEquals(status.getText())) status.setText(text);
            status.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
            if (foreground && (seconds > 0 || valid || blocked)) main.postDelayed(timer, 1000);
        }

        void request() {
            if (recovery != this || !foreground || busy || destroyed || !send.isEnabled()) return;
            if (activeEmail.isEmpty()) {
                address.requestFocus();
                address.setError(L10n.tr("请输入有效的邮箱地址或 QQ 号。"));
                return;
            }
            String email = activeEmail;
            int sequence = generation;
            withConsent.accept(() -> {
                long start = SystemClock.elapsedRealtime();
                if (recovery != this || generation != sequence || busy || destroyed || !foreground
                        || !host.hasNetworkConsent() || !email.equals(activeEmail) || start < mailRetryAt(email)) return;
                error = "";
                code.setText("");
                code.setError(null);
                // 新申请会使同址旧码失效。中途返回时也先遵守一分钟的发信冷却。
                receipts.remove(email);
                resetReceipts.put(email, new RecoveryReceipt(null, start + 60_000, 0, 0));
                var client = accountClient();
                api = client;
                perform(() -> client.requestRecovery(email), result -> {
                    resetReceipts.put(email, new RecoveryReceipt(result, start + 1000L * result.retryAfter(),
                            start + 1000L * result.expiresIn(), 0));
                    update();
                    if (foreground && email.equals(activeEmail)) code.requestFocus();
                }, ignored -> {});
                update();
            });
        }

        void submit() {
            if (recovery != this || !foreground || busy || destroyed || !host.hasNetworkConsent()) return;
            update();
            if (!submit.isEnabled()) return;
            var receipt = resetReceipts.get(activeEmail);
            String digits = code.getText().toString(), secret = next.getText().toString();
            if (!digits.matches("[0-9]{6}")) {
                code.requestFocus();
                code.setError(L10n.tr("请输入 6 位验证码"));
            } else if (!MobileAccountClient.validPassword(secret)) {
                next.requestFocus();
                next.setError(L10n.tr("密码需为 8 至 64 个字符。"));
            } else if (!secret.contentEquals(confirm.getText())) {
                confirm.requestFocus();
                confirm.setError(L10n.tr("两次输入的密码不一致"));
            } else {
                submitting = true;
                error = "";
                host.hideKeyboard();
                var client = accountClient();
                perform(() -> client.resetPassword(receipt.challenge(), digits, secret),
                        result -> finishRecovery("密码已重置，请使用新密码登录。", true), ignored -> {});
                update();
            }
        }

        void failure(int http, int retry, MobileAccountClient.MailIssue issue) {
            boolean reset = submitting;
            submitting = false;
            if (reset && http != 400 && http != 404 && http != 429) {
                finishRecovery("未能确认重置结果，请先尝试用新密码登录。", false);
                return;
            }
            long until = SystemClock.elapsedRealtime() + retry * 1000L;
            if (!reset || http == 404) {
                resetReceipts.put(activeEmail, new RecoveryReceipt(null, until, 0, 0));
            } else if (http == 429) {
                var receipt = resetReceipts.get(activeEmail);
                resetReceipts.put(activeEmail, new RecoveryReceipt(receipt.challenge(), Math.max(receipt.retryAt(), until),
                        receipt.expiresAt(), until));
            }
            error = switch (http) {
                case 400 -> switch (issue) {
                    case QQ_ONLY -> "此服务仅支持 QQ 邮箱，请输入 QQ 号或 QQ 邮箱。";
                    case INVALID_EMAIL -> "请输入有效的邮箱地址或 QQ 号。";
                    case INVALID_PASSWORD -> "密码需为 8 至 64 个字符。";
                    default -> "请核对邮箱和验证码，过期后请重新获取。";
                };
                case 404 -> "当前服务暂不支持此操作。";
                case 429 -> "请求过于频繁，请稍后再试。";
                case 503 -> issue == MobileAccountClient.MailIssue.DELIVERY_FAILED
                        ? "验证码邮件投递失败，请稍后重新获取。" : "无法连接账号服务，请检查网络后重试。";
                default -> "无法确认验证码是否发出，请稍后重试。";
            };
            if (reset && issue != MobileAccountClient.MailIssue.INVALID_PASSWORD) code.setText("");
            update();
            if (reset && foreground && code.isEnabled()) code.requestFocus();
        }
    }

    private String installation(String origin) {
        var saved = origin.equals(preferences.getString("origin", "")) ? preferences.getString("installation", "") : "";
        if (saved != null && saved.matches("[a-zA-Z0-9_-]{20,80}")) return saved;
        return installDraft.isEmpty() ? UUID.randomUUID().toString() : installDraft;
    }

    private void passwordLogin() {
        if (destroyed || busy || password == null || !foreground) return;
        final String email;
        try {
            email = MobileAccountClient.mailbox(mailAddress.getText().toString());
        } catch (MobileAccountClient.Failure invalid) {
            mailAddress.requestFocus();
            mailAddress.setError(L10n.tr("请输入有效的邮箱地址或 QQ 号。"));
            return;
        }
        var field = password;
        if (!MobileAccountClient.validPassword(field.getText().toString())) {
            field.requestFocus();
            mailFeedback.setTextColor(MobileUi.RED);
            mailFeedback.setText(L10n.tr("密码需为 8 至 64 个字符。"));
            mailFeedback.setVisibility(View.VISIBLE);
            return;
        }
        int sequence = generation;
        String original = mailAddress.getText().toString();
        withConsent.accept(() -> {
            if (sequence != generation || destroyed || !foreground || busy || !host.hasNetworkConsent()
                    || password != field || !original.contentEquals(mailAddress.getText())) return;
            String secret = field.getText().toString();
            if (!MobileAccountClient.validPassword(secret)) return;
            var client = accountClient();
            api = client;
            var id = installation(client.origin());
            mailDraft = email;
            note = mailError = "";
            emailRequest = mailSubmitting = true;
            long start = SystemClock.elapsedRealtime();
            perform(() -> client.passwordLogin(email, id, secret), result -> {
                preferences.edit().putString("origin", client.origin()).putString("installation", id).apply();
                field.setText("");
                clearMail();
                acceptGrant(result, start);
            }, stale -> revoke(client, stale.token()));
            setMailBusy(true, true);
        });
    }

    private void restoreReceipt(String key) {
        long now = SystemClock.elapsedRealtime();
        receipts.values().removeIf(receipt -> receipt.retryAt() <= now && receipt.expiresAt() <= now);
        Receipt receipt = receipts.get(key);
        resendAfter = mailRetryAt(key);
        mailChallenge = receipt == null || receipt.expiresAt() <= now ? null : receipt.challenge();
        codeUntil = mailChallenge == null ? 0 : receipt.expiresAt();
        if (receipt != null && receipt.challenge() != null) installDraft = receipt.installation();
    }

    private void setMailBusy(boolean sending, boolean login) {
        if (screen == null || mailAddress == null) return;
        mailAddress.setEnabled(!sending);
        for (int i = 0; i < loginModes.getChildCount(); i++)
            loginModes.getChildAt(i).setEnabled(!sending);
        if (forgot != null) forgot.setEnabled(!sending);
        if (register != null) register.setEnabled(!sending);
        if (password != null) {
            password.setEnabled(!sending);
            mailFeedback.setTextColor(MobileUi.RED);
            mailFeedback.setText(mailError);
            mailFeedback.setVisibility(mailError.isEmpty() ? View.GONE : View.VISIBLE);
        } else {
            verificationCode.setEnabled(!sending);
            agreed.setEnabled(!sending);
        }
        loginAction.setEnabled(!sending);
        loginAction.setAlpha(sending ? .72f : 1f);
        loginAction.setText(L10n.tr(sending && login ? "正在确认登录…" : password != null ? "登录" : "登录 / 注册"));
        updateSendButton();
    }

    private void clearMail() {
        main.removeCallbacks(sendTimer);
        mailChallenge = null;
        mailDraft = installDraft = "";
        receipts.clear();
        resetReceipts.clear();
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
        sendCode.setText(seconds == 0 ? L10n.tr(mailChallenge == null ? "获取验证码" : "重新发送") : L10n.format("{0} 秒", seconds));
        sendCode.setTextColor(sendCode.isEnabled() ? MobileUi.accent() : MobileUi.SECONDARY);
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
        var client = accountClient();
        String origin = client.origin();
        withConsent.accept(() -> {
            if (current != generation || destroyed || !foreground || busy || !host.hasNetworkConsent()
                    || original != mailAddress || !raw.contentEquals(mailAddress.getText())
                    || login && (!agreed.isChecked()
                    || !code.contentEquals(verificationCode.getText()))) return;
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
                resetReceipts.remove(addressValue);
                mailChallenge = null;
                codeUntil = 0;
                verificationCode.setText("");
                String install = installation(origin);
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
                    // 登录码与改密码的邮件共用发信间隔。保留原始截止时刻，不能从登录成功重新计时。
                    passwordRetryAt = resendAfter;
                    waitingAfterLogin = true;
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

    private EditText passwordField(TextView title, String hint) {
        EditText input = inputField(title, "", hint, InputType.TYPE_TEXT_VARIATION_PASSWORD);
        if (!hint.isEmpty()) ui.compactHint(input, L10n.tr("8–64 个字符"));
        input.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        input.setTypeface(Typeface.DEFAULT);
        input.setPaddingRelative(ui.dp(15), ui.dp(11), ui.dp(50), ui.dp(11));
        screen.removeView(input);
        var box = new android.widget.FrameLayout(host);
        box.addView(input, new android.widget.FrameLayout.LayoutParams(-1, -2));
        var eye = ui.icon("eye", MobileUi.SECONDARY);
        var toggle = ui.iconButton(eye, L10n.tr("显示密码"), button -> {
            if (!input.isEnabled()) return;
            boolean reveal = input.getTransformationMethod() != null;
            int start = input.getSelectionStart(), end = input.getSelectionEnd();
            input.setTransformationMethod(reveal ? null : android.text.method.PasswordTransformationMethod.getInstance());
            if (start >= 0 && end >= 0) input.setSelection(start, end);
            eye.setName(reveal ? "eye_off" : "eye");
            button.setContentDescription(L10n.tr(reveal ? "隐藏密码" : "显示密码"));
        });
        // 切换字段就恢复遮挡，防止已显示的旧密码在提交时一直留在屏幕上。
        input.setOnFocusChangeListener((v, focused) -> {
            if (focused || input.getTransformationMethod() != null) return;
            input.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
            eye.setName("eye");
            toggle.setContentDescription(L10n.tr("显示密码"));
        });
        toggle.setBackground(null);
        box.addView(toggle, new android.widget.FrameLayout.LayoutParams(ui.dp(48), ui.dp(48),
                Gravity.END | Gravity.CENTER_VERTICAL));
        screen.addView(box, ui.size(-1, -2));
        return input;
    }

    private void start() {
        if (busy || deviceName == null || !foreground) return;
        final String rawLabel = deviceName.getText().toString();
        final String label;
        try {
            label = MobileAccountClient.checkedLabel(rawLabel);
        } catch (MobileAccountClient.Failure invalid) {
            deviceName.setError(L10n.tr("设备名称可留空，填写时请使用 1 至 24 个可显示字符。"));
            deviceName.requestFocus();
            return;
        }
        ((InputMethodManager)host.getSystemService(Context.INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(deviceName.getWindowToken(), 0);
        final int current = generation;
        withConsent.accept(() -> {
            if (destroyed || current != generation || screen == null || busy || !host.hasNetworkConsent()
                    || !foreground || deviceName == null || !rawLabel.contentEquals(deviceName.getText())) return;
            var client = accountClient();
            api = client;
            deviceDraft = rawLabel;
            note = "";
            String origin = client.origin();
            String installId = installation(origin);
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
        host.hideKeyboard();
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

    AccountDeviceFilter activeDeviceFilter() {
        if (screen == null || !foreground || !hasProfile() || editor != null || exitDialog != null || busy) return null;
        if (loginDevices != null) return loginDevices.deviceFilter();
        return directory == null ? null : directory.deviceFilter();
    }

    // 登录设备只在明确打开子页后查询，切换页面时取消旧列表和确认框的回写。
    private void showLoginDevices() {
        if (loginDevices != null || editor != null || screen == null || !foreground || expireIfNeeded()
                || !hasProfile() || !host.hasNetworkConsent()) return;
        generation++;
        busy = resolving = false;
        pendingComputer = null;
        note = "";
        host.hideKeyboard();
        host.setFormTitle(L10n.tr("登录设备"));
        loginDevices = new LoginDevicesPage(ui, screen, this::requestSessions);
        loginDevices.refresh();
        schedule();
    }

    private boolean requestSessions(LoginDevicesPage owner, MobileAccountClient.LoginDevice selected) {
        if (owner != loginDevices || screen == null || busy || !foreground || expireIfNeeded()
                || !hasProfile() || !host.hasNetworkConsent()) return false;
        var client = api;
        String current = token;
        perform(() -> selected == null ? client.sessions(current) : client.revokeSession(current, selected),
                owner::received, ignored -> {});
        return true;
    }

    private void closeLoginDevices() {
        if (loginDevices == null) return;
        host.hideKeyboard();
        loginDevices.close();
        loginDevices = null;
        generation++;
        busy = false;
    }

    // 编辑期间暂停目录刷新，保留未提交的输入，并继续执行会话到期清理。
    private void edit(boolean security) {
        if (editor != null || loginDevices != null || screen == null || expireIfNeeded() || !hasProfile()) return;
        generation++;
        busy = false;
        note = "";
        pendingComputer = null;
        resolving = false;
        editor = new AccountEditor();
        editor.show(security);
        schedule();
    }

    private void endEdit() {
        if (editor == null) return;
        host.hideKeyboard();
        editor.clear();
        editor = null;
        generation++;
        busy = false;
    }

    void resizeConfirmation() {
        if (editor != null) host.sizeConfirmationDialog(editor.discardDialog);
    }

    private void closeEditor() {
        boolean returnHome = editor != null && editor.fromHome;
        endEdit();
        if (returnHome) {
            leave();
            return;
        }
        nextCheck = retryAt;
        render();
        schedule();
    }

    void photoResult(Uri uri) {
        if (destroyed || editor == null || !editor.picking || expireIfNeeded() || busy) return;
        AccountEditor form = editor;
        form.picking = false;
        if (uri == null) return;
        form.setBusy(true);
        int sequence = generation;
        var resolver = host.getContentResolver();
        worker.execute(() -> {
            String result;
            try { result = AccountAvatar.photo(resolver, uri); }
            catch (java.io.IOException | RuntimeException badImage) { result = ""; }
            String value = result;
            main.post(() -> {
                if (destroyed || sequence != generation || form != editor || expireIfNeeded()) return;
                form.setBusy(false);
                if (value.isEmpty()) form.feedback("无法读取图片，请重新选择。", true);
                else form.choose(value);
            });
        });
    }

    private final class AccountEditor {
        private MobileAccountClient.Profile before = profile;
        private final MobileAccountClient client = api;
        private final String session = token;
        private final Runnable countdown = this::updateCode;
        private final TextView status = ui.text("", 14, false);
        private String avatar = before.avatar();
        private EditText nickname, label, current, code, next, confirm;
        private TextView save, send, cooldown;
        private android.widget.ImageView preview;
        private LinearLayout presets;
        private SegmentedControl method;
        private boolean picking, submitting, sending, fromHome, needsRefresh;
        private Dialog discardDialog;

        void show(boolean security) {
            screen.removeAllViews();
            String title = security ? (before.passwordSet() ? "修改密码" : "设置密码") : "编辑资料";
            host.setFormTitle(L10n.tr(title));
            if (security) passwordFields();
            else profileFields();
            status.setSaveEnabled(false);
            status.setPadding(0, ui.dp(12), 0, 0);
            status.setVisibility(View.GONE);
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            screen.addView(status, ui.size(-1, -2));
            ui.gap(screen, security ? 22 : 16);
            save = ui.primary(L10n.tr("保存修改"), this::submit);
            screen.addView(save, ui.size(-1, 52));
            updateSave();
            screen.post(() -> {
                if (editor == this && screen.getParent() instanceof android.widget.ScrollView scroll) scroll.scrollTo(0, 0);
            });
        }

        void profileFields() {
            var box = ui.column();
            box.setGravity(Gravity.CENTER);
            box.setPadding(ui.dp(4), ui.dp(10), ui.dp(4), ui.dp(8));
            ui.card(box, 15);
            preview = AccountAvatar.view(ui, avatar);
            preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            WorkspaceViews.command(preview, L10n.tr("更换头像"), this::pick);
            var photo = ui.action(L10n.tr("选择图片"), MobileUi.accent(), this::pick);
            photo.setTextSize(14);
            box.addView(AccountAvatar.picker(ui, preview, photo), ui.size(-1, -2));
            presets = AccountAvatar.presets(ui);
            for (int i = 1; i <= AccountAvatar.PRESET_COUNT; i++) {
                var cell = ui.column();
                cell.setGravity(Gravity.CENTER);
                String value = "avatar-" + i;
                WorkspaceViews.command(cell, L10n.tr("更换头像") + " " + i, () -> {
                    if (editor == this && discardDialog == null && !picking && foreground && !destroyed) choose(value);
                });
                var icon = AccountAvatar.view(ui, value);
                var ring = ui.row();
                ring.setGravity(Gravity.CENTER);
                ring.addView(icon, ui.size(38, 38));
                cell.addView(ring, ui.size(46, 46));
                presets.addView(cell);
            }
            box.addView(presets, ui.size(-1, -2));
            screen.addView(box, ui.size(-1, -2));
            choose(avatar);
            nickname = profileInput("昵称", before.nickname());
            nickname.setImeOptions(EditorInfo.IME_ACTION_NEXT | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            label = profileInput("设备名称", before.deviceLabel());
            onSubmit(label);
        }

        EditText profileInput(String name, String value) {
            var line = ui.row();
            var title = ui.text(L10n.tr(name), 14, true);
            var count = ui.text("", 13, false);
            count.setTextDirection(View.TEXT_DIRECTION_LTR);
            line.setPadding(ui.dp(4), ui.dp(16), ui.dp(4), ui.dp(9));
            line.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            line.addView(count);
            screen.addView(line);
            EditText input = inputField(title, "", "", InputType.TYPE_TEXT_VARIATION_NORMAL);
            TextView reason = ui.text("", 13, false);
            reason.setTextColor(MobileUi.RED);
            reason.setPadding(ui.dp(4), ui.dp(6), ui.dp(4), 0);
            reason.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            reason.setVisibility(View.GONE);
            MobileUi.wrapLabel(reason);
            // 键盘弹出时让错误说明跟随正在编辑的字段，不能把其他输入框滚走。
            reason.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
                if (!input.hasFocus() || !reason.isShown() || b <= t) return;
                input.requestRectangleOnScreen(new android.graphics.Rect(0, 0, input.getWidth(),
                        b - input.getTop() + ui.dp(6)), true);
            });
            screen.addView(reason, ui.size(-1, -2));
            input.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence text, int start, int before, int after) {}
                @Override public void onTextChanged(CharSequence text, int start, int before, int after) {}
                @Override public void afterTextChanged(Editable text) {
                    // 与接口按 Unicode 码点计数，避免把一个表情误算成两个字符。
                    String trimmed = text.toString().trim();
                    int length = trimmed.codePointCount(0, trimmed.length());
                    int maximum = MobileAccountClient.MAX_LABEL_LENGTH;
                    boolean valid = MobileAccountClient.displayable(trimmed);
                    count.setText(String.format(java.util.Locale.ROOT, "%d / %d", length, maximum));
                    count.setTextColor(valid ? MobileUi.SECONDARY : MobileUi.RED);
                    // 每个输入框有独立提示。只有错误原因变化时才让读屏重新播报。
                    if (!valid) {
                        String message = trimmed.isEmpty() ? L10n.tr("此项不能为空。")
                                : L10n.format("请输入 1 至 {0} 个可显示字符。", maximum);
                        if (!message.contentEquals(reason.getText())) reason.setText(message);
                    }
                    reason.setVisibility(valid ? View.GONE : View.VISIBLE);
                    status.setVisibility(View.GONE);
                    updateSave();
                }
            });
            input.setText(value);
            return input;
        }

        private boolean nameChanged() {
            return !before.nickname().contentEquals(nickname.getText().toString().trim());
        }

        private boolean deviceChanged() {
            return !before.deviceLabel().contentEquals(label.getText().toString().trim());
        }

        boolean profileChanged() {
            return nameChanged() || deviceChanged() || !before.avatar().equals(avatar);
        }

        void dismissDiscard() {
            Dialog current = discardDialog;
            discardDialog = null;
            if (current != null) current.dismiss();
        }

        void requestLeave() {
            // 密码、验证码不保留草稿。已提交的请求仍按原有回执规则处理。
            if (nickname == null || submitting || !profileChanged()) {
                closeEditor();
                return;
            }
            if (discardDialog != null || !foreground || destroyed || expireIfNeeded() || editor != this) return;
            host.hideKeyboard();
            var changed = new java.util.ArrayList<String>();
            if (nameChanged()) changed.add(L10n.tr("昵称"));
            if (deviceChanged()) changed.add(L10n.tr("设备名称"));
            if (!before.avatar().equals(avatar)) changed.add(L10n.tr("更换头像"));

            Dialog dialog = new Dialog(host, R.style.DisconnectDialogTheme);
            discardDialog = dialog;
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            var content = ui.column();
            content.setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(4));
            var title = ui.text(L10n.tr("放弃修改？"), 19, true);
            if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
            MobileUi.wrapLabel(title);
            content.addView(title);
            var fields = ui.text(String.join(" · ", changed), 15, false);
            fields.setTextColor(MobileUi.SECONDARY);
            fields.setPadding(0, ui.dp(10), 0, ui.dp(14));
            MobileUi.wrapLabel(fields);
            content.addView(fields);
            var discard = ui.action(L10n.tr("放弃修改"), MobileUi.RED, () -> {
                // 弹窗取消、切换账号或会话到期后，旧按钮不能关闭另一份草稿。
                if (editor == this && discardDialog == dialog && dialog.isShowing()
                        && foreground && !expireIfNeeded() && session.equals(token)) closeEditor();
            });
            var keep = ui.action(L10n.tr("继续编辑"), MobileUi.accent(), () -> {
                if (discardDialog == dialog) dismissDiscard();
            });
            for (var action : new TextView[]{discard, keep}) {
                action.setSingleLine(false);
                action.setEllipsize(null);
                action.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));
                MobileUi.wrapLabel(action);
            }
            content.addView(discard, ui.size(-1, -2));
            var scroll = new ScrollView(host);
            scroll.addView(content);
            var panel = ui.column();
            ui.card(panel, 18);
            panel.setClipToOutline(true);
            panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
            ui.divider(panel);
            panel.addView(keep, ui.size(-1, -2));
            dialog.setContentView(panel);
            dialog.setOnDismissListener(ignored -> { if (discardDialog == dialog) discardDialog = null; });
            dialog.setCanceledOnTouchOutside(true);
            dialog.show();
            host.sizeConfirmationDialog(dialog);
            keep.requestFocus();
        }

        void updateSave() {
            if (save == null) return;
            boolean enabled = !submitting && (needsRefresh || nickname == null || profileChanged()
                    && MobileAccountClient.displayable(nickname.getText().toString().trim())
                    && MobileAccountClient.displayable(label.getText().toString().trim()));
            save.setText(L10n.tr(needsRefresh ? "刷新" : "保存修改"));
            save.setEnabled(enabled);
            save.setAlpha(enabled ? 1f : .48f);
        }

        void choose(String value) {
            if (submitting) return;
            avatar = value;
            updateSave();
            AccountAvatar.show(ui, preview, value);
            for (int i = 0; i < presets.getChildCount(); i++) {
                var cell = presets.getChildAt(i);
                boolean active = value.equals("avatar-" + (i + 1));
                cell.setSelected(active);
                var ring = ui.background(MobileUi.SURFACE, 30);
                if (active) ring.setStroke(ui.dp(2), MobileUi.BLUE);
                ((LinearLayout) cell).getChildAt(0).setBackground(ring);
            }
            status.setVisibility(View.GONE);
        }

        void pick() {
            if (editor != this || discardDialog != null || picking || submitting || !foreground || destroyed) return;
            try {
                host.hideKeyboard();
                picking = true;
                host.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), MainActivity.PICK_AVATAR);
            } catch (ActivityNotFoundException | SecurityException error) {
                picking = false;
                feedback("此设备没有可用的文件选择器", true);
            }
        }

        EditText secret(TextView title, String hint) {
            var field = passwordField(title, hint);
            field.setImeOptions(EditorInfo.IME_ACTION_NEXT | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            return field;
        }

        void onSubmit(EditText field) {
            field.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            field.setOnEditorActionListener((v, action, event) -> {
                if (action != EditorInfo.IME_ACTION_DONE) return false;
                submit();
                return true;
            });
        }

        void passwordFields() {
            var hint = ui.text(L10n.tr("更新密码后，其他设备和网页将退出登录。"), 14, false);
            hint.setTextColor(MobileUi.SECONDARY);
            hint.setLineSpacing(ui.dp(4), 1);
            screen.addView(hint);
            var currentTitle = before.passwordSet() ? fieldTitle("当前密码") : null;
            if (currentTitle != null) current = secret(currentTitle, "");
            var codeTitle = fieldTitle("邮箱验证码");
            code = inputField(codeTitle, "", L10n.tr("6 位验证码"), InputType.TYPE_TEXT_VARIATION_NORMAL);
            prepareCodeInput(code);
            code.setImeOptions(EditorInfo.IME_ACTION_NEXT | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            send = attachCodeRow(code, this::request);
            View row = (View) code.getParent();
            cooldown = ui.text(L10n.tr("请等倒计时结束后获取新验证码，登录验证码不能用于改密。"), 13, false);
            cooldown.setPadding(0, ui.dp(8), 0, 0);
            cooldown.setTextColor(MobileUi.SECONDARY);
            screen.addView(cooldown, ui.size(-1, -2));
            if (current != null) {
                var currentBox = (View) current.getParent();
                method = SegmentedControl.settings(ui, new String[]{L10n.tr("当前密码"), L10n.tr("验证码验证")},
                        0, true, choice -> {
                            if (submitting) return;
                            host.hideKeyboard();
                            status.setVisibility(View.GONE);
                            current.setText("");
                            code.setText("");
                            currentBox.setVisibility(choice == 0 ? View.VISIBLE : View.GONE);
                            currentTitle.setVisibility(currentBox.getVisibility());
                            row.setVisibility(choice == 1 ? View.VISIBLE : View.GONE);
                            codeTitle.setVisibility(row.getVisibility());
                            updateCode();
                        });
                screen.addView(method, screen.indexOfChild(currentTitle), ui.size(-1, -2));
                method.setPadding(ui.dp(2), ui.dp(2), ui.dp(2), ui.dp(2));
                ((LinearLayout.LayoutParams) method.getLayoutParams()).topMargin = ui.dp(16);
                row.setVisibility(View.GONE);
                codeTitle.setVisibility(row.getVisibility());
            }
            next = secret(fieldTitle("新密码"), L10n.tr("密码需为 8 至 64 个字符。"));
            confirm = secret(fieldTitle("确认新密码"), "");
            onSubmit(confirm);
            updateCode();
        }

        void feedback(String text, boolean error) {
            status.setTextColor(error ? MobileUi.RED : MobileUi.GREEN);
            status.setText(L10n.tr(text));
            status.setVisibility(View.VISIBLE);
        }

        void updateCode() {
            main.removeCallbacks(countdown);
            if (editor != this || send == null || !foreground) return;
            long left = Math.max(0, (passwordRetryAt - SystemClock.elapsedRealtime() + 999) / 1000);
            if (left == 0) waitingAfterLogin = false;
            cooldown.setVisibility(waitingAfterLogin && ((View) code.getParent()).getVisibility() == View.VISIBLE
                    ? View.VISIBLE : View.GONE);
            send.setEnabled(!submitting && left == 0);
            send.setText(left > 0 ? L10n.format("{0} 秒", left) : L10n.tr("获取验证码"));
            send.setTextColor(send.isEnabled() ? MobileUi.accent() : MobileUi.SECONDARY);
            if (left > 0) main.postDelayed(countdown, 1000);
        }

        void setBusy(boolean value) {
            submitting = value;
            if (method != null) method.setOptionsEnabled(!value);
            for (EditText input : new EditText[]{nickname, label, current, code, next, confirm})
                if (input != null) input.setEnabled(!value);
            updateSave();
            if (value) status.setVisibility(View.GONE);
            updateCode();
        }

        void clear() {
            dismissDiscard();
            main.removeCallbacks(countdown);
            for (EditText input : new EditText[]{code, current, next, confirm})
                if (input != null) input.setText("");
        }

        boolean available() {
            return editor == this && discardDialog == null && !busy && !submitting && !destroyed && foreground && host.hasNetworkConsent()
                    && !expireIfNeeded() && session.equals(token);
        }

        void request() {
            if (!available() || SystemClock.elapsedRealtime() < passwordRetryAt) return;
            sending = true;
            code.setText("");
            setBusy(true);
            perform(() -> client.requestPasswordCode(session), seconds -> {
                passwordRetryAt = SystemClock.elapsedRealtime() + seconds * 1000L;
                setBusy(false);
                feedback("验证码已发出，请在 5 分钟内输入。", false);
                code.requestFocus();
            }, ignored -> {});
        }

        // 保留没有冲突的本地草稿。发生冲突的字段先展示服务端的新值，待用户核对后再保存。
        void refreshProfile() {
            needsRefresh = true;
            setBusy(true);
            perform(() -> client.me(session), latest -> {
                if (!latest.userId().equals(before.userId())) {
                    invalidate(L10n.tr("设备码或登录已失效，请重新获取设备码。"));
                    if (host.hasNetworkConsent()) revoke(client, session);
                    return;
                }
                var old = before;
                before = profile = latest;
                needsRefresh = false;
                if (!latest.nickname().equals(old.nickname())) nickname.setText(latest.nickname());
                if (!latest.deviceLabel().equals(old.deviceLabel())) label.setText(latest.deviceLabel());
                setBusy(false);
                if (!latest.avatar().equals(old.avatar()) || !latest.avatarRevision().equals(old.avatarRevision()))
                    choose(latest.avatar());
                host.refreshAccountEntry();
                feedback("其他设备已更新资料，请核对后再保存。", false);
            }, ignored -> {});
        }

        void failure(int http, int retry, MobileAccountClient.MailIssue issue) {
            if (needsRefresh) {
                setBusy(false);
                feedback("资料已变化，请刷新后重试。", true);
                return;
            }
            if (http == 409 || issue == MobileAccountClient.MailIssue.PROFILE_CHANGED) {
                if (nickname != null) {
                    refreshProfile();
                    return;
                }
                Toast.makeText(host, L10n.tr("资料已变化，请刷新后重试。"), Toast.LENGTH_LONG).show();
                closeEditor();
                return;
            }
            if (sending && retry > 0) passwordRetryAt = SystemClock.elapsedRealtime() + retry * 1000L;
            String message = switch (issue) {
                case INVALID_CREDENTIALS -> "账号或密码错误";
                case INVALID_CODE -> "请核对邮箱和验证码，过期后请重新获取。";
                case INVALID_PASSWORD -> "密码需为 8 至 64 个字符。";
                case EMAIL_REQUIRED -> "请先在网页绑定邮箱。";
                case DELIVERY_FAILED -> "验证码邮件投递失败，请稍后重新获取。";
                default -> switch (http) {
                    case 429 -> "请求过于频繁，请稍后再试。";
                    case 404 -> "当前服务暂不支持此操作。";
                    default -> sending ? "无法确认验证码是否发出，请稍后重试。" : "保存失败，请重试";
                };
            };
            setBusy(false);
            feedback(message, true);
        }

        void submit() {
            if (!available()) return;
            if (needsRefresh) {
                refreshProfile();
                return;
            }
            Callable<MobileAccountClient.Profile> task;
            if (nickname != null) {
                if (!profileChanged()) return;
                String name = nickname.getText().toString().trim(), device = label.getText().toString().trim();
                if (!MobileAccountClient.displayable(name) || !MobileAccountClient.displayable(device)) {
                    (MobileAccountClient.displayable(name) ? label : nickname).requestFocus();
                    return;
                }
                String image = avatar;
                task = () -> client.saveProfile(session, before, name, device, image);
            } else {
                boolean passwordMode = current != null && ((View) current.getParent()).getVisibility() == View.VISIBLE;
                String old = passwordMode ? current.getText().toString() : "";
                String digits = passwordMode ? "" : MobileAccountClient.normalDigits(code.getText().toString().trim());
                String secret = next.getText().toString();
                if (!passwordMode && !digits.matches("[0-9]{6}")) {
                    code.requestFocus();
                    feedback("请输入 6 位验证码", true);
                    return;
                }
                if ((passwordMode && !MobileAccountClient.validPassword(old)) || !MobileAccountClient.validPassword(secret)) {
                    (passwordMode && !MobileAccountClient.validPassword(old) ? current : next).requestFocus();
                    feedback("密码需为 8 至 64 个字符。", true);
                    return;
                }
                if (!secret.contentEquals(confirm.getText())) {
                    confirm.requestFocus();
                    feedback("两次输入的密码不一致", true);
                    return;
                }
                task = () -> client.changePassword(session, old, secret, digits);
            }
            host.hideKeyboard();
            sending = false;
            setBusy(true);
            perform(task, updated -> {
                if (!updated.userId().equals(before.userId())) {
                    invalidate(L10n.tr("设备码或登录已失效，请重新获取设备码。"));
                    if (host.hasNetworkConsent()) revoke(client, session);
                    return;
                }
                profile = updated;
                host.refreshAccountEntry();
                Toast.makeText(host, L10n.tr(nickname == null ? "密码已更新" : "资料已保存"), Toast.LENGTH_SHORT).show();
                closeEditor();
            }, updated -> {
                // 用户按返回键后保存仍可能成功。只更新同一会话尚未变化的本地副本，不覆盖新表单。
                if (!session.equals(token) || !before.equals(profile) || !before.userId().equals(updated.userId())) return;
                profile = updated;
                host.refreshAccountEntry();
                if (screen != null && editor == null) render();
            });
        }
    }

    private void clearDirectory() {
        if (directory != null) directory.clear();
        directory = null;
    }

    private void renderComputers() {
        if (directory == null) directory = new AccountComputerList(ui, computersOnly, this::refreshComputers, this::resolve);
        directory.update(computers, directoryReadAt, !note.isEmpty());
        screen.addView(directory.view, ui.size(-1, -2));
    }

    private void refreshComputers() {
        if (busy || token == null || profile == null || screen == null || loginDevices != null
                || editor != null || !foreground || !host.hasNetworkConsent()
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
            // 慢请求可能在凭据过期后才返回。状态按请求起点计算，避免立即反复重试。
            if (directoryAt <= SystemClock.elapsedRealtime()) directoryAt = SystemClock.elapsedRealtime() + 3000;
            computers = list;
            boolean clearAlert = !note.isEmpty();
            note = "";
            if (clearAlert || directory == null) render();
            else directory.update(computers, directoryReadAt, false);
            resumeConnection();
        }, ignored -> {});
        schedule();
    }

    private boolean fresh(MobileAccountClient.Computer computer) {
        return AccountComputerList.fresh(computer, directoryReadAt, SystemClock.elapsedRealtime());
    }

    // 定时刷新与点击可能重叠。只在当前会话重新核对设备标识、名称、平台和有效期后继续。
    private void resumeConnection() {
        var selected = pendingComputer;
        pendingComputer = null;
        if (selected == null || !foreground || screen == null || editor != null || computers == null) return;
        for (var computer : computers) {
            if (computer.id().equals(selected.id()) && computer.label().equals(selected.label())
                    && computer.platform().equals(selected.platform()) && fresh(computer)) {
                resolve(computer);
                return;
            }
        }
        Toast.makeText(host, L10n.tr("电脑状态已变化，请刷新后重试。"), Toast.LENGTH_SHORT).show();
    }

    private void resolve(MobileAccountClient.Computer computer) {
        if (!foreground || screen == null || editor != null || loginDevices != null || token == null || profile == null
                || !host.hasNetworkConsent() || expireIfNeeded() || resolving) return;
        if (computers == null || !computers.contains(computer) || !fresh(computer)) {
            refreshComputers();
            return;
        }
        if (busy) {
            pendingComputer = computer;
            return;
        }
        String current = token;
        if (!host.accountNetworkReady()) {
            int sequence = generation;
            host.enableAccountNetwork(() -> {
                if (sequence != generation || !current.equals(token)) return;
                pendingComputer = computer;
                resumeConnection();
            });
            return;
        }
        var client = api;
        resolving = directoryRequest = true;
        perform(() -> client.resolve(current, computer), peer -> {
            resolving = false;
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
        // 后台或离页只做会话到期清理。请求在途时仍需及时撤下已过期的连接入口。
        if (foreground && screen != null && editor == null && loginDevices == null) {
            if (challenge != null || confirmedExpiresAt != 0) delay = Math.min(delay, 500);
            if (profile != null && directory != null) {
                delay = Math.min(delay, Math.max(0L, directory.nextExpiry() - now));
                directory.showRefreshState(busy, retryAt, now);
                if (!busy && retryAt > now) delay = Math.min(delay, Math.min(1000, retryAt - now));
            }
            if (!busy) delay = Math.min(delay, Math.max(200, Math.max(nextCheck, retryAt) - now));
            if (!busy && profile != null) delay = Math.min(delay, Math.max(200, Math.max(directoryAt, retryAt) - now));
        }
        main.postDelayed(timer, delay);
    }

    private void tick() {
        if (destroyed || expireIfNeeded() || !foreground || screen == null || editor != null
                || loginDevices != null || !host.hasNetworkConsent()) return;
        long now = SystemClock.elapsedRealtime();
        if (challenge != null || confirmedExpiresAt != 0) showTime();
        if (profile != null && directory != null && directory.nextExpiry() <= now)
            directory.update(computers, directoryReadAt, !note.isEmpty());
        if (!busy && profile != null && now >= Math.max(directoryAt, retryAt) && now < nextCheck) {
            refreshComputers();
            return;
        }
        // 网络请求尚在途中也要更新倒计时，但不能同时发起第二次领取。
        if (busy || now < Math.max(nextCheck, retryAt)) {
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
                if (profile == null) host.clearAccountTransfers();
                profile = value;
                if (confirmedExpiresAt != 0) {
                    expiresAt = confirmedExpiresAt;
                    confirmedExpiresAt = 0;
                }
                nextCheck = SystemClock.elapsedRealtime() + 60000;
                note = "";
                if (changed) render();
                resumeConnection();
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
                    busy = resolving = false;
                    pendingComputer = null;
                    if (recovery != null) {
                        recovery.failure(code, retry, issue);
                    } else if (loginDevices != null && code != 401 && code != 403) {
                        loginDevices.failed(code, retry);
                        schedule();
                    } else if (editor != null && code != 401 && code != 403) {
                        editor.failure(code, retry, issue);
                        schedule();
                    } else if (listing && code != 401 && code != 403) {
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
                            case 400 -> password != null ? "账号或密码错误"
                                    : mailSubmitting ? "请核对邮箱和验证码，过期后请重新获取。"
                                    : issue == MobileAccountClient.MailIssue.QQ_ONLY ? "此服务仅支持 QQ 邮箱，请输入 QQ 号或 QQ 邮箱。"
                                    : "请核对邮箱地址和当前服务支持的邮箱类型。";
                            case 503 -> issue == MobileAccountClient.MailIssue.DELIVERY_FAILED
                                    ? "验证码邮件投递失败，请稍后重新获取。" : "无法连接账号服务，请检查网络后重试。";
                            case 408, 502, 504, 524 -> mailSubmitting ? "无法连接账号服务，请检查网络后重试。"
                                    : "无法确认验证码是否发出，请稍后重试。";
                            case 409 -> "设备数量已达上限。请先在账号中心移除不用的设备。";
                            case 429 -> "请求过于频繁，请稍后再试。";
                            case 404 -> password != null ? "当前服务暂不支持此操作。"
                                    : "当前站点尚未开通客户端邮箱登录，可试用设备码登录。";
                            default -> !mailSubmitting && (timeout || malformed)
                                    ? "无法确认验证码是否发出，请稍后重试。" : "无法连接账号服务，请检查网络后重试。";
                        });
                        setMailBusy(false, mailSubmitting);
                        if (password != null) {
                            password.setText("");
                            if (foreground) password.requestFocus();
                        } else if (mailSubmitting && verificationCode != null) {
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
        endEdit();
        closeLoginDevices();
        if (exitDialog != null) exitDialog.dismiss();
        clearRecovery();
        waitingAfterLogin = resolving = false;
        pendingComputer = null;
        passwordRetryAt = 0;
        generation++;
        busy = false;
        main.removeCallbacks(timer);
        challenge = null;
        retryAt = nextCheck = expiresAt = confirmedExpiresAt = 0;
        firstReadDelay = 5;
        token = null;
        if (profile != null) host.clearAccountTransfers();
        profile = null;
        computersOnly = false;
        host.refreshAccountEntry();
        computers = null;
        clearDirectory();
        directoryAt = directoryReadAt = 0;
        clearMail();
        mode = LoginMode.PASSWORD;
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
                    // 旧账号注销较慢时，新账号可能已经输入甚至开始登录。不得重建当前表单。
                    if (!destroyed && generation == current && token == null && foreground && screen != null)
                        Toast.makeText(host, L10n.tr("本机已退出。请在账号中心检查并撤销剩余会话。"),
                                Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void confirmExit() {
        if (exitDialog != null || !hasProfile() || !foreground) return;
        String session = token;
        exitDialog = new AlertDialog.Builder(host)
                .setTitle(L10n.tr("确认退出登录？"))
                .setMessage(profile.nickname())
                .setNegativeButton(L10n.tr("取消"), null)
                .setPositiveButton(L10n.tr("退出登录"), (dialog, button) -> {
                    if (session.equals(token) && hasProfile()) signOut();
                }).create();
        exitDialog.setOnDismissListener(dialog -> exitDialog = null);
        exitDialog.show();
        exitDialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(MobileUi.RED);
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
        if (recovery != null) {
            // 提交已发出时返回，服务端仍可能已生效。丢弃迟到回执，不重复写入。
            finishRecovery(recovery.submitting ? "未能确认重置结果，请先尝试用新密码登录。" : "", false);
            return;
        }
        if (loginDevices != null) {
            closeLoginDevices();
            nextCheck = directoryAt = retryAt;
            render();
            schedule();
            return;
        }
        if (editor != null) { editor.requestLeave(); return; }
        detach();
        pageBack.run();
    }

    void detach() {
        if (screen == null) return;
        endEdit();
        closeLoginDevices();
        if (exitDialog != null) exitDialog.dismiss();
        clearRecovery();
        resolving = false;
        pendingComputer = null;
        screen = null;
        computersOnly = false;
        clearMail();
        // 转场动画还会短暂保留旧页面。离开时清除可见的密码和验证码。
        if (verificationCode != null) verificationCode.setText("");
        if (password != null) password.setText("");
        mailAddress = verificationCode = password = null;
        loginModes = null;
        agreed = null;
        sendCode = loginAction = mailFeedback = forgot = register = null;
        computers = null;
        clearDirectory();
        mode = LoginMode.PASSWORD;
        deviceName = null;
        deviceDraft = "";
        detail = null;
        generation++;
        busy = false;
        main.removeCallbacks(timer);
        if (challenge != null || confirmedExpiresAt != 0) signOut();
        else schedule();
    }

    void foreground(boolean value) {
        boolean resumed = value && !foreground;
        foreground = value;
        if (!value) pendingComputer = null;
        if (expireIfNeeded()) return;
        if (editor != null) {
            if (!value) editor.dismissDiscard();
            editor.updateCode();
        }
        if (recovery != null) recovery.update();
        if (loginDevices != null) {
            if (!value) loginDevices.dismissConfirmation();
            else if (resumed) loginDevices.refresh();
        }
        if (value && challenge == null) nextCheck = directoryAt = retryAt;
        updateSendButton();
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
