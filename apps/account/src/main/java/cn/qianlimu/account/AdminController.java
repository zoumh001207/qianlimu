package cn.qianlimu.account;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/**
 * 运营管理端 API。管理员身份 = 已登录账号绑定的邮箱在 QLM_ADMIN_EMAILS 白名单内，
 * 复用账号中心的浏览器会话 Cookie，不另设管理员密码。
 */
@RestController
@RequestMapping("/api/v1/admin")
class AdminController {
    private final Accounts accounts;
    private final AccountSettings settings;
    private final WebAccess access;
    private final JdbcTemplate db;
    private final Clock clock;

    AdminController(Accounts accounts, AccountSettings settings, WebAccess access, JdbcTemplate db, Clock clock) {
        this.accounts = accounts;
        this.settings = settings;
        this.access = access;
        this.db = db;
        this.clock = clock;
    }

    record StatusChange(String status) {}
    record Rename(String nickname) {}

    private Accounts.Session admin(HttpServletRequest req) {
        var session = access.browser(req);
        // 账号密码登录不能直接获取管理权限，需先验证已绑定的邮箱或微信。
        if ("password".equals(session.method()) || !settings.isAdminEmail(accounts.identity(session.user(), "email")))
            throw new Problem(403, "not_admin", "当前账号不是管理员");
        return session;
    }

