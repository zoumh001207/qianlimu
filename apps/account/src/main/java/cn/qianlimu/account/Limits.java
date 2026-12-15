package cn.qianlimu.account;

import java.time.Clock;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class Limits {
    private final JdbcTemplate db;
    private final Secrets secrets;
    private final Clock clock;

    Limits(JdbcTemplate db, Secrets secrets, Clock clock) {
        this.db = db;
        this.secrets = secrets;
        this.clock = clock;
    }

    record Window(String scope, int maximum, int seconds) {}

    private String bucket(String scope, String value) {
        return secrets.hash("limit/" + scope, value);
    }

    // 一次按主键查询两个发送窗口。只读取已经达到上限的窗口，查看资料不能创建或延长限流。
    long retryAfter(String value, Window first, Window second) {
        Long deadline = db.queryForObject("SELECT MAX(resets_at) FROM qlm_limit "
                + "WHERE (bucket_hash=? AND hits>=?) OR (bucket_hash=? AND hits>=?)", Long.class,
                bucket(first.scope(), value), first.maximum(), bucket(second.scope(), value), second.maximum());
        if (deadline == null) return 0;
        long seconds = (deadline - clock.millis() + 999) / 1000;
        return Math.min(Math.max(first.seconds(), second.seconds()), Math.max(0, seconds));
    }

    // 同一收件人的两个窗口一并提交。小时额度用尽时，不消耗或延长下一次的分钟间隔。
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void takeTogether(Window first, Window second, String value) {
        increment(first.scope(), value, first.maximum(), first.seconds());
        increment(second.scope(), value, second.maximum(), second.seconds());
    }

    // 独立提交计数。外层业务拒绝、验证码失败或并发请求不能使限流失效。
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void take(String scope, String value, int count, int seconds) {
        increment(scope, value, count, seconds);
    }

    private void increment(String scope, String value, int count, int seconds) {
        String key = bucket(scope, value);
        long now = clock.millis();
        long reset = now + seconds * 1000L;
        db.update("INSERT INTO qlm_limit(bucket_hash,hits,resets_at) VALUES (?,0,?) "
                + "ON DUPLICATE KEY UPDATE hits=hits", key, reset);
        long[] row = db.queryForObject("SELECT hits,resets_at FROM qlm_limit WHERE bucket_hash=? FOR UPDATE",
                (rs, i) -> new long[]{rs.getLong(1), rs.getLong(2)}, key);
        if (row[1] <= now) {
            db.update("UPDATE qlm_limit SET hits=1,resets_at=? WHERE bucket_hash=?", reset, key);
        } else if (row[0] < count) {
            db.update("UPDATE qlm_limit SET hits=hits+1 WHERE bucket_hash=?", key);
        } else {
            throw new Problem(429, "slow_down", "请求过于频繁，请稍后再试", (row[1] - now + 999) / 1000);
        }
    }

    @Scheduled(fixedDelay = 300000, initialDelay = 30000)
    public void clean() {
        long now = clock.millis();
        for (String table : List.of("qlm_email_code", "qlm_pairing", "qlm_wechat_flow", "qlm_session")) {
            db.update("DELETE FROM " + table + " WHERE expires_at<=?", now);
        }
        db.update("DELETE FROM qlm_limit WHERE resets_at<=?", now);
        db.update("DELETE FROM qlm_event WHERE happened_at<=?", now - 30L * 86400000);
    }
}
