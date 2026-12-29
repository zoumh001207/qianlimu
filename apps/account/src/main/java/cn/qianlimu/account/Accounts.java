package cn.qianlimu.account;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class Accounts {
    static final long WEB_SECONDS = 12 * 3600;
    static final long DEVICE_SECONDS = 7 * 86400;
    static final long RECEIPT_SECONDS = 120;
    static final long FRESH_MS = 10 * 60000;

    record Session(String id, String user, String method, String device, long start, long end, boolean pendingReceipt) {
        boolean browser() { return device == null; }
        @Override public String toString() { return "Session[已隐藏会话资料]"; }
    }

    private final JdbcTemplate db;
    private final Secrets secrets;
    private final Clock clock;

    private final AccountSettings settings;
    private final EmailCodes mail;

    Accounts(JdbcTemplate db, Secrets secrets, Clock clock, AccountSettings settings, EmailCodes mail) {
        this.settings = settings;
        this.mail = mail;
        this.db = db;
        this.secrets = secrets;
        this.clock = clock;
    }

    private static String id() { return UUID.randomUUID().toString(); }
    private long now() { return clock.millis(); }

    void event(String user, String type) {
        eventAt(user, type, now());
    }

    private void eventAt(String user, String type, long happenedAt) {
        db.update("INSERT INTO qlm_event(id,user_id,event_type,happened_at) VALUES (?,?,?,?)", id(), user, type, happenedAt);
    }

    private String newUser() {
        String user = id();
        String number = secrets.readable(10);
        db.update("INSERT INTO qlm_user(id,public_id,nickname,created_at) VALUES (?,?,?,?)",
                user, number, "千里目用户 " + number.substring(6), now());
        db.update("INSERT INTO qlm_user_agreement(user_id,revision,accepted_at) VALUES (?,?,?)",
                user, settings.agreement(), now());
        event(user, "registered");
        return user;
    }

    void lockUser(String user) {
        if (db.query("SELECT id FROM qlm_user WHERE id=? FOR UPDATE",
                (rs, i) -> rs.getString(1), user).isEmpty()) throw Problem.unauthorized();
    }

    private void link(String user, String provider, String subject) {
        db.update("INSERT INTO qlm_identity(user_id,provider,subject_key,linked_at) VALUES (?,?,?,?)",
                user, provider, subject, now());
    }

    // 网页和客户端共用同一身份。调用方必须在本次登录事务内创建对应类型的会话。
    String findOrCreateUser(String provider, String subject) {
        List<String> existing = db.query("SELECT user_id FROM qlm_identity WHERE provider=? AND subject_key=?",
                (rs, i) -> rs.getString(1), provider, subject);
        String user;
        if (existing.isEmpty()) {
            user = newUser();
            link(user, provider, subject);
        } else {
            user = existing.getFirst();
            lockUser(user);
            if (!"active".equals(db.queryForObject("SELECT status FROM qlm_user WHERE id=?", String.class, user)))
                throw new Problem(403, "disabled", "账号已被停用，请联系运营方");
            // 等待账号锁时身份可能已解绑，必须读取最新提交结果，不能沿用旧的事务快照。
            var linked = db.query("SELECT subject_key FROM qlm_identity WHERE user_id=? AND provider=? FOR UPDATE",
                    (r,i) -> r.getString(1), user, provider);
            if (linked.isEmpty() || !subject.equals(linked.getFirst())) throw Problem.unauthorized();
            if ("email".equals(provider)) recordAgreement(user);
        }
        return user;
    }

    // 仅在已验证身份且用户明确同意当前版本后调用。刷新会话和设备码登录不代为同意。
    void recordAgreement(String user) {
        if (db.queryForObject("SELECT COUNT(*) FROM qlm_user_agreement WHERE user_id=? AND revision=?",
                Integer.class, user, settings.agreement()) == 0) {
            db.update("INSERT INTO qlm_user_agreement(user_id,revision,accepted_at) VALUES (?,?,?)",
                    user, settings.agreement(), now());
        }
    }

    @Transactional
    public String login(String provider, String subject, String previousToken) {
        String user = findOrCreateUser(provider, subject);
        return issueBrowserLogin(user, provider, previousToken);
    }

    // 已完成身份核验，且调用方在当前事务中锁定了账号。密码与验证码登录共用会话轮换规则。
    String issueBrowserLogin(String user, String provider, String previousToken) {
        // 切换账号或重新验证时同时失效旧的浏览器会话。
        if (previousToken != null) {
            db.update("DELETE FROM qlm_session WHERE token_hash=? AND device_id IS NULL",
                    secrets.hash("session", previousToken));
        }
        event(user, "login_" + provider);
        return issue(user, provider, null);
    }

    String issue(String user, String method, String device) {
        String raw = secrets.token();
        long time = now();
        // 票据只能兑换一次。若兑换回包丢失，未被客户端使用的登录凭据最多保留两分钟。
        long end = time + 1000L * (device == null ? WEB_SECONDS : RECEIPT_SECONDS);
        db.update("INSERT INTO qlm_session(id,user_id,token_hash,login_method,device_id,started_at,seen_at,expires_at,"
                        + "receipt_pending) VALUES (?,?,?,?,?,?,?,?,?)",
                id(), user, secrets.hash("session", raw), method, device, time, time, end, device != null);
        return raw;
    }

    private static Session readSession(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new Session(rs.getString("id"), rs.getString("user_id"), rs.getString("login_method"),
                rs.getString("device_id"), rs.getLong("started_at"), rs.getLong("expires_at"),
                rs.getBoolean("receipt_pending"));
    }

    // 登录表单可能早于其他标签页中的新会话。不得让过时的邮箱或扫码登录顶替它。
    void requireSignedOut(String token) {
        if (token == null) return;
        try {
            authorize(token, true);
        } catch (Problem e) {
            if (e.status == 401) return;
            throw e;
        }
        throw Problem.sessionChanged();
    }

    Session authorize(String token, boolean browser) {
        if (token == null || !token.matches("[a-zA-Z0-9_-]{43}")) throw Problem.unauthorized();
        var rows = db.query("SELECT s.* FROM qlm_session s JOIN qlm_user u ON u.id=s.user_id "
                        + "WHERE s.token_hash=? AND s.expires_at>? AND u.status='active'",
                Accounts::readSession, secrets.hash("session", token), now());
        if (rows.isEmpty()) throw Problem.unauthorized();
        Session s = rows.getFirst();
        if (browser != s.browser()) throw Problem.forbidden();
        // 待确认的客户端在首次成功读取资料时统一记录访问时间，不受普通访问的一分钟间隔影响。
        if (s.pendingReceipt()) return s;
        long time = now();
        if (db.update("UPDATE qlm_session SET seen_at=? WHERE id=? AND seen_at<?", time, s.id(), time - 60000) == 1
                && !browser) {
            recordDeviceVisit(s, time);
        }
        return s;
    }

    private void recordDeviceVisit(Session s, long time) {
        // 普通请求可能晚于同一设备的下一次登录写回，不能把较新的访问时间改回去。
        db.update("UPDATE qlm_device SET seen_at=? WHERE user_id=? AND id=? AND seen_at<?",
                time, s.user(), s.device(), time);
    }

    private Session lockedSession(Session s) {
        lockUser(s.user());
        var rows = db.query("SELECT * FROM qlm_session WHERE id=? AND user_id=? FOR UPDATE",
                Accounts::readSession, s.id(), s.user());
        // 可能刚等待过账号锁或会话锁，取得锁后才判断期限。
        if (rows.isEmpty() || rows.getFirst().end() <= now()) throw Problem.unauthorized();
        return rows.getFirst();
    }

    // 修改身份、授权客户端和注销账号时，事务内重新确认会话没有被撤销。
    void confirm(Session s, boolean recent) {
        if (!s.equals(lockedSession(s))) throw Problem.unauthorized();
        if (recent) fresh(s);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String,Object> clientSummary(Session s) {
        if (s.browser()) throw Problem.forbidden();
        if (s.pendingReceipt()) {
            // 客户端用刚收到的令牌读取自己的资料即为确认。并发首读共用同一截止时间，不会重复续期。
            var current = lockedSession(s);
            if (!s.device().equals(current.device()) || s.start() != current.start()) throw Problem.unauthorized();
            if (current.pendingReceipt()) {
                long end = current.start() + 1000L * DEVICE_SECONDS;
                long confirmedAt = now();
                if (db.update("UPDATE qlm_session SET receipt_pending=FALSE,expires_at=?,seen_at=GREATEST(seen_at,?) "
                        + "WHERE id=? AND user_id=? AND receipt_pending=TRUE AND expires_at>?",
                        end, confirmedAt, s.id(), s.user(), confirmedAt) != 1) throw Problem.unauthorized();
                recordDeviceVisit(s, confirmedAt);
                // 登录活动、会话和设备共用确认时刻，跨分钟提交也不会显示互相矛盾的时间。
                eventAt(s.user(), "login_device", confirmedAt);
            }
        }
        return summary(s);
    }

    void fresh(Session s) {
        if (!s.browser() || "password".equals(s.method()) || now() >= s.start() + FRESH_MS) {
            throw new Problem(403, "reauth", "为保护账号，请重新登录后在 10 分钟内操作");
        }
    }

    String identity(String user, String provider) {
        var list = db.query("SELECT subject_key FROM qlm_identity WHERE user_id=? AND provider=?",
                (rs, i) -> rs.getString(1), user, provider);
        return list.isEmpty() ? null : list.getFirst();
    }

    boolean emailEnabled(String address) {
        if (address == null || settings.delivery().equals("disabled")) return false;
        if (settings.delivery().equals("outbox")) return address.endsWith("@qianlimu.test");
        return !EmailCodes.reserved(address) && (!settings.qqOnly() || address.endsWith("@qq.com"));
    }

    // 重新核验只允许使用当前账号已有的身份。成功后轮换当前会话，避免旧凭据一同获得权限。
    @Transactional
    public String reauthenticate(Session s, String provider, String subject) {
        confirm(s, false);
        if (!s.browser() || subject == null || !subject.equals(identity(s.user(), provider)))
            throw Problem.forbidden();
        boolean enabled = switch (provider) {
            case "wechat" -> settings.wechat();
            case "email" -> emailEnabled(subject);
            default -> false;
        };
        if (!enabled) throw Problem.disabled();
        db.update("DELETE FROM qlm_session WHERE user_id=? AND id=?", s.user(), s.id());
        event(s.user(), "verify_" + provider);
        return issue(s.user(), provider, null);
    }

    @Transactional
    public void bind(Session s, String provider, String subject) {
        confirm(s, true);
        if (identity(s.user(), provider) != null) throw Problem.conflict();
        link(s.user(), provider, subject);
        event(s.user(), "bind_" + provider);
    }

    @Transactional
    public String changeEmail(Session s, EmailCodes.Change change) {
        confirm(s, true);
        // 用两端验证时的原地址作为更新条件，防止并发换绑覆盖新身份。
        // 新地址已属于其他账号时唯一约束使事务回滚，不合并账号或迁移设备。
        if (db.update("UPDATE qlm_identity SET subject_key=?, linked_at=? "
                        + "WHERE user_id=? AND provider='email' AND subject_key=?",
                change.next(), now(), s.user(), change.current()) != 1) throw Problem.sessionChanged();
        // 所有旧会话失效。外键同时清理它们批准的待领取授权和未结束的微信绑定。
        db.update("DELETE FROM qlm_session WHERE user_id=?", s.user());
        event(s.user(), "change_email");
        return issue(s.user(), "email", null);
    }

    @Transactional
    public void unlink(Session s, String provider) {
        confirm(s, true);
        String keep = switch (provider) {
            case "email" -> "wechat";
            case "wechat" -> "email";
            default -> throw Problem.invalid();
        };
        String remaining = identity(s.user(), keep);
        boolean enabled = switch (keep) {
            case "wechat" -> settings.wechat();
            case "email" -> emailEnabled(remaining);
            default -> false;
        };
        if (!enabled || remaining == null || !keep.equals(s.method())) {
            throw new Problem(409, "keep_identity", "请先绑定并使用另一种登录方式重新登录，再解除当前绑定");
        }
        if ("email".equals(provider)) mail.discard(identity(s.user(), "email"));
        if (db.update("DELETE FROM qlm_identity WHERE user_id=? AND provider=?", s.user(), provider) == 0)
            throw Problem.denied();
        if ("wechat".equals(provider)) db.update("DELETE FROM qlm_identity WHERE user_id=? AND provider='wechat_union'", s.user());
        db.update("DELETE FROM qlm_session WHERE user_id=? AND id<>?", s.user(), s.id());
        db.update("DELETE FROM qlm_pairing WHERE approved_by=?", s.id());
        event(s.user(), "unlink_" + provider);
    }

    static String name(String value) {
        if (value == null) throw Problem.invalid();
        String clean = value.strip();
        if (clean.isEmpty() || clean.codePoints().allMatch(Character::isSpaceChar)
                || clean.codePointCount(0, clean.length()) > 24
                || clean.codePoints().anyMatch(c -> Character.isISOControl(c)
                || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE
                || Character.getType(c) == Character.LINE_SEPARATOR || Character.getType(c) == Character.PARAGRAPH_SEPARATOR)) {
            throw new Problem(400, "invalid_name", "名称需要 1 至 24 个可显示字符");
        }
        return clean;
    }

    @Transactional
    public void rename(Session s, String nickname, String expectedNickname) {
        confirm(s, false);
        // 在持有账号锁时逐字核对编辑前的名称，避免旧标签页覆盖刚保存的新昵称。
        var current = db.queryForObject("SELECT nickname FROM qlm_user WHERE id=? FOR UPDATE", String.class, s.user());
        if (expectedNickname != null && !expectedNickname.equals(current)) throw Problem.profileChanged();
        String next = name(nickname);
        if (next.equals(current)) return;
        db.update("UPDATE qlm_user SET nickname=? WHERE id=?", next, s.user());
        event(s.user(), "nickname");
    }

    // 版本按账号和实际保存的缩略图生成。客户端无需重复上传旧图，空头像也有可核对的版本。
    private String avatarRevision(String user, String avatar) {
        return secrets.hash("avatar-revision/" + user, avatar);
    }

    @Transactional
    public void avatar(Session s, String value, String expectedRevision) {
        if (value == null) throw Problem.invalid();
        confirm(s, false);
        String current = java.util.Objects.toString(db.queryForObject(
                "SELECT avatar FROM qlm_user WHERE id=? FOR UPDATE", String.class, s.user()), "");
        if (expectedRevision != null && !avatarRevision(s.user(), current).equals(expectedRevision)) {
            throw Problem.profileChanged();
        }
        if (value.equals(current)) return;
        db.update("UPDATE qlm_user SET avatar=? WHERE id=?", AvatarImage.normalize(value), s.user());
        event(s.user(), "avatar");
    }

    @Transactional
    public void logout(Session s) {
        lockUser(s.user());
        if (db.update("DELETE FROM qlm_session WHERE user_id=? AND id=?", s.user(), s.id()) > 0)
            event(s.user(), "logout");
    }

    @Transactional
    public void revoke(Session s, String session) {
        confirm(s, false);
        if (s.id().equals(session)) throw Problem.invalid();
        // 与列表使用相同的到期边界。待定时清理的过期记录不能算作本次退出。
        long time = now();
        if ("others".equals(session)) {
            int deleted = db.update("DELETE FROM qlm_session WHERE user_id=? AND id<>? AND expires_at>?",
                    s.user(), s.id(), time);
            // 其他会话的待领取授权随会话删除。还需撤销当前浏览器批准的有效授权。
            deleted += db.update("DELETE FROM qlm_pairing WHERE approved_by=? AND expires_at>?", s.id(), time);
            if (deleted == 0) return;
        } else if (db.update("DELETE FROM qlm_session WHERE user_id=? AND id=? AND expires_at>?",
                s.user(), session, time) != 1) {
            throw Problem.denied();
        }
        event(s.user(), "revoke");
    }

    @Transactional
    public void close(Session s, String verifiedEmail, String confirmation) {
        confirm(s, true);
        if (!"注销账号".equals(confirmation) || !java.util.Objects.equals(identity(s.user(), "email"), verifiedEmail)
                || (verifiedEmail == null && !"wechat".equals(s.method()))) throw Problem.forbidden();
        mail.discard(verifiedEmail);
        db.update("DELETE FROM qlm_user WHERE id=?", s.user());
    }

    Map<String, Object> summary(Session s) {
        // 由当前会话确定设备，不能由客户端传入设备编号。浏览器会话没有当前设备名称。
        var data = db.query("SELECT u.public_id,u.nickname,u.created_at,d.label,s.expires_at,u.avatar,"
                + "i.password_hash IS NOT NULL AS password_set FROM qlm_user u "
                + "JOIN qlm_session s ON s.user_id=u.id "
                + "LEFT JOIN qlm_device d ON d.id=s.device_id AND d.user_id=u.id "
                + "LEFT JOIN qlm_identity i ON i.user_id=u.id AND i.provider='email' "
                + "WHERE u.id=? AND s.id=? AND s.expires_at>? AND (s.device_id IS NULL OR d.id IS NOT NULL)",
                (rs, i) -> {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("userId", rs.getString(1));
            result.put("nickname", rs.getString(2));
            result.put("createdAt", rs.getLong(3));
            result.put("expiresAt", rs.getLong(5));
            if (rs.getString(4) != null) result.put("deviceLabel", rs.getString(4));
            String avatar = java.util.Objects.toString(rs.getString(6), "");
            result.put("avatar", avatar);
            result.put("avatarRevision", avatarRevision(s.user(), avatar));
            result.put("passwordSet", rs.getBoolean(7));
            return result;
        }, s.user(), s.id(), now());
        if (data.isEmpty()) throw Problem.unauthorized();
        return data.getFirst();
    }

    static String maskEmail(String address) {
        return address == null ? null : address.substring(0, Math.min(2, address.indexOf('@')))
                + "***" + address.substring(address.indexOf('@'));
    }

    Map<String, Object> profile(Session s) {
        Map<String, Object> out = summary(s);
        String address = identity(s.user(), "email");
        out.put("email", maskEmail(address));
        boolean wechat = identity(s.user(), "wechat") != null;
        out.put("wechat", wechat);
        boolean canEmail = emailEnabled(address);
        out.put("canVerifyEmail", canEmail);
        // 仅在本人浏览器中提示已绑定邮箱的等待时间。客户端摘要和公开配置没有这个字段。
        out.put("emailRetryAfter", canEmail ? mail.retryAfter(address) : 0L);
        out.put("canVerifyWechat", wechat && settings.wechat());
        out.put("serverTime", now());
        out.put("maxDevices", DeviceAuthorization.MAX_DEVICES);
        out.put("loginMethod", s.method());
        out.put("freshUntil", "password".equals(s.method()) ? 0L : s.start() + FRESH_MS);
        out.put("devices", db.query("SELECT id,label,platform,paired_at,seen_at FROM qlm_device "
                        + "WHERE user_id=? ORDER BY seen_at DESC,id",
                (r, i) -> Map.of("id", r.getString(1), "label", r.getString(2), "platform", r.getString(3),
                        "pairedAt", r.getLong(4), "seenAt", r.getLong(5)), s.user()));
        out.put("sessions", db.query("SELECT id,login_method,device_id,started_at,seen_at,expires_at,receipt_pending FROM qlm_session "
                        + "WHERE user_id=? AND expires_at>? ORDER BY started_at DESC,id",
                (r, i) -> Map.of("id", r.getString(1), "current", s.id().equals(r.getString(1)),
                        "method", r.getString(2), "deviceId", java.util.Objects.toString(r.getString(3), ""),
                        "startedAt", r.getLong(4), "seenAt", r.getLong(5), "expiresAt", r.getLong(6),
                        "pendingReceipt", r.getBoolean(7)), s.user(), now()));
        return out;
    }
}
