package cn.qianlimu.account;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/client")
class ClientProfileController {
    private final WebAccess access;
    private final ClientAddress address;
    private final AccountPasswords passwords;
    private final EmailCodes mail;
    private final Accounts accounts;
    private final DeviceAuthorization devices;
    private final ClientSessions sessions;
    private final Limits limits;

    ClientProfileController(WebAccess access, ClientAddress address, AccountPasswords passwords, EmailCodes mail,
                            Accounts accounts, DeviceAuthorization devices, ClientSessions sessions, Limits limits) {
        this.access = access;
        this.address = address;
        this.passwords = passwords;
        this.mail = mail;
        this.accounts = accounts;
        this.devices = devices;
        this.sessions = sessions;
        this.limits = limits;
    }

    record Login(String email, String password, String platform, String installation, String label) {
        @Override public String toString() { return "Login[已隐藏登录信息]"; }
    }

    private Accounts.Session confirmed(HttpServletRequest req) {
        var session = access.client(req);
        if (session.pendingReceipt()) throw Problem.forbidden();
        return session;
    }

    @PostMapping("/password/login")
    Map<String, Object> login(@RequestBody Login body, HttpServletRequest req) {
        if (req.getHeader("Authorization") != null) throw Problem.forbidden();
        String email = mail.address(body.email());
        if (!accounts.emailEnabled(email)) throw Problem.disabled();
        var device = new DeviceAuthorization.Request(body.platform(), Accounts.name(body.label()), body.installation());
        return passwords.login(email, body.password(), address.resolve(req), device);
    }

    @PostMapping("/password/recovery/request")
    AccountPasswords.RecoveryReceipt recover(@RequestBody AccountPasswords.RecoveryRequest body, HttpServletRequest req) {
        if (req.getHeader("Authorization") != null) throw Problem.forbidden();
        return passwords.recover(body, address.resolve(req));
    }

    @PostMapping("/password/recovery/reset")
    Map<String, Boolean> reset(@RequestBody AccountPasswords.RecoveryReset body, HttpServletRequest req) {
        if (req.getHeader("Authorization") != null) throw Problem.forbidden();
        return passwords.reset(body, address.resolve(req));
    }

    @PostMapping("/password/request")
    Map<String, Object> request(@RequestBody AccountPasswords.Empty body, HttpServletRequest req) {
        return passwords.request(confirmed(req), address.resolve(req));
    }

    @PostMapping("/password/change")
    Map<String, Object> change(@RequestBody AccountPasswords.Password body, HttpServletRequest req) {
        return passwords.change(confirmed(req), body, address.resolve(req));
    }

    @PostMapping("/profile")
    Map<String, Object> update(@RequestBody DeviceAuthorization.Profile body, HttpServletRequest req) {
        var session = confirmed(req);
        limits.take("client/profile", session.user(), 30, 600);
        return devices.updateProfile(session, body);
    }

    @GetMapping("/sessions")
    ClientSessions.Listing list(HttpServletRequest req) {
        var session = confirmed(req);
        limits.take("client/sessions", session.id(), 60, 60);
        return sessions.list(session);
    }

    @PostMapping("/sessions/revoke")
    ClientSessions.Listing revoke(@RequestBody ClientSessions.Revoke body, HttpServletRequest req) {
        var session = confirmed(req);
        limits.take("client/sessions/revoke", session.user(), 30, 600);
        return sessions.revoke(session, body);
    }
}
