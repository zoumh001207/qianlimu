package cn.crossdesk.mobile;

import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import javax.net.ssl.HttpsURLConnection;

/** 账号登录只向用户选择的 HTTPS 站点发送随机安装标识，不接触远程桌面凭据。 */
final class MobileAccountClient {
    static final class Failure extends IOException {
        final int status;
        final int retryAfter;
        // 仅在协议异常时供当前请求的所有者回收已签发的凭据。不写入错误信息或序列化数据。
        final transient String discardToken;
        Failure(int status) { this(status, null); }
        Failure(int status, String header) { this(status, header, null); }
        private Failure(int status, String header, String discardToken) {
            super("账号请求失败");
            this.status = status;
            this.discardToken = discardToken;
            int seconds = header != null && header.matches("[0-9]{1,9}") ? Integer.parseInt(header) : 0;
            retryAfter = status == 429 ? (seconds > 0 ? Math.min(seconds, 3600) : 60) : 0;
        }
    }

    enum LoginMethods { PREVIEW, EMAIL, QQ, WECHAT, EMAIL_WECHAT, QQ_WECHAT, DISABLED }

    interface Transport {
        JSONObject request(String url, JSONObject payload, String token) throws IOException, JSONException;
    }

    record Challenge(String ticket, String code, int expiresIn, int interval) {
        @Override public String toString() { return "Challenge[已隐藏设备票据]"; }
    }
    record Grant(String token, int expiresIn, int confirmWithin) {
        @Override public String toString() { return "Grant[已隐藏会话令牌]"; }
    }
    record Profile(String nickname, String userId, String deviceLabel) {
        @Override public String toString() { return "Profile[已隐藏账号资料]"; }
    }

    private final String origin;
    private final Transport transport;

    MobileAccountClient(String origin) {
        this(origin, MobileAccountClient::send);
    }

    MobileAccountClient(String origin, Transport transport) {
        this.origin = checkedOrigin(origin);
        this.transport = transport;
    }

    static String checkedOrigin(String input) {
        if (input == null || input.length() > 270) throw new IllegalArgumentException();
        if (input.matches("(?s).*\\p{Cc}.*")) throw new IllegalArgumentException();
        URI parsed = URI.create(input.trim());
        int port = parsed.getPort();
        String host = parsed.getHost();
        if (!"https".equalsIgnoreCase(parsed.getScheme()) || host == null || host.length() > 253
                || host.endsWith(".") || !host.matches("[a-zA-Z0-9.-]+") || parsed.getRawUserInfo() != null
                || port == 0 || port > 65535 || parsed.getRawQuery() != null || parsed.getRawFragment() != null
                || !parsed.getRawPath().isEmpty() && !parsed.getRawPath().equals("/")) {
            throw new IllegalArgumentException();
        }
        String authority = host + (port > 0 ? ":" + port : "");
        if (!authority.equals(parsed.getRawAuthority())) throw new IllegalArgumentException();
        // 浏览器会将某些纯数字、缩写或十六进制主机重写为 IP，避免和应用访问不同站点。
        String tail = host.substring(host.lastIndexOf('.') + 1);
        if (tail.matches("[0-9]+|0[xX][0-9a-fA-F]*")) {
            String[] parts = host.split("\\.");
            if (parts.length != 4) throw new IllegalArgumentException();
            for (String part : parts) {
                if (!part.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(part) > 255)
                    throw new IllegalArgumentException();
            }
        }
        return "https://" + (port == 443 ? host : authority).toLowerCase(Locale.ROOT);
    }

    String origin() { return origin; }

    // 单独的账号站点和带官网首页的站点都能识别这两个片段。
    String portal(boolean waiting) { return origin + (waiting ? "/#activate" : "/#devices"); }

    // 只读取公开配置，既不申请设备码，也不发送账号、安装标识或会话令牌。
    LoginMethods checkService() throws IOException, JSONException {
        JSONObject data = transport.request(origin + "/api/v1/config", null, null);
        boolean email = flag(data, "email");
        boolean qq = flag(data, "qqOnly");
        boolean preview = flag(data, "testMailbox");
        boolean wechat = flag(data, "wechat");
        if (preview) {
            if (!email || wechat) throw new Failure(0);
            return LoginMethods.PREVIEW;
        }
        if (!email) return wechat ? LoginMethods.WECHAT : LoginMethods.DISABLED;
        if (qq) return wechat ? LoginMethods.QQ_WECHAT : LoginMethods.QQ;
        return wechat ? LoginMethods.EMAIL_WECHAT : LoginMethods.EMAIL;
    }

    private static boolean flag(JSONObject data, String key) throws Failure {
        if (!(data.opt(key) instanceof Boolean value)) throw new Failure(0);
        return value;
    }

    private JSONObject call(String action, JSONObject body, String token) throws IOException, JSONException {
        if (token != null) requireToken(token);
        return transport.request(origin + "/api/v1/client/" + action, body, token);
    }

    // JSONObject 的 getString/getInt 会隐式转换字段，设备身份和有效期只接受约定的原始类型。
    private static String text(JSONObject source, String key) throws Failure {
        if (!(source.opt(key) instanceof String value)) throw new Failure(0);
        return value;
    }

