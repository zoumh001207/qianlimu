package cn.qianlimu.account;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class DeviceAuthorization {
    static final int MAX_DEVICES = 30;
    private final JdbcTemplate db;
    private final Accounts accounts;
    private final Secrets secrets;
    private final Clock clock;

    DeviceAuthorization(JdbcTemplate db, Accounts accounts, Secrets secrets, Clock clock) {
        this.db = db;
        this.accounts = accounts;
        this.secrets = secrets;
        this.clock = clock;
    }

    record Request(String platform, String label, String installation) {
        @Override public String toString() { return "Request[已隐藏名称和安装标识]"; }
    }
    record Code(String code) {
        @Override public String toString() { return "Code[已隐藏设备码]"; }
    }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Review(String platform, String label, long expiresAt, long serverTime, String registeredLabel) {
        @Override public String toString() { return "Review[已隐藏设备信息]"; }
    }
    record Poll(String ticket) {
        @Override public String toString() { return "Poll[已隐藏设备票据]"; }
    }
    record Profile(String nickname, String deviceLabel, String avatar, String expectedNickname, String expectedDeviceLabel,
                   String expectedAvatarRevision) {
        @Override public String toString() { return "Profile[已隐藏个人资料]"; }
    }

    private String installation(Request request) {
        if (request == null || request.platform() == null
                || !Set.of("windows", "macos", "linux", "android", "ios", "harmony").contains(request.platform())
                || request.installation() == null || !request.installation().matches("[a-zA-Z0-9_-]{20,80}")) {
            throw Problem.invalid();
        }
        return secrets.hash("install/" + request.platform(), request.installation());
    }

    Map<String, Object> start(Request request) {
        String install = installation(request);
        String code = secrets.readable(8);
        String ticket = secrets.token();
        db.update("INSERT INTO qlm_pairing(poll_hash,code_hash,install_hash,platform,label,expires_at)"
                        + " VALUES (?,?,?,?,?,?)",
                secrets.hash("ticket", ticket), secrets.hash("pair", code),
                install, request.platform(),
                Accounts.name(request.label()), clock.millis() + 300000);
        // 屏幕上的短码只能用于确认设备。取回令牌还须持有发起端独有的随机票据。
        return Map.of("ticket", ticket, "code", code.substring(0, 4) + "-" + code.substring(4),
                "expiresIn", 300, "interval", 4);
    }

    private String codeHash(String supplied) {
        if (supplied == null) throw Problem.invalid();
        String raw = supplied.strip();
        // 先核对原始字符，再做大小写转换，避免特殊 Unicode 字符展开成其他有效的设备码。
        if (!raw.matches("[A-HJ-NP-Za-hj-np-z2-9]{4}-?[A-HJ-NP-Za-hj-np-z2-9]{4}")) throw Problem.invalid();
        String code = raw.toUpperCase(Locale.ROOT).replace("-", "");
        return secrets.hash("pair", code);
    }

    Review review(Accounts.Session browser, String code) {
        accounts.fresh(browser);
        record Candidate(Review review, String install) {
            @Override public String toString() { return "Candidate[已隐藏安装摘要]"; }
        }
        long now = clock.millis();
        // 仅向当前登录账号返回它自己保存的设备名，其他账号使用同一安装实例也不能看到该备注。
        var list = db.query("SELECT p.platform,p.label,p.expires_at,p.install_hash,d.label "
                        + "FROM qlm_pairing p LEFT JOIN qlm_device d ON d.user_id=? AND d.install_hash=p.install_hash "
                        + "WHERE p.code_hash=? AND p.expires_at>? AND p.approved_by IS NULL",
                (r, i) -> new Candidate(new Review(r.getString(1), r.getString(2), r.getLong(3), now, r.getString(5)),
                        r.getString(4)), browser.user(), codeHash(code), now);
        if (list.isEmpty()) throw Problem.denied();
        Candidate candidate = list.getFirst();
        ensureCapacity(browser.user(), candidate.install());
        return candidate.review();
    }

    // 已批准但还未领取的请求也占一个名额，相同安装实例重新登录不重复占位。
    private void ensureCapacity(String user, String install) {
        long now = clock.millis();
        var reserved = db.query("SELECT install_hash FROM qlm_device WHERE user_id=? UNION "
                        + "SELECT p.install_hash FROM qlm_pairing p JOIN qlm_session s ON s.id=p.approved_by "
                        + "WHERE s.user_id=? AND s.expires_at>? AND p.expires_at>?",
                (r,i) -> r.getString(1), user, user, now, now);
        if (reserved.size() >= MAX_DEVICES && !reserved.contains(install)) throw limit();
    }

    private Problem limit() {
        return new Problem(409, "limit", "设备数量已达上限，请先移除不用的设备或取消待领取的授权");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void approve(Accounts.Session browser, String code) {
        accounts.confirm(browser, true);
        review(browser, code);
        if (db.update("UPDATE qlm_pairing SET approved_by=?,approved_at=? "
                + "WHERE code_hash=? AND expires_at>? AND approved_by IS NULL",
                browser.id(), clock.millis(), codeHash(code), clock.millis()) != 1) throw Problem.denied();
        accounts.event(browser.user(), "approved");
    }

    record ApprovalInfo(String id, String platform, String label, long approvedAt, long expiresAt) {
        @Override public String toString() { return "ApprovalInfo[已隐藏待领取的授权]"; }
    }
    record Approvals(List<ApprovalInfo> items, List<Long> reservedUntil) {
        @Override public String toString() { return "Approvals[已隐藏授权列表和到期时间]"; }
    }
    private record Grant(String ticketDigest, String session, String reservation, ApprovalInfo info) {
        @Override public String toString() { return "Grant[已隐藏授权摘要]"; }
    }

    private List<Grant> grants(String user) {
        long now = clock.millis();
        // 给网页提供独立的撤销编号，不能据此推断短码、领取票据或安装标识。
        return db.query("SELECT p.poll_hash,p.approved_by,p.platform,p.label,p.approved_at,p.expires_at,s.expires_at, "
                        + "CASE WHEN d.id IS NULL THEN p.install_hash ELSE NULL END "
                        + "FROM qlm_pairing p JOIN qlm_session s ON s.id=p.approved_by "
                        + "LEFT JOIN qlm_device d ON d.user_id=s.user_id AND d.install_hash=p.install_hash "
                        + "WHERE s.user_id=? AND s.expires_at>? AND p.expires_at>? "
                        + "ORDER BY p.approved_at DESC,p.poll_hash",
                (r,i) -> {
                    String digest = r.getString(1);
                    String id = secrets.hash("grant/" + user, digest).substring(0, 32);
                    var summary = new ApprovalInfo(id, r.getString(3), r.getString(4), r.getLong(5),
                            Math.min(r.getLong(6),r.getLong(7)));
                    return new Grant(digest, r.getString(2), r.getString(8), summary);
                }, user, now, now);
    }

    Approvals approvals(Accounts.Session s) {
        var active = grants(s.user());
        // 已登记的设备不重复占位。同一安装实例的多份待领取授权，在最后一份到期时释放名额。
        // 网页只得到这些到期时间，不需要安装标识，也不能由此关联另一账号的数据。
        var reservations = new HashMap<String, Long>();
        for (var grant : active) {
            if (grant.reservation() != null) {
                reservations.merge(grant.reservation(), grant.info().expiresAt(), Long::max);
            }
        }
        return new Approvals(active.stream().map(Grant::info).toList(), reservations.values().stream().sorted().toList());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void cancelApproval(Accounts.Session s, String id) {
        if (id == null || !id.matches("[a-f0-9]{32}")) throw Problem.invalid();
        accounts.confirm(s, false);
        var grant = grants(s.user()).stream().filter(row -> Secrets.matches(row.info().id(), id))
                .findFirst().orElseThrow(Problem::denied);
        if (db.update("DELETE FROM qlm_pairing WHERE poll_hash=? AND approved_by=?",
                grant.ticketDigest(), grant.session()) != 1) throw Problem.denied();
        accounts.event(s.user(), "cancel_approval");
    }

    private String ticketHash(String ticket) {
        if (ticket == null || !ticket.matches("[A-Za-z0-9_-]{43}")) throw Problem.invalid();
        return secrets.hash("ticket", ticket);
    }

    void cancel(String ticket) {
        db.update("DELETE FROM qlm_pairing WHERE poll_hash=?", ticketHash(ticket));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> poll(String ticket) {
        String hash = ticketHash(ticket);
        // 轮询先无锁查找候选会话。未批准时无需写锁，批准后按账号、会话、票据的顺序重新核对。
        record Approval(String session, String user) {
            @Override public String toString() { return "Approval[已隐藏会话和用户编号]"; }
        }
        var found = db.query("SELECT p.approved_by,s.user_id FROM qlm_pairing p "
                        + "LEFT JOIN qlm_session s ON p.approved_by=s.id AND s.device_id IS NULL AND s.expires_at>? "
                        + "WHERE p.poll_hash=? AND p.expires_at>?",
                (r,i) -> new Approval(r.getString(1), r.getString(2)), clock.millis(), hash, clock.millis());
        if (found.isEmpty()) throw Problem.denied();
        var approval = found.getFirst();
        if (approval.session() == null) return Map.of("status", "waiting");
        String user = approval.user();
        if (user == null) throw Problem.denied();
        accounts.lockUser(user);
        var session = db.query("SELECT id FROM qlm_session WHERE user_id=? AND id=? AND device_id IS NULL "
                        + "AND expires_at>? FOR UPDATE",
                (r,i) -> r.getString(1), user, approval.session(), clock.millis());
        if (session.isEmpty()) throw Problem.denied();
        record Pending(String install, String platform, String label) {
            @Override public String toString() { return "Pending[已隐藏待领取的设备信息]"; }
        }
        var rows = db.query("SELECT install_hash,platform,label FROM qlm_pairing "
                        + "WHERE poll_hash=? AND approved_by=? AND expires_at>? FOR UPDATE",
                (r,i) -> new Pending(r.getString(1), r.getString(2), r.getString(3)),
                hash, approval.session(), clock.millis());
        if (rows.isEmpty()) throw Problem.denied();
        Pending pending = rows.getFirst();
        db.update("DELETE FROM qlm_pairing WHERE poll_hash=?", hash);
        return grant(user, pending.install(), pending.platform(), pending.label());
    }

    String emailBinding(Request request) {
        // 客户端验证码只能由申请邮件的安装实例使用，不能转作网页登录凭据。
        return secrets.hash("device/email", installation(request));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> loginEmail(String email, Request request) {
        String user = accounts.findOrCreateUser("email", email);
        return loginDevice(user, request);
    }

    // 调用方须先在当前事务内锁定并核验账号。不同登录方式共用设备名额和首读确认逻辑。
    Map<String, Object> loginDevice(String user, Request request) {
        String install = installation(request);
        ensureCapacity(user, install);
        return grant(user, install, request.platform(), Accounts.name(request.label()));
    }

    private Map<String, Object> grant(String user, String install, String platform, String label) {
        var existing = db.query("SELECT id FROM qlm_device WHERE user_id=? AND install_hash=? FOR UPDATE",
                (r,i) -> r.getString(1), user, install);
        String device;
        if (existing.isEmpty()) {
            if (db.queryForObject("SELECT COUNT(*) FROM qlm_device WHERE user_id=?", Integer.class, user) >= MAX_DEVICES)
                throw limit();
            device = UUID.randomUUID().toString();
            db.update("INSERT INTO qlm_device(id,user_id,install_hash,label,platform,paired_at,seen_at) VALUES (?,?,?,?,?,?,?)",
                    device, user, install, label, platform, clock.millis(), clock.millis());
        } else {
            device = existing.getFirst();
            db.update("DELETE FROM qlm_session WHERE user_id=? AND device_id=?", user, device);
            db.update("UPDATE qlm_device SET seen_at=? WHERE id=?", clock.millis(), device);
        }
        String token = accounts.issue(user, "device", device);
        return Map.of("status", "accepted", "token", token, "expiresIn", Accounts.DEVICE_SECONDS,
                "confirmWithin", Accounts.RECEIPT_SECONDS);
    }

    // 比较时必须先锁账号，再锁本人的设备。使用 Java 精确比较，避免数据库的大小写和重音折叠规则。
    private String checkedLabel(Accounts.Session s, String id, String expectedLabel) {
        var labels = db.query("SELECT label FROM qlm_device WHERE user_id=? AND id=? FOR UPDATE",
                (r, i) -> r.getString(1), s.user(), id);
        if (labels.isEmpty()) throw Problem.denied();
        String current = labels.getFirst();
        if (expectedLabel != null && !expectedLabel.equals(current)) throw Problem.profileChanged();
        return current;
    }

    @Transactional
    public void rename(Accounts.Session s, String id, String label, String expectedLabel) {
        accounts.confirm(s, false);
        String current = checkedLabel(s, id, expectedLabel);
        String next = Accounts.name(label);
        if (next.equals(current)) return;
        if (db.update("UPDATE qlm_device SET label=? WHERE user_id=? AND id=?", next, s.user(), id) != 1)
            throw Problem.denied();
        accounts.event(s.user(), "rename_device");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> updateProfile(Accounts.Session session, Profile body) {
        String nickname = Accounts.name(body.nickname());
        String label = Accounts.name(body.deviceLabel());
        // 同一事务只修改本人的资料和本次登录设备。任一名称已变化都必须先重新读取。
        accounts.confirm(session, false);
        var before = accounts.summary(session);
        if (!before.get("nickname").equals(body.expectedNickname())
                || !before.get("deviceLabel").equals(body.expectedDeviceLabel())) throw Problem.profileChanged();
        if (!nickname.equals(body.expectedNickname())) accounts.rename(session, nickname, body.expectedNickname());
        if (!label.equals(body.expectedDeviceLabel())) rename(session, session.device(), label, body.expectedDeviceLabel());
        if (body.avatar() != null) {
            accounts.avatar(session, body.avatar(), body.expectedAvatarRevision());
        }
        return accounts.summary(session);
    }

    @Transactional
    public void remove(Accounts.Session s, String id, String expectedLabel, String expectedSessionId) {
        accounts.confirm(s, false);
        // 兼容只提交设备编号的旧客户端。新页面同时携带名称和会话，空串表示当时没有有效登录。
        if ((expectedLabel == null) != (expectedSessionId == null)) throw Problem.invalid();
        if (expectedSessionId != null) {
            checkedLabel(s, id, expectedLabel);
            var sessions = db.query("SELECT id FROM qlm_session WHERE user_id=? AND device_id=? AND expires_at>? FOR UPDATE",
                    (r, i) -> r.getString(1), s.user(), id, clock.millis());
            if (sessions.size() > 1 || !expectedSessionId.equals(sessions.isEmpty() ? "" : sessions.getFirst())) {
                throw Problem.profileChanged();
            }
        }
        // 移除设备时也取消本账号对同一安装实例已批准、尚未领取的登录请求。
        db.update("DELETE FROM qlm_pairing WHERE approved_by IN (SELECT id FROM qlm_session WHERE user_id=?) "
                + "AND install_hash=(SELECT install_hash FROM qlm_device WHERE user_id=? AND id=?)",
                s.user(), s.user(), id);
        if (db.update("DELETE FROM qlm_device WHERE user_id=? AND id=?", s.user(), id) != 1)
            throw Problem.denied();
        accounts.event(s.user(), "remove_device");
    }
}
