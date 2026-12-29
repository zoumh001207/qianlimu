package cn.crossdesk.mobile;

import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import java.util.ArrayList;
import java.util.function.Consumer;

import static cn.crossdesk.mobile.MobileUi.*;

/** 只索引固定的选项名和别名，不从输入框、账号或连接记录采集搜索词。 */
final class SettingsSearch {
    enum Target {
        ACCOUNT(false, "账号中心", "登录账号", "账号密码", "修改密码", "昵称", "设备名称", "更换头像", "登录设备"),
        SESSION(false, "会话设置", "全局默认设置"),
        RELAY(false, "强制中继连接", "连接与网络", "中继传输", "UDP TCP TURN"),
        SERVER(false, "服务器", "连接与网络", "启用设备码", "服务器地址", "服务器端口", "IP"),
        PROXY(false, "网络代理", "服务器", "连接与网络", "远控数据也使用代理", "proxy"),
        FINGERPRINT(false, "查看指纹", "连接与网络"),
        PRIVACY(false, "隐私与授权", "隐私"),
        PREVIEWS(false, "保存远程画面预览", "隐私"),
        CLEAR_PREVIEWS(false, "清除预览图", "隐私"),
        ABOUT(false, "关于", "新版本", "检查更新"),
        POINTER(true, "控制模式", "鼠标控制", "相对位置", "绝对位置"),
        MOUSE(true, "虚拟鼠标", "鼠标控制"),
        FIXED_POINTER(true, "固定虚拟鼠标指针", "鼠标控制"),
        GAME(true, "游戏模式", "鼠标控制"),
        TOUCH(true, "原生触控", "鼠标控制"),
        EDGE(true, "光标贴边时画面行为", "自动平移", "保持原位"),
        PREFERENCE(true, "偏好模式", "画面偏好", "视频"),
        QUALITY(true, "画面质量", "画面偏好", "画质", "视频"),
        RATE(true, "画面采集帧率", "画面偏好", "视频", "FPS 30 60 120 144"),
        ROTATE(true, "自动旋转屏幕", "屏幕方向"),
        PIP(true, "切换应用时进入画中画", "PiP"),
        KEYS(true, "实体按键替代", "Ctrl Win Alt Caps Lock Tab", "键盘");

        final boolean session;
        final String label;
        final String[] aliases;

        Target(boolean session, String label, String... aliases) {
            this.session = session;
            this.label = label;
            this.aliases = aliases;
        }

        String section() { return L10n.tr(session ? "会话设置" : "设置"); }
    }

    private record Option(Target target, String title, String keywords, View divider, View row) {}

    private final MobileUi ui;
    private final ScrollView scroll;
    private final EditText input;
    private final View empty;
    private final ArrayList<Section> sections = new ArrayList<>();
    private Target only;

    // 准备固定的两组设置项。输入时只调整可见性，保留行和分隔线，避免逐字重建视图。
    private final class Section {
        final View heading;
        final LinearLayout card = ui.column();
        final ArrayList<Option> options = new ArrayList<>();

        Section(LinearLayout results, String title) {
            var name = ui.text(title, 14, true);
            name.setTextColor(SECONDARY);
            name.setPaddingRelative(ui.dp(10), ui.dp(16), ui.dp(10), ui.dp(8));
            if (android.os.Build.VERSION.SDK_INT >= 28) name.setAccessibilityHeading(true);
            heading = name;
            results.addView(name);
            ui.card(card, SETTINGS_CARD_RADIUS);
            results.addView(card);
        }

