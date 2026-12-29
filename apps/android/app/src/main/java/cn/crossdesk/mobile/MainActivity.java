package cn.crossdesk.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.ClipboardManager;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Bundle;
import android.text.*;
import android.text.method.PasswordTransformationMethod;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import cn.crossdesk.mobile.SettingsSearch.Target;

import static cn.crossdesk.mobile.MobileUi.*;

public final class MainActivity extends Activity implements NativeSession.Listener {
    private MobileUi ui;
    private AccountPage accountPage;
    private PageHost pageHost;
    private AboutPages aboutPages;
    private AppUpdateChecker appUpdates;
    private View settingsUpdateDot, aboutUpdateDot, settingsUpdateButton, aboutUpdateRow;
    private TextView aboutUpdateLabel;
    private boolean navigatingBack;
    private FrameLayout canvas, safeArea;
    private LinearLayout root;
    private EditText remote;
    private boolean connectViewOnly;
    private Dialog quickSheet;
    private TextView status, signalBadge, identitySummary;
    private AnnouncementInbox announcementInbox;
    private AnnouncementView announcementView;
    private TextView announcementBadge;
    private View workspaceBadge;
    private View announcementRefresh;
    private String announcementServer="";
    private static final String FIXED_PICTURE = "fixedPicture";
    private static final String AUTO_PICTURE_IN_PICTURE = "autoPictureInPicture";
    private static final String RIGHT_CTRL_AS_WIN = "rightCtrlAsWin", ALT_CAPS_AS_ALT_TAB = "altCapsAsAltTab";
    private SharedPreferences preferences;
    private RecentConnections history;
    private RecentConnections.Visit visit;
    private static final String PLAY_REMOTE_AUDIO = "playRemoteAudio";
    private final RecentConnectionPresence recentPresence=new RecentConnectionPresence();
    private LinearLayout recentGrid;
    private final Runnable presenceTick=new Runnable(){public void run(){
        if(!recentPresence.isConnected())return;
        recentPresence.maintain(android.os.SystemClock.elapsedRealtime());
        mainHandler.postDelayed(this,1000);
    }};
    private RemotePreviewStore previews;
    private RemotePreviewStore.Capture previewCapture;
    private boolean previewCopying,updatingPreviewSwitch;
    private int previewAttempts;
    private Switch previewSwitch;
    private TextView clearPreviewsButton,previewCleanupError;
    private AlertDialog previewDialog;
    private final Runnable previewChanged=this::renderPreviews;
    private NativeSession session, signaling;
    private final android.net.ConnectivityManager.NetworkCallback signalingNetwork =
        new android.net.ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(android.net.Network network) {
                runOnUiThread(() -> verifySignaling());
            }
        };
    private void verifySignaling() {
        if ((signaling == null && session == null) || !hasNetworkConsent()) return;
        boolean canResume = foreground && resumed && !isInPictureInPictureMode() &&
                getSystemService(android.net.ConnectivityManager.class).getActiveNetwork() != null;
        if (signaling != null) signaling.verifySignaling(canResume);
        if (session != null && session != signaling) session.verifySignaling(canResume);
    }
    private void markSignalingBackgrounded() {
        if (signaling != null) signaling.markBackgrounded();
        if (session != null && session != signaling) session.markBackgrounded();
    }
    private String signalingServer="", localIdentity="", signalError="";
    private int signalState=-1;
    private boolean foreground, resumed;
    private boolean keyboardCaptureRequested;
    private boolean pictureInPictureUi;
    private boolean enteredPictureInPicture;
    private BackgroundSession backgroundSession;
    private int videoWidth,videoHeight;
    private final RemotePictureInPicture pictureInPicture=new RemotePictureInPicture();
    private RemoteVideoView video;
    private SessionControls controls;
    private Dialog passwordDialog, progressDialog, privacyDialog;
    private AlertDialog codeServiceDialog;
    private Dialog disconnectDialog;
    private TransferHistory.Pending disconnectTransfers;
    private TextView disconnectMessage, lockAction, disconnectAction, cancelDisconnect;
    private TextView disconnectWarning, saveBeforeDisconnect;
    private AlertDialog connectionDialog;
    private String pendingConnectionMessage="";
    private AlertDialog remoteUpdateDialog;
    private AlertDialog privacyUnlockDialog;
    private RemoteVersionCheck remoteVersionCheck;
    private String host, connectedRemote="", hostPlatform="", remoteClipboard="", pendingPassword="", page="home";
    private int port,selectedDisplay;
    private JSONArray displays=new JSONArray();
    private boolean muted,ready,rememberPassword;
    private boolean remoteServiceAvailable;
    private static final int PICK_FILE=41,SAVE_FILE=42;
    static final int PICK_AVATAR = 43;
    private NativeSession documentSession;
    private java.io.File documentToSave;
    private AlertDialog receivedPicker;
    private final Runnable documentTimeout=()->{if(documentSession!=null&&!foreground)end(L10n.tr("文件选择已超时，会话已结束"));};
    private RemoteVideoSettings videoSettings=new RemoteVideoSettings(1);
    private SharedPreferences sessionDefaults;
    private final android.os.Handler mainHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable videoSettingsTimeout;
    private RemoteDisplayResolutions displayResolutions=new RemoteDisplayResolutions();
    private Runnable displayResolutionTimeout;
    private final RemotePhysicalKeyboard physicalKeyboard = new RemotePhysicalKeyboard((code, down) -> {
        if (session != null) session.key(code, down);
    }, this::sendText);
    private final InputManager.InputDeviceListener inputDevices = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int id) {}
        @Override public void onInputDeviceChanged(int id) { physicalKeyboard.releaseDevice(id); }
        @Override public void onInputDeviceRemoved(int id) {
            physicalKeyboard.releaseDevice(id);
            if (video != null) video.inputDeviceRemoved(id);
        }
    };
    private Runnable backAction;

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("connectViewOnly", connectViewOnly);
    }

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        connectViewOnly = state != null && state.getBoolean("connectViewOnly");
        getSystemService(InputManager.class).registerInputDeviceListener(inputDevices, null);
        getSystemService(android.net.ConnectivityManager.class).registerDefaultNetworkCallback(signalingNetwork);
        ui=new MobileUi(this);history=new RecentConnections(this);
        pageHost=new PageHost(this);setContentView(pageHost);
        // Session menus, editors and view-only mode can change within the
        // same window. Observe the activity tree once across reconnections.
        if (Build.VERSION.SDK_INT >= 36 && Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1) {
            pageHost.getViewTreeObserver().addOnGlobalLayoutListener(this::syncKeyboardCapture);
            pageHost.getViewTreeObserver().addOnGlobalFocusChangeListener((old, next) -> syncKeyboardCapture());
        }
        preferences=getSharedPreferences("settings",MODE_PRIVATE);host=preferences.getString("host","");port=preferences.getInt("port",9099);
        // 仅迁移旧版内置服务的地址，不改用户自建服务，也不跨服务复用凭据。
        if ("189.24.71.159".equals(host) && port == 19099) {
            String preset = NativeSession.publicServerPreset();
            if (DeviceCode.hasPreset(preset) && preset.endsWith(":" + port)) {
                host = preset.substring(0, preset.indexOf(':'));
                preferences.edit().putString("host", host).apply();
            }
        }
        physicalKeyboard.setRightCtrlAsWin(preferences.getBoolean(RIGHT_CTRL_AS_WIN, false));
        physicalKeyboard.setAltCapsAsAltTab(preferences.getBoolean(ALT_CAPS_AS_ALT_TAB, false));
        recentPresence.sender=ids->{if(signaling!=null&&!signaling.isClosed())signaling.presenceRequest(ids);};
        recentPresence.changed=this::renderRecentConnections;
        sessionDefaults = preferences;
        accountPage = new AccountPage(this, ui, this::settings, accepted -> {
            if (hasNetworkConsent()) accepted.run();
            else consent(accepted);
        });
        remoteVersionCheck=new RemoteVersionCheck(this::showRemoteUpdate);
        appUpdates=new AppUpdateChecker(applicationVersion(),this::renderAppUpdates);
        previews=RemotePreviewStore.get(this);previews.addListener(previewChanged);previews.enforceConsent();
        announcementInbox=new AnnouncementInbox(new java.io.File(getNoBackupFilesDir(),"AnnouncementReads"));
        announcementInbox.sender=(request,id)->{if(signaling!=null&&!signaling.isClosed())signaling.announcementRequest(request,id);else announcementInbox.failed(id);};
        announcementInbox.changed=this::renderAnnouncements;
        home("");
    }
    private int dp(float value){return ui.dp(value);}
    private LinearLayout column(){return ui.column();}
    private LinearLayout row(){return ui.row();}
    private TextView text(String title,int size,boolean bold){return ui.text(title,size,bold);}
    private String serverKey(){return host.isEmpty() ? "offline" : host+":"+port;}
    private void toast(String value){Toast.makeText(this,value,Toast.LENGTH_SHORT).show();}
    void hideKeyboard(){((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(root.getWindowToken(),0);root.clearFocus();}
    // Legacy inset handling also includes the IME on non-session pages. The
    // decor-fitting call below is restricted to Android 11–14.
    @SuppressWarnings("deprecation")
    private void installRoot(String nextPage,boolean dark){
        // 进入设置子页只保留内存草稿，不隐式启用服务。离开设置流程后丢弃未保存的内容。
        if (captureServerDraft != null) captureServerDraft.run();
        captureServerDraft = null;
        if ("home".equals(nextPage) || "session".equals(nextPage)) serverDraft = null;
        // 非返回键导航同样要使等待中的设备授权失效，避免离开账号页后继续轮询。
        if (accountPage != null && "account".equals(page) && !"account".equals(nextPage)) accountPage.detach();
        PageHost.Motion motion=PageHost.Motion.NONE;
        if(canvas!=null&&foreground&&!page.equals(nextPage)){
            if(nextPage.equals("session"))motion=PageHost.Motion.SESSION_IN;
            else if(page.equals("session"))motion=PageHost.Motion.SESSION_OUT;
            else motion=navigatingBack||nextPage.equals("home")?PageHost.Motion.POP:PageHost.Motion.PUSH;
        }
        if(root!=null)hideKeyboard();page=nextPage;
        navigationTitle = null;
        activeSettingsSearch = null;
        if (!"home".equals(nextPage)) {
            workspace.search = null;
            workspace.query = "";
        }
        syncKeyboardCapture();
        // Remote controls own the IME inset. Android 11–14 otherwise also resize
        // the content, unlike Android 15's enforced edge-to-edge layout.
        if(android.os.Build.VERSION.SDK_INT>=30&&android.os.Build.VERSION.SDK_INT<35)getWindow().setDecorFitsSystemWindows(!dark);
        workspaceBadge=null;
        workspace.accountEntry = workspace.profileName = workspace.profileDetail = null;
        workspace.profileAvatar = null;
        workspace.profileActions = null;
        workspace.passwordEntry = null;
        accountSettingsEntry = null;
        signalBadge=null;identitySummary=null;announcementBadge=null;announcementView=null;announcementRefresh=null;
        settingsUpdateDot=null;aboutUpdateDot=null;settingsUpdateButton=null;aboutUpdateRow=null;aboutUpdateLabel=null;
        previewSwitch=null;clearPreviewsButton=null;previewCleanupError=null;recentGrid=null;
        canvas=new FrameLayout(this);canvas.setBackgroundColor(dark?Color.BLACK:BACKGROUND);
        // 远控画面、指针和可拖动工具栏使用屏幕绝对坐标，本地界面才跟随系统语言镜像。
        if ("session".equals(nextPage)) canvas.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        safeArea=new FrameLayout(this);canvas.addView(safeArea,new FrameLayout.LayoutParams(-1,-1));
        root=ui.pageColumn(dark?0:nextPage.equals("home")?1200:720);
        safeArea.addView(root,new FrameLayout.LayoutParams(-1,-1,Gravity.TOP|Gravity.CENTER_HORIZONTAL));
        safeArea.setOnApplyWindowInsetsListener((view,insets)->{
            if(dark&&(pictureInPictureUi||isInPictureInPictureMode())){view.setPadding(0,0,0,0);return insets;}
            if ("home".equals(nextPage) && android.os.Build.VERSION.SDK_INT >= 30) {
                // 各页签只在输入框获得焦点期间避让键盘，切页收起键盘时不留下大块空白。
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                int bottom = bars.bottom;
                if (view.findFocus() instanceof EditText) {
                    bottom = Math.max(bottom, insets.getInsets(WindowInsets.Type.ime()).bottom);
                }
                view.setPadding(bars.left, bars.top, bars.right, bottom);
            } else if(dark&&android.os.Build.VERSION.SDK_INT>=30){
                android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                view.setPadding(bars.left,bars.top,bars.right,bars.bottom);
                if(controls!=null)controls.keyboardInsets(Math.max(0,insets.getInsets(WindowInsets.Type.ime()).bottom-bars.bottom),insets.isVisible(WindowInsets.Type.ime()),bars.bottom);
            }else view.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),insets.getSystemWindowInsetRight(),insets.getSystemWindowInsetBottom());return insets;
        });
        root.setFocusableInTouchMode(true);pageHost.show(canvas,motion);
        applySystemBars();
    }
    // Android 8–10 require system UI flags instead of WindowInsetsController.
    @SuppressWarnings("deprecation")
    private void applySystemBars() {
        boolean sessionPage = "session".equals(page);
        boolean immersive = sessionPage && !isInMultiWindowMode();
        if (video != null) {
            video.setSessionGestureExclusion(immersive && !isInPictureInPictureMode());
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller == null) return;
            int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            controller.setSystemBarsAppearance(sessionPage || MobileUi.DARK ? 0 : light, light);
            int bars = WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars();
            if (immersive) {
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(bars);
            } else {
                controller.show(bars);
            }
        } else {
            int flags = sessionPage || MobileUi.DARK ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            if (immersive) flags |= View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION;
            getWindow().getDecorView().setSystemUiVisibility(flags);
        }
    }
    private EditText field(String hint,int type){
        EditText v=new EditText(this);v.setHint(hint);v.setContentDescription(hint);v.setInputType(type);v.setSingleLine(true);v.setTextSize(17);v.setTextColor(INK);v.setHintTextColor(SECONDARY);
        v.setPadding(dp(14),0,dp(14),0);v.setBackground(ui.background(BACKGROUND,12));v.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);return v;
    }
    private TextView navigationTitle;

    void setFormTitle(String label) {
        if (navigationTitle != null) navigationTitle.setText(label);
    }

    private LinearLayout navigation(String title,Runnable back){
        LinearLayout bar = row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setMinimumHeight(dp(56));
        bar.setPaddingRelative(dp(12), dp(4), dp(12), dp(4));
        root.addView(bar, ui.size(-1, -2));
        bar.addView(ui.iconButton("back", L10n.tr("返回"), this::navigateBack), ui.size(48, 48));
        TextView label = text(title, 17, true);
        label.setGravity(Gravity.CENTER);
        label.setPaddingRelative(dp(6), 0, dp(6), 0);
        label.setMaxLines(3);
        label.setEllipsize(TextUtils.TruncateAt.END);
        MobileUi.wrapLabel(label);
        if (Build.VERSION.SDK_INT >= 28) label.setAccessibilityHeading(true);
        bar.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        navigationTitle = label;
        if ("settings".equals(page) || "session-settings".equals(page)) {
            bar.addView(ui.iconButton("search", L10n.tr("搜索设置"), this::searchSettings), ui.size(48, 48));
        } else {
            bar.addView(new View(this), ui.size(48, 48));
        }
        backAction = back;
        return bar;
    }
    LinearLayout formPage(String name,String title,Runnable back){
        installRoot(name,false);navigation(title,back);ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        // 平板上限制表单行宽，避免邮箱、密码与保存按钮跨越整块屏幕。
        LinearLayout content = ui.pageColumn("account".equals(name) ? 540 : 700);
        content.setPadding(dp(20), dp(16), dp(20), dp(28));
        scroll.addView(content, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL));
        return content;
    }
    LinearLayout section(LinearLayout content,String title){
        return section(content,title,12);
    }
    private LinearLayout section(LinearLayout content,String title,int radius){
        return section(content,title,radius,null);
    }
    private LinearLayout section(LinearLayout content,String title,int radius,String help){
        if(!title.isEmpty()){
            TextView label=text(title,13,false);label.setTextColor(SECONDARY);label.setPadding(dp(16),dp(12),0,dp(8));
            if(help!=null)label.setTooltipText(help);
            content.addView(label);
        }
        LinearLayout card=column();ui.card(card,radius);content.addView(card);return card;
    }
    void footer(LinearLayout content,String title){TextView v=text(title,12,false);v.setTextColor(SECONDARY);v.setLineSpacing(dp(3),1);v.setPadding(dp(16),dp(8),dp(16),dp(16));content.addView(v);}
    MobileUi.ValueRow link(LinearLayout parent, String title, String detail, Runnable action) {
        var item = linkRow(parent, title, detail);
        item.view().setOnClickListener(v -> action.run());
        return item;
    }
    private MobileUi.ValueRow linkRow(LinearLayout parent, String title, String detail) {
        TextView name = text(title, 16, false);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setMaxLines(3);
        name.setPaddingRelative(0, 0, dp(8), 0);
        TextView value = text(detail, 14, false);
        value.setTextColor(SECONDARY);
        value.setMaxLines(2);
        value.setEllipsize(TextUtils.TruncateAt.END);
        value.setPaddingRelative(0, 0, dp(6), 0);
        var link = ui.valueRow(name, value, ui.icon("next", SECONDARY), 16);
        LinearLayout item = link.view();
        item.setPaddingRelative(dp(16), dp(14), dp(12), dp(14));
        item.setMinimumHeight(dp(52));
        item.setContentDescription(title + (detail.isEmpty() ? "" : "，" + detail));
        item.setClickable(true);
        item.setFocusable(true);
        parent.addView(item);
        return link;
    }
    private boolean isTablet(){
        boolean tablet=getResources().getConfiguration().smallestScreenWidthDp>=600;
        if(android.os.Build.VERSION.SDK_INT>=30){
            android.graphics.Rect bounds=getWindowManager().getMaximumWindowMetrics().getBounds();
            tablet|=Math.min(bounds.width(),bounds.height())>=dp(600);
        }
        return tablet;
    }
    @android.annotation.SuppressLint("SourceLockedOrientationActivity") // Phones keep the portrait home; tablets and multi-window follow user rotation settings.
    private void updateHomeOrientation(){
        int orientation=isTablet()||isInMultiWindowMode()?ActivityInfo.SCREEN_ORIENTATION_FULL_USER:ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
        if(getRequestedOrientation()!=orientation)setRequestedOrientation(orientation);
    }
    private static final class WorkspaceState {
        int tab = WorkspaceViews.DEVICES;
        int transferTab, historyTab;
        DeviceDirectoryOptions.Order deviceOrder = DeviceDirectoryOptions.Order.ONLINE;
        TransferHistory files = new TransferHistory();
        boolean searching, homeOnlineOnly, onlineOnly, favoritesOnly, historyFavorites;
        String query = "", server = "", draft, deviceGroup, historyGroup;
        EditText search;
        TextView accountEntry, profileName, profileDetail, passwordEntry;
        android.widget.ImageView profileAvatar;
        LinearLayout profileActions;
        WorkspaceViews views;

        String group() {
            return tab == WorkspaceViews.HISTORY ? historyGroup : deviceGroup;
        }

        void setGroup(String group) {
            if (tab == WorkspaceViews.HISTORY) historyGroup = group;
            else deviceGroup = group;
        }
    }
    private final WorkspaceState workspace = new WorkspaceState();

    // 离开账号页后保持本地到期提醒，不重建首页，以免打断设备码输入。
    void refreshAccountEntry() {
        String label = L10n.tr(accountPage.hasProfile() ? "我的电脑" : "登录账号");
        if (workspace.accountEntry != null) workspace.accountEntry.setText(label);
        if (workspace.passwordEntry != null) workspace.passwordEntry.setText(accountPage.passwordTitle());
        if (accountSettingsEntry != null) {
            String title = accountPage.profileTitle();
            accountSettingsEntry.detail().setText(title);
            accountSettingsEntry.view().setContentDescription(L10n.tr("账号中心") + "，" + title);
        }
        if (workspace.profileActions != null)
            workspace.profileActions.setVisibility(accountPage.hasProfile() ? View.VISIBLE : View.GONE);
        if (workspace.profileAvatar != null) AccountAvatar.show(ui, workspace.profileAvatar, accountPage.profileAvatar());
        if (workspace.profileName != null) workspace.profileName.setText(accountPage.profileTitle());
        if (workspace.profileDetail != null)
            workspace.profileDetail.setText(accountPage.profileDetail());
    }

    private void openWorkspaceAccount() {
        accountPage.openComputersFromHome(() -> showWorkspace(WorkspaceViews.DEVICES, false));
    }

    private void home(String message) {
        updateHomeOrientation();
        workspace.draft = null;
        showWorkspace(WorkspaceViews.DEVICES, false);
        if (!message.isEmpty()) pendingConnectionMessage = message;
        showConnectionMessage();
    }

    private void showWorkspace(int tab, boolean searching) {
        if (workspace.views == null) workspace.views = new WorkspaceViews(ui);
        if (!serverKey().equals(workspace.server)) {
            workspace.server = serverKey();
            workspace.deviceOrder = DeviceDirectoryOptions.Order.ONLINE;
            workspace.files.clear();
            workspace.transferTab = workspace.historyTab = 0;
            workspace.homeOnlineOnly = workspace.onlineOnly = workspace.favoritesOnly = false;
            workspace.draft = null;
            workspace.deviceGroup = workspace.historyGroup = null;
            workspace.historyFavorites = false;
        }
        if (!searching || workspace.tab != tab) {
            workspace.query = "";
            workspace.favoritesOnly = false;
            workspace.onlineOnly = false;
        }
        workspace.search = null;
        if (workspace.tab != tab) workspace.transferTab = workspace.historyTab = 0;
        workspace.tab = tab;
        workspace.searching = searching;
        backAction = searching || tab != WorkspaceViews.DEVICES
                ? () -> showWorkspace(searching ? tab : WorkspaceViews.DEVICES, false) : null;
        installRoot("home", false);
        WorkspaceViews views = workspace.views;
        views.background(canvas);
        HomeLayout layout = new HomeLayout(ui);
        LinearLayout content = layout.panels;
        if (tab != WorkspaceViews.DEVICES || searching) remote = null;
        if (tab == WorkspaceViews.DEVICES || tab == WorkspaceViews.HISTORY) {
            if (searching) {
                searchBar(this::renderRecentConnections);
            } else {
                boolean historyPage = tab == WorkspaceViews.HISTORY;
                LinearLayout bar = views.toolbar(root, historyPage ? L10n.tr("连接记录") : L10n.tr("我的设备"));
                bar.addView(views.tool("search", L10n.tr("搜索设备"), INK, 22,
                        () -> showWorkspace(tab, true)), ui.size(48, 48));
                if (historyPage) {
                    var filter = views.tool("sliders", L10n.tr("筛选记录"), INK, 22, this::showRecentFilter);
                    filter.setTooltipText(L10n.tr("筛选记录"));
                    bar.addView(filter, ui.size(48, 48));
                } else {
                    bar.addView(views.tool("plus", L10n.tr("添加设备"), INK, 24,
                            () -> connectionOptions(true)), ui.size(48, 48));
                    buildQuickPanel(content);
                }
            }
            recentGrid = column();
            recentGrid.setClipChildren(false);
            recentGrid.setClipToPadding(false);
            content.addView(recentGrid, ui.size(-1, -2));
            recentPresence.watch(history.list(serverKey()), android.os.SystemClock.elapsedRealtime());
            renderRecentConnections();
        } else {
            LinearLayout stack = column();
            content.addView(stack, ui.size(-1, -2));
            if (tab == WorkspaceViews.TRANSFERS) transferPage(stack);
            else {
                views.toolbar(root, L10n.tr("个人页签"));
                profilePage(stack);
            }
        }
        root.addView(layout, new LinearLayout.LayoutParams(-1, 0, 1));
        workspaceBadge = views.navigation(root, tab, searching, next -> {
            if (next != workspace.tab || workspace.searching) showWorkspace(next, false);
            else layout.smoothScrollTo(0, 0);
        });
        updateWorkspaceBadge();
        if (searching) focusEntry(workspace.search);
    }

    private void workspaceHelp() {
        new AlertDialog.Builder(this).setTitle(L10n.tr("使用帮助"))
                .setMessage(L10n.tr("在电脑上打开千里目，然后在这里输入电脑的 9 位设备码和访问密码。"))
                .setPositiveButton(L10n.tr("确定"), null).show();
    }

    private void confirmClearHistory() {
        String server = serverKey();
        new AlertDialog.Builder(this).setTitle(L10n.tr("清空记录"))
                .setMessage(L10n.tr("清空此服务器的连接记录？设备、分组和已保存的设置会保留。"))
                .setNegativeButton(L10n.tr("取消"), null)
                .setPositiveButton(L10n.tr("清空记录"), (dialog, which) -> {
                    if (!server.equals(serverKey()) || workspace.tab != WorkspaceViews.HISTORY
                            || workspace.searching || workspace.historyGroup != null
                            || workspace.historyFavorites || workspace.historyTab != 0) return;
                    if (!history.clearHistory(server)) {
                        toast(L10n.tr("保存失败，请重试"));
                        return;
                    }
                    workspace.historyGroup = null;
                    workspace.historyTab = 0;
                    renderRecentConnections();
                }).show();
    }

    private void focusEntry(EditText editor) {
        editor.post(() -> {
            if (!editor.isAttachedToWindow()) return;
            editor.requestFocus();
            if (!editor.hasSelection()) editor.setSelection(editor.length());
            getSystemService(InputMethodManager.class).showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    private void searchBar(Runnable updateResults) {
        boolean transfers = workspace.tab == WorkspaceViews.TRANSFERS;
        LinearLayout bar = row();
        bar.setPaddingRelative(dp(4), dp(7), dp(16), dp(7));
        // 与清空输入分开。返回按钮固定在起始侧，长译文不挤占搜索区域。
        View back = workspace.views.tool("back", L10n.tr("取消"), accent(), 21,
                () -> showWorkspace(workspace.tab, false));
        back.setTooltipText(L10n.tr("返回"));
        bar.addView(back, ui.size(48, 48));
        LinearLayout box = row();
        box.setPaddingRelative(0, 0, dp(4), 0);
        box.setBackground(ui.background(SURFACE, 14));
        String hint = L10n.tr(transfers ? "搜索文件名、设备或设备码" : "搜索名称、设备码或分组");
        EditText search = field(hint, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setSaveEnabled(false);
        workspace.search = search;
        search.setBackground(null);
        search.setPaddingRelative(dp(14), 0, dp(2), 0);
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        search.setOnEditorActionListener((view, action, event) -> {
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) return false;
            hideKeyboard();
            return true;
        });
        search.setTextSize(15);
        ui.compactHint(search, L10n.tr(transfers ? "搜索文件" : "搜索设备"), L10n.tr("搜索"));
        search.setText(workspace.query);
        View clear = workspace.views.tool("close", L10n.tr("清空输入"), SECONDARY, 17, () -> {
            search.setText("");
            focusEntry(search);
        });
        clear.setVisibility(search.length() == 0 ? View.GONE : View.VISIBLE);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (workspace.search != search) return;
                workspace.query = s.toString();
                clear.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
                updateResults.run();
            }
            public void afterTextChanged(Editable text) {}
        });
        box.addView(search, new LinearLayout.LayoutParams(0, dp(48), 1));
        box.addView(clear, ui.size(48, 48));
        if (!transfers) {
            String label = L10n.tr(workspace.tab == WorkspaceViews.HISTORY ? "筛选记录" : "筛选与排序");
            box.addView(workspace.views.tool("sliders", label, SECONDARY, 20,
                    this::showRecentFilter), ui.size(48, 48));
        }
        bar.addView(box, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(bar, ui.size(-1, -2));
    }

    // 窄屏、分屏或大字号下使用短提示，保留完整的无障碍描述及原来的输入字号。
    private EditText deviceCodeInput() {
        EditText value = field(L10n.tr("输入对方的 9 位设备码"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        // 只切换输入法，不让数字过滤器悄悄删去粘贴文本中的点号和端口分隔符。
        value.setRawInputType(InputType.TYPE_CLASS_NUMBER);
        value.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO
                | android.view.inputmethod.EditorInfo.IME_FLAG_FORCE_ASCII);
        value.setBackground(null);
        value.setTextSize(16);
        value.setTextDirection(View.TEXT_DIRECTION_LTR);
        value.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        value.setHintTextColor(SECONDARY);
        value.setPaddingRelative(dp(14), 0, dp(4), 0);
        return value;
    }

    private void buildQuickPanel(LinearLayout parent) {
        LinearLayout lead = column();
        lead.setClipChildren(false);
        lead.setClipToPadding(false);
        parent.addView(lead, ui.size(-1, -2));
        WorkspaceViews views = workspace.views;
        LinearLayout form = views.connectPanel(lead, connectViewOnly, () -> connectionOptions(false),
                value -> connectViewOnly = value);
        LinearLayout field = row();
        EditText editor = deviceCodeInput();
        TextView connect = ui.primary(L10n.tr("连接"), () -> promptConnection(id()));
        connect.setContentDescription(L10n.tr("连接"));
        connect.setMinWidth(dp(72));
        connect.setPadding(dp(10), 0, dp(10), 0);
        FrameLayout connectBox = new FrameLayout(this);
        connectBox.setPaddingRelative(0, 0, dp(2), 0);
        connectBox.addView(connect, new FrameLayout.LayoutParams(-1, dp(48)));
        LinearLayout entry = ui.actionRow(field, connectBox, () -> {
            // 预留清空按钮的位置，输入第一个数字时不改变连接按钮的布局。
            int code = (int) Math.ceil(android.text.Layout.getDesiredWidth("888 888 888", editor.getPaint()));
            return code + editor.getCompoundPaddingLeft() + editor.getCompoundPaddingRight() + dp(48);
        }, true);
        var idle = ui.background(BACKGROUND, 12);
        idle.setStroke(dp(1), LINE);
        entry.setBackground(idle);
        form.addView(entry, ui.size(-1, -2));
        ui.compactHint(editor, L10n.tr("输入 9 位设备码"), L10n.tr("设备码"));
        remote = editor;
        editor.setText(workspace.draft == null ? "" : formatId(workspace.draft));
        editor.setOnFocusChangeListener((view, focused) -> {
            GradientDrawable shape = ui.background(SURFACE, 12);
            shape.setStroke(dp(2), BLUE);
            entry.setBackground(focused ? shape : idle);
        });
        editor.setOnEditorActionListener((view, action, event) -> {
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_GO) return false;
            promptConnection(id());
            return true;
        });
        field.addView(editor, new LinearLayout.LayoutParams(0, dp(52), 1));
        View clear = views.tool("close", L10n.tr("清空输入"), SECONDARY, 17, () -> {
            editor.setText("");
            focusEntry(editor);
        });
        clear.setVisibility(editor.length() == 0 ? View.GONE : View.VISIBLE);
        field.addView(clear, ui.size(48, 48));
        // 将服务状态和账号入口放在快速连接下方，设备列表变长时也能找到。
        var status = statusControl();
        var badge = row();
        badge.addView(status, ui.size(-2, -2));
        workspace.accountEntry = ui.action("", accent(), this::openWorkspaceAccount);
        workspace.accountEntry.setTextSize(14);
        workspace.accountEntry.setSingleLine(false);
        workspace.accountEntry.setMaxLines(2);
        workspace.accountEntry.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        workspace.accountEntry.setPaddingRelative(dp(6), 0, dp(5), 0);
        views.touchFeedback(workspace.accountEntry);
        LinearLayout actions = ui.actionRow(badge, workspace.accountEntry, () ->
                (int) Math.ceil(android.text.Layout.getDesiredWidth(status.getText(), status.getPaint()))
                        + status.getCompoundPaddingLeft() + status.getCompoundPaddingRight(), false);
        actions.setPaddingRelative(0, dp(4), 0, 0);
        refreshAccountEntry();
        lead.addView(actions, ui.size(-1, -2));
        trackDeviceCode(editor, formatted -> {
            if (editor != remote) return;
            workspace.draft = formatted;
            clear.setVisibility(formatted.isEmpty() ? View.GONE : View.VISIBLE);
        });
    }

    // 首页和弹层共用同一套分组规则。弹层中的修改仅在明确提交时写回首页。
    private static void trackDeviceCode(EditText editor, java.util.function.Consumer<String> draft) {
        editor.addTextChangedListener(new TextWatcher() {
            private boolean editing;
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable value) {
                if (editing) return;
                // 程序填入或清除设备码时，系统可能继续显示上次提交的错误。
                if (editor.getError() != null) editor.setError(null);
                String formatted = DeviceCode.format(value.toString());
                if (!formatted.equals(value.toString())) {
                    editing = true;
                    int cursor = Math.max(0, editor.getSelectionStart());
                    int digits = DeviceCode.compact(value.subSequence(0, cursor).toString()).length();
                    editor.setText(formatted);
                    editor.setSelection(Math.min(formatted.length(), digits + Math.max(0, digits - 1) / 3));
                    editing = false;
                }
                if (draft != null) draft.accept(formatted);
            }
        });
    }

    private Dialog createWorkspaceSheet() {
        if (remote != null && remote.getError() != null) remote.setError(null);
        hideKeyboard();
        Dialog sheet = new Dialog(this, R.style.AppTheme);
        quickSheet = sheet;
        sheet.setOnDismissListener(dialog -> { if (quickSheet == sheet) quickSheet = null; });
        return sheet;
    }

    private void connectionOptions(boolean add) {
        if (quickSheet != null) return;
        Dialog sheet = createWorkspaceSheet();
        LinearLayout panel = column();
        panel.setBackground(ui.background(SURFACE, 22));
        panel.setPadding(dp(22), dp(14), dp(22), dp(24));
        LinearLayout top = row();
        top.addView(text(add ? L10n.tr("添加设备") : L10n.tr("快速连接"), 20, true), new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(workspace.views.tool("close", L10n.tr("取消"), SECONDARY, 21, sheet::dismiss), ui.size(48, 48));
        panel.addView(top);
        ui.gap(panel, 10);
        EditText value = deviceCodeInput();
        if (!add) value.setText(remote.getText().toString());
        ui.accountInput(value);
        value.setMinHeight(dp(52));
        panel.addView(value, ui.size(-1, -2));
        ui.compactHint(value, L10n.tr("输入 9 位设备码"), L10n.tr("设备码"));
        trackDeviceCode(value, null);
        RadioGroup modes = new RadioGroup(this) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int largest = 0;
                for (int i = 0; i < getChildCount(); i++) {
                    RadioButton option = (RadioButton) getChildAt(i);
                    int textWidth = (int) Math.ceil(Layout.getDesiredWidth(option.getText(), option.getPaint()));
                    largest = Math.max(largest, textWidth + option.getCompoundPaddingLeft()
                            + option.getCompoundPaddingRight() + dp(6));
                }
                boolean stack = MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED
                        && largest * getChildCount() > MeasureSpec.getSize(widthSpec);
                setOrientation(stack ? VERTICAL : HORIZONTAL);
                for (int i = 0; i < getChildCount(); i++) {
                    var size = (RadioGroup.LayoutParams) getChildAt(i).getLayoutParams();
                    size.width = stack ? -1 : 0;
                    size.weight = stack ? 0 : 1;
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        String[] labels = {L10n.tr("远程控制"), L10n.tr("仅观看")};
        for (int i = 0; i < 2; i++) {
            RadioButton button = new RadioButton(this);
            button.setId(View.generateViewId());
            button.setText(labels[i]);
            button.setTextSize(14);
            button.setTextColor(INK);
            button.setButtonTintList(ColorStateList.valueOf(accent()));
            button.setSingleLine(false);
            button.setMinHeight(dp(52));
            button.setPaddingRelative(dp(6), dp(6), dp(6), dp(6));
            modes.addView(button, new RadioGroup.LayoutParams(0, -2, 1));
        }
        modes.check(modes.getChildAt(connectViewOnly ? 1 : 0).getId());
        panel.addView(modes);
        Runnable submit = () -> {
            String target = DeviceCode.compact(value.getText().toString());
            if (!DeviceCode.valid(target)) {
                value.setError(L10n.tr("输入对方的 9 位设备码"));
                value.requestFocus();
                return;
            }
            connectViewOnly = modes.getCheckedRadioButtonId() == modes.getChildAt(1).getId();
            workspace.draft = target;
            sheet.dismiss();
            showWorkspace(WorkspaceViews.DEVICES, false);
            promptConnection(id());
        };
        value.setOnEditorActionListener((v, action, event) -> {
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_GO) return false;
            submit.run();
            return true;
        });
        var start = ui.primary(L10n.tr("发起连接"), submit);
        start.setPadding(dp(12), dp(8), dp(12), dp(8));
        panel.addView(start, ui.size(-1, -2));
        if (add) {
            panel.addView(ui.action(L10n.tr("我的电脑"), accent(), () -> {
                // 通过账号选电脑时也沿用当前选择，尤其不能丢掉用户刚勾选的“仅观看”。
                connectViewOnly = modes.getCheckedRadioButtonId() == modes.getChildAt(1).getId();
                sheet.dismiss();
                openWorkspaceAccount();
            }), ui.size(-1, -2));
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        showWorkspaceSheet(sheet, scroll);
        focusEntry(value);
    }

    private void showWorkspaceSheet(Dialog sheet, View content) {
        FrameLayout frame = new FrameLayout(this);
        frame.addView(content, new FrameLayout.LayoutParams(-1, -2));
        sheet.setContentView(frame);
        sheet.setCanceledOnTouchOutside(true);
        Window window = sheet.getWindow();
        window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(0.32f);
        frame.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 35) {
                // 全屏边到边窗口会把键盘覆盖区域一并交给弹层。取各边最大值，避免重复扣除导航栏。
                var safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            }
            return insets;
        });
        sheet.show();
        sizeWorkspaceDialog(sheet, 500);
    }

    private void sizeWorkspaceDialog(Dialog dialog, int maxDp) {
        if (dialog == null || dialog.getWindow() == null) return;
        // 切换页签后可能还没有完成首次测量。按当前窗口宽度排版，避免弹层宽度被设成零。
        int width = getResources().getConfiguration().screenWidthDp;
        boolean wide = width >= 600;
        Window window = dialog.getWindow();
        window.setGravity(wide ? Gravity.CENTER : Gravity.BOTTOM);
        window.setLayout(wide ? dp(Math.min(maxDp, width - 48)) : -1, -2);
    }

    void clearAccountTransfers() {
        workspace.files.clear();
        workspace.transferTab = 0;
        if ("home".equals(page) && workspace.tab == WorkspaceViews.TRANSFERS)
            showWorkspace(WorkspaceViews.TRANSFERS, false);
    }

    private void transferPage(LinearLayout stack) {
        Runnable start = () -> {
            showWorkspace(WorkspaceViews.DEVICES, false);
            connectionOptions(false);
        };
        var transfers = new TransferPage(ui, workspace.views, stack, workspace.files, this::transferDeviceNames,
                start, tab -> workspace.transferTab = tab);
        if (workspace.searching) searchBar(transfers::renderResults);
        else transfers.toolbar(root, () -> showWorkspace(WorkspaceViews.TRANSFERS, true), this::workspaceHelp);
        transfers.show(workspace.transferTab, workspace.search);
    }

    private java.util.Map<String, String> transferDeviceNames() {
        // 只取当前服务器的显示名，不把别名、凭据或预览复制进传输历史。
        var labels = new java.util.HashMap<String, String>();
        JSONArray devices = history.list(serverKey());
        for (int index = 0; index < devices.length(); index++) {
            JSONObject device = devices.optJSONObject(index);
            if (device != null) labels.put(device.optString("id"), RecentConnections.displayName(device));
        }
        return labels;
    }

    private TextView statusControl() {
        signalBadge = text("", 12, true);
        signalBadge.setGravity(Gravity.CENTER);
        signalBadge.setMinHeight(dp(48));
        signalBadge.setMaxLines(3);
        signalBadge.setEllipsize(TextUtils.TruncateAt.END);
        signalBadge.setFocusable(true);
        signalBadge.setOnClickListener(v -> {
            if (host.isEmpty()) { enableCodeService(this::renderSignaling); return; }
            if (!preferences.getBoolean("networkConsent", false)) consent(this::renderSignaling);
            else if (signalState == 1) toast(L10n.tr("已连接 ") + serverKey());
            else { stopSignaling(); ensureSignaling(); }
        });
        renderSignaling();
        return signalBadge;
    }

    private void profilePage(LinearLayout stack) {
        WorkspaceViews views = workspace.views;
        workspace.profileAvatar = AccountAvatar.view(ui, accountPage.profileAvatar());
        workspace.profileName = views.label(accountPage.profileTitle(), 19, INK, true);
        workspace.profileName.setSingleLine(false);
        workspace.profileName.setMaxLines(2);
        workspace.profileDetail = ui.text(accountPage.profileDetail(), 13, false);
        workspace.profileDetail.setTextColor(SECONDARY);
        Runnable back = () -> showWorkspace(WorkspaceViews.PROFILE, false);
        var brand = views.profileHeader(workspace.profileAvatar, workspace.profileName, workspace.profileDetail,
                () -> accountPage.showFromHome(back));
        if (accountPage.hasProfile()) {
            var panel = views.whitePanel();
            brand.setBackground(null);
            panel.addView(brand, ui.size(-1, -2));
            workspace.profileActions = column();
            views.divider(workspace.profileActions);
            var computers = ui.action(L10n.tr("我的电脑"), accent(), () -> accountPage.openComputersFromHome(back));
            var edit = ui.action(L10n.tr("编辑资料"), accent(), () -> accountPage.openEditorFromHome(back, false));
            workspace.passwordEntry = ui.action(accountPage.passwordTitle(), accent(),
                    () -> accountPage.openEditorFromHome(back, true));
            workspace.profileActions.addView(views.profileShortcuts(computers, edit, workspace.passwordEntry));
            panel.addView(workspace.profileActions);
            stack.addView(panel, ui.size(-1, -2));
        } else stack.addView(brand, ui.size(-1, -2));

        views.groupLabel(stack, L10n.tr("画面与声音"));
        LinearLayout media = views.whitePanel();
        int quality = preferences.getInt(RemoteVideoSettings.DEFAULT_QUALITY, -1);
        views.qualityPicker(media, new String[]{L10n.tr("自动"), L10n.tr("流畅"), L10n.tr("高清"), L10n.tr("超清")},
                quality >= 0 && quality <= 2 ? quality + 1 : 0, choice -> {
                    SharedPreferences.Editor edit = preferences.edit();
                    if (choice == 0) edit.remove(RemoteVideoSettings.DEFAULT_QUALITY);
                    else edit.putInt(RemoteVideoSettings.DEFAULT_QUALITY, choice - 1);
                    edit.apply();
                });
        views.divider(media);
        views.soundSwitch(media, preferences.getBoolean(PLAY_REMOTE_AUDIO, true),
                enabled -> preferences.edit().putBoolean(PLAY_REMOTE_AUDIO, enabled).apply());
        stack.addView(media, ui.size(-1, -2));

        ui.gap(stack, 14);
        LinearLayout tools = views.whitePanel();
        LinearLayout announcements = views.entry(tools, "envelope", L10n.tr("通知公告"), this::announcements);
        announcementBadge = text("", 11, true);
        announcementBadge.setTextColor(Color.WHITE);
        announcementBadge.setGravity(Gravity.CENTER);
        announcementBadge.setPadding(dp(6), 0, dp(6), 0);
        announcementBadge.setBackground(ui.background(RED_BG, 12));
        announcements.addView(announcementBadge, announcements.getChildCount() - 1, ui.size(-2, 20));
        renderAnnouncements();
        views.divider(tools);
        views.entry(tools, "help", L10n.tr("体验指南"), this::workspaceHelp);
        views.divider(tools);
        LinearLayout settings = views.entry(tools, "settings", L10n.tr("设置"), this::settings);
        settingsUpdateButton = settings;
        settingsUpdateDot = new View(this);
        settingsUpdateDot.setBackground(ui.background(RED_BG, 5));
        settings.addView(settingsUpdateDot, settings.getChildCount() - 1, ui.size(9, 9));
        renderAppUpdates();
        stack.addView(tools, ui.size(-1, -2));
    }

    private void showConnectionMessage(){
        if(pendingConnectionMessage.isEmpty()||!foreground||isFinishing()||isDestroyed())return;
        if(connectionDialog!=null)connectionDialog.dismiss();
        connectionDialog=new AlertDialog.Builder(this).setTitle(L10n.tr("连接提示")).setMessage(pendingConnectionMessage)
                .setNeutralButton(L10n.tr("复制最近故障信息"),(d,w)->copyDiagnostics(true)).setPositiveButton(L10n.tr("确定"),null).create();
        connectionDialog.setOnDismissListener(dialog->connectionDialog=null);
        pendingConnectionMessage="";connectionDialog.show();
    }
    private String id() { return remote == null ? "" : DeviceCode.compact(remote.getText().toString()); }
    static String formatId(String value) { return DeviceCode.format(value); }
    private void renderRecentConnections() {
        if (recentGrid == null) return;
        JSONArray all = history.list(serverKey());
        WorkspaceViews views = workspace.views;
        boolean historyPage = workspace.tab == WorkspaceViews.HISTORY;
        boolean browsing = workspace.searching || historyPage;
        boolean directory = workspace.searching && !historyPage;
        boolean onlineOnly = !historyPage && (directory ? workspace.onlineOnly : workspace.homeOnlineOnly);
        JSONArray historyRows = RecentConnections.historyRows(all);
        if (historyPage && historyRows.length() == 0) workspace.historyFavorites = false;
        boolean favoritesOnly = historyPage ? workspace.historyFavorites : directory && workspace.favoritesOnly;
        String recentFilter = browsing ? workspace.group() : null;
        if (recentFilter != null && (historyPage && historyRows.length() == 0 || !recentFilter.isEmpty()
                && !RecentConnections.availableGroups(historyPage ? historyRows : all).contains(recentFilter))) {
            workspace.setGroup(null);
            recentFilter = null;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        // 首页按最近连接顺序排列，在线状态变化时不移动用户正在点选的设备。
        JSONArray records = historyPage ? historyRows : directory
                ? workspace.deviceOrder.apply(all, recentPresence, now, getResources().getConfiguration().getLocales().get(0))
                : all;
        JSONObject featured = browsing ? null : historyRows.optJSONObject(0);
        recentGrid.removeAllViews();
        if (!browsing && (featured != null || all.length() == 0)) {
            ui.gap(recentGrid, 6);
            LinearLayout recent = views.section(recentGrid, L10n.tr("最近连接"));
            if (featured == null) {
                recent.addView(views.moreLink(L10n.tr("体验指南"), this::workspaceHelp));
                views.empty(recentGrid, L10n.tr("还没有连接记录"), L10n.tr("成功连接后，这里会显示最近的远程设备。"));
            } else {
                recent.addView(views.moreLink(L10n.tr("全部设备"), () -> {
                    workspace.deviceGroup = null;
                    workspace.favoritesOnly = workspace.onlineOnly = false;
                    showWorkspace(WorkspaceViews.DEVICES, true);
                }));
                addRecent(recentGrid, featured, true, false);
            }
        }
        List<JSONObject> visible = new ArrayList<>();
        boolean unknownStatus = false;
        DeviceSearch query = new DeviceSearch(workspace.query);
        for (int i = 0; i < records.length(); i++) {
            JSONObject record = records.optJSONObject(i);
            if (record == null) continue;
            String id = record.optString("id");
            if (featured != null && id.equals(featured.optString("id"))) continue;
            if (historyPage && workspace.historyTab != 0) {
                String platform = record.optString("platform");
                boolean mobile = "android".equals(platform) || "ios".equals(platform) || "harmonyos".equals(platform);
                boolean desktop = "macos".equals(platform) || "windows".equals(platform) || "linux".equals(platform);
                if (workspace.historyTab == 1 ? !desktop : !mobile) continue;
            }
            if (recentFilter != null) {
                Set<String> groups = RecentConnections.groups(record);
                if (recentFilter.isEmpty() ? !groups.isEmpty() : !groups.contains(recentFilter)) continue;
            }
            if (favoritesOnly && !record.optBoolean("favorite")) continue;
            if (!query.matches(record)) continue;
            if (onlineOnly && !recentPresence.isOnline(id, now)) {
                if (!recentPresence.hasFreshStatus(id, now)) unknownStatus = true;
                continue;
            }
            visible.add(record);
        }
        if (browsing || all.length() > (featured == null ? 0 : 1)) {
            if (historyPage) {
                LinearLayout bar = views.filterBar(recentGrid, new String[]{
                        L10n.tr("全部"), L10n.tr("电脑端"), L10n.tr("手机端")
                }, workspace.historyTab, tab -> {
                    if (tab != workspace.historyTab) {
                        workspace.historyTab = tab;
                        renderRecentConnections();
                    }
                });
                // 有筛选条件时只允许清除筛选，避免用户把清空整份记录理解成清除当前结果。
                if (recentFilter != null || favoritesOnly) {
                    String selected = favoritesOnly ? L10n.tr("只看收藏") : "";
                    if (recentFilter != null) selected += (favoritesOnly ? " · " : "") + recentGroupLabel(recentFilter);
                    var summary = views.section(recentGrid, selected + "  " + visible.size());
                    summary.addView(views.resetFilters(this::clearRecentFilters));
                } else {
                    if (workspace.historyTab != 0 || !query.isEmpty()) {
                        bar.addView(views.resetFilters(this::clearRecentFilters));
                    } else if (!workspace.searching && historyRows.length() > 0) {
                        bar.addView(views.clearButton(this::confirmClearHistory));
                    }
                    ui.gap(recentGrid, 12);
                }
            } else {
                String section = favoritesOnly && recentFilter == null ? L10n.tr("收藏")
                        : featured == null ? recentGroupLabel(recentFilter) : L10n.tr("其他设备");
                LinearLayout bar = views.section(recentGrid, section + "  " + visible.size());
                if (directory) {
                    bar.addView(views.favoriteFilter(favoritesOnly, () -> {
                        workspace.favoritesOnly = !favoritesOnly;
                        renderRecentConnections();
                    }), ui.size(48, 48));
                }
                bar.addView(views.onlineFilter(onlineOnly, () -> {
                    if (directory) workspace.onlineOnly = !onlineOnly;
                    else workspace.homeOnlineOnly = !onlineOnly;
                    renderRecentConnections();
                }), ui.size(-2, -2));
            }
            if (visible.isEmpty()) {
                if (historyPage && historyRows.length() == 0) {
                    views.empty(recentGrid, L10n.tr("还没有连接记录"), L10n.tr("成功连接后，这里会显示最近的远程设备。"));
                } else {
                    boolean byName = workspace.searching && !query.isEmpty();
                    boolean filtered = byName || recentFilter != null || favoritesOnly || onlineOnly
                            || (historyPage && workspace.historyTab != 0);
                    // 收藏的设备可能已经删除了连接记录，不能据此判断设备库没有收藏。
                    boolean noFavorites = !historyPage && favoritesOnly && !byName && recentFilter == null && !onlineOnly;
                    String hint = unknownStatus ? L10n.tr("在线状态待核验")
                            : noFavorites ? L10n.tr("还没有收藏")
                            : byName || (historyPage && workspace.historyTab != 0) || favoritesOnly ? L10n.tr("没有匹配的设备")
                            : onlineOnly ? L10n.tr("没有在线设备")
                            : recentFilter != null ? L10n.tr("该分组暂无近期连接") : L10n.tr("还没有设备");
                    LinearLayout panel = views.whitePanel();
                    panel.setGravity(Gravity.CENTER);
                    panel.setPadding(dp(16), dp(16), dp(16), dp(16));
                    TextView empty = views.label(hint, 14, SECONDARY, false);
                    empty.setGravity(Gravity.CENTER);
                    empty.setSingleLine(false);
                    empty.setMinimumHeight(dp(36));
                    panel.addView(empty, ui.size(-1, -2));
                    if (noFavorites) {
                        TextView help = views.label(L10n.tr("点击设备旁的星标，常用连接就会出现在这里。"), 13, SECONDARY, false);
                        help.setSingleLine(false);
                        help.setGravity(Gravity.CENTER);
                        panel.addView(help, ui.size(-1, -2));
                    }
                    if (filtered && !historyPage) {
                        panel.addView(ui.action(L10n.tr("清除筛选"), accent(), this::clearRecentFilters), ui.size(-2, 48));
                    }
                    recentGrid.addView(panel, ui.size(-1, -2));
                }
            } else {
                LinearLayout list = views.whitePanel();
                recentGrid.addView(list, ui.size(-1, -2));
                for (int i = 0; i < visible.size(); i++) {
                    if (i > 0) views.divider(list);
                    JSONObject device = visible.get(i);
                    addRecent(list, device, false, browsing);
                }
            }
        }
    }

    private void clearRecentFilters() {
        workspace.setGroup(null);
        if (workspace.tab == WorkspaceViews.HISTORY) {
            workspace.historyTab = 0;
            workspace.historyFavorites = false;
        } else if (workspace.searching) workspace.favoritesOnly = workspace.onlineOnly = false;
        else workspace.homeOnlineOnly = false;
        workspace.query = "";
        if (workspace.search != null && workspace.search.length() > 0) workspace.search.setText("");
        else renderRecentConnections();
    }

    private String recentGroupLabel(String filter) {
        if (filter == null) return L10n.tr("全部设备");
        return filter.isEmpty() ? L10n.tr("未分组") : filter;
    }
    private void showRecentFilter() {
        String server = serverKey();
        List<String> filters = new ArrayList<>();
        filters.add(null);
        filters.add("");
        boolean historyPage = workspace.tab == WorkspaceViews.HISTORY;
        JSONArray records = history.list(server);
        String[] groups = RecentConnections.availableGroups(historyPage
                ? RecentConnections.historyRows(records) : records).toArray(new String[0]);
        java.util.Collections.addAll(filters, groups);
        String[] labels = new String[filters.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = recentGroupLabel(filters.get(i));
        if (historyPage) {
            if (quickSheet != null || recentGrid == null) return;
            var source = recentGrid;
            var sheet = createWorkspaceSheet();
            var options = DeviceDirectoryOptions.history(ui, workspace.views, workspace.historyFavorites, labels,
                    filters.indexOf(workspace.historyGroup), sheet::dismiss, selection -> {
                        if (!sheet.isShowing() || workspace.tab != WorkspaceViews.HISTORY || source != recentGrid
                                || !server.equals(serverKey())) return;
                        workspace.historyGroup = filters.get(selection.group());
                        workspace.historyFavorites = selection.favoritesOnly();
                        sheet.dismiss();
                        renderRecentConnections();
                    });
            showWorkspaceSheet(sheet, options.panel);
            return;
        }
        if (quickSheet != null || workspace.tab != WorkspaceViews.DEVICES || workspace.search == null) return;
        var source = workspace.search;
        var sheet = createWorkspaceSheet();
        // 应用前再次核对当前搜索页和服务器，旧面板不会覆盖另一套设备的分组。
        var options = new DeviceDirectoryOptions(ui, workspace.views, workspace.deviceOrder, labels,
                filters.indexOf(workspace.deviceGroup), sheet::dismiss, selection -> {
                    if (!sheet.isShowing() || source != workspace.search || !server.equals(serverKey())) return;
                    workspace.deviceOrder = selection.order();
                    workspace.deviceGroup = filters.get(selection.group());
                    sheet.dismiss();
                    renderRecentConnections();
                }, groups.length == 0 ? null : () -> {
                    if (!sheet.isShowing() || source != workspace.search || !server.equals(serverKey())) return;
                    sheet.dismiss();
                    new AlertDialog.Builder(this).setTitle(L10n.tr("删除分组"))
                        .setItems(groups, (list, index) -> confirmDeleteGroup(server, groups[index]))
                        .setNegativeButton(L10n.tr("取消"), null).show();
                });
        showWorkspaceSheet(sheet, options.panel);
    }

    private void confirmDeleteGroup(String server, String group) {
        new AlertDialog.Builder(this).setTitle(group).setMessage(L10n.tr("组内设备和连接记录将保留。"))
            .setNegativeButton(L10n.tr("取消"), null)
            .setPositiveButton(L10n.tr("删除分组"), (dialog, which) -> {
                if (!server.equals(serverKey())) return;
                if (!history.deleteGroup(server, group)) toast(L10n.tr("保存失败，请重试"));
                renderRecentConnections();
            }).show();
    }
    private void addRecent(LinearLayout parent, JSONObject item, boolean featured, boolean details) {
        String server = serverKey(), id = item.optString("id"), platform = item.optString("platform");
        String title = RecentConnections.displayName(item);
        long now = android.os.SystemClock.elapsedRealtime();
        boolean online = recentPresence.isOnline(id, now);
        boolean known = recentPresence.hasFreshStatus(id, now);
        boolean remembered = item.optBoolean("remember");
        boolean favorite = item.optBoolean("favorite");
        String status = !known ? L10n.tr("未知") : online ? L10n.tr("在线") : L10n.tr("离线");
        String os = WorkspaceViews.systemName(platform);
        String identity = formatId(id);
        String groups = TextUtils.join(" · ", RecentConnections.groups(item));
        String subtitle = !featured && (details || os.isEmpty()) ? identity : os;
        if (!details && !groups.isEmpty()) subtitle = subtitle.isEmpty() ? groups : subtitle + " · " + groups;
        String description = L10n.tr("连接 ") + title + "，" + identity
                + (groups.isEmpty() ? "" : "，" + groups)
                + (favorite ? "，" + L10n.tr("收藏") : "") + (remembered ? L10n.tr("，已保存密码") : "")
                + "，" + (known ? status : L10n.tr("在线状态待核验"));
        Runnable open = () -> openRecent(id, connectViewOnly);
        Runnable menu = () -> showRecentActions(server, item);
        boolean preview = previews.hasPreview(server, id);
        boolean cover = featured && preview;
        WorkspaceViews.DeviceLayout layout = featured
                ? (preview ? WorkspaceViews.DeviceLayout.COVER : WorkspaceViews.DeviceLayout.RECENT)
                : (preview ? WorkspaceViews.DeviceLayout.PREVIEW_ROW : WorkspaceViews.DeviceLayout.ROW);
        ImageView image = workspace.tab == WorkspaceViews.HISTORY
                ? workspace.views.historyRow(parent, title, identity, platform, preview, item.optLong("connectedAt"),
                        item.optLong("connectedSeconds", -1), open, menu)
                : workspace.views.device(parent, title, platform, subtitle, groups, status, online,
                        remembered, layout, description, open, menu, favorite,
                        details ? () -> setRecentFavorite(server, id, !favorite) : null);
        // 无预览的设备只显示平台图标，省去图片控件、挂载监听和解码请求。
        if (image == null) return;
        int targetWidth = cover ? RemotePreviewStore.WIDTH : dp(46);
        int targetHeight = cover ? RemotePreviewStore.HEIGHT : dp(33);
        Runnable load = () -> {
            if (!image.isAttachedToWindow()) return;
            Object binding = new Object();
            image.setTag(binding);
            WorkspaceViews.resetPreview(image);
            if (!previews.hasPreview(server, id)) return;
            previews.load(server, id, targetWidth, targetHeight, bitmap -> {
                if (image.getTag() != binding || !image.isAttachedToWindow() || !server.equals(serverKey())) {
                    if (bitmap != null) bitmap.recycle();
                    return;
                }
                if (bitmap != null) {
                    image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    image.setImageBitmap(bitmap);
                }
            });
        };
        image.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View view) { load.run(); }
            public void onViewDetachedFromWindow(View view) { image.setTag(null); }
        });
        if (image.isAttachedToWindow()) load.run();
    }

    private void openRecent(String id, boolean viewOnly) {
        if (workspace.searching || workspace.tab != WorkspaceViews.DEVICES) {
            workspace.draft = id;
            showWorkspace(WorkspaceViews.DEVICES, false);
        }
        promptConnection(id, viewOnly);
    }

    private void setRecentFavorite(String server, String id, boolean favorite) {
        if (!server.equals(serverKey())) return;
        if (!history.setFavorite(server, id, favorite)) toast(L10n.tr("保存失败，请重试"));
        renderRecentConnections();
    }

    private void showRecentActions(String server, JSONObject item) {
        String id = item.optString("id");
        boolean historyOnly = workspace.tab == WorkspaceViews.HISTORY;
        String action = historyOnly ? L10n.tr("删除记录") : L10n.tr("移除设备");
        boolean favorite = item.optBoolean("favorite");
        List<String> actions = new ArrayList<>();
        actions.add(L10n.tr("仅观看"));
        actions.add(L10n.tr("修改名称"));
        actions.add(L10n.tr("修改分组"));
        if (!historyOnly && !workspace.searching) {
            actions.add(favorite ? L10n.tr("取消收藏") : L10n.tr("加入收藏"));
        }
        actions.add(action);
        new AlertDialog.Builder(this).setTitle(RecentConnections.displayName(item)).setItems(actions.toArray(new String[0]), (dialog, index) -> {
            if (!server.equals(serverKey())) return;
            switch (index) {
                case 0: openRecent(id, true); break;
                case 1: editRecentDevice(server, item, false); break;
                case 2: editRecentDevice(server, item, true); break;
                default:
                    if (index == actions.size() - 1) confirmRecentRemoval(server, item, action, historyOnly);
                    else if (index == 3) setRecentFavorite(server, id, !favorite);
                    break;
            }
        }).show();
    }

    private void confirmRecentRemoval(String server, JSONObject item, String action, boolean historyOnly) {
        String id = item.optString("id");
        String name = RecentConnections.displayName(item);
        String target = name.equals(id) ? formatId(id) : name + "\n" + formatId(id);
        String detail = historyOnly
                ? L10n.tr("仅删除这条连接记录，保留设备、分组、预览、已保存的密码和专属设置。")
                : L10n.tr("将从本机移除此设备，并删除其连接记录、分组信息、预览、已保存的密码和专属设置。");
        new AlertDialog.Builder(this).setTitle(action).setMessage(target + "\n\n" + detail)
                .setNegativeButton(L10n.tr("取消"), null)
                .setPositiveButton(action, (dialog, which) -> {
                    if (!server.equals(serverKey())) return;
                    boolean saved = historyOnly ? history.deleteHistoryEntry(server, id) : history.removeDevice(server, id);
                    if (!saved) {
                        toast(L10n.tr("保存失败，请重试"));
                        return;
                    }
                    if (historyOnly) renderRecentConnections();
                    else recentPresence.watch(history.list(server), android.os.SystemClock.elapsedRealtime());
                }).show();
    }
    private void editRecentDevice(String server, JSONObject item, boolean editGroups) {
        String id = item.optString("id");
        String title = RecentConnections.displayName(item);
        LinearLayout fields = column();
        fields.setPadding(dp(22), dp(12), dp(22), 0);
        fields.addView(text(editGroups ? title + " · ID " + id : "ID " + id, 13, false));
        EditText input = field(editGroups ? L10n.tr("新建分组（可选）") : item.optString("name", id), InputType.TYPE_CLASS_TEXT);
        Set<String> selected = RecentConnections.groups(item);
        if (editGroups) {
            addGroupChoices(fields, input, selected, RecentConnections.availableGroups(history.list(server)));
        } else {
            input.setText(title);
            input.setSelectAllOnFocus(true);
        }
        fields.addView(input, ui.size(-1, 48));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(fields);
        new AlertDialog.Builder(this).setTitle(editGroups ? L10n.tr("修改分组") : L10n.tr("修改名称"))
            .setView(scroll).setNegativeButton(L10n.tr("取消"), null)
            .setPositiveButton(L10n.tr("保存"), (dialog, which) -> {
                String value = input.getText().toString().trim();
                if (editGroups) {
                    if (!value.isEmpty()) selected.add(value);
                    history.edit(server, id, null, selected);
                } else {
                    history.edit(server, id, value, null);
                }
                renderRecentConnections();
            }).show();
    }
    private void addGroupChoices(LinearLayout fields, EditText input, Set<String> selected, Set<String> groups) {
        CheckBox ungrouped = new CheckBox(this);
        ungrouped.setText(L10n.tr("未分组"));
        fields.addView(ungrouped);
        Runnable updateUngrouped = () -> ungrouped.setChecked(selected.isEmpty() && input.getText().toString().trim().isEmpty());
        List<CheckBox> choices = new ArrayList<>();
        for (String group : groups) {
            CheckBox choice = new CheckBox(this);
            choice.setText(group);
            choice.setChecked(selected.contains(group));
            choice.setOnClickListener(v -> {
                if (choice.isChecked()) selected.add(group);
                else selected.remove(group);
                updateUngrouped.run();
            });
            fields.addView(choice);
            choices.add(choice);
        }
        ungrouped.setOnClickListener(v -> {
            selected.clear();
            for (CheckBox choice : choices) choice.setChecked(false);
            input.setText("");
            updateUngrouped.run();
        });
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { updateUngrouped.run(); }
            public void afterTextChanged(Editable s) {}
        });
        updateUngrouped.run();
    }
    // 默认服务只在用户明确启用后写入。自建服务与账号目录互相隔离。
    private void enableCodeService(Runnable next) {
        if (!foreground || isFinishing() || (codeServiceDialog != null && codeServiceDialog.isShowing())) return;
        if (!hasNetworkConsent()) {
            consent(() -> enableCodeService(next));
            return;
        }
        if (!host.isEmpty()) {
            ensureSignaling();
            next.run();
            return;
        }
        String preset = NativeSession.publicServerPreset();
        if (!DeviceCode.hasPreset(preset)) {
            codeServiceDialog = new AlertDialog.Builder(this).setTitle(L10n.tr("设置连接服务"))
                    .setMessage(L10n.tr("请先配置可信的连接服务，再启用设备码。"))
                    .setNegativeButton(L10n.tr("取消"), null)
                    .setPositiveButton(L10n.tr("设置"), (d, w) -> settings()).show();
            return;
        }
        codeServiceDialog = new AlertDialog.Builder(this).setTitle(L10n.tr("启用设备码"))
                .setMessage(L10n.tr("启用后将连接千里目服务。连接电脑仍需对方的访问密码。"))
                .setNegativeButton(L10n.tr("取消"), null)
                .setPositiveButton(L10n.tr("启用设备码"), (dialog, which) -> {
                    if (!foreground || isFinishing() || !hasNetworkConsent() || !host.isEmpty() || session != null) return;
                    int split = preset.indexOf(':');
                    host = preset.substring(0, split);
                    port = Integer.parseInt(preset.substring(split + 1));
                    preferences.edit().putString("host", host).putInt("port", port).apply();
                    String draft = workspace.draft;
                    ensureSignaling();
                    if ("home".equals(page) && workspace.tab == WorkspaceViews.DEVICES) {
                        showWorkspace(WorkspaceViews.DEVICES, false);
                        if (remote != null && draft != null) remote.setText(draft);
                    }
                    next.run();
                }).show();
    }

    boolean accountNetworkReady() {
        String preset = NativeSession.publicServerPreset();
        return DeviceCode.hasPreset(preset) && preset.equalsIgnoreCase(serverKey()) && hasNetworkConsent();
    }

    void enableAccountNetwork(Runnable ready) {
        if (host.isEmpty()) {
            enableCodeService(() -> { if (accountNetworkReady()) ready.run(); });
        } else {
            new AlertDialog.Builder(this).setTitle(L10n.tr("使用千里目连接服务"))
                    .setMessage(L10n.tr("账号设备仅支持千里目连接服务。请在设置中切换服务后重试。"))
                    .setNegativeButton(L10n.tr("取消"), null)
                    .setPositiveButton(L10n.tr("设置"), (d, w) -> settings()).show();
        }
    }

    void connectAccountComputer(String id) {
        if (!foreground || !resumed || !"account".equals(page) || !id.matches("[1-9][0-9]{8}")
                || !accountNetworkReady() || session != null || passwordDialog != null && passwordDialog.isShowing()) return;
        if (id.equals(localIdentity)) {
            toast(L10n.tr("不能连接本机"));
            return;
        }
        home("");
        remote.setText(formatId(id));
        // 从账号目录发起新连接也必须由用户核对目标、输入远控密码。
        passwordSheet(id, "", false, connectViewOnly);
    }

    private void promptConnection(String id){
        promptConnection(id, connectViewOnly);
    }
    private void promptConnection(String id, boolean viewOnly){
        if (session != null || (passwordDialog != null && passwordDialog.isShowing()) ||
                (privacyDialog != null && privacyDialog.isShowing())) return;
        final String target = DeviceCode.compact(id);
        if (!DeviceCode.valid(target)) {
            if (remote != null) {
                focusEntry(remote);
                remote.setError(L10n.tr("输入对方的 9 位设备码"));
            }
            return;
        }
        hideKeyboard();
        if (remote != null && !target.equals(id())) remote.setText(formatId(target));
        enableCodeService(() -> {
            if (!foreground || session != null || !"home".equals(page)) return;
            if (target.equals(localIdentity)) {
                if (remote != null) remote.setError(L10n.tr("不能连接本机"));
                return;
            }
            connectOrPrompt(target, viewOnly);
        });
    }
    private void connectOrPrompt(String id, boolean viewOnly){
        String stored;
        try{stored=history.password(serverKey(),id);}catch(Exception error){passwordSheet(id,L10n.tr("已保存密码无法读取，请重新输入"),true,viewOnly);return;}
        if(!stored.isEmpty()){rememberPassword=true;begin(id,stored,viewOnly);return;}
        boolean remember=history.remembersPassword(serverKey(),id);
        passwordSheet(id,remember?L10n.tr("已保存的密码未能保留，请重新输入一次"):"",remember,viewOnly);
    }
    private void consent(Runnable accepted){
        if(privacyDialog!=null&&privacyDialog.isShowing())return;
        Dialog dialog=new PrivacyConsentDialog(this,ui,()->{
            preferences.edit().putBoolean("networkConsent",true).apply();appUpdates.setEnabled(foreground);renderSignaling();ensureSignaling();accepted.run();
        });
        privacyDialog=dialog;dialog.setOnDismissListener(d->{if(privacyDialog==dialog)privacyDialog=null;});dialog.show();
    }
    private void passwordSheet(String id,String error,boolean rememberDefault,boolean viewOnly){
        Dialog dialog=new Dialog(this);passwordDialog=dialog;LinearLayout sheet=column();sheet.setPadding(dp(22),dp(10),dp(22),dp(22));sheet.setBackground(ui.background(BACKGROUND,24));
        View handle=new View(this);handle.setBackground(ui.background(CHEVRON,3));LinearLayout.LayoutParams hp=ui.size(36,5);hp.gravity=Gravity.CENTER;sheet.addView(handle,hp);ui.gap(sheet,20);
        LinearLayout header=row(),titles=column();titles.addView(text(L10n.tr("连接远程桌面"),22,true));ui.gap(titles,5);TextView subtitle=text(L10n.format("设备码  {0}",formatId(id)),15,false);subtitle.setTextColor(SECONDARY);subtitle.setSingleLine();subtitle.setEllipsize(TextUtils.TruncateAt.END);titles.addView(subtitle);header.addView(titles,new LinearLayout.LayoutParams(0,-2,1));header.addView(ui.iconButton("close",L10n.tr("关闭"),dialog::dismiss),ui.size(48,48));sheet.addView(header);ui.gap(sheet,18);
        if(!error.isEmpty())sheet.addView(ui.action(L10n.tr("复制最近故障信息"),accent(),()->copyDiagnostics(true)));
        LinearLayout passwordRow = row();
        ui.card(passwordRow, 10);
        EditText password = field(L10n.tr("访问密码"), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        // 设置单行输入会替换系统的转换方法，最后显式恢复掩码，避免首次输入可见。
        password.setTransformationMethod(PasswordTransformationMethod.getInstance());
        password.setBackgroundColor(Color.TRANSPARENT);
        password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_YES);
        password.setAutofillHints(View.AUTOFILL_HINT_PASSWORD);
        password.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO |
                android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        passwordRow.addView(password, new LinearLayout.LayoutParams(0, dp(52), 1));
        MobileUi.Icon eye = ui.icon("eye", INK);
        View show = ui.iconButton(eye, L10n.tr("显示密码"), view -> {
            boolean masked = password.getTransformationMethod() instanceof PasswordTransformationMethod;
            int start = password.getSelectionStart(), end = password.getSelectionEnd();
            password.setTransformationMethod(masked ? null : PasswordTransformationMethod.getInstance());
            if (start >= 0 && end >= 0) password.setSelection(start, end);
            eye.setName(masked ? "eye_off" : "eye");
            view.setContentDescription(masked ? L10n.tr("隐藏密码") : L10n.tr("显示密码"));
        });
        passwordRow.addView(show, ui.size(48, 48));
        sheet.addView(passwordRow);
        ui.gap(sheet, 18);
        LinearLayout save=row(),saveText=column();saveText.addView(text(L10n.tr("保存密码"),15,true));ui.gap(saveText,3);TextView security=text(L10n.tr("密码将加密保存在本机 Android Keystore 中"),11,false);security.setTextColor(SECONDARY);saveText.addView(security);save.addView(saveText,new LinearLayout.LayoutParams(0,-2,1));Switch remember=new Switch(this);remember.setContentDescription(L10n.tr("保存密码"));save.addView(remember);sheet.addView(save);
        remember.setChecked(rememberDefault);
        ui.gap(sheet,18);TextView connect=ui.primary(L10n.tr("连接"),()->{
            if (!dialog.isShowing() || session != null) return;
            String secret=password.getText().toString();if(secret.isEmpty()||secret.length()>128||secret.contains("@")){password.setError(L10n.tr("请输入有效访问密码"));return;}
            rememberPassword=remember.isChecked();password.setText("");dialog.dismiss();begin(id,secret,viewOnly);
        });connect.setContentDescription(L10n.tr("确认连接"));sheet.addView(connect,ui.size(-1,48));
        password.setOnEditorActionListener((v,action,event)->{if(action!=android.view.inputmethod.EditorInfo.IME_ACTION_GO)return false;connect.performClick();return true;});
        ScrollView scroll=new ScrollView(this);scroll.addView(sheet);
        // This floating dialog uses window-managed IME resizing on all supported APIs.
        @SuppressWarnings("deprecation") int resizeMode=WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        dialog.setContentView(scroll);Window window=dialog.getWindow();if(window!=null){window.setBackgroundDrawableResource(android.R.color.transparent);window.setSoftInputMode(resizeMode);window.setDimAmount(.22f);}dialog.show();sizePasswordDialog();password.requestFocus();if(!error.isEmpty())password.setError(error);
        dialog.setOnDismissListener(d->{password.setText("");if(passwordDialog==dialog)passwordDialog=null;});
    }
    private void sizePasswordDialog() {
        sizeWorkspaceDialog(passwordDialog, 520);
    }
    private void begin(String id,String secret,boolean viewOnly){
        if (session != null || !foreground || !hasNetworkConsent() || host.isEmpty() || !DeviceCode.valid(id)) return;
        ensureSignaling();
        if (id.equals(localIdentity)) { toast(L10n.tr("不能连接本机")); return; }
        if (signaling == null) { toast(L10n.tr("请先完成联网授权")); return; }
        videoWidth=videoHeight=0;enteredPictureInPicture=false;
        pictureInPicture.disconnect();updatePictureInPicture();
        remoteServiceAvailable=false;
        resetRemoteVersionCheck();
        sessionDefaults = defaultsForDevice(id);
        resetVideoSettings();
        previewCapture=previews.begin(serverKey(),id);previewCopying=false;previewAttempts=0;
        connectedRemote=id;pendingPassword=rememberPassword?secret:"";ready=false;muted=!preferences.getBoolean(PLAY_REMOTE_AUDIO, true);selectedDisplay=0;hostPlatform="";remoteClipboard="";displays=new JSONArray();
        session=new NativeSession(this,host,port,id,secret,this);
        session.setViewOnly(viewOnly);
        showProgress();
        session.start();
        if(signalState==1)session.connectAs(localIdentity);
    }
    private void showProgress(){
        Dialog dialog=new Dialog(this);progressDialog=dialog;LinearLayout card=column();ui.card(card,24);card.setGravity(Gravity.CENTER_HORIZONTAL);LinearLayout body=column();body.setGravity(Gravity.CENTER);body.setPadding(dp(26),dp(24),dp(26),dp(20));
        ProgressBar spinner=new ProgressBar(this);spinner.setIndeterminateTintList(ColorStateList.valueOf(BLUE));body.addView(spinner,ui.size(34,34));ui.gap(body,14);TextView title=text(L10n.tr("正在连接"),20,true);title.setGravity(Gravity.CENTER);body.addView(title);ui.gap(body,6);status=text(L10n.tr("正在建立安全连接…"),14,false);status.setGravity(Gravity.CENTER);status.setTextColor(SECONDARY);status.setMinHeight(dp(36));body.addView(status);card.addView(body,ui.size(-1,-2));ui.divider(card);card.addView(ui.action(L10n.tr("取消连接"),RED,()->end("")),ui.size(-1,48));
        dialog.setContentView(card);dialog.setCanceledOnTouchOutside(false);dialog.setOnCancelListener(d->end(""));Window w=dialog.getWindow();if(w!=null){w.setBackgroundDrawableResource(android.R.color.transparent);w.setDimAmount(.08f);}dialog.show();if(w!=null)w.setLayout(dp(292),-2);
    }
    private boolean temporaryLandscape;
    private void applySessionOrientation() {
        RemoteOrientation.apply(this, !temporaryLandscape && RemoteOrientation.enabled(sessionDefaults, preferences),
                !isTablet() && !isInMultiWindowMode());
    }

    private void sessionScreen(){
        installRoot("session",true);
        temporaryLandscape = false;
        applySessionOrientation();
        video=new RemoteVideoView(this,session);
        video.setCursor(session.cursorShape, session.cursorBitmap);
        video.setSessionGestureExclusion(!isInMultiWindowMode() && !isInPictureInPictureMode());
        video.setRelative(sessionDefaults.getBoolean("relativeMouse",true));
        video.setFixedMousePointer(sessionDefaults.getBoolean(VirtualMousePreference.FIXED_POINTER_KEY, false));
        video.setFixedPicture(sessionDefaults.getBoolean(FIXED_PICTURE, false));
        VirtualMousePreference virtualMousePreference = new VirtualMousePreference(sessionDefaults);
        // Video, cursor and touch input must share the area inside system bars
        // and display cutouts; fitting to the outer canvas hides image edges.
        safeArea.addView(video,0,new FrameLayout.LayoutParams(-1,-1));
        controls=new SessionControls(this,ui,video::setKeyboardInset,new SessionControls.Actions(){
            public void disconnect(){confirmDisconnect();}public void display(){selectDisplay();}public void clipboard(){MainActivity.this.clipboard();}
            public void sendFile(){chooseFile();}public void saveFile(){saveReceivedFile();}public void secureAttention(){MainActivity.this.secureAttention();}
            public boolean layoutTextEnabled(){return useLayoutText() && !physicalKeyboard.hasShortcutModifier();}
            public void releasePhysicalKeys(){ releaseKeys(); }
            public void toggleMicrophone(){MainActivity.this.toggleMicrophone();}
            public void togglePrivacy(){if(ready&&session!=null)session.togglePrivacy();}
            public void key(int code){sendKeyChord(code);}
            public boolean textEdit(int count,String value){return sendTextEdit(count,value);}
            public void chord(int code,int[] modifiers){sendKeyChord(code,modifiers);}public void shortcut(int code){MainActivity.this.shortcut(code);}public void text(String value){sendText(value);}
            public void mute(){muted=!muted;if(session!=null)session.control(2,muted?0:1);controls.setMuted(muted);}
            public void mouse(){boolean relative=!sessionDefaults.getBoolean("relativeMouse",true);sessionDefaults.edit().putBoolean("relativeMouse",relative).apply();video.setRelative(relative);controls.setRelative(relative);}
            public void virtualMouse(){controls.setVirtualMouseVisible(virtualMousePreference.toggle());}
            public boolean canRotate() { return !isTablet() && !isInMultiWindowMode(); }
            public void landscape() {
                if (!canRotate()) return;
                temporaryLandscape = true;
                applySessionOrientation();
            }
            public boolean autoRotate() { return !temporaryLandscape && RemoteOrientation.enabled(sessionDefaults, preferences); }
            public void setAutoRotate(boolean enabled) {
                temporaryLandscape = false;
                sessionDefaults.edit().putBoolean(RemoteOrientation.AUTO_ROTATE, enabled).apply();
                applySessionOrientation();
            }
            public void displayResolution(RemoteDisplayResolutions.Mode mode){updateDisplayResolution(mode);}
            public void videoSettings(int field, int value) {
                RemoteVideoSettings.Values old = MainActivity.this.videoSettings.selection;
                RemoteVideoSettings.Values requested = new RemoteVideoSettings.Values(
                        field == 0 ? value : old.quality, field == 1 ? value : old.frameRate,
                        field == 2 ? value : old.preference);
                int saveFields = field == 0 ? RemoteVideoSettings.SAVE_QUALITY
                        : field == 1 ? RemoteVideoSettings.SAVE_FRAME_RATE : RemoteVideoSettings.SAVE_PREFERENCE;
                updateVideoSettings(requested, saveFields);
            }
            public void retryVideoSettings() {
                if (videoSettings.failed) updateVideoSettings(videoSettings.lastRequested, videoSettings.lastSaveFields);
            }
        });controls.setHostPlatform(hostPlatform);controls.setRelative(sessionDefaults.getBoolean("relativeMouse",true));controls.setMuted(muted);controls.videoSettings(videoSettings);controls.displayResolutions(displayResolutions,selectedDisplay);root.addView(controls,new LinearLayout.LayoutParams(-1,-1));getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        controls.setVirtualMouseVisible(virtualMousePreference.visible());
        controls.attachGamePad(session,video,sessionDefaults);
        controls.identify(history.displayName(serverKey(), connectedRemote));
        video.pictureBounds = controls::pictureBounds;
        controls.attachMouseBar(safeArea,safeArea.indexOfChild(root),new VirtualMouseBar(ui,video.mouseInput));
        privacyChanged();
        video.remoteFocusChanged = () -> {
            physicalKeyboard.resetTextContext();
            if (controls != null) controls.resetKeyboardContext();
        };
        controls.requestApplyInsets();
        video.addOnLayoutChangeListener((view,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom)->{
            if(!pictureInPictureUi&&!isInPictureInPictureMode())updatePictureInPicture();
        });
        pictureInPicture.connected();updatePictureInPicture();
        syncKeyboardCapture();
    }
    private void confirmDisconnect() {
        if (!ready || session == null || disconnectDialog != null) return;
        session.disconnectLockFailed = false;
        LinearLayout body = ui.column();
        body.setPadding(dp(20), dp(20), dp(20), dp(4));
        TextView heading = ui.text(L10n.tr("断开会话？"), 19, true);
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        body.addView(heading);
        disconnectMessage = ui.text("", 15, false);
        disconnectMessage.setPadding(0, dp(8), 0, 0);
        disconnectMessage.setTextColor(SECONDARY);
        disconnectMessage.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(disconnectMessage);
        disconnectWarning = ui.text("", 14, false);
        disconnectWarning.setTextColor(AMBER);
        disconnectWarning.setBackground(ui.background(SOFT_AMBER, 10));
        disconnectWarning.setPadding(dp(12), dp(10), dp(12), dp(10));
        disconnectWarning.setLineSpacing(dp(3), 1);
        disconnectWarning.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        var warningSize = ui.size(-1, -2);
        warningSize.topMargin = dp(12);
        body.addView(disconnectWarning, warningSize);
        ui.gap(body, 12);
        NativeSession source = session;
        saveBeforeDisconnect = ui.primary(L10n.tr("先保存文件"), () -> {
            if (session != source || source.lockPending() || disconnectDialog == null
                    || documentSession != null || workspace.files.pending().unsaved() == 0) return;
            disconnectDialog.dismiss();
            saveReceivedFile();
        });
        saveBeforeDisconnect.setPadding(dp(10), dp(10), dp(10), dp(10));
        body.addView(saveBeforeDisconnect, ui.size(-1, -2));
        disconnectAction = ui.action(L10n.tr("断开连接"), RED, () -> {
            if (session == source && !source.lockPending()) end("");
        });
        lockAction = ui.action(L10n.tr("锁屏并断开"), accent(), () -> {
            if (session == source) source.requestDisconnectLock();
        });
        cancelDisconnect = ui.action(L10n.tr("取消"), accent(), () -> disconnectDialog.dismiss());
        var feedback = new WorkspaceViews(ui);
        for (TextView action : new TextView[]{disconnectAction, lockAction, cancelDisconnect}) {
            action.setSingleLine(false);
            action.setPadding(dp(4), dp(9), dp(4), dp(9));
            feedback.touchFeedback(action);
            if (action != cancelDisconnect) body.addView(action, ui.size(-1, -2));
        }
        // 小屏和系统大字号下标题随正文滚动，保留底部可随时取消的安全操作。
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        LinearLayout panel = ui.column();
        ui.card(panel, 18);
        panel.setClipToOutline(true);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        ui.divider(panel);
        panel.addView(cancelDisconnect, ui.size(-1, -2));
        disconnectDialog = new Dialog(this, R.style.DisconnectDialogTheme);
        disconnectDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        disconnectDialog.setContentView(panel);
        disconnectDialog.setOnDismissListener(d -> {
            if (disconnectDialog != d) return;
            disconnectDialog = null;
            disconnectTransfers = null;
            disconnectMessage = lockAction = disconnectAction = cancelDisconnect = null;
            disconnectWarning = saveBeforeDisconnect = null;
        });
        disconnectLockChanged();
        disconnectDialog.show();
        sizeConfirmationDialog(disconnectDialog);
    }

    void sizeConfirmationDialog(Dialog dialog) {
        if (dialog == null) return;
        Window window = dialog.getWindow();
        if (window == null) return;
        window.setBackgroundDrawableResource(android.R.color.transparent);
        int available = getWindow().getDecorView().getWidth();
        if (available > dp(32)) window.setLayout(Math.min(dp(420), available - dp(32)), -2);
    }

    @Override public void disconnectLockChanged() {
        if (disconnectDialog == null || session == null) return;
        boolean pending = session.lockPending();
        boolean manual = Boolean.FALSE.equals(session.lockOnDisconnect) && !session.isViewOnly();
        disconnectTransfers = workspace.files.pending();
        String warning = disconnectTransfers.warning();
        String message = pending ? L10n.tr("正在请求锁屏…")
                : session.disconnectLockFailed ? L10n.tr("未能确认锁屏，连接已保留。")
                : Boolean.TRUE.equals(session.lockOnDisconnect) ? L10n.tr("所有控制端断开后锁屏")
                : manual && session.otherControllersConnected ? L10n.tr("其他控制端正在使用此设备")
                : warning.isEmpty() ? L10n.tr("断开后将返回首页") : "";
        if (!message.contentEquals(disconnectMessage.getText())) disconnectMessage.setText(message);
        disconnectMessage.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
        lockAction.setVisibility(manual ? View.VISIBLE : View.GONE);
        lockAction.setEnabled(!pending && !session.otherControllersConnected);
        lockAction.setAlpha(lockAction.isEnabled() ? 1f : .45f);
        disconnectAction.setEnabled(!pending);
        cancelDisconnect.setEnabled(!pending);
        disconnectAction.setAlpha(pending ? .45f : 1f);
        cancelDisconnect.setAlpha(pending ? .45f : 1f);
        disconnectDialog.setCancelable(!pending);
        // 只在提示改变时通知读屏，避免按进度反复播报。
        if (!warning.contentEquals(disconnectWarning.getText())) {
            disconnectWarning.setText(warning);
            disconnectAction.setText(L10n.tr(warning.isEmpty() ? "断开连接" : "仍然断开"));
        }
        disconnectWarning.setVisibility(warning.isEmpty() ? View.GONE : View.VISIBLE);
        saveBeforeDisconnect.setVisibility(disconnectTransfers.unsaved() > 0 ? View.VISIBLE : View.GONE);
        saveBeforeDisconnect.setEnabled(!session.lockPending() && documentSession == null);
        saveBeforeDisconnect.setAlpha(saveBeforeDisconnect.isEnabled() ? 1f : .45f);
    }

    private void finishVisit() {
        if (visit != null) visit.finish();
        visit = null;
    }

    private void end(String reason){
        finishVisit();
        if (disconnectDialog != null) disconnectDialog.dismiss();
        releaseKeys();
        dismissPrivacyUnlockDialog();
        if(backgroundSession!=null){BackgroundSession retained=backgroundSession;backgroundSession=null;retained.detach(this);retained.finish(reason);}
        boolean closeWindow=isInPictureInPictureMode();
        pictureInPicture.disconnect();updatePictureInPicture();
        if(controls!=null)controls.cancelMouseInput();if(video!=null)video.releaseMouse();
        mainHandler.removeCallbacks(documentTimeout);documentSession=null;documentToSave=null;remoteServiceAvailable=false;
        if (receivedPicker != null) receivedPicker.dismiss();
        resetRemoteVersionCheck();
        sessionDefaults = preferences;
        resetVideoSettings();
        previewCapture=null;previewCopying=false;
        if(progressDialog!=null){progressDialog.dismiss();progressDialog=null;}
        if(session!=null){session.close();session=null;}
        if(!foreground)stopSignaling();
        pendingPassword="";remoteClipboard="";hostPlatform="";displays=new JSONArray();ready=false;video=null;controls=null;getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        workspace.files.disconnect();
        if(closeWindow){finish();return;}
        home(reason);
        appUpdates.checkNow();
    }
    private SharedPreferences defaultsForDevice(String id) {
        SharedPreferences profile = history.deviceProfile(serverKey(), id);
        return profile.getBoolean("enabled", false) ? profile : preferences;
    }

    private void showProfileSelector(LinearLayout content, JSONObject device) {
        JSONArray recent = history.list(serverKey());
        if (recent.length() == 0) return;
        LinearLayout section = section(content, L10n.tr("会话设置"));
        String global = L10n.tr("全局默认设置");
        String label = device == null ? global : RecentConnections.displayName(device);
        section.addView(ui.action(label, accent(), () -> {
            List<String> labels = new ArrayList<>();
            List<JSONObject> devices = new ArrayList<>();
            labels.add(global);
            devices.add(null);
            for (int index = 0; index < recent.length(); index++) {
                JSONObject item = recent.optJSONObject(index);
                if (item == null || item.optString("id").isEmpty()) continue;
                String id = item.optString("id"), name = RecentConnections.displayName(item);
                labels.add(name.equals(id) ? id : name + " · " + id);
                devices.add(item);
            }
            new AlertDialog.Builder(this).setTitle(L10n.tr("会话设置"))
                    .setItems(labels.toArray(new String[0]), (dialog, index) -> {
                        if (index == 0) sessionPreferences(); else deviceSettings(devices.get(index));
                    }).show();
        }));
    }

    private void deviceSettings(JSONObject device) {
        LinearLayout content = formPage("device-settings", L10n.tr("会话设置"), this::sessionPreferences);
        showProfileSelector(content, device);
        SharedPreferences profile = history.deviceProfile(serverKey(), device.optString("id"));
        Switch custom = new Switch(this);
        custom.setText(L10n.tr("使用设备专属设置"));
        custom.setTextColor(INK);custom.setTextSize(16);
        custom.setPadding(dp(16),dp(8),dp(16),dp(8));custom.setMinimumHeight(dp(56));
        custom.setChecked(profile.getBoolean("enabled", false));
        section(content, "").addView(custom);
        if (custom.isChecked()) sessionSettings(content, profile);
        custom.setOnCheckedChangeListener((button, enabled) -> {
            // 暂停使用只切回全局设置。首次启用时复制一份默认值，以后恢复本设备的选择。
            SharedPreferences.Editor edit = profile.edit().putBoolean("enabled", enabled);
            if (enabled && !profile.contains("enabled")) {
                edit.putBoolean(RemoteOrientation.AUTO_ROTATE, RemoteOrientation.enabled(preferences, preferences));
                for (String key : new String[]{"relativeMouse", VirtualMousePreference.KEY, VirtualMousePreference.FIXED_POINTER_KEY,
                        "gameMode", "nativeTouch", FIXED_PICTURE}) {
                    if (preferences.contains(key)) edit.putBoolean(key, preferences.getBoolean(key, false));
                }
                for (String key : new String[]{"videoPreference", RemoteVideoSettings.DEFAULT_QUALITY,
                        RemoteVideoSettings.DEFAULT_FRAME_RATE}) {
                    if (preferences.contains(key)) edit.putInt(key, preferences.getInt(key, 0));
                }
            }
            edit.apply();
            deviceSettings(device);
        });
    }

    private void addModeSwitch(LinearLayout section, Target target, SharedPreferences defaults, String key, boolean defaultValue) {
        Switch toggle = setting(target, new Switch(this));
        toggle.setText(L10n.tr(target.label));
        MobileUi.wrapLabel(toggle);
        toggle.setChecked(defaults.getBoolean(key, defaultValue));
        toggle.setOnCheckedChangeListener((button, checked) -> defaults.edit().putBoolean(key, checked).apply());
        toggle.setMinHeight(dp(48));
        toggle.setSwitchPadding(dp(12));
        section.addView(toggle, ui.size(-1, -2));
    }

    private void addSettingPicker(LinearLayout card, Target option, int gap, SegmentedControl picker) {
        var title = text(L10n.tr(option.label), 14, false);
        card.addView(title);
        if (gap > 0) ui.gap(card, gap);
        card.addView(picker);
        // 定位时让名称和选项同时可见，描边避开字号较小的标题。
        if (requestedSetting == option) SettingsSearch.reveal(ui, title, picker);
    }

    private void sessionSettings(LinearLayout content, SharedPreferences defaults) {
        VirtualMousePreference virtualMousePreference = new VirtualMousePreference(defaults);
        LinearLayout mouse=section(content,L10n.tr("鼠标控制"),MobileUi.SETTINGS_CARD_RADIUS);mouse.setPadding(dp(12),dp(12),dp(12),dp(12));boolean relative=defaults.getBoolean("relativeMouse",true);
        addSettingPicker(mouse, Target.POINTER, 5, segments(new String[]{L10n.tr("相对位置"),L10n.tr("绝对位置")},relative?0:1,true,index->defaults.edit().putBoolean("relativeMouse",index==0).apply()));
        mouse.addView(text(L10n.tr("单指轻点左击，滑动移动光标，长按后拖动。双指轻点右击，滑动滚动，捏合缩放。放大后三指平移画面。"), 12, false));
        ui.gap(mouse,12);
        addSettingPicker(mouse, Target.MOUSE, 5, segments(new String[]{L10n.tr("显示"),L10n.tr("隐藏")},virtualMousePreference.visible()?0:1,true,
                index->virtualMousePreference.setVisible(index==0)));
        addModeSwitch(mouse, Target.FIXED_POINTER, defaults, VirtualMousePreference.FIXED_POINTER_KEY, false);
        addModeSwitch(mouse, Target.GAME, defaults, "gameMode", false);
        addModeSwitch(mouse, Target.TOUCH, defaults, "nativeTouch", false);
        LinearLayout panning = section(content, L10n.tr("光标贴边时画面行为"), MobileUi.SETTINGS_CARD_RADIUS,
                L10n.tr("放大后可用三指拖动画面。"));
        panning.setPadding(dp(12), dp(12), dp(12), dp(12));
        SegmentedControl edgeMode = segments(new String[]{L10n.tr("自动平移"), L10n.tr("保持原位")},
                defaults.getBoolean(FIXED_PICTURE, false) ? 1 : 0, true,
                index -> defaults.edit().putBoolean(FIXED_PICTURE, index == 1).apply());
        edgeMode.enableSliding();
        panning.addView(setting(Target.EDGE, edgeMode));
        LinearLayout picture=section(content,L10n.tr("画面偏好"),MobileUi.SETTINGS_CARD_RADIUS);picture.setPadding(dp(12),dp(12),dp(12),dp(12));int preference=Math.max(0,Math.min(2,defaults.getInt("videoPreference",1)));
        addSettingPicker(picture, Target.PREFERENCE, 0, segments(RemoteVideoSettings.preferences(),preference,true,index->defaults.edit().putInt("videoPreference",index).apply()));
        ui.gap(picture, 12);
        RemoteVideoSettings videoDefaults = loadVideoDefaults(defaults);
        String[] qualities = {L10n.tr("低"), L10n.tr("中"), L10n.tr("高")};
        int recommended = videoDefaults.recommendedQuality;
        qualities[recommended] = L10n.format("{0}（推荐）", qualities[recommended]);
        SegmentedControl qualityPicker = segments(qualities, videoDefaults.selection.quality, true,
                index -> defaults.edit().putInt(RemoteVideoSettings.DEFAULT_QUALITY, index).apply());
        addSettingPicker(picture, Target.QUALITY, 0, qualityPicker);
        ui.gap(picture, 12);
        List<Integer> rates = Arrays.asList(30, 60, 120, 144);
        addSettingPicker(picture, Target.RATE, 0, segments(new String[]{"30 fps", "60 fps", "120 fps", "144 fps"},
                rates.indexOf(videoDefaults.selection.frameRate), true,
                index -> defaults.edit().putInt(RemoteVideoSettings.DEFAULT_FRAME_RATE, rates.get(index)).apply()));
        ui.gap(content, 28);
        LinearLayout direction = section(content, L10n.tr("屏幕方向"), MobileUi.SETTINGS_CARD_RADIUS);
        Switch autoRotate = new Switch(this);
        autoRotate.setText(L10n.tr("自动旋转屏幕"));
        MobileUi.wrapLabel(autoRotate);
        autoRotate.setPadding(dp(16), dp(8), dp(16), dp(8));
        autoRotate.setTooltipText(L10n.tr("手机全屏会话中，开启后跟随手机方向，关闭后保持横屏。"));
        autoRotate.setChecked(RemoteOrientation.enabled(defaults, preferences));
        autoRotate.setOnCheckedChangeListener((button, checked) ->
                defaults.edit().putBoolean(RemoteOrientation.AUTO_ROTATE, checked).apply());
        autoRotate.setMinHeight(dp(48));
        autoRotate.setSwitchPadding(dp(12));
        direction.addView(setting(Target.ROTATE, autoRotate), ui.size(-1, -2));
        ui.gap(content, 28);
    }

    private void sessionPreferences() {
        LinearLayout content = formPage("session-settings", L10n.tr("会话设置"), this::settings);
        showProfileSelector(content, null);
        sessionSettings(content, preferences);
        LinearLayout background = section(content, "", MobileUi.SETTINGS_CARD_RADIUS);
        setting(Target.PIP, preferenceSwitch(background, L10n.tr("切换应用时进入画中画"),
                AUTO_PICTURE_IN_PICTURE, true, checked -> updatePictureInPicture()));
        ui.gap(content, 28);
        LinearLayout hardwareKeys = setting(Target.KEYS,
                section(content, L10n.tr("实体按键替代"), MobileUi.SETTINGS_CARD_RADIUS));
        preferenceSwitch(hardwareKeys, L10n.tr("右 Ctrl → 远端 Win"), RIGHT_CTRL_AS_WIN, false, physicalKeyboard::setRightCtrlAsWin);
        ui.divider(hardwareKeys);
        preferenceSwitch(hardwareKeys, L10n.tr("Alt+Caps Lock → 远端 Alt+Tab"), ALT_CAPS_AS_ALT_TAB, false, physicalKeyboard::setAltCapsAsAltTab);
        footer(content, L10n.tr("仅在前台远控时替代应用收到的实体按键，不拦截系统保留键。本机 Caps Lock 状态仍可能改变。"));
    }

    private Target requestedSetting;
    private SettingsSearch activeSettingsSearch;

    private void searchSettings() {
        boolean sessionPage = "session-settings".equals(page);
        installRoot("settings-search", false);
        backAction = sessionPage ? this::sessionPreferences : this::settings;
        activeSettingsSearch = new SettingsSearch(ui, root, this::navigateBack, target -> {
            if (!"settings-search".equals(page)) return;
            // 定位标记仅在构建目标页面时有效，不保留上一次搜索词和页面引用。
            requestedSetting = target;
            try {
                if (target.session || target == Target.SESSION) sessionPreferences();
                else settings();
            } finally {
                requestedSetting = null;
            }
        });
    }

    private <T extends View> T setting(Target destination, T view) {
        if (requestedSetting == destination) SettingsSearch.reveal(ui, view);
        return view;
    }

    private MobileUi.ValueRow accountSettingsEntry;

    private void settings() {
        LinearLayout content = formPage("settings", L10n.tr("设置"), this::returnToWorkspace);
        LinearLayout account = section(content, "", MobileUi.SETTINGS_CARD_RADIUS);
        accountSettingsEntry = link(account, L10n.tr("账号中心"), accountPage.profileTitle(), accountPage::show);
        setting(Target.ACCOUNT, accountSettingsEntry.view());
        ui.divider(account);
        link(account, L10n.tr("会话设置"), "", this::sessionPreferences);
        ui.gap(content, 8);
        LinearLayout network = section(content, L10n.tr("连接与网络"), MobileUi.SETTINGS_CARD_RADIUS);
        Runnable refreshTransport = relaySettings(network);
        ui.divider(network);
        serverSettings(network, refreshTransport);
        ui.divider(network);
        setting(Target.FINGERPRINT, link(network, L10n.tr("查看指纹"), "", this::showPairingInfo).view());
        identitySummary = text("", 12, false);
        identitySummary.setTextColor(SECONDARY);
        identitySummary.setPaddingRelative(dp(16), dp(10), dp(16), dp(2));
        identitySummary.setTextIsSelectable(true);
        content.addView(identitySummary);
        renderSignaling();
        footer(content, L10n.tr("本设备仅作为控制端使用，无访问密码"));
        LinearLayout privacy = section(content, L10n.tr("隐私"), MobileUi.SETTINGS_CARD_RADIUS);
        var privacyLink = link(privacy, L10n.tr("隐私与授权"),
                preferences.getBoolean("networkConsent", false) ? L10n.tr("已授权") : L10n.tr("未授权"), this::privacyPage);
        setting(Target.PRIVACY, privacyLink.view());
        ui.divider(privacy);
        LinearLayout preview=row();preview.setMinimumHeight(dp(56));preview.setPadding(dp(16),dp(10),dp(16),dp(10));preview.addView(text(L10n.tr("保存远程画面预览"),16,false),new LinearLayout.LayoutParams(0,-2,1));previewSwitch=new Switch(this);previewSwitch.setContentDescription(L10n.tr("保存远程画面预览"));preview.addView(previewSwitch);privacy.addView(preview);
        setting(Target.PREVIEWS, preview);
        workspace.views.styleToggle(previewSwitch);
        preview.setOnClickListener(v -> previewSwitch.toggle());
        previewSwitch.setOnCheckedChangeListener((button,checked)->{if(updatingPreviewSwitch)return;if(checked){renderPreviews();confirmPreviewSaving();}else previews.setEnabled(false);});
        ui.divider(privacy);
        clearPreviewsButton = ui.action(L10n.tr("清除预览图"), RED, this::confirmClearPreviews);
        clearPreviewsButton.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        clearPreviewsButton.setTypeface(Typeface.DEFAULT);
        clearPreviewsButton.setSingleLine(false);
        clearPreviewsButton.setEllipsize(null);
        clearPreviewsButton.setPadding(dp(16), dp(10), dp(16), dp(10));
        privacy.addView(setting(Target.CLEAR_PREVIEWS, clearPreviewsButton), ui.size(-1, -2));
        previewCleanupError=text("",12,false);previewCleanupError.setTextColor(RED);previewCleanupError.setPadding(dp(16),dp(8),dp(16),dp(12));privacy.addView(previewCleanupError);renderPreviews();
        ui.gap(content, 18);
        LinearLayout about = section(content, "", MobileUi.SETTINGS_CARD_RADIUS);
        var aboutLink = link(about, L10n.tr("关于"), L10n.tr("新版本"), this::about);
        aboutUpdateRow = setting(Target.ABOUT, aboutLink.view());
        aboutUpdateLabel = aboutLink.detail();
        aboutUpdateLabel.setPaddingRelative(0, 0, dp(8), 0);
        aboutUpdateDot = updateDot();
        var dotPosition = ui.size(8, 8);
        dotPosition.setMarginEnd(dp(8));
        aboutLink.view().addView(aboutUpdateDot, aboutLink.view().indexOfChild(aboutLink.arrow()), dotPosition);
        renderAppUpdates();
    }
    private EditText serverField(LinearLayout parent, String title, String hint, int inputType) {
        TextView label = text(title, 14, false);
        parent.addView(label);
        ui.gap(parent, 6);
        EditText input = field(hint, inputType);
        input.setId(View.generateViewId());
        label.setLabelFor(input.getId());
        input.setContentDescription(title);
        input.setPaddingRelative(dp(14), dp(8), dp(14), dp(8));
        input.setMinHeight(dp(48));
        parent.addView(input, ui.size(-1, -2));
        return input;
    }

    private Runnable relaySettings(LinearLayout card) {
        LinearLayout options = new LinearLayout(this);
        options.setOrientation(LinearLayout.VERTICAL);
        Runnable refresh = () -> options.setVisibility(NativeSession.canSelectRelayTransport(preferences)
                ? View.VISIBLE : View.GONE);
        setting(Target.RELAY, preferenceSwitch(card, L10n.tr("强制中继连接"),
                NativeSession.FORCE_RELAY_PREFERENCE, false, enabled -> refresh.run()));
        ui.divider(options);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(10), dp(12), dp(12));
        String label = L10n.tr("中继传输");
        box.addView(text(label, 14, false));
        ui.gap(box, 6);
        String[] modes = {"UDP / TCP", "TCP", "UDP"};
        SegmentedControl picker = segments(modes, NativeSession.relayTransport(preferences), true, index -> {
            if (NativeSession.canSelectRelayTransport(preferences))
                preferences.edit().putInt(NativeSession.RELAY_TRANSPORT_PREFERENCE, index).apply();
        });
        for (int i = 0; i < modes.length; ++i)
            picker.getChildAt(i).setContentDescription(label + " " + modes[i]);
        box.addView(picker);
        options.addView(box);
        card.addView(options);
        refresh.run();
        return refresh;
    }

    private record ServerDraft(String server, boolean enabled, String address, String port, String proxy,
                               boolean sessionProxy, boolean pendingPreset) {
        @Override public String toString() { return "ServerDraft[已隐藏网络配置]"; }
    }
    private ServerDraft serverDraft;
    private Runnable captureServerDraft;

    private void serverSettings(LinearLayout card, Runnable refreshTransport) {
        boolean custom = !host.isEmpty();
        String title = L10n.tr("服务器");
        var link = linkRow(card, title, serviceLabel());
        LinearLayout header = setting(Target.SERVER, link.view());
        TextView detail = link.detail();
        MobileUi.Icon arrow = link.arrow();

        LinearLayout fields = column();
        fields.setVisibility(View.GONE);
        card.addView(fields);
        ui.divider(fields);
        LinearLayout form = column();
        form.setPaddingRelative(dp(16), 0, dp(16), dp(12));
        fields.addView(form);
        Switch toggle = new Switch(this);
        toggle.setText(L10n.tr("启用设备码"));
        MobileUi.wrapLabel(toggle);
        toggle.setTextSize(16);
        toggle.setTextColor(INK);
        toggle.setSwitchPadding(dp(12));
        toggle.setMinimumHeight(dp(48));
        toggle.setChecked(custom);
        form.addView(toggle, ui.size(-1, -2));

        LinearLayout endpoint = column();
        form.addView(endpoint);
        int addressType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI;
        EditText address = serverField(endpoint, L10n.tr("服务器地址"), "server.example.com", addressType);
        address.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        address.setText(custom ? host : "");
        ui.gap(endpoint, 12);
        EditText number = serverField(endpoint, L10n.tr("服务器端口"), "9099", InputType.TYPE_CLASS_NUMBER);
        // 不截短粘贴的端口。六位数必须提示错误，不能静默变成另一台服务的端口。
        number.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        number.setText(custom ? String.valueOf(port) : "");
        ui.gap(endpoint, 12);
        endpoint.setVisibility(custom ? View.VISIBLE : View.GONE);
        toggle.setOnCheckedChangeListener((button, checked) -> {
            endpoint.setVisibility(checked ? View.VISIBLE : View.GONE);
            String value = checked ? L10n.tr("自定义") : L10n.tr("未启用设备码");
            detail.setText(value);
            header.setContentDescription(title + "，" + value);
        });

        // 仅填写草稿。用户确认保存前不登记设备，也不建立公网连接。
        boolean[] pendingPreset = {false};
        String preset = NativeSession.publicServerPreset();
        if (DeviceCode.hasPreset(preset)) {
            int split = preset.indexOf(':');
            String buttonTitle = L10n.tr("使用千里目连接服务");
            form.addView(ui.action(buttonTitle, accent(), () -> {
                pendingPreset[0] = true;
                toggle.setChecked(true);
                address.setText(preset.substring(0, split));
                number.setText(preset.substring(split + 1));
                address.setError(null);
                number.setError(null);
            }), ui.size(-1, -2));
            TextView notice = text(L10n.tr("点「完成」保存，返回或收起可取消本次填入。"), 13, false);
            notice.setTextColor(SECONDARY);
            form.addView(notice);
            ui.gap(form, 12);
        }

        EditText proxy = serverField(form, L10n.tr("网络代理"), "proxy:8080", addressType);
        proxy.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        proxy.setText(preferences.getString(NativeSession.PROXY_PREFERENCE, ""));
        ui.gap(form, 6);
        TextView hint = text(L10n.tr("留空时直接连接。"), 13, false);
        hint.setTextColor(SECONDARY);
        form.addView(hint);

        Switch sessionProxy = new Switch(this);
        sessionProxy.setText(L10n.tr("远控数据也使用代理"));
        sessionProxy.setTextColor(INK);
        sessionProxy.setMinimumHeight(dp(48));
        sessionProxy.setSwitchPadding(dp(12));
        MobileUi.wrapLabel(sessionProxy);
        sessionProxy.setChecked(preferences.getBoolean(NativeSession.SESSION_PROXY_PREFERENCE, false));
        form.addView(sessionProxy);
        Runnable collapse = () -> {
            pendingPreset[0] = false;
            hideKeyboard();
            fields.setVisibility(View.GONE);
            arrow.setName("next");
            boolean savedCustom = !host.isEmpty();
            toggle.setChecked(savedCustom);
            detail.setText(serviceLabel());
            header.setContentDescription(title + "，" + serviceLabel());
            address.setText(savedCustom ? host : "");
            number.setText(savedCustom ? String.valueOf(port) : "");
            proxy.setText(preferences.getString(NativeSession.PROXY_PREFERENCE, ""));
            sessionProxy.setChecked(preferences.getBoolean(NativeSession.SESSION_PROXY_PREFERENCE, false));
            address.setError(null);
            number.setError(null);
            proxy.setError(null);
        };
        Runnable saveAndCollapse = () -> {
            if (saveNetworkSettings(toggle.isChecked(), address, number, proxy, sessionProxy.isChecked())) {
                refreshTransport.run();
                collapse.run();
            }
        };
        proxy.setOnEditorActionListener((v, action, event) -> {
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) return false;
            saveAndCollapse.run();
            return true;
        });
        java.util.function.Supplier<ServerDraft> snapshot = () -> new ServerDraft(serverKey(),
                toggle.isChecked(), address.getText().toString(), number.getText().toString(),
                proxy.getText().toString(), sessionProxy.isChecked(), pendingPreset[0]);
        // 同一页可以多次点完成。每次与当前已保存值比较，尤其要识别保存代理后再清空的情况。
        java.util.function.BooleanSupplier unchanged = () -> {
            boolean enabled = !host.isEmpty();
            String url = proxy.getText().toString();
            return toggle.isChecked() == enabled && (!enabled ||
                    (host.equals(address.getText().toString().trim()) &&
                     String.valueOf(port).equals(number.getText().toString().trim()))) &&
                    savedProxyMatches(url, sessionProxy.isChecked());
        };
        var draft = serverDraft;
        serverDraft = null;
        if (draft != null && draft.server().equals(serverKey())) {
            fields.setVisibility(View.VISIBLE);
            arrow.setName("down");
            toggle.setChecked(draft.enabled());
            address.setText(draft.address());
            number.setText(draft.port());
            proxy.setText(draft.proxy());
            sessionProxy.setChecked(draft.sessionProxy());
            pendingPreset[0] = draft.pendingPreset();
        }
        if (requestedSetting == Target.SERVER || requestedSetting == Target.PROXY) {
            fields.setVisibility(View.VISIBLE);
            arrow.setName("down");
            setting(Target.PROXY, proxy);
        }
        captureServerDraft = () -> {
            if (fields.getVisibility() == View.VISIBLE) serverDraft = snapshot.get();
        };
        ui.divider(fields);
        fields.addView(ui.action(L10n.tr("完成"), accent(), saveAndCollapse));
        header.setOnClickListener(v -> {
            if (fields.getVisibility() == View.VISIBLE) {
                if (pendingPreset[0] || unchanged.getAsBoolean()) collapse.run();
                else saveAndCollapse.run();
            } else {
                fields.setVisibility(View.VISIBLE);
                arrow.setName("down");
            }
        });
        backAction = () -> {
            // 只打开查看或从搜索定位后直接返回，不触发保存和连接。
            if (fields.getVisibility() != View.VISIBLE || pendingPreset[0] || unchanged.getAsBoolean() ||
                    saveNetworkSettings(toggle.isChecked(), address, number, proxy, sessionProxy.isChecked())) {
                hideKeyboard();
                returnToWorkspace();
            }
        };
    }
    private LinearLayout preferenceSwitch(LinearLayout card, String label, String preference, boolean defaultValue,
                                  java.util.function.Consumer<Boolean> update) {
        LinearLayout item = row();
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setMinimumHeight(dp(56));
        item.setPadding(dp(16), dp(10), dp(16), dp(10));
        item.addView(text(label, 16, false), new LinearLayout.LayoutParams(0, -2, 1));
        Switch toggle = new Switch(this);
        toggle.setContentDescription(label);
        toggle.setChecked(preferences.getBoolean(preference, defaultValue));
        toggle.setOnCheckedChangeListener((button, checked) -> {
            preferences.edit().putBoolean(preference, checked).apply();
            update.accept(checked);
        });
        workspace.views.styleToggle(toggle);
        item.addView(toggle);
        item.setOnClickListener(v -> toggle.toggle());
        card.addView(item);
        return item;
    }
    private void showPairingInfo(){
        NativeSession.pairingInfo(this,localIdentity,info->{
            if(isFinishing()||isDestroyed()||!page.equals("settings"))return;
            if(info==null){toast(L10n.tr("安全存储不可用，请解锁设备后重试"));return;}
            TextView fingerprint=text(info.optString("fingerprint").replaceAll("(.{4})(?!$)","$1 "),14,false);
            fingerprint.setTypeface(android.graphics.Typeface.MONOSPACE);fingerprint.setTextIsSelectable(true);fingerprint.setPadding(dp(24),dp(16),dp(24),dp(16));
            new AlertDialog.Builder(this).setTitle(L10n.tr("本机配对信息"))
                .setMessage(L10n.tr("将配对信息添加到被控端的可信设备列表，并核对指纹。"))
                .setView(fingerprint).setNegativeButton(L10n.tr("取消"),null)
                .setPositiveButton(L10n.tr("复制配对信息"),(dialog,which)->{
                    try{((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("QianLiMu",info.getString("pairing")));toast(L10n.tr("配对信息已复制。"));}
                    catch(Exception error){toast(L10n.tr("无法复制配对信息，请重试。"));}
                }).show();
        });
    }
    private void confirmPreviewSaving(){
        previewDialog=new AlertDialog.Builder(this).setTitle(L10n.tr("保存远程画面预览？"))
            .setMessage(L10n.tr("预览可能包含远程电脑上的个人或工作信息。开启后，每次连接会自动将一张画面保存在本机并显示在最近连接中。你可以随时关闭并清除。"))
            .setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("开启保存"),(d,w)->previews.setEnabled(true)).show();
        previewDialog.setOnDismissListener(d->{previewDialog=null;renderPreviews();});
    }
    private void confirmClearPreviews(){
        previewDialog=new AlertDialog.Builder(this).setTitle(L10n.tr("清除预览图？"))
            .setMessage(L10n.tr("将删除本机保存的所有远程预览图，保留连接记录和密码。")+(previews.enabled()?L10n.tr("后续连接仍会保存新的预览图。"):""))
            .setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("清除"),(d,w)->previews.clear()).show();
        previewDialog.setOnDismissListener(d->previewDialog=null);
    }
    private void renderPreviews(){
        if(previews==null)return;
        if(!previews.enabled()||previews.cleaning)previewCapture=null;
        if(previewSwitch!=null){updatingPreviewSwitch=true;previewSwitch.setChecked(previews.enabled());previewSwitch.setEnabled(preferences.getBoolean("networkConsent",false)&&!previews.cleaning);updatingPreviewSwitch=false;}
        if(clearPreviewsButton!=null){clearPreviewsButton.setText(previews.cleaning?L10n.tr("正在清除…"):L10n.tr("清除预览图"));clearPreviewsButton.setEnabled(!previews.cleaning);}
        if(previewCleanupError!=null){previewCleanupError.setText(previews.cleanupError);previewCleanupError.setVisibility(previews.cleanupError.isEmpty()?View.GONE:View.VISIBLE);}
        // 新增、删除或撤回预览授权时重排卡片。旧请求会因图片脱离窗口而失效。
        if (recentGrid != null) renderRecentConnections();
    }
    private void capturePreviewIfNeeded(){
        if(!ready||video==null||previewCapture==null||previewCopying||!previews.current(previewCapture))return;
        if(!history.contains(serverKey(),connectedRemote)){previewCapture=null;return;}
        RemotePreviewStore.Capture capture=previewCapture;NativeSession source=session;previewCopying=true;
        video.capturePreview(bitmap->{
            if(session!=source||previewCapture!=capture||!previews.current(capture)){if(bitmap!=null)bitmap.recycle();return;}
            previewCopying=false;
            if(bitmap!=null){previewCapture=null;previews.save(capture,bitmap);}
            else if(++previewAttempts>=3)previewCapture=null;
        });
    }
    private SegmentedControl segments(String[] titles,int selected,boolean enabled,java.util.function.IntConsumer changed){
        return SegmentedControl.settings(ui, titles, selected, enabled, changed);
    }
    private String serviceLabel() {
        if (host.isEmpty()) return L10n.tr("未启用设备码");
        return serverKey().equalsIgnoreCase(NativeSession.publicServerPreset()) ? L10n.tr("千里目") : L10n.tr("自定义");
    }

    private boolean savedProxyMatches(String url, boolean full) {
        return url.equals(preferences.getString(NativeSession.PROXY_PREFERENCE, "")) &&
                (full && !url.isEmpty()) == preferences.getBoolean(NativeSession.SESSION_PROXY_PREFERENCE, false);
    }

    private boolean saveNetworkSettings(boolean custom, EditText address, EditText number, EditText proxy, boolean full) {
        String name = "";
        int value = 9099;
        if (custom) {
            name = address.getText().toString().trim();
            if (!DeviceCode.validHost(name)) {
                address.requestFocus();
                address.setError(L10n.tr("填写主机名或 IPv4 地址，不含协议和路径"));
                return false;
            }
            String enteredPort = number.getText().toString().trim();
            if (!enteredPort.matches("[0-9]{1,5}")) {
                number.requestFocus();
                number.setError(L10n.tr("请输入 1–65535 范围内的端口"));
                return false;
            }
            value = Integer.parseInt(enteredPort);
            if (value < 1 || value > 65535) {
                number.requestFocus();
                number.setError(L10n.tr("端口范围为 1–65535"));
                return false;
            }
        }
        String normalized = NativeSession.normalizeProxy(proxy.getText().toString(), full);
        if (normalized == null) {
            proxy.requestFocus();
            proxy.setError(L10n.tr("请检查代理地址和账号设置。"));
            return false;
        }
        // 去空格、补协议等规范化不应导致重新登记或重置离线状态。
        if (host.equals(name) && (!custom || port == value) && savedProxyMatches(normalized, full)) return true;
        host = name;
        port = value;
        preferences.edit().putString("host", host).putInt("port", port)
                .putString(NativeSession.PROXY_PREFERENCE, normalized)
                .putBoolean(NativeSession.SESSION_PROXY_PREFERENCE, full && !normalized.isEmpty()).apply();
        ensureSignaling();
        return true;
    }
    private void returnToWorkspace() {
        showWorkspace(workspace.tab, false);
    }

    private void announcements(){
        installRoot("announcements",false);LinearLayout bar=navigation(L10n.tr("通知公告"),this::returnToWorkspace);
        bar.removeViewAt(bar.getChildCount()-1);announcementRefresh=ui.iconButton("refresh",L10n.tr("刷新公告"),announcementInbox::refresh);bar.addView(announcementRefresh,ui.size(48,48));
        announcementView=new AnnouncementView(ui,announcementInbox,null,this::announcementDetail,this::connectAnnouncements);
        root.addView(announcementView,new LinearLayout.LayoutParams(-1,0,1));announcementInbox.refresh();renderAnnouncements();
    }
    private void announcementDetail(AnnouncementInbox.Item item){
        installRoot("announcement-detail",false);navigation(L10n.tr("公告详情"),this::announcements);
        announcementView=new AnnouncementView(ui,announcementInbox,item,this::announcementDetail,this::connectAnnouncements);
        root.addView(announcementView,new LinearLayout.LayoutParams(-1,0,1));announcementInbox.markRead(item);
    }
    private void connectAnnouncements(){
        if (host.isEmpty()) { enableCodeService(this::renderAnnouncements); return; }
        if(!preferences.getBoolean("networkConsent",false))consent(()->{ensureSignaling();renderAnnouncements();});
        else{stopSignaling();ensureSignaling();}
    }
    private void updateWorkspaceBadge() {
        if (workspaceBadge == null) return;
        int unread = announcementInbox.unread;
        boolean update = appUpdates.updateAvailable();
        workspaceBadge.setVisibility(unread > 0 || update ? View.VISIBLE : View.GONE);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            View profile = (View) workspaceBadge.getParent().getParent();
            String state = unread > 0 ? L10n.format("{0} 条未读", unread) : "";
            if (update) state += (state.isEmpty() ? "" : " · ") + L10n.tr("设置，有新版本");
            profile.setStateDescription(state.isEmpty() ? null : state);
        }
    }
    private void renderAnnouncements(){
        updateWorkspaceBadge();
        if(announcementBadge!=null){int unread=announcementInbox.unread;announcementBadge.setText(unread>99?"99+":String.valueOf(unread));announcementBadge.setVisibility(unread>0?View.VISIBLE:View.GONE);
            if(android.os.Build.VERSION.SDK_INT>=30)((View)announcementBadge.getParent()).setStateDescription(unread>0?L10n.format("{0} 条未读",unread):L10n.tr("无未读公告"));}
        if(announcementRefresh!=null){boolean enabled=announcementInbox.isConnected()&&!announcementInbox.loading;announcementRefresh.setEnabled(enabled);announcementRefresh.setAlpha(enabled?1:.4f);}
        if(announcementView!=null)announcementView.render();
    }
    @Override public void announcement(JSONObject message){
        if(!preferences.getBoolean("networkConsent",false)||signalState!=1)return;
        if("announcements_changed".equals(message.optString("type")))announcementInbox.catalogChanged(message.optBoolean("reset_pages"));else announcementInbox.receive(message);
    }
    @Override public void announcementFailed(String requestId){announcementInbox.failed(requestId);}
    private void privacyPage(){
        LinearLayout content=formPage("privacy",L10n.tr("隐私与授权"),this::settings);LinearLayout card=section(content,"");boolean consent=preferences.getBoolean("networkConsent",false);link(card,L10n.tr("授权状态"),consent?L10n.tr("已授权"):L10n.tr("未授权"),()->{});ui.divider(card);link(card,L10n.tr("隐私政策"),"",this::privacyPolicyPage);
        footer(content,L10n.tr("设备身份及选择保存的访问密码使用 Android Keystore 加密。连接记录仅保存在本机，不纳入设备备份。剪贴板内容在结束会话时清除。离开应用后通过画中画或连接通知保持会话，可在应用或通知中断开。"));
        if(consent)content.addView(ui.action(L10n.tr("撤回联网授权"),RED,()->new AlertDialog.Builder(this).setTitle(L10n.tr("撤回联网授权？")).setMessage(L10n.tr("撤回后将停止远程连接、关闭画面预览保存并清除已有预览。连接记录和密码会保留，重新连接前需再次授权。")).setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("撤回"),(d,w)->{preferences.edit().putBoolean("networkConsent",false).apply();accountPage.withdraw();appUpdates.setEnabled(false);previews.setEnabled(false);stopSignaling();announcementInbox.reset();privacyPage();}).show()));else content.addView(ui.primary(L10n.tr("阅读并授权"),()->consent(this::privacyPage)));
    }
    private void privacyPolicyPage(){
        installRoot("privacy-policy",false);navigation(L10n.tr("隐私政策"),this::privacyPage);
        root.addView(new PrivacyPolicyDocument(this).view(ui),new LinearLayout.LayoutParams(-1,0,1));
    }
    String applicationVersion(){
        try{return getPackageManager().getPackageInfo(getPackageName(),0).versionName;}catch(android.content.pm.PackageManager.NameNotFoundException error){return "";}
    }
    View updateDot(){View dot=new View(this);dot.setBackground(ui.background(RED,4));dot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);return dot;}
    boolean hasNetworkConsent(){return preferences.getBoolean("networkConsent",false);}
    void checkAppUpdates(){
        if(hasNetworkConsent())appUpdates.checkNow();
        else consent(appUpdates::checkNow);
    }
    private void renderAppUpdates(){
        updateWorkspaceBadge();
        boolean available=appUpdates.updateAvailable();
        if(settingsUpdateDot!=null)settingsUpdateDot.setVisibility(available?View.VISIBLE:View.GONE);
        if(aboutUpdateDot!=null)aboutUpdateDot.setVisibility(available?View.VISIBLE:View.GONE);
        if(aboutUpdateLabel!=null)aboutUpdateLabel.setVisibility(available?View.VISIBLE:View.GONE);
        if(settingsUpdateButton!=null)settingsUpdateButton.setContentDescription(available?L10n.tr("设置，有新版本"):L10n.tr("设置"));
        if(aboutUpdateRow!=null)aboutUpdateRow.setContentDescription(available?L10n.tr("关于，有新版本"):L10n.tr("关于"));
        if(aboutPages!=null&&page.equals("about"))aboutPages.renderUpdates();
    }
    private void about(){
        if(aboutPages==null)aboutPages=new AboutPages(this,ui,this::settings,appUpdates);aboutPages.show();
    }
    private void sendText(String value){sendTextEdit(0,value);}
    private boolean sendTextEdit(int count,String value){
        if(session==null)return false;
        if(session.textEdit(count,value))return true;
        toast(L10n.tr("当前远端不支持直接输入此文本，请使用支持文本输入的被控端版本，或通过剪贴板发送"));return false;
    }
    private void sendKeyChord(int code, int... modifiers) {
        if (!ready || session == null) return;
        // Capture ownership on the input thread before queuing the chord on RTC.
        int[] addedModifiers = Arrays.stream(RemoteShortcuts.normalize(modifiers))
                .filter(modifier -> !physicalKeyboard.isHeld(modifier)).toArray();
        session.chord(code, addedModifiers, !physicalKeyboard.isHeld(code));
    }
    private void shortcut(int code){sendKeyChord(code, hostPlatform.equals("macos") ? 0x5B : 0x11);}
    private void selectDisplay(){
        if(!ready)return;int count=Math.min(displays.length(),8);if(count==0){toast(L10n.tr("等待远端屏幕信息"));return;}String[] labels=new String[count];for(int i=0;i<count;i++){JSONObject display=displays.optJSONObject(i);labels[i]=(i+1)+" · "+(display==null?L10n.tr("显示器"):display.optString("name",L10n.tr("显示器")));}new AlertDialog.Builder(this).setTitle(L10n.tr("显示器")).setItems(labels,(d,w)->{if(session!=null){if(w!=selectedDisplay&&video!=null)video.resetViewport();selectedDisplay=w;session.control(4,w);if(controls!=null)controls.displayResolutions(displayResolutions,selectedDisplay);if(controls!=null)controls.resetVideoStatistics();}}).show();
    }
    private void secureAttention(){
        if(!ready||session==null||!hostPlatform.equals("windows"))return;
        if(!remoteServiceAvailable){controlFeedback(L10n.tr("请在远端启用 CrossDesk 系统服务后重试"));return;}
        session.secureAttention();
    }
    private void chooseFile(){
        if(!ready||session==null)return;
        openDocument(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),PICK_FILE);
    }
    private void saveReceivedFile() {
        if (!ready || session == null || documentSession != null || receivedPicker != null) return;
        List<TransferHistory.Entry> options = workspace.files.available();
        if (options.isEmpty()) return;
        NativeSession source = session;
        if (options.size() == 1) {
            chooseDestination(source, options.get(0));
            return;
        }
        var choices = new ReceivedFileChoices(ui, options);
        var caches = new ArrayList<java.io.File>(options.size());
        for (var option : options) caches.add(option.cache);
        TextView heading = ui.text(L10n.tr("保存收到的文件"), 18, true);
        heading.setPadding(dp(20), dp(18), dp(20), dp(10));
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        AlertDialog picker = new AlertDialog.Builder(this)
                .setCustomTitle(heading)
                .setAdapter(choices, (dialog, index) -> chooseDestination(source, choices.getItem(index)))
                .setNegativeButton(L10n.tr("取消"), null).create();
        receivedPicker = picker;
        picker.setOnDismissListener(dialog -> {
            if (receivedPicker == picker) receivedPicker = null;
        });
        picker.show();
        source.receivedSizes(caches, sizes -> {
            if (session == source && receivedPicker == picker && picker.isShowing()) choices.showSizes(sizes);
        });
    }

    private void chooseDestination(NativeSession source, TransferHistory.Entry entry) {
        if (!ready || source != session || source.isClosed() || documentSession != null
                || !workspace.files.available().contains(entry)) return;
        documentToSave = entry.cache;
        openDocument(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(SessionDocuments.documentType(entry.name)).putExtra(Intent.EXTRA_TITLE, entry.name), SAVE_FILE);
    }
    private void openDocument(Intent intent,int request){
        if(documentSession!=null)return;
        documentSession=session;releaseKeys();
        pictureInPicture.choosingDocument(true);updatePictureInPicture();
        try{startActivityForResult(intent,request);mainHandler.postDelayed(documentTimeout,5*60*1000);}
        catch (android.content.ActivityNotFoundException | SecurityException error) {
            documentSession = null;
            documentToSave = null;
            pictureInPicture.choosingDocument(false);
            updatePictureInPicture();
            controlFeedback(L10n.tr("此设备没有可用的文件选择器"));
        }
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if (request == PICK_AVATAR) {
            if (accountPage != null) accountPage.photoResult(result == RESULT_OK && data != null ? data.getData() : null);
            return;
        }
        if(request!=PICK_FILE&&request!=SAVE_FILE)return;
        NativeSession source=documentSession;java.io.File saved=documentToSave;
        documentSession=null;documentToSave=null;mainHandler.removeCallbacks(documentTimeout);
        pictureInPicture.choosingDocument(false);updatePictureInPicture();
        if(source==null||source!=session||!ready||result!=RESULT_OK||data==null||data.getData()==null)return;
        if (request == PICK_FILE) source.sendFile(data.getData());
        else if (saved != null && !source.isClosed() && workspace.files.beginSave(saved)) {
            refreshTransferStatus();
            source.saveFile(saved, data.getData());
        }
    }

    private void refreshTransferStatus() {
        var pending = workspace.files.pending();
        if (controls != null) controls.fileStatus(workspace.files.latest, pending.unsaved() > 0);
        if (disconnectDialog != null && !pending.equals(disconnectTransfers)) disconnectLockChanged();
    }

    @Override public void filePreparing() {
        if (!ready) return;
        workspace.files.preparing();
        refreshTransferStatus();
    }

    @Override public void fileTransfer(String name, double progress, boolean sending, java.io.File received) {
        if (!ready) return;
        workspace.files.record(connectedRemote, name, progress, sending, received);
        refreshTransferStatus();
        if (progress < 0 || progress >= 1) toast(workspace.files.latest);
    }

    @Override public void fileSaved(java.io.File file, boolean success) {
        if (ready && workspace.files.saved(file, success)) {
            refreshTransferStatus();
            toast(workspace.files.latest);
        }
    }
    @Override public void controlFeedback(String message){
        toast(message);
    }
    private void clipboard() {
        NativeSession target = session;
        if (!ready || target == null || target.isViewOnly()) return;
        LinearLayout panel = column();
        panel.setPadding(dp(16), dp(8), dp(16), 0);
        EditText input = field(L10n.tr("要发送到远端的文本"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setSingleLine(false);
        input.setMinLines(2);
        panel.addView(input);
        TextView feedback = text("", 13, false);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        java.util.function.BooleanSupplier active = () -> ready && session == target && !target.isClosed() && !target.isViewOnly();
        LinearLayout first = row(), second = row();
        panel.addView(first);
        panel.addView(second);
        panel.addView(feedback);
        clipboardAction(first, L10n.tr("从本机粘贴"), () -> {
            if (!active.getAsBoolean()) return;
            try {
                ClipData clip = clipboard.getPrimaryClip();
                for (int i = 0; clip != null && i < clip.getItemCount(); i++) {
                    CharSequence value = clip.getItemAt(i).getText();
                    if (!TextUtils.isEmpty(value)) {
                        input.setText(value);
                        feedback.setText("");
                        return;
                    }
                }
                feedback.setText(L10n.tr("剪贴板中没有文本"));
            } catch (SecurityException denied) {
                feedback.setText(L10n.tr("无法访问剪贴板，请重试。"));
            }
        });
        clipboardAction(first, L10n.tr("发送文本"), () -> {
            String value = input.getText().toString();
            byte[] bytes = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            if (value.isEmpty()) feedback.setText(L10n.tr("剪贴板中没有文本"));
            else if (bytes.length > NativeSession.MAX_CLIPBOARD_BYTES) feedback.setText(L10n.tr("剪贴板文本超过 128 KiB"));
            else if (!active.getAsBoolean() || value.indexOf(0) >= 0) feedback.setText(L10n.tr("指令发送失败，请重试"));
            else target.sendClipboard(bytes, sent -> {
                if (active.getAsBoolean()) feedback.setText(sent ? L10n.tr("已发送，请在远端粘贴") : L10n.tr("指令发送失败，请重试"));
            });
        });
        clipboardAction(second, L10n.tr("粘贴到远端"), () -> { if (active.getAsBoolean()) shortcut(86); });
        clipboardAction(second, L10n.tr("复制到本机"), () -> {
            if (!active.getAsBoolean()) return;
            if (remoteClipboard.isEmpty()) { feedback.setText(L10n.tr("尚未收到远端文本")); return; }
            try {
                clipboard.setPrimaryClip(ClipData.newPlainText("QianLiMu", remoteClipboard));
                feedback.setText(L10n.tr("已复制远端文本"));
            } catch (SecurityException denied) {
                feedback.setText(L10n.tr("复制失败，请重试"));
            }
        });
        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        new AlertDialog.Builder(this).setTitle(L10n.tr("剪贴板")).setView(scroll)
                .setNegativeButton(L10n.tr("关闭"), null).show();
    }

    private void clipboardAction(LinearLayout row, String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setOnClickListener(v -> action.run());
        row.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
    }
    void licenseDocument(String title,String value,Runnable back){
        installRoot("document:"+title,false);navigation(title,back);
        // Bound each selectable accessibility node while keeping every character of long notices.
        java.util.List<String> chunks=new java.util.ArrayList<>();
        for(int start=0;start<value.length();){int end=Math.min(start+4000,value.length());if(end<value.length()){int newline=value.lastIndexOf('\n',end-1);if(newline>start)end=newline+1;else if(Character.isHighSurrogate(value.charAt(end-1)))end--;}chunks.add(value.substring(start,end));start=end;}
        ListView paragraphs=new ListView(this);paragraphs.setBackgroundColor(SURFACE);paragraphs.setDivider(null);paragraphs.setClipToPadding(false);paragraphs.setPadding(0,dp(8),0,dp(8));
        paragraphs.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,chunks){
            @Override public View getView(int position,View reuse,ViewGroup parent){
                TextView item=(TextView)super.getView(position,reuse,parent);item.setTextColor(INK);item.setTextSize(16);item.setAutoLinkMask(android.text.util.Linkify.WEB_URLS);item.setText(getItem(position));item.setTextIsSelectable(true);item.setLinksClickable(true);item.setLinkTextColor(accent());item.setPadding(dp(16),dp(8),dp(16),dp(8));return item;
            }
        });root.addView(paragraphs,new LinearLayout.LayoutParams(-1,0,1));
    }
    private void ensureSignaling(){
        // 未启用服务时，前后台切换和网络恢复都不应创建会话。
        if (host.isEmpty()) {
            if (!announcementServer.equals(serverKey())) {
                announcementInbox.reset();
                announcementServer = serverKey();
            }
            stopSignaling();
            return;
        }
        if(!foreground||!preferences.getBoolean("networkConsent",false))return;
        if(signaling!=null&&!signaling.isClosed()&&signalingServer.equals(serverKey())
                && signaling.proxyRemoteSession == preferences.getBoolean(NativeSession.SESSION_PROXY_PREFERENCE, false)
                && signaling.signalingProxy.equals(preferences.getString(NativeSession.PROXY_PREFERENCE, ""))) return;
        if(!announcementServer.equals(serverKey())){announcementInbox.reset();announcementServer=serverKey();}
        stopSignaling();signalState=0;signalError="";signalingServer=serverKey();
        signaling=new NativeSession(this,host,port,"","",this);
        renderSignaling();signaling.start();
    }
    private void stopSignaling(){
        mainHandler.removeCallbacks(presenceTick);recentPresence.setConnected(false,android.os.SystemClock.elapsedRealtime());
        announcementInbox.setConnected(false);
        if(signaling!=null)signaling.close();
        signaling=null;signalingServer="";localIdentity="";signalState=-1;signalError="";renderSignaling();
    }
    static String signalFailureLabel(String error) {
        if (error.equals(NativeSession.serverTimeoutMessage(true))) return L10n.tr("VPN 下超时 · 重试");
        return error.contains("TLS") ? L10n.tr("证书校验失败 · 点击重试") : L10n.tr("连接失败 · 点击重试");
    }

    private void renderSignaling(){
        boolean consent=preferences.getBoolean("networkConsent",false);
        boolean connected=consent&&signalError.isEmpty()&&signalState==1;
        String label;int tint,background;
        if(host.isEmpty()){
            label=DeviceCode.hasPreset(NativeSession.publicServerPreset()) ? L10n.tr("启用设备码") : L10n.tr("设置连接服务");
            tint=accent();background=SOFT_BLUE;
        }
        else if(!consent){label=L10n.tr("等待隐私授权");tint=AMBER;background=SOFT_AMBER;}
        else if (!signalError.isEmpty()) {
            label = signalFailureLabel(signalError);
            tint = RED;
            background = SOFT_RED;
        }
        else if(connected){label=L10n.tr("已连接服务器");tint=GREEN;background=SOFT_GREEN;}
        else if(signalState==7){label=L10n.tr("服务器升级中");tint=AMBER;background=SOFT_AMBER;}
        else{label=signalState==0?L10n.tr("正在连接服务器…"):signalState==4?L10n.tr("正在重连服务器…"):L10n.tr("未连接服务器 · 点击重试");tint=AMBER;background=SOFT_AMBER;}
        if(signalBadge!=null){
            android.graphics.drawable.Drawable icon=connected?getDrawable(R.drawable.ic_check_circle):null;
            if(icon!=null){int size=dp(14);icon.setBounds(0,0,size,size);}
            signalBadge.setCompoundDrawablesRelative(icon,null,null,null);signalBadge.setCompoundDrawablePadding(dp(6));
            signalBadge.setText(label);
            signalBadge.setTextColor(tint);
            // 保留细胶囊的视觉高度，扩大点击区域，避免与相邻操作争抢焦点。
            signalBadge.setBackground(new InsetDrawable(ui.background(background, 20), 0, dp(7), 0, dp(7)));
            signalBadge.setPadding(dp(11), dp(10), dp(11), dp(10));
            signalBadge.setContentDescription(signalError.isEmpty() ? label : signalError + L10n.tr("，点击重试"));
        }
        if (identitySummary != null) {
            identitySummary.setVisibility(host.isEmpty() ? View.GONE : View.VISIBLE);
            identitySummary.setText(!consent ? L10n.tr("完成隐私授权后登记本机身份")
                    : !localIdentity.isEmpty() ? L10n.format("本机设备码  {0}", formatId(localIdentity))
                    : !signalError.isEmpty() ? signalError : L10n.tr("正在获取设备码…"));
        }
    }
    @Override public void signaling(int state,String deviceId){
        signalState=state;localIdentity=deviceId;signalError="";renderSignaling();
        if (state == 1 && session != null && !ready) {
            if (connectedRemote.equals(deviceId)) { end(L10n.tr("不能连接本机")); return; }
            session.connectAs(deviceId);
        }
        long now=android.os.SystemClock.elapsedRealtime();recentPresence.watch(history.list(serverKey()),now);
        recentPresence.setConnected(foreground&&preferences.getBoolean("networkConsent",false)&&state==1&&!deviceId.isEmpty(),now);
        mainHandler.removeCallbacks(presenceTick);if(recentPresence.isConnected())mainHandler.postDelayed(presenceTick,1000);
        if(preferences.getBoolean("networkConsent",false)){announcementInbox.configure(host,port,deviceId);announcementInbox.setConnected(state==1);}
    }
    @Override public void presence(JSONObject message){recentPresence.receive(message,android.os.SystemClock.elapsedRealtime());}
    @Override public void status(String value){if(session!=null&&status!=null)status.setText(value);}
    @Override public void connected(){
        // Transport readiness can be reported again after ICE changes its selected path.
        // The first success consumes pendingPassword; a duplicate must not save it again.
        if(session==null||ready)return;ready=true;if(progressDialog!=null){progressDialog.dismiss();progressDialog=null;}
        if (muted) session.control(2, 0);
        try {
            visit = history.save(serverKey(), connectedRemote, connectedRemote, hostPlatform,
                    rememberPassword, pendingPassword);
        } catch (Exception error) {
            toast(L10n.tr("密码保存失败，本次连接仍可使用"));
        }
        pendingPassword = "";
        sessionScreen();
        if (session.isViewOnly()) controls.showViewOnlyNotice();
        if(!canUsePictureInPicture())prepareBackgroundSession(true);
        if(videoSettings.supported&&videoSettings.requestId==0)updateVideoSettings(videoSettings.selection, 0);
        if(foreground&&preferences.getBoolean("networkConsent",false))remoteVersionCheck.connected();
    }
    @Override public void ended(String reason){
        if(session!=null)end(reason);
    }
    void copyDiagnostics(boolean failure) {
        String directory = new java.io.File(getNoBackupFilesDir(), "diagnostics").getAbsolutePath();
        String report = NativeSession.diagnosticReport(directory, host, port, failure);
        if (report.isEmpty()) { toast(L10n.tr("复制失败，请重试")); return; }
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("QianLiMu",
                "QianLiMu " + applicationVersion() + " (Android)\n" + report));
        toast(L10n.tr("已复制到剪贴板"));
    }

    @Override public void signalingEnded(String reason){
        stopSignaling();signalError=reason;renderSignaling();
        if(session!=null&&!ready)end(reason);
    }
    @Override public void passwordRejected(){
        if(session==null)return;
        String id=connectedRemote;boolean remember=rememberPassword;
        boolean viewOnly=session.isViewOnly();
        end("");
        // Let the user replace an expired credential; never retry it automatically.
        if(foreground)passwordSheet(id,L10n.tr("访问密码错误，请重新输入"),remember,viewOnly);
    }
    private void cancelVideoSettingsTimeout(){if(videoSettingsTimeout!=null)mainHandler.removeCallbacks(videoSettingsTimeout);videoSettingsTimeout=null;}
    private void showRemoteUpdate(){
        if(!ready||session==null||!foreground||pictureInPictureUi||isInPictureInPictureMode()||isFinishing()||!preferences.getBoolean("networkConsent",false))return;
        remoteUpdateDialog=new AlertDialog.Builder(this).setTitle(L10n.tr("升级提示")).setMessage(L10n.tr(RemoteVersionCheck.NOTICE)).setPositiveButton(L10n.tr("知道了"),null).create();
        remoteUpdateDialog.setOnDismissListener(dialog->remoteUpdateDialog=null);
        remoteUpdateDialog.setCanceledOnTouchOutside(false);
        remoteUpdateDialog.show();
    }
    private void resetRemoteVersionCheck(){
        remoteVersionCheck.reset();
        if(remoteUpdateDialog!=null){remoteUpdateDialog.dismiss();remoteUpdateDialog=null;}
    }
    private void cancelDisplayResolutionTimeout(){if(displayResolutionTimeout!=null)mainHandler.removeCallbacks(displayResolutionTimeout);displayResolutionTimeout=null;}
    private void updateDisplayResolution(RemoteDisplayResolutions.Mode mode){
        if(!ready||session==null||!hasNetworkConsent())return;
        RemoteDisplayResolutions.Display display=displayResolutions.display(selectedDisplay);
        if(!displayResolutions.pending&&display!=null&&display.supports(mode)&&display.current.same(mode)){
            session.rememberDisplayResolution(display);return;
        }
        RemoteDisplayResolutions.Request request=displayResolutions.begin(selectedDisplay,mode);if(request==null)return;
        cancelDisplayResolutionTimeout();session.displayResolution(request);
        if(controls!=null)controls.displayResolutions(displayResolutions,selectedDisplay);
        displayResolutionTimeout=()->{displayResolutions.expire(request.id);if(controls!=null)controls.displayResolutions(displayResolutions,selectedDisplay);};
        mainHandler.postDelayed(displayResolutionTimeout,10000);
    }
    @Override public void displayResolutionFailed(long requestId){
        displayResolutions.expire(requestId);
        if(!displayResolutions.pending)cancelDisplayResolutionTimeout();
        if(controls!=null)controls.displayResolutions(displayResolutions,selectedDisplay);
    }
    private RemoteVideoSettings loadVideoDefaults(SharedPreferences defaults) {
        android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
        return new RemoteVideoSettings(defaults, Math.max(metrics.widthPixels, metrics.heightPixels));
    }
    private void resetVideoSettings(){
        cancelDisplayResolutionTimeout();displayResolutions=new RemoteDisplayResolutions();
        cancelVideoSettingsTimeout();
        videoSettings = loadVideoDefaults(sessionDefaults);
    }
    private void updateVideoSettings(RemoteVideoSettings.Values value, int saveFields){
        if(!ready||session==null||!hasNetworkConsent())return;
        long request=videoSettings.begin(value, saveFields);if(request<0)return;
        cancelVideoSettingsTimeout();if(controls!=null)controls.videoSettings(videoSettings);session.videoSettings(value,request);
        videoSettingsTimeout=()->{videoSettings.expire(request);if(controls!=null)controls.videoSettings(videoSettings);};mainHandler.postDelayed(videoSettingsTimeout,5000);
    }
    @Override public void cursorChanged(int shape, RemoteCursorBitmap bitmap) { if (video != null) video.setCursor(shape, bitmap); }
    @Override public void data(JSONObject message){
        if(session==null)return;
        if(message.optInt("type",-1)==3||message.optInt("type",-1)==16){
            RemoteDisplayResolutions.Display confirmed=displayResolutions.receive(message);
            if(confirmed!=null&&session!=null)session.rememberDisplayResolution(confirmed);
            if(!displayResolutions.pending)cancelDisplayResolutionTimeout();
            if(controls!=null)controls.displayResolutions(displayResolutions,selectedDisplay);
            if(message.optInt("type",-1)==16)return;
        }
        if(message.optInt("type",-1)==5){JSONObject service=message.optJSONObject("service_status");remoteServiceAvailable=service!=null&&service.optBoolean("available",false);return;}
        if(message.optInt("type",-1)==12){if(!ready)return;videoSettings.receive(message);if(!videoSettings.pending)cancelVideoSettingsTimeout();if(controls!=null)controls.videoSettings(videoSettings);return;}
        JSONObject info=message.optJSONObject("host_info");
        if(info!=null){
            hostPlatform=info.optString("platform","");JSONArray list=info.optJSONArray("displays");if(list!=null)displays=list;history.metadata(serverKey(),connectedRemote,info.optString("host_name"),hostPlatform);
            if (controls != null) controls.identify(history.displayName(serverKey(), connectedRemote));
            if(controls!=null)controls.setHostPlatform(hostPlatform);
            syncKeyboardCapture();
            if(video!=null)video.refreshCursorVisibility();
            if(controls!=null)controls.refreshTouchCapability();
            boolean wasSupported=videoSettings.supported;videoSettings.setSupported(info.optBoolean("supports_video_settings", false), info.optBoolean("supports_high_frame_rate", false));
            if(!videoSettings.supported)cancelVideoSettingsTimeout();
            if(controls!=null)controls.videoSettings(videoSettings);
            if(videoSettings.supported&&!wasSupported)updateVideoSettings(videoSettings.selection, 0);
            if(foreground&&preferences.getBoolean("networkConsent",false))remoteVersionCheck.hostInfo(info);
        }
    }
    private void dismissPrivacyUnlockDialog() {
        if (privacyUnlockDialog != null) { privacyUnlockDialog.dismiss(); privacyUnlockDialog = null; }
    }
    private static final int MICROPHONE_PERMISSION = 44;
    private NativeSession microphonePermissionSession;
    private long microphonePermissionRequest;
    private void toggleMicrophone() {
        if (session == null || !ready || !foreground || pictureInPictureUi) return;
        if (session.microphonePending()) { session.stopMicrophone(); return; }
        long request = session.beginMicrophone();
        if (request == 0) return;
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            session.microphonePermission(request, true);
        } else {
            microphonePermissionSession = session;
            microphonePermissionRequest = request;
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, MICROPHONE_PERMISSION);
        }
    }
    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != MICROPHONE_PERMISSION) return;
        if (session != null && session == microphonePermissionSession && foreground && !pictureInPictureUi)
            session.microphonePermission(microphonePermissionRequest,
                    results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED);
        microphonePermissionSession = null;
    }
    @Override public void microphoneChanged() {
        if (controls != null) controls.refreshMicrophone();
    }
    @Override public void privacyChanged() {
        if (controls != null && session != null) controls.privacyScreen(session.privacyScreen);
        if (!ready || session == null || !session.privacyScreen.unlockNotice) {
            dismissPrivacyUnlockDialog(); return;
        }
        if (!foreground || pictureInPictureUi || isInPictureInPictureMode() || isFinishing()) return;
        if (privacyUnlockDialog == null) {
            releaseKeys();
            if (controls != null) { controls.closeKeyboard(); controls.cancelMouseInput(); }
            if (video != null) video.releaseMouse();
            privacyUnlockDialog = new AlertDialog.Builder(this).setTitle(L10n.tr("隐私屏已被解锁"))
                .setMessage(L10n.tr("被控端已通过组合键解除隐私屏。点击“锁定”将重新开启隐私屏，并禁止本机使用组合键解锁。"))
                .setNegativeButton(L10n.tr("确认"), (dialog, which) -> {
                    if (session != null) session.privacyScreen.unlockNotice = false;
                    dismissPrivacyUnlockDialog();
                }).setPositiveButton(L10n.tr("锁定"), null).create();
            privacyUnlockDialog.setCancelable(false);
            privacyUnlockDialog.show();
            privacyUnlockDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                if (session != null) session.lockPrivacy();
            });
        }
        String feedback = session.privacyScreen.feedback(android.os.SystemClock.elapsedRealtime());
        privacyUnlockDialog.setMessage(L10n.tr("被控端已通过组合键解除隐私屏。点击“锁定”将重新开启隐私屏，并禁止本机使用组合键解锁。")
            + (feedback.isEmpty() ? "" : "\n\n" + feedback));
        privacyUnlockDialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(
            !session.isViewOnly() && session.privacyScreen.canLock(android.os.SystemClock.elapsedRealtime()));
    }
    @Override public void videoSize(int width,int height){videoWidth=width;videoHeight=height;if(video!=null)video.videoSize(width,height);if(controls!=null)controls.videoSize(width,height);pictureInPicture.videoSize(width,height);updatePictureInPicture();}
    @Override public void clipboard(String value){remoteClipboard=value;}
    @Override public void statistics(RemoteNetworkStatistics.Snapshot value){if(controls!=null)controls.statistics(value);if(value.fps>0)capturePreviewIfNeeded();}
    @Override public boolean onGenericMotionEvent(MotionEvent event) {
        // Position-class touchpad wheels follow keyboard focus. Give local controls first refusal.
        if (resumed && "session".equals(page) && video != null && controls != null && controls.acceptsTouchpadScroll()
                && video.forwardRawTouchpadScroll(event)) return true;
        return super.onGenericMotionEvent(event);
    }

    private boolean acceptsRemoteKeys() {
        return foreground && resumed && ready && session != null && !session.isClosed() &&
                !session.isViewOnly() && "session".equals(page) && !pictureInPictureUi &&
                !isInPictureInPictureMode() && privacyUnlockDialog == null && hasWindowFocus();
    }

    private void syncKeyboardCapture() {
        if (Build.VERSION.SDK_INT < 36 || Build.VERSION.SDK_INT_FULL < Build.VERSION_CODES_FULL.BAKLAVA_1) return;
        View focus = getCurrentFocus();
        boolean capture = acceptsRemoteKeys() && "windows".equals(hostPlatform) &&
                controls != null && !controls.menuOpen() &&
                (!(focus instanceof EditText) || focus instanceof RemoteKeyboardInput);
        if (keyboardCaptureRequested == capture) return;
        keyboardCaptureRequested = capture;
        if (!capture) releaseKeys();
        Window window = getWindow();
        WindowManager.LayoutParams attrs = window.getAttributes();
        attrs.setKeyboardCaptureEnabled(capture);
        window.setAttributes(attrs);
    }

    private boolean useLayoutText() {
        return session != null && session.supportsTextInput() && controls != null && !controls.gameModeActive();
    }

    private AccountDeviceFilter visibleAccountFilter() {
        return "account".equals(page) && accountPage != null ? accountPage.activeDeviceFilter() : null;
    }

    private boolean canSearchWorkspace() {
        return "home".equals(page) && (workspace.tab == WorkspaceViews.DEVICES
                || workspace.tab == WorkspaceViews.HISTORY
                || workspace.tab == WorkspaceViews.TRANSFERS && !workspace.files.rows.isEmpty());
    }

    @Override public boolean onKeyShortcut(int keyCode, KeyEvent event) {
        // 仅本地可搜索的页面接管查找键，远控画面和非搜索页仍走原有键盘路径。
        if (keyCode == KeyEvent.KEYCODE_F && event.getAction() == KeyEvent.ACTION_DOWN &&
                event.hasModifiers(KeyEvent.META_CTRL_ON) && privacyUnlockDialog == null) {
            if (canSearchWorkspace()) {
                if (event.getRepeatCount() == 0) {
                    if (!workspace.searching || workspace.search == null) showWorkspace(workspace.tab, true);
                    else {
                        workspace.search.requestFocus();
                        workspace.search.selectAll();
                    }
                }
                return true;
            }
            var filter = visibleAccountFilter();
            if (filter != null && filter.selectQuery(event.getRepeatCount() != 0)) return true;
            if (activeSettingsSearch != null || "settings".equals(page) || "session-settings".equals(page)) {
                if (event.getRepeatCount() == 0) {
                    if (activeSettingsSearch != null) activeSettingsSearch.selectQuery();
                    else searchSettings();
                }
                return true;
            }
        }
        return super.onKeyShortcut(keyCode, event);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int keyCode = event.getKeyCode(), deviceId = event.getDeviceId();
        if (keyCode == KeyEvent.KEYCODE_ESCAPE && event.hasNoModifiers() &&
                event.getAction() == KeyEvent.ACTION_DOWN && privacyUnlockDialog == null) {
            if (activeSettingsSearch != null) {
                if (event.getRepeatCount() == 0 && !activeSettingsSearch.clearQuery()) navigateBack();
                return true;
            }
            var filter = visibleAccountFilter();
            if (filter != null && filter.clearFocusedQuery(event.getRepeatCount() != 0)) return true;
            if (canSearchWorkspace() && workspace.searching && workspace.search != null) {
                if (event.getRepeatCount() == 0) {
                    if (workspace.search.length() == 0) navigateBack();
                    else {
                        workspace.search.setText("");
                        workspace.search.requestFocus();
                    }
                }
                return true;
            }
        }
        if (event.getAction() == KeyEvent.ACTION_UP) {
            // Release the original route even if the modifier state or focused view changed.
            if (keyCode == KeyEvent.KEYCODE_BACK && !RemotePhysicalKeyboard.isEscBack(event) &&
                    video != null && video.mouseInput.backButtonUp(deviceId)) return true;
            return physicalKeyboard.up(deviceId, keyCode) || super.dispatchKeyEvent(event);
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN || !acceptsRemoteKeys() ||
                (controls != null && controls.menuOpen())) {
            return super.dispatchKeyEvent(event);
        }
        InputDevice device = event.getDevice();
        boolean hardware = device != null && !device.isVirtual() && (event.getFlags() & KeyEvent.FLAG_SOFT_KEYBOARD) == 0
                && event.isFromSource(InputDevice.SOURCE_KEYBOARD);
        View focus = getCurrentFocus();
        boolean remoteEditor = focus instanceof RemoteKeyboardInput;
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (controls == null || controls.menuOpen() || (focus instanceof EditText && !remoteEditor))
                return super.dispatchKeyEvent(event);
            if (video != null && controls.acceptsRemappedMouseButton() && RemoteMouseInput.isRightButtonBack(event)) {
                video.mouseInput.backButtonDown(deviceId, event.getRepeatCount());
                return true;
            }
            if (!RemotePhysicalKeyboard.isEscBack(event)) return super.dispatchKeyEvent(event);
        }
        boolean shortcut = event.isCtrlPressed() || event.isAltPressed() || event.isMetaPressed() ||
                (hardware && physicalKeyboard.hasShortcutModifier());
        boolean layoutText = hardware && useLayoutText();
        if (layoutText && physicalKeyboard.layoutChord(event)) shortcut = false;
        final boolean forwardShortcut = shortcut;
        boolean forwarded = physicalKeyboard.down(event, hardware, layoutText, "windows".equals(hostPlatform), code -> {
            if (!(focus instanceof EditText)) return true;
            if (!remoteEditor) return false;
            return !((RemoteKeyboardInput) focus).isAcceptingInput() || forwardShortcut ||
                    code == 17 || code == 18 || code == 91 || code == 27 || code == 9 ||
                    (code >= 33 && code <= 40) || code == 45 || code == 46 || (code >= 112 && code <= 123);
        });
        if (!forwarded) return super.dispatchKeyEvent(event);
        if (remoteEditor && controls != null) controls.resetKeyboardContext();
        return true;
    }

    private void releaseKeys() { physicalKeyboard.releaseAll(); }
    private void navigateBack(){if(backAction==null)return;navigatingBack=true;try{backAction.run();}finally{navigatingBack=false;}}
    private void back() {
        if (session != null && ready) {
            if (controls != null) controls.dismissPanelOnBack();
            return;
        }
        pageHost.finish();
        if (session != null) end("");
        else if (backAction != null) navigateBack();
        else finish();
    }
    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        syncKeyboardCapture();
        if (focus) {
            applySystemBars();
        } else {
            releaseKeys();
            if (video != null) video.releaseMouse();
        }
    }
    @Override public void onMultiWindowModeChanged(boolean multiWindow, Configuration config) {
        super.onMultiWindowModeChanged(multiWindow, config);
        applySystemBars();
    }
    // The manifest keeps key dispatch enabled so hardware Back events retain their source.
    @SuppressWarnings("deprecation")
    @android.annotation.SuppressLint("GestureBackNavigation") @Override public void onBackPressed(){back();}
    @Override public void onConfigurationChanged(Configuration config){
        super.onConfigurationChanged(config);
        releaseKeys();
        if(!page.equals("session"))updateHomeOrientation();
        else if(!isInPictureInPictureMode())applySessionOrientation();
        sizePasswordDialog();
        sizeWorkspaceDialog(quickSheet, 500);
        if(privacyDialog instanceof PrivacyConsentDialog)((PrivacyConsentDialog)privacyDialog).updateSize();
        if (disconnectDialog != null || accountPage != null && "account".equals(page)) {
            getWindow().getDecorView().post(() -> {
                sizeConfirmationDialog(disconnectDialog);
                if (accountPage != null) accountPage.resizeConfirmation();
            });
        }
        if(controls!=null&&!pictureInPictureUi)controls.post(controls::constrainPanels);
        if(video!=null)video.post(this::updatePictureInPicture);
    }
    private boolean supportsPictureInPicture(){return getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE);}
    private boolean canUsePictureInPicture(){
        if(!preferences.getBoolean(AUTO_PICTURE_IN_PICTURE, true) || !supportsPictureInPicture())return false;
        android.app.AppOpsManager ops=getSystemService(android.app.AppOpsManager.class);
        int mode=ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_PICTURE_IN_PICTURE,android.os.Process.myUid(),getPackageName());
        return mode==android.app.AppOpsManager.MODE_ALLOWED||mode==android.app.AppOpsManager.MODE_DEFAULT;
    }
    private void captureBackgroundSession(){
        BackgroundSession retained=backgroundSession;if(retained==null)return;
        retained.identity=localIdentity;retained.signalState=signalState;retained.platform=hostPlatform;retained.displays=displays;
        retained.visit = visit;
        retained.muted=muted;retained.selectedDisplay=selectedDisplay;retained.remoteServiceAvailable=remoteServiceAvailable;
        retained.clipboard=remoteClipboard;retained.videoSettings=videoSettings;retained.displayResolutions=displayResolutions;
        retained.width=videoWidth;retained.height=videoHeight;
    }
    private boolean prepareBackgroundSession(boolean inform){
        if(!ready||session==null||session.isClosed()||isFinishing()||!hasNetworkConsent())return false;
        if(backgroundSession!=null&&!backgroundSession.ended)return RemoteSessionService.current()==backgroundSession;
        BackgroundSession retained=new BackgroundSession(this,session,host,port,connectedRemote,workspace.files);
        backgroundSession=retained;captureBackgroundSession();retained.attach(this);session.setListener(retained);
        if(!RemoteSessionService.retain(this,retained)){
            session.setListener(this);retained.detach(this);backgroundSession=null;
            if(inform)toast(L10n.tr("后台保活未能启动，请保持应用在前台"));return false;
        }
        if(inform){
            toast(L10n.tr("已启用后台保活，可从连接通知返回或断开"));
            requestBackgroundNotifications();
        }
        return true;
    }
    private void requestBackgroundNotifications(){
        if(android.os.Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED&&!preferences.getBoolean("notificationPermissionAsked",false)){
            preferences.edit().putBoolean("notificationPermissionAsked",true).apply();
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},43);
        }
    }
    private boolean restoreBackgroundSession(){
        BackgroundSession retained=backgroundSession!=null?backgroundSession:RemoteSessionService.current();
        if(retained==null)return false;
        if(retained.ended||retained.session.isClosed()||!hasNetworkConsent()||!host.equals(retained.host)||port!=retained.port){
            retained.detach(this);retained.finish(L10n.tr("后台连接已结束，请重新连接"));backgroundSession=null;
            if(session==retained.session)end(retained.endReason);return false;
        }
        boolean rebuild=session!=retained.session||video==null||!page.equals("session");
        backgroundSession=retained;session=retained.session;
        if(retained.signaling!=null){
            signaling=retained.signaling;retained.signaling=null;signaling.setListener(this);
            signalingServer=serverKey();localIdentity=retained.identity;signalState=retained.signalState;
        }
        connectedRemote=retained.remote;
        sessionDefaults = defaultsForDevice(connectedRemote);
        visit = retained.visit;
        hostPlatform=retained.platform;displays=retained.displays;muted=retained.muted;selectedDisplay=retained.selectedDisplay;
        remoteServiceAvailable=retained.remoteServiceAvailable;remoteClipboard=retained.clipboard;workspace.files=retained.files;
        videoSettings=retained.videoSettings;displayResolutions=retained.displayResolutions;ready=true;retained.attach(this);
        if(rebuild)sessionScreen();
        if(videoSettings.supported && videoSettings.requestId == 0) updateVideoSettings(videoSettings.selection, 0);
        if(retained.width>0&&retained.height>0)videoSize(retained.width,retained.height);
        if(controls!=null){controls.setHostPlatform(hostPlatform);controls.setMuted(muted);controls.videoSettings(videoSettings);controls.displayResolutions(displayResolutions,selectedDisplay);refreshTransferStatus();}
        retained.setBackground(false);signaling(signalState,localIdentity);
        return true;
    }
    private android.app.PictureInPictureParams pictureInPictureParams(){
        Rect source = video==null||pictureInPictureUi||isInPictureInPictureMode()?null:video.pictureInPictureBounds();
        return pictureInPicture.parameters(source, canUsePictureInPicture());
    }
    private void updatePictureInPicture(){
        if(!supportsPictureInPicture()||isDestroyed())return;
        try{setPictureInPictureParams(pictureInPictureParams());}
        catch(IllegalArgumentException|IllegalStateException error){android.util.Log.w("QianLiMu","Picture in Picture parameters unavailable",error);}
    }
    private void enterRemotePictureInPicture(){
        if(isInPictureInPictureMode())return;
        if(!canUsePictureInPicture()){
            prepareBackgroundSession(false);return;
        }
        if(!pictureInPicture.canEnter()||session==null||session.isClosed()||isFinishing())return;
        android.app.PictureInPictureParams params=pictureInPictureParams();
        setPictureInPictureUi(true);
        boolean entered=false;
        try{entered=enterPictureInPictureMode(params);}
        catch(IllegalArgumentException|IllegalStateException error){android.util.Log.w("QianLiMu","Picture in Picture could not start",error);}
        if(!entered){setPictureInPictureUi(false);prepareBackgroundSession(false);}
    }
    private void setPictureInPictureUi(boolean value){
        pictureInPictureUi=value;
        if (value && session != null) session.stopMicrophone();
        syncKeyboardCapture();
        if(value){releaseKeys();hideKeyboard();pageHost.finish();if(disconnectDialog!=null)disconnectDialog.dismiss();if(remoteUpdateDialog!=null)remoteUpdateDialog.dismiss();}
        if(controls!=null)controls.setPictureInPicture(value);
        if(video!=null)video.setPictureInPicture(value);
        if(safeArea!=null)safeArea.requestApplyInsets();
    }
    @Override protected void onUserLeaveHint(){
        super.onUserLeaveHint();
        if(documentSession!=null)return;
        if(!canUsePictureInPicture()||!pictureInPicture.canEnter())prepareBackgroundSession(false);
        else if(android.os.Build.VERSION.SDK_INT<31)enterRemotePictureInPicture();
    }
    @Override public void onPictureInPictureModeChanged(boolean active,Configuration config){
        super.onPictureInPictureModeChanged(active,config);
        if(active){enteredPictureInPicture=true;markSignalingBackgrounded();}
        else if(resumed)verifySignaling();
        setPictureInPictureUi(active);
        if(!active&&video!=null)video.post(this::updatePictureInPicture);
    }
    @android.annotation.TargetApi(31)
    @Override public void onPictureInPictureUiStateChanged(android.app.PictureInPictureUiState state){
        super.onPictureInPictureUiStateChanged(state);
        if(android.os.Build.VERSION.SDK_INT>=35&&state.isTransitioningToPip())setPictureInPictureUi(true);
    }
    @Override protected void onResume(){super.onResume();accountPage.foreground(true);resumed=true;verifySignaling();privacyChanged();if(!isInPictureInPictureMode())enteredPictureInPicture=false;setPictureInPictureUi(isInPictureInPictureMode());updatePictureInPicture();if(ready&&!canUsePictureInPicture())prepareBackgroundSession(true);if(backgroundSession!=null)requestBackgroundNotifications();}
    // onStart marks a new visit; focus/resume callbacks must not reopen a refused notice.
    @Override protected void onPause(){resumed=false;syncKeyboardCapture();releaseKeys();if(controls!=null)controls.cancelMouseInput();if(video!=null)video.releaseMouse();super.onPause();}
    @Override protected void onStart(){super.onStart();foreground=true;restoreBackgroundSession();appUpdates.setEnabled(preferences.getBoolean("networkConsent",false));if(!preferences.getBoolean("networkConsent",false))consent(this::renderSignaling);ensureSignaling();showConnectionMessage();}
    @Override protected void onStop(){accountPage.foreground(false);if(session!=null)session.stopMicrophone();dismissPrivacyUnlockDialog();if(controls!=null)controls.closeKeyboard();foreground=false;appUpdates.setEnabled(false);if(privacyDialog!=null)privacyDialog.dismiss();pageHost.finish();
        markSignalingBackgrounded();
        if(connectionDialog!=null)connectionDialog.dismiss();
        // Closing native PiP is an explicit end, not a request for invisible
        // fallback. An unavailable/failed PiP can hand its live session off.
        if(!isFinishing()&&!enteredPictureInPicture&&ready&&(backgroundSession!=null||documentSession==null)&&prepareBackgroundSession(false)){
            captureBackgroundSession();backgroundSession.detach(this);backgroundSession.setBackground(true);
            backgroundSession.signaling=signaling;
            if(signaling!=null){signaling.setListener(backgroundSession);signaling=null;}
            mainHandler.removeCallbacks(presenceTick);recentPresence.setConnected(false,android.os.SystemClock.elapsedRealtime());announcementInbox.setConnected(false);
            cancelDisplayResolutionTimeout();if(displayResolutions.pending)displayResolutions.expire(displayResolutions.requested.id);
            cancelVideoSettingsTimeout();if(videoSettings.pending)videoSettings.expire(videoSettings.requestId);
            resetRemoteVersionCheck();if(disconnectDialog!=null)disconnectDialog.dismiss();
        }else if(documentSession==null||documentSession!=session||isFinishing()){if(session!=null)end(isFinishing()?"":L10n.tr("远程窗口已关闭，或后台保活未能启动，会话已结束"));stopSignaling();}
        super.onStop();}
    @Override protected void onDestroy(){
        if (codeServiceDialog != null) codeServiceDialog.dismiss();
        if (quickSheet != null) quickSheet.dismiss();
        if (receivedPicker != null) receivedPicker.dismiss();
        accountPage.destroy();
        releaseKeys();
        getSystemService(InputManager.class).unregisterInputDeviceListener(inputDevices);
        getSystemService(android.net.ConnectivityManager.class).unregisterNetworkCallback(signalingNetwork);dismissPrivacyUnlockDialog();mainHandler.removeCallbacks(documentTimeout);documentSession=null;documentToSave=null;appUpdates.setEnabled(false);pageHost.finish();resetRemoteVersionCheck();cancelVideoSettingsTimeout();cancelDisplayResolutionTimeout();previews.removeListener(previewChanged);if(privacyDialog!=null)privacyDialog.dismiss();if(previewDialog!=null)previewDialog.dismiss();announcementInbox.close();if(disconnectDialog!=null)disconnectDialog.dismiss();if(passwordDialog!=null)passwordDialog.dismiss();if(progressDialog!=null)progressDialog.dismiss();
        if(connectionDialog!=null)connectionDialog.dismiss();
        boolean retained=!isFinishing()&&backgroundSession!=null&&!backgroundSession.ended&&RemoteSessionService.current()==backgroundSession;
        if(backgroundSession!=null){
            backgroundSession.detach(this);
            if(!retained)backgroundSession.finish("");
        }
        if(!retained){finishVisit();if(session!=null)session.close();stopSignaling();}else{mainHandler.removeCallbacks(presenceTick);session=signaling=null;}
        super.onDestroy();}
}
