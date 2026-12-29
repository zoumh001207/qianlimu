package cn.qianlimu.account;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import static java.nio.charset.StandardCharsets.US_ASCII;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
class ComputerDirectory {
    static final long LIVE_MS = 65000;
    private final JdbcTemplate db;
    private final Accounts accounts;
    private final Secrets secrets;
    private final SignalDirectory signal;
    private final Clock clock;

    ComputerDirectory(JdbcTemplate db, Accounts accounts, Secrets secrets, SignalDirectory signal, Clock clock) {
        this.db = db;
        this.accounts = accounts;
        this.secrets = secrets;
        this.signal = signal;
        this.clock = clock;
    }

    record Report(String id, String label, String state, String peer, String key, String signature) {
        @Override public String toString() { return "Report[已隐藏设备签名和身份]"; }
    }
    record Item(String id, String label, String platform, String state, long reportedAt, long validUntil,
                boolean self, boolean publishing) {
        @Override public String toString() { return "Item[已隐藏电脑资料]"; }
    }
    private record Host(String id, String device, String label, String platform, String state, String peer,
                        String keyHash, String proof, long last, String publisher, long expires) {
        @Override public String toString() { return "Host[已隐藏电脑资料]"; }
    }

    private void confirmClient(Accounts.Session s) {
        if (s.browser() || s.pendingReceipt()) throw Problem.forbidden();
        accounts.confirm(s, false);
    }

    private List<Host> hosts(String user) {
        return db.query("""
                SELECT c.id,d.id,c.label,d.platform,p.reported_state,p.peer_id,c.key_hash,p.proof_hash,
                       c.reported_at,s.id,s.expires_at
                FROM qlm_computer c JOIN qlm_device d ON d.id=c.device_id
                LEFT JOIN qlm_computer_status p ON p.computer_id=c.id
                LEFT JOIN qlm_session s ON s.id=p.publishing_session AND s.device_id=c.device_id
                     AND s.user_id=d.user_id AND s.receipt_pending=FALSE
                WHERE d.user_id=? ORDER BY c.joined_at,c.id
                """, (r,i) -> new Host(r.getString(1), r.getString(2), r.getString(3), r.getString(4),
                r.getString(5), r.getString(6), r.getString(7), r.getString(8), r.getLong(9), r.getString(10),
                r.getLong(11)), user);
    }

    private Host get(Accounts.Session s, String id) {
        return hosts(s.user()).stream().filter(h -> h.id().equals(id)).findFirst().orElseThrow(Problem::denied);
    }

    private static long validUntil(Host h) {
        return Math.min(h.expires(), h.last() + LIVE_MS);
    }

    private static boolean live(Host h, long now) {
        return h.last() <= now && now < validUntil(h);
    }

    private static boolean needsSignal(Host h, long now) {
        return "online".equals(h.state()) && h.proof() != null && live(h, now);
    }

    private Item item(Accounts.Session s, Host h, SignalDirectory.Snapshot snapshot, long now) {
        boolean self = h.device().equals(s.device());
        String state = h.state();
        if (!live(h, now)) {
            state = "offline";
        } else if ("online".equals(state)) {
            // 必须同时满足账号会话、客户端心跳、真实信令在线和身份一致四个条件。
            if (!snapshot.available() || h.proof() == null) state = "unverified";
            else if (!snapshot.verifies(h.proof())) state = "offline";
        }
        return new Item(h.id(), h.label(), h.platform(), state, h.last(), validUntil(h), self,
                self && s.id().equals(h.publisher()));
    }

    List<Item> list(Accounts.Session s) {
        return list(s, null);
    }

    private List<Item> list(Accounts.Session s, SignalDirectory.Snapshot verified) {
        var rows = hosts(s.user());
        long now = clock.millis();
        // 心跳和响应使用同一份核验结果。只含局域网、暂停或已离线电脑的列表无需读取信令文件。
        var snapshot = verified != null ? verified : rows.stream().anyMatch(h -> needsSignal(h, now))
                ? signal.read() : SignalDirectory.Snapshot.unavailable();
        return rows.stream().map(h -> item(s, h, snapshot, now)).toList();
    }

    private String context(Accounts.Session s) {
        var revision = db.queryForObject("SELECT join_revision FROM qlm_device WHERE user_id=? AND id=?",
                Long.class, s.user(), s.device());
        return secrets.hash("computer/report", s.id() + "/" + revision);
    }

    private Map<String,Object> directory(Accounts.Session s, SignalDirectory.Snapshot verified) {
        return Map.of("computers", list(s, verified), "context", context(s), "serverTime", clock.millis());
    }

    public Map<String,Object> read(Accounts.Session s) {
        confirmClient(s);
        return directory(s, null);
    }

