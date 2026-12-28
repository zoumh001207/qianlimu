package cn.qianlimu.account;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AccountRecords {
    private static final int PAGE_SIZE = 12;
    private static final int EXPORT_SIZE = 1000;
    private static final long RETENTION_MS = 30L * 86400000;
    private final JdbcTemplate db;
    private final Accounts accounts;
    private final Clock clock;
    private final DeviceAuthorization devices;
    private final ComputerDirectory computers;

    AccountRecords(JdbcTemplate db, Accounts accounts, Clock clock, DeviceAuthorization devices,
                   ComputerDirectory computers) {
        this.computers = computers;
        this.devices = devices;
        this.db = db;
        this.accounts = accounts;
        this.clock = clock;
    }

    private record Row(String id, String type, long at) {}
    record Entry(String type, long at) {}
    record Page(List<Entry> items, String cursor) {
        @Override public String toString() { return "Page[已隐藏活动记录和游标]"; }
    }
    record Device(String label, String platform, long pairedAt, long seenAt) {
        @Override public String toString() { return "Device[已隐藏登记名称]"; }
    }
    record Agreement(String revision, long acceptedAt) {}

    // 分类由服务端固定定义。客户端只选择分类名，不能指定数据库字段或表达式。
    private static String categoryFilter(String category) {
        return switch (category) {
            case "all" -> "";
            case "login" -> "AND event_type IN ('registered','login_email','login_wechat','login_device','login_password',"
                    + "'verify_email','verify_wechat','logout','revoke') ";
            case "devices" -> "AND event_type IN ('approved','cancel_approval','rename_device','remove_device',"
                    + "'join_computer','rename_computer','leave_computer') ";
            case "account" -> "AND event_type IN ('nickname','avatar','change_password','account_export','change_email','bind_email',"
                    + "'bind_wechat','unlink_email','unlink_wechat') ";
            default -> throw Problem.invalid();
        };
    }

    private Page page(String user, String cursor, int size, String category) {
        long since = clock.millis() - RETENTION_MS;
        String filter = categoryFilter(category);
        String select = "SELECT id,event_type,happened_at FROM qlm_event WHERE user_id=? AND happened_at>? " + filter;
        String order = "ORDER BY happened_at DESC,id DESC LIMIT ?";
        org.springframework.jdbc.core.RowMapper<Row> mapper =
                (r,i) -> new Row(r.getString(1), r.getString(2), r.getLong(3));
        List<Row> rows;
        if (cursor == null) {
            rows = db.query(select + order, mapper, user, since, size + 1);
        } else {
            // 时间精确到毫秒，同一毫秒内按编号继续翻页，新增记录不会挤走上一页末尾的记录。
            if (!cursor.matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")) throw Problem.invalid();
            // 只接受当前账号且属于所选范围的活动作为分页边界。
            var boundary = db.query("SELECT happened_at FROM qlm_event WHERE id=? AND user_id=? AND happened_at>? " + filter,
                    (r,i) -> r.getLong(1), cursor, user, since);
            if (boundary.isEmpty()) throw Problem.denied();
            long at = boundary.getFirst();
            rows = db.query(select + "AND (happened_at<? OR (happened_at=? AND id<?)) " + order,
                    mapper, user, since, at, at, cursor, size + 1);
        }
        String next = rows.size() > size ? rows.get(size - 1).id() : null;
        return new Page(rows.stream().limit(size).map(r -> new Entry(r.type(), r.at())).toList(), next);
    }

    Page activity(Accounts.Session s, String category, String cursor) {
        // 兼容只传游标的旧网页。显式选择分类时允许从该分类的第一页开始。
        if (category == null && cursor == null) throw Problem.invalid();
        return page(s.user(), cursor, PAGE_SIZE, category == null ? "all" : category);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> profile(Accounts.Session s) {
        Map<String, Object> result = accounts.profile(s);
        var grants = devices.approvals(s);
        result.put("computers", computers.list(s));
        result.put("approvals", grants.items());
        result.put("reservedUntil", grants.reservedUntil());
        var recent = page(s.user(), null, PAGE_SIZE, "all");
        result.put("events", recent.items());
        result.put("eventCursor", recent.cursor());
        return result;
    }

    @Transactional
    public Map<String, Object> snapshot(Accounts.Session s) {
        accounts.confirm(s, true);
        String user = s.user();
        var basics = accounts.summary(s);
        // 导出字段使用允许清单。会话编号、设备标识、微信身份及所有凭据都不进入下载内容。
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", 1);
        out.put("exportedAt", clock.millis());
        out.put("userId", basics.get("userId"));
        out.put("nickname", basics.get("nickname"));
        out.put("createdAt", basics.get("createdAt"));
        out.put("emailHint", Accounts.maskEmail(accounts.identity(user, "email")));
        out.put("wechatLinked", accounts.identity(user, "wechat") != null);
        out.put("agreements", db.query("SELECT revision,accepted_at FROM qlm_user_agreement "
                        + "WHERE user_id=? ORDER BY accepted_at,revision",
                (r,i) -> new Agreement(r.getString(1), r.getLong(2)), user));
        out.put("devices", db.query("SELECT label,platform,paired_at,seen_at FROM qlm_device "
                        + "WHERE user_id=? ORDER BY seen_at DESC,id",
                (r,i) -> new Device(r.getString(1), r.getString(2), r.getLong(3), r.getLong(4)), user));
        out.put("computers", db.query("SELECT c.label,d.platform,c.joined_at,c.reported_at FROM qlm_computer c "
                        + "JOIN qlm_device d ON d.id=c.device_id WHERE d.user_id=? ORDER BY c.joined_at,c.id",
                (r,i) -> Map.of("label", r.getString(1), "platform", r.getString(2),
                        "joinedAt", r.getLong(3), "reportedAt", r.getLong(4)), user));
        var history = page(user, null, EXPORT_SIZE, "all");
        out.put("events", history.items());
        out.put("eventsTruncated", history.cursor() != null);
        accounts.event(user, "account_export");
        return out;
    }
}
