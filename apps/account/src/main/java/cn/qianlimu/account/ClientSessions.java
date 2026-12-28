package cn.qianlimu.account;

import java.time.Clock;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

// 原生端只管理已确认的客户端登录。网页会话、待领取授权和设备登记仍由网页管理。
@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
class ClientSessions {
    private final Accounts accounts;
    private final JdbcTemplate db;
    private final Clock clock;

    ClientSessions(Accounts accounts, JdbcTemplate db, Clock clock) {
        this.accounts = accounts;
        this.db = db;
        this.clock = clock;
    }

    record Entry(String id, String label, String platform, boolean current, long seenAt) {
        @Override public String toString() { return "Entry[已隐藏登录设备资料]"; }
    }
    record Listing(long serverTime, List<Entry> sessions) {
        @Override public String toString() { return "Listing[已隐藏登录设备列表]"; }
    }
    record Revoke(String id, String expectedLabel) {
        @Override public String toString() { return "Revoke[已隐藏目标会话与名称]"; }
    }

    private void confirm(Accounts.Session caller) {
        if (caller.browser() || caller.pendingReceipt()) throw Problem.forbidden();
        accounts.confirm(caller, false);
    }

    private Listing snapshot(Accounts.Session caller) {
        long now = clock.millis();
        // 最近访问时间由并发的鉴权请求单独更新，不能把本次快照之后的时间返回给客户端。
        var rows = db.query("""
                SELECT s.id,d.label,d.platform,s.seen_at
                FROM qlm_session s JOIN qlm_device d ON d.id=s.device_id AND d.user_id=s.user_id
                WHERE s.user_id=? AND s.login_method='device' AND s.receipt_pending=FALSE AND s.expires_at>?
                ORDER BY CASE WHEN s.id=? THEN 0 ELSE 1 END,s.seen_at DESC,s.id
                """, (rs, i) -> new Entry(rs.getString(1), rs.getString(2), rs.getString(3),
                caller.id().equals(rs.getString(1)), Math.clamp(rs.getLong(4), 1L, now)),
                caller.user(), now, caller.id());
        if (rows.isEmpty() || !rows.getFirst().current()) throw Problem.unauthorized();
        return new Listing(now, rows);
    }

    public Listing list(Accounts.Session caller) {
        confirm(caller);
        return snapshot(caller);
    }

    public Listing revoke(Accounts.Session caller, Revoke target) {
        confirm(caller);
        String id = target.id();
        if (id == null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
                || caller.id().equals(id) || target.expectedLabel() == null || target.expectedLabel().isBlank()) {
            throw Problem.invalid();
        }
        // 在账号锁内核对原会话和原名称。重新登录会换会话编号，不能根据设备名或登记编号追到新登录。
        var labels = db.query("""
                SELECT d.label FROM qlm_session s JOIN qlm_device d ON d.id=s.device_id AND d.user_id=s.user_id
                WHERE s.user_id=? AND s.id=? AND s.device_id<>? AND s.login_method='device'
                    AND s.receipt_pending=FALSE AND s.expires_at>? FOR UPDATE
                """, (rs, i) -> rs.getString(1), caller.user(), id, caller.device(), clock.millis());
        // 使用精确字符比较，不受数据库大小写折叠影响。目标不可用时统一要求刷新。
        if (labels.isEmpty() || !labels.getFirst().equals(target.expectedLabel())) throw Problem.profileChanged();
        if (db.update("""
                DELETE FROM qlm_session WHERE user_id=? AND id=? AND device_id<>?
                    AND login_method='device' AND receipt_pending=FALSE AND expires_at>?
                """, caller.user(), id, caller.device(), clock.millis()) != 1) throw Problem.profileChanged();
        accounts.event(caller.user(), "revoke");
        return snapshot(caller);
    }
}