    private void verify(Accounts.Session s, Report report, boolean join) {
        var state = report.state();
        if (state == null || !Set.of("online","lan","paused","connecting").contains(state)
                || report.peer() == null || report.id() == null
                || ("online".equals(state) ? !report.peer().matches("[1-9][0-9]{8}") : !report.peer().isEmpty())
                || !report.id().matches("([0-9a-f-]{36})?")
                || report.key() == null || !report.key().matches("[0-9a-f]{64}")
                || report.signature() == null || !report.signature().matches("[0-9a-f]{128}"))
            throw Problem.invalid();
        // 固定用途与字段集合。绑定当前会话和加入版本，撤回后旧签名不得再次加入。
        var transcript = String.join("\n", "qianlimu.computer.v1", context(s), join ? "join" : "beat",
                report.id(), state, report.peer(), report.key());
        try {
            var hex = HexFormat.of();
            var key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(
                    hex.parseHex("302a300506032b6570032100" + report.key())));
            var verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(key);
            verifier.update(transcript.getBytes(US_ASCII));
            if (!verifier.verify(hex.parseHex(report.signature()))) throw Problem.forbidden();
        } catch (GeneralSecurityException error) {
            throw Problem.forbidden();
        }
    }

    public Map<String,Object> publish(Accounts.Session s, Report report, boolean join) {
        confirmClient(s);
        var platform = db.queryForObject("SELECT platform FROM qlm_device WHERE user_id=? AND id=?",
                String.class, s.user(), s.device());
        if (!Set.of("windows", "macos", "linux").contains(platform)) throw Problem.forbidden();
        var rows = hosts(s.user());
        var existing = rows.stream().filter(h -> h.device().equals(s.device())).findFirst().orElse(null);
        if (existing == null && (!join || !"".equals(report.id()))) throw Problem.denied();
        if (existing != null && !existing.id().equals(report.id())) throw Problem.profileChanged();
        if (!join && (!s.id().equals(existing.publisher()) || report.label() != null)) throw Problem.forbidden();
        verify(s, report, join);
        var keyHash = secrets.hash("computer/key/" + s.user(), report.key());
        if (existing != null && !Secrets.matches(existing.keyHash(), keyHash)) throw Problem.forbidden();
        if (rows.stream().anyMatch(h -> !s.device().equals(h.device()) && h.keyHash().equals(keyHash)))
            throw new Problem(409, "computer_exists", "这台电脑已加入，请先移除原来的记录");
        long now = clock.millis();
        String peer = null, proof = null;
        SignalDirectory.Snapshot snapshot = null;
        if ("online".equals(report.state())) {
            String digest = SignalDirectory.digest(report.peer(), report.key());
            snapshot = signal.read();
            if (snapshot.verifies(digest)) {
                peer = report.peer();
                proof = digest;
            }
        }
        String id = existing == null ? UUID.randomUUID().toString() : existing.id();
        if (existing == null) {
            db.update("""
                    INSERT INTO qlm_computer(id,device_id,label,key_hash,joined_at,reported_at)
                    VALUES(?,?,?,?,?,?)
                    """, id, s.device(), Accounts.name(report.label()), keyHash, now, now);
        } else {
            db.update("UPDATE qlm_computer SET reported_at=? WHERE id=?", now, id);
        }
        if (join) {
            // 同一台电脑只有一个发布会话。重新加入时保留网页修改过的备注。
            db.update("DELETE FROM qlm_computer_status WHERE computer_id=?", id);
            db.update("""
                    INSERT INTO qlm_computer_status(computer_id,publishing_session,reported_state,peer_id,proof_hash)
                    VALUES(?,?,?,?,?)
                    """, id, s.id(), report.state(), peer, proof);
            bump(s.device());
            accounts.event(s.user(), "join_computer");
        } else {
            db.update("""
                    UPDATE qlm_computer_status SET reported_state=?,peer_id=?,proof_hash=?
                    WHERE computer_id=? AND publishing_session=?
                    """, report.state(), peer, proof, id, s.id());
        }
        return directory(s, snapshot);
    }

    private void bump(String device) {
        db.update("UPDATE qlm_device SET join_revision=join_revision+1 WHERE id=?", device);
    }

    public Map<String,String> resolve(Accounts.Session s, String id) {
        confirmClient(s);
        var selected = get(s, id);
        if (s.device().equals(selected.device())) throw Problem.forbidden();
        if (!needsSignal(selected, clock.millis()) || selected.peer() == null
                || !signal.read().verifies(selected.proof()))
            throw new Problem(409, "computer_offline", "当前无法确认电脑在线，请刷新后重试");
        // 识别码只在用户选择连接后返回给原生客户端，远控验证仍由两端完成。
        return Map.of("peer", selected.peer());
    }

    public void rename(Accounts.Session s, String id, String expected, String label) {
        accounts.confirm(s, false);
        var selected = get(s, id);
        if (!selected.label().equals(expected)) throw Problem.profileChanged();
        String next = Accounts.name(label);
        if (next.equals(selected.label())) return;
        db.update("UPDATE qlm_computer SET label=? WHERE id=?", next, selected.id());
        accounts.event(s.user(), "rename_computer");
    }

    public void leave(Accounts.Session s, String id, String expected) {
        if (s.browser()) accounts.confirm(s, false);
        else confirmClient(s);
        var selected = get(s, id);
        if (!s.browser() && !selected.device().equals(s.device())) throw Problem.forbidden();
        if (!selected.label().equals(expected)) throw Problem.profileChanged();
        db.update("DELETE FROM qlm_computer WHERE id=?", selected.id());
        bump(selected.device());
        accounts.event(s.user(), "leave_computer");
    }
}