        void add(Target target, Consumer<Target> onPick) {
            String title = L10n.tr(target.label);
            var terms = new StringBuilder(target.section());
            for (String alias : target.aliases) terms.append(' ').append(L10n.tr(alias));
            View divider = options.isEmpty() ? null : ui.divider(card);
            var row = ui.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(ui.dp(52));
            row.setPaddingRelative(ui.dp(16), ui.dp(12), ui.dp(14), ui.dp(12));
            var label = ui.text(title, 16, false);
            MobileUi.wrapLabel(label);
            row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(ui.icon("next", SECONDARY), ui.size(16, 16));
            row.setContentDescription(title);
            row.setFocusable(true);
            row.setBackground(new android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(SELECTED), null, ui.background(SURFACE, 10)));
            row.setOnClickListener(v -> onPick.accept(target));
            card.addView(row);
            options.add(new Option(target, title, terms.toString(), divider, row));
        }
    }

    SettingsSearch(MobileUi ui, LinearLayout root, Runnable back, Consumer<Target> onPick) {
        this.ui = ui;
        LinearLayout header = ui.row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPaddingRelative(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
        header.addView(ui.iconButton("back", L10n.tr("返回"), back), ui.size(48, 48));
        input = new EditText(ui.context);
        input.setSingleLine(true);
        input.setTextSize(16);
        input.setTextColor(INK);
        input.setHintTextColor(SECONDARY);
        input.setHint(L10n.tr("搜索设置"));
        input.setContentDescription(input.getHint());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setBackground(ui.background(SURFACE, 12));
        input.setPaddingRelative(ui.dp(14), ui.dp(6), ui.dp(8), ui.dp(6));
        input.setMinHeight(ui.dp(48));
        ui.compactHint(input, L10n.tr("搜索"));
        var field = new LinearLayout.LayoutParams(0, -2, 1);
        field.setMarginStart(ui.dp(8));
        field.setMarginEnd(ui.dp(6));
        header.addView(input, field);
        View clear = ui.iconButton("close", L10n.tr("清空搜索"), this::clearQuery);
        clear.setVisibility(View.INVISIBLE);
        header.addView(clear, ui.size(48, 48));
        root.addView(header, ui.size(-1, -2));
        scroll = new ScrollView(ui.context);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        var results = ui.pageColumn(700);
        results.setPadding(ui.dp(18), 0, ui.dp(18), ui.dp(28));
        scroll.addView(results, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL));

        var general = new Section(results, L10n.tr("设置"));
        var session = new Section(results, L10n.tr("会话设置"));
        sections.add(general);
        sections.add(session);
        for (Target target : Target.values()) (target.session ? session : general).add(target, onPick);
        var message = ui.text(L10n.tr("没有匹配的设置"), 16, false);
        message.setGravity(Gravity.CENTER);
        message.setTextColor(SECONDARY);
        message.setPadding(ui.dp(12), ui.dp(32), ui.dp(12), ui.dp(24));
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        empty = message;
        results.addView(empty);

        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable value) {
                clear.setVisibility(value.length() == 0 ? View.INVISIBLE : View.VISIBLE);
                render(value.toString());
            }
        });
        input.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            if (only != null) onPick.accept(only);
            else ui.context.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(v.getWindowToken(), 0);
            return true;
        });
        render("");
        focus();
    }

    void selectQuery() {
        input.requestFocus();
        input.selectAll();
    }

    boolean clearQuery() {
        if (input.length() == 0) return false;
        input.setText("");
        focus();
        return true;
    }

    private void focus() {
        input.requestFocus();
        input.post(() -> {
            if (input.isAttachedToWindow() && input.hasFocus())
                ui.context.getSystemService(InputMethodManager.class).showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    private void render(String text) {
        DeviceSearch query = new DeviceSearch(text);
        int count = 0;
        only = null;
        for (Section section : sections) {
            boolean found = false;
            for (Option option : section.options) {
                boolean show = query.matchesLabel(option.title, option.keywords);
                option.row.setVisibility(show ? View.VISIBLE : View.GONE);
                if (option.divider != null) option.divider.setVisibility(show && found ? View.VISIBLE : View.GONE);
                if (!show) continue;
                found = true;
                only = ++count == 1 ? option.target : null;
            }
            section.heading.setVisibility(found ? View.VISIBLE : View.GONE);
            section.card.setVisibility(found ? View.VISIBLE : View.GONE);
        }
        empty.setVisibility(count == 0 ? View.VISIBLE : View.GONE);
        scroll.scrollTo(0, 0);
    }

    // 只滚动并短暂描边。不能通过模拟点击定位开关、清除操作或含有草稿的表单。
    static void reveal(MobileUi ui, View target) {
        reveal(ui, target, target);
    }

    static void reveal(MobileUi ui, View anchor, View target) {
        target.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                target.getViewTreeObserver().removeOnPreDrawListener(this);
                if (!target.isShown()) return true;
                ViewParent parent = target.getParent();
                while (parent != null && !(parent instanceof ScrollView)) parent = parent.getParent();
                if (!(parent instanceof ScrollView container)) return true;
                var bounds = new Rect();
                anchor.getDrawingRect(bounds);
                container.offsetDescendantRectToMyCoords(anchor, bounds);
                int top = bounds.top - ui.dp(target instanceof EditText ? 56 : 18);
                container.scrollTo(0, Math.max(0, top));
                var border = new GradientDrawable();
                border.setCornerRadius(ui.dp(target instanceof SegmentedControl ? 16 : 10));
                border.setStroke(ui.dp(2), accent());
                border.setColor(0x14205BE2);
                border.setBounds(0, 0, target.getWidth(), target.getHeight());
                target.getOverlay().add(border);
                target.postDelayed(() -> target.getOverlay().remove(border), 2200);
                return true;
            }
        });
    }
}