    private long count(String sql, Object... args) {
        Long value = db.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    @GetMapping("/me")
    Map<String, Object> me(HttpServletRequest req) {
        var session = admin(req);
        return Map.of("email", accounts.identity(session.user(), "email"));
    }

    @GetMapping("/stats")
    Map<String, Object> stats(HttpServletRequest req) {
        admin(req);
        long now = clock.millis();
        var result = new LinkedHashMap<String, Object>();
        result.put("users", count("SELECT COUNT(*) FROM qlm_user"));
        result.put("usersToday", count("SELECT COUNT(*) FROM qlm_user WHERE created_at>=?", now - 86400000L));
        result.put("usersWeek", count("SELECT COUNT(*) FROM qlm_user WHERE created_at>=?", now - 7 * 86400000L));
        result.put("disabled", count("SELECT COUNT(*) FROM qlm_user WHERE status<>'active'"));
        result.put("devices", count("SELECT COUNT(*) FROM qlm_device"));
        result.put("computers", count("SELECT COUNT(*) FROM qlm_computer"));
        result.put("sessions", count("SELECT COUNT(*) FROM qlm_session WHERE expires_at>?", now));
        return result;
    }

    @GetMapping("/users")
    Map<String, Object> users(HttpServletRequest req,
                              @RequestParam(defaultValue = "") String q,
                              @RequestParam(defaultValue = "") String status,
                              @RequestParam(defaultValue = "0") int page,
                              @RequestParam(defaultValue = "20") int size) {
        admin(req);
        if (!status.isBlank() && !"active".equals(status) && !"disabled".equals(status))
            throw new Problem(400, "bad_status", "状态只能是 active 或 disabled");
        int pageSize = Math.min(Math.max(size, 1), 100);
        int offset = Math.max(page, 0) * pageSize;
        String like = "%" + q.trim() + "%";
        var clauses = new ArrayList<String>();
        var values = new ArrayList<Object>();
        if (!q.isBlank()) {
            clauses.add("(u.nickname LIKE ? OR u.public_id LIKE ? OR i.subject_key LIKE ?)");
            values.add(like);
            values.add(like);
            values.add(like);
        }
        if (!status.isBlank()) {
            clauses.add("active".equals(status) ? "u.status='active'" : "u.status<>'active'");
        }
        String where = clauses.isEmpty() ? "" : " WHERE " + String.join(" AND ", clauses);
        Object[] filter = values.toArray();
        long total = count("SELECT COUNT(DISTINCT u.id) FROM qlm_user u "
                + "LEFT JOIN qlm_identity i ON i.user_id=u.id AND i.provider='email'" + where, filter);
        var args = new ArrayList<>(List.of(filter));
        args.add(pageSize);
        args.add(offset);
        var rows = db.query(
                "SELECT u.id,u.public_id,u.nickname,u.status,u.created_at,i.subject_key AS email,"
                        + "(SELECT COUNT(*) FROM qlm_device d WHERE d.user_id=u.id) AS devices,"
                        + "(SELECT COUNT(*) FROM qlm_computer c JOIN qlm_device cd ON cd.id=c.device_id WHERE cd.user_id=u.id) AS computers,"
                        + "(SELECT COUNT(*) FROM qlm_session s WHERE s.user_id=u.id AND s.expires_at>?) AS sessions,"
                        + "(SELECT MAX(happened_at) FROM qlm_event e WHERE e.user_id=u.id) AS last_event "
                        + "FROM qlm_user u LEFT JOIN qlm_identity i ON i.user_id=u.id AND i.provider='email'"
                        + where + " GROUP BY u.id,u.public_id,u.nickname,u.status,u.created_at,i.subject_key"
                        + " ORDER BY u.created_at DESC LIMIT ? OFFSET ?",
                (rs, i) -> {
                    var row = new LinkedHashMap<String, Object>();
                    row.put("id", rs.getString("id"));
                    row.put("publicId", rs.getString("public_id"));
                    row.put("nickname", rs.getString("nickname"));
                    row.put("status", rs.getString("status"));
                    row.put("createdAt", rs.getLong("created_at"));
                    row.put("email", rs.getString("email"));
                    row.put("devices", rs.getLong("devices"));
                    row.put("computers", rs.getLong("computers"));
                    row.put("sessions", rs.getLong("sessions"));
                    long last = rs.getLong("last_event");
                    row.put("lastEventAt", rs.wasNull() ? null : last);
                    return row;
                }, prepend(clock.millis(), args));
        return Map.of("total", total, "page", Math.max(page, 0), "size", pageSize, "users", rows);
    }

    private static Object[] prepend(Object first, List<Object> rest) {
        var all = new ArrayList<>();
        all.add(first);
        all.addAll(rest);
        return all.toArray();
    }

    @GetMapping("/users/{id}")
    Map<String, Object> user(HttpServletRequest req, @PathVariable String id) {
        admin(req);
        var users = db.query("SELECT * FROM qlm_user WHERE id=?", (rs, i) -> {
            var row = new LinkedHashMap<String, Object>();
            row.put("id", rs.getString("id"));
            row.put("publicId", rs.getString("public_id"));
            row.put("nickname", rs.getString("nickname"));
            row.put("status", rs.getString("status"));
            row.put("createdAt", rs.getLong("created_at"));
            return row;
        }, id);
        if (users.isEmpty()) throw new Problem(404, "not_found", "用户不存在");
        var result = users.getFirst();
        result.put("identities", db.query(
                "SELECT provider,subject_key,linked_at FROM qlm_identity WHERE user_id=? ORDER BY provider",
                (rs, i) -> Map.of("provider", rs.getString(1),
                        "subject", "email".equals(rs.getString(1)) ? rs.getString(2) : "已绑定",
                        "linkedAt", rs.getLong(3)), id));
        result.put("devices", db.query(
                "SELECT id,label,platform,paired_at,seen_at FROM qlm_device WHERE user_id=? ORDER BY seen_at DESC",
                (rs, i) -> Map.of("id", rs.getString(1), "label", rs.getString(2), "platform", rs.getString(3),
                        "pairedAt", rs.getLong(4), "seenAt", rs.getLong(5)), id));
        result.put("computers", db.query(
                "SELECT c.id,c.label,d.platform,c.joined_at FROM qlm_computer c "
                        + "JOIN qlm_device d ON d.id=c.device_id WHERE d.user_id=? ORDER BY c.joined_at DESC",
                (rs, i) -> Map.of("id", rs.getString(1), "label", rs.getString(2), "platform", rs.getString(3),
                        "createdAt", rs.getLong(4)), id));
        result.put("events", db.query(
                "SELECT event_type,happened_at FROM qlm_event WHERE user_id=? ORDER BY happened_at DESC LIMIT 50",
                (rs, i) -> Map.of("type", rs.getString(1), "at", rs.getLong(2)), id));
        return result;
    }

    @PostMapping("/users/{id}/status")
    @Transactional
    Map<String, Object> status(HttpServletRequest req, @PathVariable String id, @RequestBody StatusChange body) {
        var session = admin(req);
        if (!"active".equals(body.status()) && !"disabled".equals(body.status()))
            throw new Problem(400, "bad_status", "状态只能是 active 或 disabled");
        if (id.equals(session.user()) && "disabled".equals(body.status()))
            throw new Problem(400, "self", "不能停用自己的管理员账号");
        accounts.lockUser(id);
        db.update("UPDATE qlm_user SET status=? WHERE id=?", body.status(), id);
        if ("disabled".equals(body.status())) db.update("DELETE FROM qlm_session WHERE user_id=?", id);
        accounts.event(id, "admin_" + body.status());
        return Map.of("ok", true, "status", body.status());
    }

    @PostMapping("/users/{id}/revoke-sessions")
    @Transactional
    Map<String, Object> revoke(HttpServletRequest req, @PathVariable String id) {
        admin(req);
        accounts.lockUser(id);
        int removed = db.update("DELETE FROM qlm_session WHERE user_id=?", id);
        accounts.event(id, "admin_revoke_sessions");
        return Map.of("ok", true, "removed", removed);
    }

    @PostMapping("/users/{id}/rename")
    @Transactional
    Map<String, Object> rename(HttpServletRequest req, @PathVariable String id, @RequestBody Rename body) {
        admin(req);
        String nickname = body.nickname() == null ? "" : body.nickname().trim();
        if (nickname.isEmpty() || nickname.length() > 96)
            throw new Problem(400, "bad_nickname", "昵称长度需在 1-96 之间");
        accounts.lockUser(id);
        db.update("UPDATE qlm_user SET nickname=? WHERE id=?", nickname, id);
        accounts.event(id, "admin_rename");
        return Map.of("ok", true, "nickname", nickname);
    }

    @DeleteMapping("/users/{id}")
    @Transactional
    Map<String, Object> delete(HttpServletRequest req, @PathVariable String id) {
        return remove(req, id);
    }

    @PostMapping("/users/{id}/delete")
    @Transactional
    Map<String, Object> deleteByPost(HttpServletRequest req, @PathVariable String id) {
        return remove(req, id);
    }

    private Map<String, Object> remove(HttpServletRequest req, String id) {
        var session = admin(req);
        if (id.equals(session.user())) throw new Problem(400, "self", "不能删除自己的管理员账号");
        accounts.lockUser(id);
        db.update("DELETE FROM qlm_user WHERE id=?", id);
        return Map.of("ok", true);
    }
}
