package cn.crossdesk.mobile;

/** 连接目标只接受九位设备码。服务器的地址与端口由独立设置管理。 */
final class DeviceCode {
    private DeviceCode() {}

    // 允许从桌面端复制的分组空格和全角数字，保留错误输入，避免误连。
    static String compact(String input) {
        if (input == null) return "";
        StringBuilder result = new StringBuilder(9);
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == ' ' || c == '\u3000' || c == '\t' || c == '\n' || c == '\r') continue;
            if (c >= '０' && c <= '９') c = (char) ('0' + c - '０');
            if (c < '0' || c > '9' || result.length() == 9) return input;
            result.append(c);
        }
        return result.toString();
    }

    static boolean valid(String code) {
        return code != null && code.length() == 9 && code.matches("[0-9]{9}");
    }

    static String format(String input) {
        String value = compact(input);
        if (!value.matches("[0-9]{0,9}")) return input;
        if (value.length() > 6) value = value.substring(0, 6) + " " + value.substring(6);
        if (value.length() > 3) value = value.substring(0, 3) + " " + value.substring(3);
        return value;
    }

    // 地址仅来自原生库编译时的预设。空预设的构建继续由用户配置自建服务。
    static boolean hasPreset(String preset) {
        if (preset == null || preset.length() > 259) return false;
        int split = preset.indexOf(':');
        if (split <= 0 || split > 253) return false;
        String port = preset.substring(split + 1);
        if (!port.matches("[1-9][0-9]{0,4}") || Integer.parseInt(port) > 65535) return false;
        return validHost(preset.substring(0, split));
    }

    static boolean validHost(String name) {
        if (name == null || name.isEmpty() || name.length() > 253) return false;
        String[] labels = name.split("\\.", -1);
        boolean numeric = name.matches("[0-9.]+");
        if (numeric && labels.length != 4) return false;
        for (String part : labels) {
            if (!part.matches("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")) return false;
            if (numeric && (part.length() > 3 || Integer.parseInt(part) > 255)) return false;
        }
        return true;
    }
}
