package cn.qianlimu.account;

import java.util.Map;
import java.util.function.Function;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class AccountPasswords {
    private final Accounts accounts;
    private final DeviceAuthorization devices;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final EmailCodes mail;
    private final Limits limits;
    private final Secrets secrets;

    AccountPasswords(Accounts accounts, DeviceAuthorization devices, JdbcTemplate db,
                     TransactionTemplate tx, EmailCodes mail, Limits limits, Secrets secrets) {
        this.accounts = accounts;
        this.devices = devices;
        this.db = db;
        this.tx = tx;
        this.mail = mail;
        this.limits = limits;
        this.secrets = secrets;
    }

    record Password(String currentPassword, String newPassword, String code) {
        @Override public String toString() { return "Password[已隐藏密码和验证码]"; }
    }
    record Empty() {}

    record RecoveryRequest(String email) {
        @Override public String toString() { return "RecoveryRequest[已隐藏找回邮箱]"; }
    }
    record RecoveryReceipt(int expiresIn, long retryAfter, String challenge) {
        @Override public String toString() { return "RecoveryReceipt[已隐藏找回凭证]"; }
    }
    record RecoveryReset(String email, String challenge, String code, String newPassword) {
        @Override public String toString() { return "RecoveryReset[已隐藏邮箱、找回凭证、验证码及密码]"; }
    }

    private record Credential(String user, String hash, long linkedAt) {
        @Override public String toString() { return "Credential[已隐藏验证资料]"; }
    }

    private static Problem incorrect() {
        return new Problem(400, "invalid_credentials", "邮箱或账号密码不正确");
    }

    private Credential credential(String address) {
        var rows = db.query("SELECT i.user_id,i.password_hash,i.linked_at FROM qlm_identity i JOIN qlm_user u ON u.id=i.user_id "
                + "WHERE i.provider='email' AND i.subject_key=? AND u.status='active'",
                (rs, n) -> new Credential(rs.getString(1), rs.getString(2), rs.getLong(3)), address);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    Map<String, Object> login(String email, String password, String ip, DeviceAuthorization.Request device) {
        return authenticate(email, password, ip, user -> devices.loginDevice(user, device));
    }

    String browserLogin(String email, String password, String ip, String previousToken) {
        return authenticate(email, password, ip, user -> {
            accounts.recordAgreement(user);
            return accounts.issueBrowserLogin(user, "password", previousToken);
        });
    }

    private <T> T authenticate(String email, String password, String ip, Function<String,T> issue) {
        limits.take("password/login/ip", ip, 40, 600);
        limits.take("password/login/address", email, 10, 600);
        Credential before = credential(email);
        if (!LoginPassword.matches(password, before == null ? null : before.hash())) throw incorrect();
        // 验证时不持有锁。签发前再核对账号、邮箱和摘要，防止旧密码在换绑、改密或停用后生效。
        return tx.execute(status -> {
            accounts.lockUser(before.user());
            if (!before.equals(credential(email))) throw incorrect();
            return issue.apply(before.user());
        });
    }

    private String boundEmail(Accounts.Session session) {
        String email = accounts.identity(session.user(), "email");
        if (email == null) throw new Problem(400, "email_required", "请先在账号中心绑定邮箱");
        if (!accounts.emailEnabled(email)) throw Problem.disabled();
        return email;
    }

    Map<String, Object> request(Accounts.Session session, String ip) {
        String email = boundEmail(session);
        mail.send(email, "password", session.id(), ip);
        return Map.of("expiresIn", 300, "retryAfter", mail.retryAfter(email));
    }

    private static void requirePassword(String password) {
        if (!LoginPassword.valid(password))
            throw new Problem(400, "invalid_password", "请设置 8 至 64 个字符的账号密码，不能全为空格或包含控制字符");
    }

    private String recoveryEmail(String input) {
        String email = mail.address(input);
        if (!accounts.emailEnabled(email)) throw Problem.disabled();
        return email;
    }

    private String recoveryBinding(String challenge, Credential state) {
        // 收件地址由验证码作用域限定。账号、绑定时间、当时的密码摘要任一变化都要求重新申请。
        // 未绑定或停用时使用一次性随机值，稍后注册或启用也无法恢复这次验证。
        String binding = state == null ? secrets.token() :
                state.user() + "\n" + state.linkedAt() + "\n" + java.util.Objects.toString(state.hash(), "");
        return secrets.hash("password/recovery", challenge + "\n" + binding);
    }

    RecoveryReceipt recover(RecoveryRequest request, String ip) {
        String email = recoveryEmail(request.email());
        String challenge = secrets.token();
        // 各种账号状态都经过相同的发信与限流流程，不能通过投递时延或错误响应判断是否注册。
        mail.send(email, "recovery", recoveryBinding(challenge, credential(email)), ip);
        return new RecoveryReceipt(300, Math.max(1, mail.retryAfter(email)), challenge);
    }

    Map<String, Boolean> reset(RecoveryReset request, String ip) {
        String email = recoveryEmail(request.email());
        requirePassword(request.newPassword());
        if (request.challenge() == null || !request.challenge().matches("[A-Za-z0-9_-]{43}")
                || request.code() == null || !request.code().matches("[0-9]{6}")) throw Problem.invalidCode();
        Credential before = credential(email);
        var proof = mail.checkRecovery(email, recoveryBinding(request.challenge(), before), request.code(), ip);
        if (before == null) throw Problem.invalidCode();
        String next = LoginPassword.create(request.newPassword());
        return tx.execute(status -> {
            // 先锁账号，再核对最新绑定和验证状态。账号注销、改密、换绑和重复提交均返回同一错误。
            if (db.query("SELECT id FROM qlm_user WHERE id=? AND status='active' FOR UPDATE",
                    (rs, i) -> rs.getString(1), before.user()).isEmpty()
                    || !before.equals(credential(email))) throw Problem.invalidCode();
            mail.consumeRecovery(proof);
            if (db.update("UPDATE qlm_identity SET password_hash=? WHERE user_id=? AND provider='email' AND subject_key=?",
                    next, before.user(), email) != 1) throw Problem.invalidCode();
            // 会话外键同时清理待领取授权、关联的微信验证及电脑在线状态，保留设备和电脑登记。
            db.update("DELETE FROM qlm_session WHERE user_id=?", before.user());
            accounts.event(before.user(), "change_password");
            return Map.of("reset", true);
        });
    }

    Map<String, Object> change(Accounts.Session session, Password body, String ip) {
        String current = body.currentPassword();
        String password = body.newPassword();
        String code = body.code();
        requirePassword(password);
        boolean byCode = code != null && !code.isEmpty();
        if (byCode == (current != null && !current.isEmpty())) throw Problem.invalid();
        String email = boundEmail(session);
        Credential before = credential(email);
        if (before == null || !session.user().equals(before.user())) throw Problem.unauthorized();
        limits.take("password/change", session.user(), 10, 600);
        if (byCode) {
            // 首次设置或忘记旧密码时需要独立验证。验证码只属于该邮箱和发起操作的会话。
            if (!code.matches("[0-9]{6}")) throw new Problem(400, "invalid_code", "请输入 6 位验证码");
            mail.verify(email, "password", session.id(), code, ip);
        } else if (!LoginPassword.matches(current, before.hash())) {
            throw incorrect();
        }
        String next = LoginPassword.create(password);
        return tx.execute(status -> {
            accounts.confirm(session, false);
            if (!before.equals(credential(email))) throw Problem.sessionChanged();
            if (db.update("UPDATE qlm_identity SET password_hash=? WHERE user_id=? AND provider='email' AND subject_key=?",
                    next, session.user(), email) != 1) throw Problem.sessionChanged();
            mail.discard(email);
            accounts.revoke(session, "others");
            accounts.event(session.user(), "change_password");
            return accounts.summary(session);
        });
    }
}
