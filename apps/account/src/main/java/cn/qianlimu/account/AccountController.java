package cn.qianlimu.account;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class AccountController {
    private final Accounts accounts;
    private final AccountRecords records;
    private final ClientAddress clientAddress;
    private final AccountSettings settings;
    private final WebAccess access;
    private final EmailCodes mail;
    private final AccountPasswords passwords;
    private final WechatFlow wechat;
    private final Limits limits;
    private final JdbcTemplate db;
    private final Clock clock;

    AccountController(Accounts accounts, AccountRecords records, AccountSettings settings, WebAccess access, EmailCodes mail,
                      AccountPasswords passwords,
                      WechatFlow wechat, Limits limits, JdbcTemplate db, Clock clock, ClientAddress clientAddress) {
        this.clientAddress = clientAddress;
        this.accounts = accounts;
        this.records = records;
        this.settings = settings;
        this.access = access;
        this.mail = mail;
        this.passwords = passwords;
        this.wechat = wechat;
        this.limits = limits;
        this.db = db;
        this.clock = clock;
    }

    record RequestCode(String email, String purpose) {
        @Override public String toString() { return "RequestCode[已隐藏收件信息]"; }
    }
    record Login(String email, String code, String agreement) {
        @Override public String toString() { return "Login[已隐藏邮箱和验证码]"; }
    }
    record PasswordLogin(String email, String password, String agreement) {
        @Override public String toString() { return "PasswordLogin[已隐藏登录资料]"; }
    }
    record Avatar(String avatar, String expectedAvatarRevision) {
        @Override public String toString() { return "Avatar[已隐藏头像]"; }
    }
    record Bind(String email, String code) {
        @Override public String toString() { return "Bind[已隐藏邮箱和验证码]"; }
    }
    record ChangeEmail(String email, String oldCode, String newCode) {
        @Override public String toString() { return "ChangeEmail[已隐藏地址和验证码]"; }
    }
    record Verify(String code) {
        @Override public String toString() { return "Verify[已隐藏验证码]"; }
    }
    record WechatStart(String purpose, String agreement) {}
    record Provider(String provider) {}
    record Rename(String nickname, String expectedNickname) {
        @Override public String toString() { return "Rename[已隐藏昵称]"; }
    }
    record SessionId(String id) {
        @Override public String toString() { return "SessionId[已隐藏会话编号]"; }
    }
    record Close(String code, String confirmation) {
        @Override public String toString() { return "Close[已隐藏注销确认信息]"; }
    }
    record Cursor(String cursor, String category) {
        @Override public String toString() { return "Cursor[已隐藏活动游标]"; }
    }
    record Download(boolean confirmed) {}

    @GetMapping("/health")
    Map<String, Object> health() {
        db.queryForObject("SELECT 1", Integer.class);
        return Map.of("status", "UP", "service", "qianlimu-account");
    }

    @GetMapping("/config")
    Map<String, Object> config(HttpServletRequest req) {
        var config = new java.util.LinkedHashMap<String, Object>(Map.of(
                "signedIn", access.cookie(req, "") != null,
                "email", !"disabled".equals(settings.delivery()), "qqOnly", settings.qqOnly(),
                "testMailbox", "outbox".equals(settings.delivery()), "wechat", settings.wechat(),
                "agreement", settings.agreement(), "operator", settings.operator(),
                "contact", settings.publicContact(), "serverTime", clock.millis()));
        config.put("password", !"disabled".equals(settings.delivery()));
        config.put("passwordRecovery", !"disabled".equals(settings.delivery()));
        if (settings.localQq()) config.put("localQq", true);
        return config;
    }

    @PostMapping("/email/request")
    Map<String, Object> send(@RequestBody RequestCode body, HttpServletRequest req) {
        String sessionId = "";
        String address;
        String purpose = body.purpose();
        if ("login".equals(purpose)) {
            access.loginPage(req);
            address = mail.address(body.email());
        } else if ("verify".equals(purpose)) {
            var s = access.browser(req);
            if (body.email() != null) throw Problem.invalid();
            sessionId = s.id();
            address = accounts.identity(s.user(), "email");
            if (!accounts.emailEnabled(address)) throw Problem.disabled();
        } else if ("change_old".equals(purpose) || "change_new".equals(purpose)) {
            var s = access.browser(req);
            var change = changing(s, body.email());
            limits.take("change/send", s.user(), 12, 3600);
            address = "change_old".equals(purpose) ? change.current() : change.next();
            sessionId = change.binding();
        } else if ("bind".equals(purpose) || "close".equals(purpose)) {
            Accounts.Session s = access.browser(req);
            accounts.fresh(s);
            sessionId = s.id();
            String current = accounts.identity(s.user(), "email");
            if (purpose.equals("close")) {
                if (current == null) throw Problem.invalid();
                address = current;
            } else {
                if (current != null) throw Problem.conflict();
                address = mail.address(body.email());
            }
        } else {
            throw Problem.invalid();
        }
        mail.send(address, purpose, sessionId, clientAddress.resolve(req));
        // 第六封邮件发出后，下一次可发送时间可能取决于小时额度。
        return Map.of("expiresIn", 300, "retryAfter", Math.toIntExact(mail.retryAfter(address)));
    }

    private void consent(String revision) {
        if (!settings.agreement().equals(revision))
            throw new Problem(400, "agreement", "请阅读并同意当前版本的用户协议和隐私政策");
    }

    @PostMapping("/email/login")
    void login(@RequestBody Login body, HttpServletRequest req, HttpServletResponse res) {
        access.loginPage(req);
        consent(body.agreement());
        String address = mail.address(body.email());
        mail.verify(address, "login", "", body.code(), clientAddress.resolve(req));
        String token = accounts.login("email", address, access.cookie(req, ""));
        access.set(req, res, "", token, Accounts.WEB_SECONDS);
    }

    @PostMapping("/password/login")
    void passwordLogin(@RequestBody PasswordLogin body, HttpServletRequest req, HttpServletResponse res) {
        if (req.getHeader("Authorization") != null) throw Problem.forbidden();
        access.loginPage(req);
        consent(body.agreement());
        String email = mail.address(body.email());
        if (!accounts.emailEnabled(email)) throw Problem.disabled();
        String token = passwords.browserLogin(email, body.password(), clientAddress.resolve(req), access.cookie(req, ""));
        access.set(req, res, "", token, Accounts.WEB_SECONDS);
    }

    @PostMapping("/password/request")
    Map<String, Object> passwordCode(@RequestBody AccountPasswords.Empty body, HttpServletRequest req) {
        return passwords.request(access.browser(req), clientAddress.resolve(req));
    }

    private void requireRecoveryPage(HttpServletRequest req) {
        // 找回密码只允许新的同源登录页发起。旧标签页不能用另一标签刚建立的会话继续找回。
        if (req.getHeader("Authorization") != null || req.getHeader("Origin") == null
                || !"anonymous".equals(req.getHeader("X-Qlm-Session"))) throw Problem.forbidden();
        access.loginPage(req);
    }

    @PostMapping("/password/recovery/request")
    AccountPasswords.RecoveryReceipt recover(@RequestBody AccountPasswords.RecoveryRequest body, HttpServletRequest req) {
        requireRecoveryPage(req);
        return passwords.recover(body, clientAddress.resolve(req));
    }

    @PostMapping("/password/recovery/reset")
    Map<String, Boolean> reset(@RequestBody AccountPasswords.RecoveryReset body, HttpServletRequest req) {
        requireRecoveryPage(req);
        return passwords.reset(body, clientAddress.resolve(req));
    }

    @PostMapping("/password/change")
    void changePassword(@RequestBody AccountPasswords.Password body, HttpServletRequest req) {
        passwords.change(access.browser(req), body, clientAddress.resolve(req));
    }

    @PostMapping("/me/avatar")
    void avatar(@RequestBody Avatar body, HttpServletRequest req) {
        var session = access.browser(req);
        limits.take("browser/avatar", session.user(), 30, 600);
        accounts.avatar(session, body.avatar(), body.expectedAvatarRevision());
    }

    @PostMapping("/email/verify-session")
    void verifySession(@RequestBody Verify body, HttpServletRequest req, HttpServletResponse res) {
        var s = access.browser(req);
        String address = accounts.identity(s.user(), "email");
        if (!accounts.emailEnabled(address)) throw Problem.disabled();
        mail.verify(address, "verify", s.id(), body.code(), clientAddress.resolve(req));
        String token = accounts.reauthenticate(s, "email", address);
        access.set(req, res, "", token, Accounts.WEB_SECONDS);
    }

    @PostMapping("/email/bind")
    void bind(@RequestBody Bind body, HttpServletRequest req) {
        var session = access.browser(req);
        accounts.fresh(session);
        String address = mail.address(body.email());
        mail.verify(address, "bind", session.id(), body.code(), clientAddress.resolve(req));
        accounts.bind(session, "email", address);
    }

    private EmailCodes.Change changing(Accounts.Session session, String target) {
        accounts.fresh(session);
        String current = accounts.identity(session.user(), "email");
        if (!accounts.emailEnabled(current)) throw Problem.disabled();
        return mail.change(current, target, session.id());
    }

    @PostMapping("/email/change")
    void changeEmail(@RequestBody ChangeEmail body, HttpServletRequest req, HttpServletResponse res) {
        var session = access.browser(req);
        var change = changing(session, body.email());
        mail.verifyChange(change, body.oldCode(), body.newCode(), clientAddress.resolve(req));
        // 更新身份前再次在账号锁内检查会话。旧凭据不能取得换绑后的访问权。
        String token = accounts.changeEmail(session, change);
        access.set(req, res, "", token, Accounts.WEB_SECONDS);
    }

    @PostMapping("/wechat/start")
    Map<String, String> startWechat(@RequestBody WechatStart body, HttpServletRequest req, HttpServletResponse res) {
        if (!settings.wechat()) throw Problem.disabled();
        Accounts.Session bind = null;
        boolean verify = "verify".equals(body.purpose());
        if (verify || "bind".equals(body.purpose())) bind = access.browser(req);
        else if ("login".equals(body.purpose())) {
            access.loginPage(req);
            consent(body.agreement());
        }
        else throw Problem.invalid();
        limits.take("wechat/ip", clientAddress.resolve(req), 40, 600);
        WechatFlow.Start flow = wechat.begin(bind, verify);
        access.set(req, res, "_wx", flow.cookie(), 300);
        return Map.of("url", flow.url());
    }

    @GetMapping("/wechat/callback")
    void wechatCallback(HttpServletRequest req, HttpServletResponse res) {
        if (!"GET".equals(req.getMethod())) throw Problem.forbidden();
        String outcome;
        try {
            String[] states = req.getParameterValues("state");
            String[] codes = req.getParameterValues("code");
            if (states == null || states.length != 1 || (codes != null && codes.length != 1)) throw Problem.invalid();
            var result = wechat.finish(states[0], access.cookie(req, "_wx"),
                    codes == null ? null : codes[0], access.cookie(req, ""),
                    () -> access.set(req, res, "_wx", "", 0));
            if (result.token() != null) access.set(req, res, "", result.token(), Accounts.WEB_SECONDS);
            outcome = result.outcome().route;
        } catch (Problem failure) {
            // 只区分暂时不可用和一般失败，不返回上游正文、授权码或任何账号归属。
            outcome = "wechat_failed".equals(failure.error) ? "wechat-unavailable" : "wechat-error";
        } catch (DuplicateKeyException failure) {
            outcome = "wechat-error";
        }
        res.setStatus(303);
        res.setHeader("Location", "/#" + outcome);
    }

    @GetMapping("/me")
    Map<String, Object> me(HttpServletRequest req) {
        return records.profile(access.browser(req));
    }

    @PostMapping("/account/activity")
    AccountRecords.Page activity(@RequestBody Cursor cursor, HttpServletRequest req) {
        var session = access.browser(req);
        limits.take("history", session.user(), 60, 60);
        return records.activity(session, cursor.category(), cursor.cursor());
    }

    @PostMapping("/account/export")
    Map<String, Object> export(@RequestBody Download body, HttpServletRequest req) {
        var session = access.browser(req);
        if (!body.confirmed()) throw Problem.invalid();
        accounts.fresh(session);
        limits.take("export", session.user(), 3, 600);
        return records.snapshot(session);
    }

    @PostMapping("/me/rename")
    void rename(@RequestBody Rename body, HttpServletRequest req) {
        var s = access.browser(req);
        limits.take("profile", s.user(), 20, 600);
        accounts.rename(s, body.nickname(), body.expectedNickname());
    }

    @PostMapping("/identities/unlink")
    void unlink(@RequestBody Provider body, HttpServletRequest req) {
        if (body.provider() == null) throw Problem.invalid();
        accounts.unlink(access.browser(req), body.provider());
    }

    @PostMapping("/sessions/revoke")
    void revoke(@RequestBody SessionId body, HttpServletRequest req) {
        accounts.revoke(access.browser(req), body.id());
    }

    @PostMapping("/logout")
    void logout(HttpServletRequest req, HttpServletResponse res) {
        try {
            accounts.logout(access.browser(req));
        } catch (Problem e) {
            if (e.status != 401) throw e;
        }
        access.set(req, res, "", "", 0);
    }

    @PostMapping("/account/close")
    void close(@RequestBody Close body, HttpServletRequest req, HttpServletResponse res) {
        var s = access.browser(req);
        accounts.fresh(s);
        if (!"注销账号".equals(body.confirmation())) throw Problem.invalid();
        String email = accounts.identity(s.user(), "email");
        if (email != null) mail.verify(email, "close", s.id(), body.code(), clientAddress.resolve(req));
        accounts.close(s, email, body.confirmation());
        access.set(req, res, "", "", 0);
    }
}
