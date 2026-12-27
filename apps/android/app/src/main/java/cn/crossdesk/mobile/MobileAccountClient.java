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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

import javax.net.ssl.HttpsURLConnection;

/** 账号登录只向用户选择的 HTTPS 站点发送随机安装标识，不接触远程桌面凭据。 */
final class MobileAccountClient {
    enum MailIssue { NONE, QQ_ONLY, DELIVERY_FAILED }

    static final class Failure extends IOException {
        final int status;
        final int retryAfter;
        final MailIssue mailIssue;
        // 仅在协议异常时供当前请求的所有者回收已签发的凭据。不写入错误信息或序列化数据。
        final transient String discardToken;
        Failure(int status) { this(status, null); }
        Failure(int status, String header) { this(status, header, null); }
        private Failure(int status, String header, String discardToken) {
            this(status, header, discardToken, MailIssue.NONE);
        }
        private Failure(int status, String header, String discardToken, MailIssue issue) {
            super("账号请求失败");
            this.status = status;
            this.discardToken = discardToken;
            this.mailIssue = issue;
            int seconds = header != null && header.matches("[0-9]{1,9}") ? Integer.parseInt(header) : 0;
            retryAfter = status == 429 ? (seconds > 0 ? Math.min(seconds, 3600) : 60)
                    : issue == MailIssue.DELIVERY_FAILED ? Math.min(seconds, 3600) : 0;
        }

        // 只保留约定的错误类型，不显示或持久化服务端的任意文字。
        static Failure mail(int status, String header, JSONObject body) {
            Object error = body.opt("error");
            MailIssue issue = status == 503 && "mail_failed".equals(error) ? MailIssue.DELIVERY_FAILED
                    : status == 400 && "qq_only".equals(error) ? MailIssue.QQ_ONLY : MailIssue.NONE;
            return new Failure(status, header, null, issue);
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

    static final String OFFICIAL = "https://qlm.zoumh.com";
    record MailChallenge(String email, String agreement, int retryAfter, int expiresIn) {
        @Override public String toString() { return "MailChallenge[已隐藏邮箱]"; }
    }
    record Computer(String id, String label, String platform, String state, long validForMs, long reportedAt) {
        boolean available() { return state.equals("online") && validForMs > 0; }
        @Override public String toString() { return "Computer[已隐藏设备信息]"; }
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
        return grant(data);
    }

    private Grant grant(JSONObject data) throws Failure {
        if (!"accepted".equals(text(data,"status"))) throw new Failure(0);
        String token = requireToken(text(data, "token"));
        if (!(data.opt("expiresIn") instanceof Integer seconds) || seconds < 1 || seconds > 604800)
            throw new Failure(0, null, token);
        // 旧服务没有单独的确认期限。新服务只允许在原寿命之内保留最多两分钟的待确认状态。
        if (!data.has("confirmWithin")) return new Grant(token, seconds, 0);
        if (!(data.opt("confirmWithin") instanceof Integer window)
                || window < 1 || window > 120 || window > seconds) throw new Failure(0, null, token);
        return new Grant(token, seconds, window);
    }

    // 只归一化全角数字，不猜测或截断粘贴内容中的验证码。
    static String normalDigits(String input) {
        StringBuilder value = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            value.append(c >= '０' && c <= '９' ? (char) ('0' + c - '０') : c);
        }
        return value.toString();
    }

    static String mailbox(String input) throws Failure {
        if (input == null || input.length() > 512) throw new Failure(0);
        String ascii = normalDigits(input);
        for (int i = 0; i < ascii.length(); i++) {
            if (ascii.charAt(i) < 32 || ascii.charAt(i) > 126) throw new Failure(0);
        }
        String value = ascii.trim().toLowerCase(Locale.ROOT);
        if (value.matches("[0-9]{5,12}")) value += "@qq.com";
        if (value.length() > 254 || value.indexOf('@') > 64 ||
                !value.matches("[a-z0-9_+%-]+(?:\\.[a-z0-9_+%-]+)*@(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}") ||
                (!value.endsWith("@qianlimu.test") && value.matches(".*\\.(?:test|invalid|example|localhost)$"))) {
            throw new Failure(0);
        }
        return value;
    }

    private JSONObject emailForm(String email, String installation) throws JSONException, Failure {
        if (installation == null || !installation.matches("[a-zA-Z0-9_-]{20,80}")) throw new Failure(0);
        return new JSONObject().put("email", mailbox(email)).put("platform", "android").put("installation", installation);
    }

