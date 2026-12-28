package cn.qianlimu.account;

import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.concurrent.Semaphore;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

// 账号登录专用。保留格式和成本标记，凭据不进入会话、日志、资料或导出内容。
final class LoginPassword {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int COST = 600_000;
    private static final String PREFIX = "pbkdf2-sha256$" + COST + "$";
    private static final Semaphore SLOTS = new Semaphore(4);

    private LoginPassword() {}

    static boolean valid(String value) {
        if (value == null || value.isBlank()) return false;
        int count = value.codePointCount(0, value.length());
        return count >= 8 && count <= 64 && value.codePoints().noneMatch(c ->
                Character.isISOControl(c) || Character.getType(c) == Character.SURROGATE);
    }

    static String create(String password) {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        return encode(password, salt);
    }

    static boolean matches(String password, String stored) {
        if (!valid(password)) return false;
        // 未注册和未设密码的邮箱也执行同等工作，且不可能通过占位计算登录。
        byte[] salt = new byte[16];
        if (stored != null && stored.startsWith(PREFIX) && stored.length() == PREFIX.length() + 97) {
            salt = HexFormat.of().parseHex(stored, PREFIX.length(), PREFIX.length() + 32);
        }
        return Secrets.matches(encode(password, salt), stored);
    }

    private static String encode(String password, byte[] salt) {
        // 慢哈希在事务和数据库连接之外计算，限制并发，保留普通账号请求的处理能力。
        if (!SLOTS.tryAcquire()) throw new Problem(429, "slow_down", "请稍后重试", 2);
        try {
            char[] chars = password.toCharArray();
            PBEKeySpec spec = new PBEKeySpec(chars, salt, COST, 256);
            Arrays.fill(chars, '\0');
            try {
                byte[] hash = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
                return PREFIX + HexFormat.of().formatHex(salt) + "$" + HexFormat.of().formatHex(hash);
            } finally {
                spec.clearPassword();
            }
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("无法计算账号密码摘要", e);
        } finally {
            SLOTS.release();
        }
    }
}
