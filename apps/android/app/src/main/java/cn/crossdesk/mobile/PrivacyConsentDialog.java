package cn.crossdesk.mobile;

import android.app.Activity;
import android.app.Dialog;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import static cn.crossdesk.mobile.MobileUi.*;

/** 阅读政策与同意联网分开处理，拒绝只关闭本次提示。 */
final class PrivacyConsentDialog extends Dialog {
    private final Activity activity;
    private final MobileUi ui;

    PrivacyConsentDialog(Activity activity, MobileUi ui, Runnable accepted) {
        this(activity, ui, new PrivacyPolicyDocument(activity), accepted);
    }

    PrivacyConsentDialog(Activity activity, MobileUi ui, PrivacyPolicyDocument policy, Runnable accepted) {
        super(activity);
        this.activity = activity;
        this.ui = ui;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setCancelable(false);
        setCanceledOnTouchOutside(false);

        ScrollView body = policy.view(ui, true);
        CheckBox read = new CheckBox(activity);
        read.setText(L10n.tr("我已阅读并同意《隐私政策》"));
        read.setTextColor(INK);
        read.setTextSize(14);
        read.setMinHeight(ui.dp(48));
        wrapLabel(read);
        TextView agree = ui.primary(L10n.tr("同意并继续"), () -> {
            // 后台或已关闭的旧弹窗不能再触发同意回调。
            if (!isShowing() || !read.isChecked() || !policy.available) return;
            dismiss();
            accepted.run();
        });
        TextView refuse = ui.action(L10n.tr("暂不同意"), SECONDARY, this::dismiss);
        agree.setEnabled(false);
        agree.setAlpha(.45f);
        ScrollView form = new ScrollView(activity);
        read.setOnCheckedChangeListener((button, checked) -> {
            boolean enabled = checked && policy.available;
            agree.setEnabled(enabled);
            agree.setAlpha(enabled ? 1 : .45f);
            // 勾选后将长表单末尾的确认键带入视野，保持当前焦点，不代替用户点击。
            if (enabled) form.post(() -> {
                if (isShowing() && agree.isEnabled() && form.canScrollVertically(1)) {
                    form.smoothScrollTo(0, form.getChildAt(0).getHeight() - form.getHeight());
                }
            });
        });
        for (TextView choice : new TextView[]{agree, refuse}) {
            choice.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE);
            choice.setTextSize(16);
            choice.setSingleLine(false);
            choice.setEllipsize(null);
            choice.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
            wrapLabel(choice);
        }

        LinearLayout controls = ui.column();
        controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(4));
        controls.addView(read, ui.size(-1, -2));
        ui.gap(controls, 8);
        controls.addView(agree, ui.size(-1, -2));
        form.setFillViewport(true);
        form.setVerticalFadingEdgeEnabled(true);
        form.addView(controls);

        // 极矮窗口只压缩可滚动的勾选和确认区域，始终完整保留拒绝按钮。
        LinearLayout choices = ui.column();
        choices.setPadding(0, 0, 0, ui.dp(4));
        choices.addView(form, new LinearLayout.LayoutParams(-1, -2, 1));
        choices.addView(refuse, ui.size(-1, -2));
        setContentView(sheet(body, choices));
        Window window = getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setDimAmount(.22f);
        }
    }

    // 按弹窗实际可用空间决定布局。矮横屏左右排，窄分屏为正文保留阅读空间。
    // 字号放大时两个区域都能独立滚动，无需滚到政策末尾才能选择暂不同意。
    private LinearLayout sheet(ScrollView body, LinearLayout choices) {
        View divider = new View(activity);
        divider.setBackgroundColor(LINE);
        LinearLayout sheet = new LinearLayout(activity) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int width = MeasureSpec.getSize(widthSpec);
                int height = MeasureSpec.getSize(heightSpec);
                boolean split = width >= ui.dp(520) && height < ui.dp(400);
                setOrientation(split ? HORIZONTAL : VERTICAL);
                LayoutParams article = (LayoutParams) body.getLayoutParams();
                LayoutParams rule = (LayoutParams) divider.getLayoutParams();
                LayoutParams buttons = (LayoutParams) choices.getLayoutParams();
                article.width = split ? 0 : LayoutParams.MATCH_PARENT;
                article.height = split ? LayoutParams.MATCH_PARENT : 0;
                rule.width = split ? ui.dp(1) : LayoutParams.MATCH_PARENT;
                rule.height = split ? LayoutParams.MATCH_PARENT : ui.dp(1);
                buttons.width = split ? Math.round(width * .45f) : LayoutParams.MATCH_PARENT;
                if (split) {
                    buttons.height = LayoutParams.MATCH_PARENT;
                } else {
                    int room = Math.max(height / 2, height - ui.dp(96));
                    choices.measure(widthSpec, MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST));
                    buttons.height = choices.getMeasuredHeight();
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        sheet.setBackground(ui.background(SURFACE, 20));
        sheet.setClipToOutline(true);
        sheet.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        sheet.addView(divider, ui.size(-1, 1));
        sheet.addView(choices, ui.size(-1, -2));
        return sheet;
    }

    @Override public void show() {
        super.show();
        updateSize();
    }

    void updateSize() {
        android.content.res.Configuration configuration = activity.getResources().getConfiguration();
        boolean wide = configuration.screenWidthDp >= 600;
        Window window = getWindow();
        if (window != null) {
            window.setLayout(wide ? ui.dp(Math.min(640, configuration.screenWidthDp - 48)) : -1,
                    Math.min(ui.dp(760), Math.round(ui.dp(configuration.screenHeightDp) * .9f)));
            window.setGravity(wide ? Gravity.CENTER : Gravity.BOTTOM);
        }
    }
}