    MailChallenge requestCode(String email, String installation) throws IOException, JSONException {
        var data = call("email/request", emailForm(email,installation), null);
        String revision = text(data,"agreement");
        if (!revision.matches("[a-zA-Z0-9._-]{1,24}")
                || !(data.opt("expiresIn") instanceof Integer expiry) || expiry < 1 || expiry > 300
                || !(data.opt("retryAfter") instanceof Integer wait) || wait < 1 || wait > 3600) throw new Failure(0);
        return new MailChallenge(mailbox(email), revision, wait, expiry);
    }

    Grant login(MailChallenge request, String installation, String label, String code, boolean consent)
            throws IOException, JSONException {
        if (request == null || code == null || !code.matches("[0-9]{6}") || !consent) throw new Failure(0);
        var input = emailForm(request.email(), installation).put("label", checkedLabel(label))
                .put("code", code).put("agreement", request.agreement());
        return grant(call("email/login", input, null));
    }

    private static long number(JSONObject obj, String field) throws Failure {
        var value = obj.opt(field);
        if (value instanceof Long || value instanceof Integer) return ((Number)value).longValue();
        throw new Failure(0);
    }

    private static String computerId(String value) throws Failure {
        if (value == null || !value.matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")) throw new Failure(0);
        return value;
    }

    List<Computer> computers(String token) throws IOException, JSONException {
        var data = call("computers", null, requireToken(token));
        var rows = data.optJSONArray("computers");
        long now = number(data,"serverTime");
        if (rows == null || rows.length() > 30 || now <= 0) throw new Failure(0);
        var list = new ArrayList<Computer>();
        var seen = new HashSet<String>();
        for (int i = 0; i < rows.length(); i++) {
            var row = rows.getJSONObject(i);
            var id = computerId(text(row,"id"));
            var label = text(row,"label");
            var platform = text(row,"platform");
            var state = text(row,"state");
            if (!seen.add(id) || !displayable(label) || flag(row,"self")
                    || !platform.matches("windows|linux|macos")
                    || !state.matches("online|offline|paused|connecting|unverified|lan")) throw new Failure(0);
            long until = number(row, "validUntil");
            long valid = until > now && until - now <= 65000 ? until - now : 0;
            if (valid == 0) state = "offline";
            // 仅用于显示最近报告时间，连接资格仅依据服务端核验和单调时钟。
            long reported = number(row, "reportedAt");
            if (reported < 0 || reported > now || reported > 253402300799999L) reported = 0;
            list.add(new Computer(id,label,platform,state,valid,reported));
        }
        return list;
    }

    String resolve(String token, Computer computer) throws IOException, JSONException {
        if (computer == null || !computer.available()) throw new Failure(0);
        var result = call("computers/resolve", new JSONObject().put("id", computerId(computer.id())), requireToken(token));
        var peer = text(result,"peer");
        if (!peer.matches("[1-9][0-9]{8}")) throw new Failure(0);
        return peer;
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
            // 发码须等待邮件服务确认，其他请求仍使用短超时。
            boolean sending = url.endsWith("/client/email/request");
            conn.setReadTimeout(sending ? 18000 : 5500);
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
            String type = conn.getContentType();
            if (status != 200) {
                String header = conn.getHeaderField("Retry-After");
                if (sending && (status == 400 || status == 503) && conn.getContentLength() <= 2048) {
                    InputStream stream = conn.getErrorStream();
                    if (stream != null) {
                        JSONObject detail;
                        try { detail = readJson(stream, type, 2048); }
                        catch (IOException | JSONException invalid) { throw new Failure(status, header); }
                        throw Failure.mail(status, header, detail);
                    }
                }
                throw new Failure(status, header);
            }
            int limit = url.endsWith("/client/computers") ? 16384 : 8192;
            if (conn.getContentLength() > limit) throw new Failure(0);
            return readJson(conn.getInputStream(), type, limit);
        } finally {
            conn.disconnect();
        }
    }

    private static JSONObject readJson(InputStream stream, String type, int limit) throws IOException, JSONException {
        try (InputStream input = stream; ByteArrayOutputStream buf = new ByteArrayOutputStream()) {
            byte[] block = new byte[1024];
            int size;
            while ((size = input.read(block)) != -1) {
                if (buf.size() + size > limit) throw new Failure(0);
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
    }
}
