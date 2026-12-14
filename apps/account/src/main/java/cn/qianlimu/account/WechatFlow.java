package cn.qianlimu.account;

import java.time.Clock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class WechatFlow {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Accounts accounts;
    private final AccountSettings settings;
    private final Secrets secrets;
    private final WechatProvider provider;
    private final Clock clock;

    WechatFlow(JdbcTemplate db, TransactionTemplate tx, Accounts accounts, AccountSettings settings,
               Secrets secrets, WechatProvider provider, Clock clock) {
        this.db = db;
        this.tx = tx;
        this.accounts = accounts;
        this.settings = settings;
        this.secrets = secrets;
        this.provider = provider;
        this.clock = clock;
    }

    record Start(String url, String cookie) {
        @Override public String toString() { return "Start[已隐藏授权网址和临时凭据]"; }
    }
    enum Outcome {
        LOGIN("wechat-ok"), BIND("wechat-bound"), VERIFY("wechat-verified"),
        LOGIN_CANCELLED("wechat-login-cancelled"), BIND_CANCELLED("wechat-bind-cancelled"),
        VERIFY_CANCELLED("wechat-verify-cancelled");

        final String route;
        Outcome(String route) { this.route = route; }
    }
    record Result(String token, Outcome outcome) {
        @Override public String toString() { return "Result[已隐藏登录凭据]"; }
    }
    private record Flow(String session, boolean verify) {
        @Override public String toString() { return "Flow[已隐藏会话编号]"; }
    }

    Start begin(Accounts.Session bind, boolean verify) {
        if (!settings.wechat()) throw Problem.disabled();
        if (verify) {
            if (bind == null || accounts.identity(bind.user(), "wechat") == null) throw Problem.forbidden();
        } else if (bind != null) accounts.fresh(bind);
        String state = secrets.token();
        String cookie = secrets.token();
        String url = provider.authorizationUrl(state);
        db.update("INSERT INTO qlm_wechat_flow(state_hash,browser_hash,bind_session,expires_at,verify_session) "
                        + "VALUES (?,?,?,?,?)",
                secrets.hash("wx-state", state), secrets.hash("wx-cookie", cookie),
                bind == null ? null : bind.id(), clock.millis() + 300000, verify);
        return new Start(url, cookie);
    }

    Result finish(String state, String cookie, String code, String loginCookie, Runnable consumed) {
        if (!settings.wechat() || state == null || cookie == null || !state.matches("[a-zA-Z0-9_-]{43}")
                || !cookie.matches("[a-zA-Z0-9_-]{43}")) throw Problem.forbidden();
        String stateHash = secrets.hash("wx-state", state);
        // 扫码状态和浏览器绑定，兑换微信临时授权之前即消费；重放不会向上游再次请求。
        Flow flow = tx.execute(status -> {
            var rows = db.query("SELECT bind_session,verify_session FROM qlm_wechat_flow WHERE state_hash=? "
                            + "AND browser_hash=? AND expires_at>? FOR UPDATE",
                    (r,i) -> new Flow(r.getString(1), r.getBoolean(2)), stateHash, secrets.hash("wx-cookie", cookie), clock.millis());
            if (rows.isEmpty()) throw Problem.forbidden();
            db.update("DELETE FROM qlm_wechat_flow WHERE state_hash=?", stateHash);
            return rows.getFirst();
        });
        // 只对已经匹配并消费的当前流程清除浏览器凭据，旧页面返回时保留较新的扫码请求。
        consumed.run();
        if (flow.session() == null) accounts.requireSignedOut(loginCookie);
        Accounts.Session session = flow.session() == null ? null : accounts.authorize(loginCookie, true);
        if (session != null && !session.id().equals(flow.session())) throw Problem.forbidden();
        // 只有已消费且会话相符的流程，才按原用途提示“未授权”。不从回调参数读取用途或返回地址。
        if (code == null || code.isEmpty()) {
            Outcome outcome = flow.verify() ? Outcome.VERIFY_CANCELLED
                    : session == null ? Outcome.LOGIN_CANCELLED : Outcome.BIND_CANCELLED;
            return new Result(null, outcome);
        }
        var identity = provider.exchange(code);
        String appSubject = secrets.hash("wechat/" + settings.wechatId(), identity.openId());
        String union = identity.unionId().isBlank() ? null : secrets.hash("wechat/union", identity.unionId());
        return tx.execute(status -> {
            String token = null;
            String user;
            if (flow.verify()) {
                if (session == null) throw Problem.forbidden();
                token = accounts.reauthenticate(session, "wechat", appSubject);
                user = session.user();
            } else if (session == null) {
                token = accounts.login("wechat", appSubject, loginCookie);
                user = accounts.authorize(token, true).user();
            } else {
                accounts.bind(session, "wechat", appSubject);
                user = session.user();
            }
            // 始终用当前应用的 OpenID 登录。首次获得 UnionID 时补记，冲突需重新验证，不能静默合并。
            if (union != null) {
                String current = accounts.identity(user, "wechat_union");
                if (current == null) {
                    db.update("INSERT INTO qlm_identity(user_id,provider,subject_key,linked_at) VALUES (?,?,?,?)",
                            user, "wechat_union", union, clock.millis());
                } else if (!Secrets.matches(current, union)) throw Problem.conflict();
            }
            return new Result(token, flow.verify() ? Outcome.VERIFY : session == null ? Outcome.LOGIN : Outcome.BIND);
        });
    }
}
