package cn.crossdesk.mobile;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;
import java.util.regex.Pattern;
import org.json.JSONObject;

/** 本地搜索共用的分词规则。只读取界面展示的名称、设备码和分组等信息，不参与连接目标解析或凭据匹配。 */
final class DeviceSearch {
    private static final Pattern SPACE = Pattern.compile("[\\s\\p{Z}]+");
    private static final Pattern DASH = Pattern.compile("[\u2010-\u2014]");
    private static final Pattern NUMBER = Pattern.compile("[0-9-]+");
    private record Term(String text, String digits) {}
    private final ArrayList<Term> terms = new ArrayList<>();

    private static String normalize(String value) {
        String text = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return SPACE.matcher(DASH.matcher(text).replaceAll("-")).replaceAll(" ").trim();
    }

    DeviceSearch(String value) {
        String query = normalize(value);
        if (query.isEmpty()) return;
        String[] words = query.split(" ");
        for (int i = 0; i < words.length; i++) {
            if (!NUMBER.matcher(words[i]).matches()) {
                terms.add(new Term(words[i], ""));
                continue;
            }
            // 设备码中的空格与连字符仅用于分组，两段数字必须连续匹配。
            StringBuilder code = new StringBuilder(words[i]);
            while (i + 1 < words.length && NUMBER.matcher(words[i + 1]).matches()) code.append(words[++i]);
            String raw = code.toString();
            terms.add(new Term(raw, raw.replace("-", "")));
        }
    }

    boolean isEmpty() { return terms.isEmpty(); }

    boolean matches(JSONObject item) {
        if (isEmpty()) return true;
        String platform = item.optString("platform");
        return matches(item.optString("id"), RecentConnections.groups(item),
                item.optString("alias"), item.optString("name"), "unknown".equals(platform) ? "" : platform);
    }

    boolean matchesTransfer(String file, String displayName, String code) {
        return matches(code, Collections.emptyList(), file, displayName);
    }

    boolean matchesLabel(String label, String platform) {
        return matches("", Collections.emptyList(), label, platform);
    }

    private boolean matches(String id, Iterable<String> groups, String... labels) {
        if (isEmpty()) return true;
        StringBuilder text = new StringBuilder();
        // 字段间保留边界。避免名称的最后一个字与系统的第一个字拼成不存在的关键词。
        for (String label : labels) text.append(normalize(label).replace(" ", "")).append('\n');
        for (String group : groups) text.append(normalize(group).replace(" ", "")).append('\n');
        for (Term term : terms) {
            if (!term.digits().isEmpty() && id.contains(term.digits())) continue;
            if (text.indexOf(term.text()) < 0) return false;
        }
        return true;
    }
}