    private static String requireToken(String value) throws Failure {
        if (value == null || !value.matches("[a-zA-Z0-9_-]{43}")) throw new Failure(0);
        return value;
    }

    private static boolean displayable(String value) {
        return value.length() <= 48 && !value.trim().isEmpty() && value.codePointCount(0, value.length()) <= 24
                && !value.codePoints().allMatch(Character::isSpaceChar)
                && !value.matches("(?s).*[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}].*");
    }

    static String checkedLabel(String value) throws Failure {
        if (value == null) throw new Failure(0);
        // 不读取设备型号或系统名称。只有本次请求会携带用户明确填写的名称。
        if (value.isEmpty()) return "Android";
        int start = 0, end = value.length();
        while (start < end && value.charAt(start) == ' ') start++;
        while (end > start && value.charAt(end - 1) == ' ') end--;
        String label = value.substring(start, end);
        if (!displayable(label)) throw new Failure(0);
        return label;
    }

    Challenge start(String installation) throws IOException, JSONException {
        return start(installation, "");
    }

    Challenge start(String installation, String label) throws IOException, JSONException {
        if (installation == null || !installation.matches("[a-zA-Z0-9_-]{20,80}")) throw new Failure(0);
        JSONObject input = new JSONObject().put("platform", "android").put("label", checkedLabel(label))
                .put("installation", installation);
        JSONObject data = call("start", input, null);
        String code = text(data, "code");
        if (!code.matches("[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}")) throw new Failure(0);
        if (!(data.opt("expiresIn") instanceof Integer seconds) || seconds < 1 || seconds > 300)
            throw new Failure(0);
        Object interval = data.has("interval") ? data.opt("interval") : Integer.valueOf(4);
        if (!(interval instanceof Integer delay) || delay < 1 || delay > 60) throw new Failure(0);
        return new Challenge(requireToken(text(data, "ticket")), code, seconds, delay);
    }

    Grant poll(String ticket) throws IOException, JSONException {
        JSONObject data = call("poll", new JSONObject().put("ticket", requireToken(ticket)), null);
        String status = text(data, "status");
        if (status.equals("waiting")) return null;
        if (!status.equals("accepted")) throw new Failure(0);
        String token = requireToken(text(data, "token"));
        if (!(data.opt("expiresIn") instanceof Integer seconds) || seconds < 1 || seconds > 604800)
            throw new Failure(0, null, token);
        // 旧服务没有单独的确认期限。新服务只允许在原寿命之内保留最多两分钟的待确认状态。
        if (!data.has("confirmWithin")) return new Grant(token, seconds, 0);
        if (!(data.opt("confirmWithin") instanceof Integer window)
                || window < 1 || window > 120 || window > seconds) throw new Failure(0, null, token);
        return new Grant(token, seconds, window);
    }

    void cancel(String ticket) throws IOException, JSONException {
        call("cancel", new JSONObject().put("ticket", requireToken(ticket)), null);
    }

    Profile me(String token) throws IOException, JSONException {
        JSONObject data = call("me", null, requireToken(token));
        String id = text(data, "userId");
        String name = text(data, "nickname");
        if (!id.matches("[A-HJ-NP-Z2-9]{10}") || !displayable(name)) throw new Failure(0);
        // 只有已认证资料里的名称代表当前登记名称。旧服务省略此字段时保持空白。
        String label = data.has("deviceLabel") ? text(data, "deviceLabel") : "";
        if (data.has("deviceLabel") && !displayable(label)) throw new Failure(0);
        return new Profile(name, id, label);
    }

    void logout(String token) throws IOException, JSONException {
        call("logout", new JSONObject(), requireToken(token));
    }

    private static JSONObject send(String url, JSONObject body, String token) throws IOException, JSONException {
        HttpsURLConnection conn = (HttpsURLConnection)new URL(url).openConnection();
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5500);
            conn.setRequestProperty("X-Qlm-Request", "1");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (token != null) conn.setRequestProperty("Authorization", "Bearer " + token);
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream output = conn.getOutputStream()) { output.write(bytes); }
            }
            int status = conn.getResponseCode();
            if (status != 200) throw new Failure(status, conn.getHeaderField("Retry-After"));
            String type = conn.getContentType();
            if (conn.getContentLength() > 8192) throw new Failure(0);
            try (InputStream input = conn.getInputStream(); ByteArrayOutputStream buf = new ByteArrayOutputStream()) {
                byte[] block = new byte[1024];
                int size;
                while ((size = input.read(block)) != -1) {
                    if (buf.size() + size > 8192) throw new Failure(0);
                    buf.write(block, 0, size);
                }
                if (buf.size() == 0) return new JSONObject();
                if (type == null || !type.split(";", 2)[0].trim().equalsIgnoreCase("application/json"))
                    throw new Failure(0);
                // 严格解码，拒绝不完整的 UTF-8 和对象之后的第二段内容。
                try {
                    String source = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(buf.toByteArray())).toString();
                    JSONTokener reader = new JSONTokener(source);
                    if (!(reader.nextValue() instanceof JSONObject value) || reader.nextClean() != 0) throw new Failure(0);
                    return value;
                } catch (CharacterCodingException error) {
                    throw new Failure(0);
                }
            }
        } finally {
            conn.disconnect();
        }
    }
}
