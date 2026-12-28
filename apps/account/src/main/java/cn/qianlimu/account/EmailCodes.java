package cn.qianlimu.account;

import java.time.Clock;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class EmailCodes {
    private static final Limits.Window MINUTE = new Limits.Window("send/minute", 1, 60);
    private static final Limits.Window HOUR = new Limits.Window("send/hour", 6, 3600);
    private static final Pattern ADDRESS = Pattern.compile(
            "^[a-z0-9_+%-]+(?:\\.[a-z0-9_+%-]+)*@(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$");
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Limits limits;
    private final AccountSettings settings;
    private final MailDelivery mail;
    private final Secrets secrets;
    private final Clock clock;

    EmailCodes(JdbcTemplate db, TransactionTemplate tx, Limits limits, AccountSettings settings,
               MailDelivery mail, Secrets secrets, Clock clock) {
        this.db = db;
        this.tx = tx;
        this.limits = limits;
        this.settings = settings;
        this.mail = mail;
        this.secrets = secrets;
        this.clock = clock;
    }

    static boolean reserved(String email) {
        return email.endsWith(".test") || email.endsWith(".invalid") ||
                email.endsWith(".example") || email.endsWith(".localhost");
    }

    String address(String supplied) {
        if (supplied == null) throw Problem.invalid();
        String email = supplied.strip().toLowerCase(Locale.ROOT);
        if (supplied.chars().anyMatch(Character::isISOControl) || email.length() > 254 || email.indexOf('@') > 64 || !ADDRESS.matcher(email).matches()) {
            throw new Problem(400, "invalid_email", "请输入有效的邮箱地址");
        }
        if (settings.delivery().equals("outbox")) {
            if (!email.endsWith("@qianlimu.test")) throw new Problem(400, "test_only", "演示环境仅接收 @qianlimu.test 测试邮箱");
        } else if (reserved(email)) {
            throw new Problem(400, "invalid_email", "请使用真实可收信的邮箱地址");
        } else if (settings.qqOnly() && !email.endsWith("@qq.com")) {
            throw new Problem(400, "qq_only", "请输入以 @qq.com 结尾的 QQ 邮箱");
        }
        return email;
    }

    // 每个收件地址只有一个有效验证码。重新发送、切换用途或撤销绑定都会使旧验证失效。
    private String scope(String email) { return secrets.hash("mail/recipient", email); }

    private String proof(String scope, String purpose, String sessionId, String code) {
        return secrets.hash("proof/" + purpose + "/" + sessionId + "/" + scope, code);
    }

    void discard(String email) {
        if (email != null) db.update("DELETE FROM qlm_email_code WHERE scope_hash=?", scope(email));
    }

    long retryAfter(String email) {
        return limits.retryAfter(email, MINUTE, HOUR);
    }

    void send(String email, String purpose, String sessionId, String ip) {
        if (settings.delivery().equals("disabled")) throw Problem.disabled();
        limits.take("send/ip", ip, 30, 3600);
        try {
            limits.takeTogether(MINUTE, HOUR, email);
        } catch (Problem limited) {
            if (limited.status != 429) throw limited;
            // 等计数事务回滚后再读取两个窗口，避免把本次被拒的申请算入等待时间。
            throw new Problem(429, limited.error, limited.getMessage(), Math.max(limited.retry, retryAfter(email)));
        }
        String scope = scope(email);
        String code = secrets.emailCode();
        String hash = proof(scope, purpose, sessionId, code);
        long end = clock.millis() + 300000;
        // 先持久化再投递，避免用长时间的 SMTP 操作占用数据库事务。
        db.update("INSERT INTO qlm_email_code(scope_hash,code_hash,attempts,expires_at) VALUES (?,?,0,?) "
                + "ON DUPLICATE KEY UPDATE code_hash=?,attempts=0,expires_at=?", scope, hash, end, hash, end);
        try {
            mail.deliver(email, code, purpose);
        } catch (RuntimeException error) {
            db.update("DELETE FROM qlm_email_code WHERE scope_hash=? AND code_hash=?", scope, hash);
            if (error instanceof Problem failure && "mail_failed".equals(failure.error)) {
                throw new Problem(503, "mail_failed", "本次验证码未能投递，请稍后重新获取。", retryAfter(email));
            }
            throw error;
        }
    }

    record Change(String current, String next, String binding) {
        @Override public String toString() { return "Change[已隐藏两个邮箱]"; }
    }

    Change change(String current, String target, String sessionId) {
        String next = address(target);
        if (next.equals(current)) throw new Problem(400, "same_email", "请输入与原邮箱不同的新邮箱");
        // 两端验证码同时绑定申请会话、原地址和目标地址，改动任一地址都需要重新申请。
        String binding = secrets.hash("mail/change", sessionId + "\n" + current + "\n" + next);
        return new Change(current, next, binding);
    }

    void verifyChange(Change change, String oldCode, String newCode, String ip) {
        checkRequest(ip, oldCode, newCode);
        var current = expected(change.current(), "change_old", change.binding(), oldCode);
        var next = expected(change.next(), "change_new", change.binding(), newCode);
        validate(true, current, next);
    }

    void verify(String email, String purpose, String sessionId, String code, String ip) {
        checkRequest(ip, code);
        validate(true, expected(email, purpose, sessionId, code));
    }

    // 先核对找回验证码并累计失败次数，避免未通过验证的请求触发密码慢哈希。
    // 成功时仍保留原码，待更新凭据的事务取得账号锁后再原子消费。
    Expected checkRecovery(String email, String binding, String code, String ip) {
        checkRequest(ip, code);
        var proof = expected(email, "recovery", binding, code);
        validate(false, proof);
        return proof;
    }

    void consumeRecovery(Expected proof) {
        if (db.update("DELETE FROM qlm_email_code WHERE scope_hash=? AND code_hash=? AND attempts<5 AND expires_at>?",
                proof.scope(), proof.hash(), clock.millis()) != 1) throw Problem.invalidCode();
    }

    private void checkRequest(String ip, String... codes) {
        if (settings.delivery().equals("disabled")) throw Problem.disabled();
        limits.take("check/ip", ip, 75, 600);
        for (String code : codes) {
            if (code == null || !code.matches("[0-9]{6}")) throw Problem.invalid();
        }
    }

    record Expected(String scope, String hash) {
        @Override public String toString() { return "Expected[已隐藏验证码摘要]"; }
    }
    private record Saved(String hash, int attempts, long end) {
        @Override public String toString() { return "Saved[已隐藏验证码摘要]"; }
    }

    private Expected expected(String email, String purpose, String sessionId, String code) {
        String scope = scope(email);
        return new Expected(scope, proof(scope, purpose, sessionId, code));
    }

    private void validate(boolean consume, Expected... checks) {
        // 在同一事务按固定顺序锁住原邮箱和新邮箱。全部通过后一起消费，只扣减不匹配项的次数。
        // 尝试次数先于错误响应提交，换绑失败时不会提前消费另一端正确的验证码。
        java.util.Arrays.sort(checks, java.util.Comparator.comparing(Expected::scope));
        boolean valid = Boolean.TRUE.equals(tx.execute(status -> {
            Saved[] found = new Saved[checks.length];
            for (int i = 0; i < checks.length; i++) {
                var rows = db.query("SELECT code_hash,attempts,expires_at FROM qlm_email_code WHERE scope_hash=? FOR UPDATE",
                        (rs, n) -> new Saved(rs.getString(1), rs.getInt(2), rs.getLong(3)), checks[i].scope());
                if (!rows.isEmpty()) found[i] = rows.getFirst();
            }
            long now = clock.millis();
            boolean accepted = true;
            for (int i = 0; i < checks.length; i++) {
                Expected check = checks[i];
                Saved saved = found[i];
                if (saved == null) {
                    accepted = false;
                    continue;
                }
                if (saved.end() > now && saved.attempts() < 5 && Secrets.matches(saved.hash(), check.hash())) continue;
                accepted = false;
                if (saved.attempts() >= 4 || saved.end() <= now) {
                    db.update("DELETE FROM qlm_email_code WHERE scope_hash=?", check.scope());
                } else {
                    db.update("UPDATE qlm_email_code SET attempts=attempts+1 WHERE scope_hash=?", check.scope());
                }
            }
            if (accepted && consume) for (Expected check : checks) {
                db.update("DELETE FROM qlm_email_code WHERE scope_hash=?", check.scope());
            }
            return accepted;
        }));
        if (!valid) throw Problem.invalidCode();
    }
}
