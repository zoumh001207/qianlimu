package cn.crossdesk.mobile;

import android.content.Context;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static cn.crossdesk.mobile.MobileUi.*;

/** 从安装包离线读取政策，未授权联网时也能阅读原文和复制地址。 */
final class PrivacyPolicyDocument {
    private static final Pattern INLINE = Pattern.compile(
            "\\[([^\\]\\r\\n]+)\\]\\((https://[^\\s)]+|mailto:[^\\s)]+)\\)|\\*\\*([^*\\r\\n]+)\\*\\*");
    final boolean available;
    final String text;

    PrivacyPolicyDocument(Context context) { this(load(context), L10n.isChinese()); }
    PrivacyPolicyDocument(String document) { this(document, true); }
    private PrivacyPolicyDocument(String document, boolean chinese) {
        available = document != null && !document.trim().isEmpty();
        // 打包时保留仓库的原始换行。先统一换行，再按语言标题和空行拆分正文。
        String value = available ? document.replace("\r\n", "\n").replace('\r', '\n')
                : L10n.tr("隐私政策暂时无法读取，请拒绝联网并重新安装应用。");
        int start = value.indexOf("## 中文\n"), end = start < 0 ? -1 : value.indexOf("## English", start);
        text = chinese && start >= 0 && end > start ? value.substring(start + "## 中文\n".length(), end).trim()
                : !chinese && end >= 0 ? value.substring(end + "## English".length()).trim() : value;
    }

    private static String load(Context context) {
        try { return LicenseCatalog.read(context, "PRIVACY.md"); }
        catch (IOException error) { return null; }
    }

    // 只识别随包文档使用的强调和链接。正文保留名称，完整地址单独列在该段之后。
    // 不解析网页、不分发点击事件。其他格式按原文显示，避免省略信息。
    static CharSequence format(String paragraph, List<String> references) {
        Matcher match = INLINE.matcher(paragraph);
        SpannableStringBuilder out = new SpannableStringBuilder();
        int next = 0;
        while (match.find()) {
            out.append(paragraph, next, match.start());
            String label = match.group(1), url = match.group(2);
            int begin = out.length();
            out.append(label == null ? match.group(3) : label);
            out.setSpan(new StyleSpan(Typeface.BOLD), begin, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (url != null && !url.equals("mailto:" + label)) {
                references.add(label + "\n" + url);
            }
            next = match.end();
        }
        return out.append(paragraph, next, paragraph.length());
    }

    ScrollView view(MobileUi ui) { return view(ui, false); }

    ScrollView view(MobileUi ui, boolean titled) {
        ScrollView scroll = new ScrollView(ui.context);
        scroll.setBackgroundColor(SURFACE);
        LinearLayout content = ui.column();
        content.setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(16));
        scroll.addView(content);
        if (titled) {
            TextView title = ui.text(L10n.tr("隐私政策"), 17, true);
            title.setGravity(Gravity.CENTER);
            if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
            content.addView(title, ui.size(-1, -2));
            ui.gap(content, 16);
        }
        for (String paragraph : text.split("\n\n")) {
            paragraph = paragraph.trim();
            if (paragraph.isEmpty() || paragraph.equals("---")) continue;
            boolean heading = paragraph.startsWith("#");
            boolean date = paragraph.startsWith("更新日期：") || paragraph.startsWith("Last updated:")
                    || paragraph.startsWith("Updated:");
            List<String> references = new ArrayList<>();
            TextView label = ui.text("", date ? 12 : 16, heading);
            label.setText(format(heading ? paragraph.replaceFirst("^#+\\s*", "") : paragraph, references));
            label.setTextIsSelectable(true);
            label.setLineSpacing(ui.dp(4), 1);
            if (heading && android.os.Build.VERSION.SDK_INT >= 28) label.setAccessibilityHeading(true);
            if (date) label.setTextColor(SECONDARY);
            content.addView(label, ui.size(-1, -2));
            if (!references.isEmpty()) {
                ui.gap(content, 8);
                TextView links = ui.text(String.join("\n\n", references), 14, false);
                links.setTextIsSelectable(true);
                links.setLineSpacing(ui.dp(2), 1);
                links.setTextColor(SECONDARY);
                links.setBackground(ui.background(BACKGROUND, 10));
                int inset = ui.dp(12);
                links.setPadding(inset, inset, inset, inset);
                content.addView(links, ui.size(-1, -2));
            }
            ui.gap(content, 14);
        }
        return scroll;
    }
}
