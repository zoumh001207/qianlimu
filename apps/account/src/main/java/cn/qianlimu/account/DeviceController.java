package cn.qianlimu.account;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class DeviceController {
    private final WebAccess access;
    private final DeviceAuthorization devices;
    private final EmailCodes mail;
    private final Limits limits;
    private final Accounts accounts;
    private final AccountSettings settings;
    private final ClientAddress clientAddress;

    DeviceController(WebAccess access, DeviceAuthorization devices, Limits limits, Accounts accounts,
                     AccountSettings settings, ClientAddress clientAddress, EmailCodes mail) {
        this.mail = mail;
        this.clientAddress = clientAddress;
        this.access = access;
        this.devices = devices;
        this.limits = limits;
        this.accounts = accounts;
        this.settings = settings;
    }

    record Change(String id, String label, String expectedLabel) {
        @Override public String toString() { return "Change[已隐藏名称和设备编号]"; }
    }
    record Forget(String id, String expectedLabel, String expectedSessionId) {
        @Override public String toString() { return "Forget[已隐藏名称、设备和会话编号]"; }
    }
    record Remove(String id) {
        @Override public String toString() { return "Remove[已隐藏设备编号]"; }
    }

    record EmailRequest(String email, String platform, String installation) {
        @Override public String toString() { return "EmailRequest[已隐藏邮箱和安装标识]"; }
    }

    record EmailLogin(String email, String platform, String installation, String label, String code, String agreement) {
        @Override public String toString() { return "EmailLogin[已隐藏登录信息]"; }
    }

    private String address(HttpServletRequest req, String email) {
        if (req.getHeader("Authorization") != null) throw Problem.forbidden();
        if (settings.delivery().equals("disabled")) throw Problem.disabled();
        var address = mail.address(email);
        if (!settings.delivery().equals("outbox") && !address.endsWith("@qq.com"))
            throw new Problem(400, "qq_only", "请输入以 @qq.com 结尾的 QQ 邮箱");
        return address;
    }

    @PostMapping("/client/email/request")
    Map<String, Object> requestEmail(@RequestBody EmailRequest body, HttpServletRequest req) {
        var email = address(req, body.email());
        var device = new DeviceAuthorization.Request(body.platform(), null, body.installation());
        mail.send(email, "login", devices.emailBinding(device), clientAddress.resolve(req));
        return Map.of("expiresIn", 300, "retryAfter", mail.retryAfter(email), "agreement", settings.agreement());
    }

    @PostMapping("/client/email/login")
    Map<String, Object> loginEmail(@RequestBody EmailLogin body, HttpServletRequest req) {
        var email = address(req, body.email());
        if (!settings.agreement().equals(body.agreement()))
            throw new Problem(400, "agreement", "请阅读并同意当前版本的用户协议和隐私政策");
        var device = new DeviceAuthorization.Request(body.platform(), Accounts.name(body.label()), body.installation());
        // 验证码的失败计数和单次消费独立提交，后续创建设备失败也不能让验证码复活。
        mail.verify(email, "login", devices.emailBinding(device), body.code(), clientAddress.resolve(req));
        return devices.loginEmail(email, device);
    }

    @PostMapping("/client/start")
    Map<String, Object> start(@RequestBody DeviceAuthorization.Request body, HttpServletRequest req) {
        if (settings.delivery().equals("disabled") && !settings.wechat()) throw Problem.disabled();
        limits.take("pair/create", clientAddress.resolve(req), 20, 600);
        return devices.start(body);
    }

    @PostMapping("/client/poll")
    Map<String, Object> poll(@RequestBody DeviceAuthorization.Poll body, HttpServletRequest req) {
        limits.take("pair/poll", clientAddress.resolve(req), 240, 60);
        return devices.poll(body.ticket());
    }

    @PostMapping("/client/cancel")
    void cancel(@RequestBody DeviceAuthorization.Poll body, HttpServletRequest req) {
        limits.take("pair/cancel", clientAddress.resolve(req), 40, 60);
        devices.cancel(body.ticket());
    }

    @GetMapping("/client/me")
    Map<String, Object> client(HttpServletRequest req) {
        return accounts.clientSummary(access.client(req));
    }

    @PostMapping("/client/logout")
    void logout(HttpServletRequest req) {
        accounts.logout(access.client(req));
    }

    @PostMapping("/devices/review")
    DeviceAuthorization.Review review(@RequestBody DeviceAuthorization.Code body, HttpServletRequest req) {
        var s = access.browser(req);
        limits.take("pair/review", s.user(), 12, 300);
        return devices.review(s, body.code());
    }

    @PostMapping("/devices/approve")
    void approve(@RequestBody DeviceAuthorization.Code body, HttpServletRequest req) {
        var s = access.browser(req);
        limits.take("pair/approve", s.user(), 12, 300);
        devices.approve(s, body.code());
    }

    @PostMapping("/devices/cancel-approval")
    void cancelApproval(@RequestBody Remove body, HttpServletRequest req) {
        var s = access.browser(req);
        limits.take("pair/revoke", s.user(), 30, 300);
        devices.cancelApproval(s, body.id());
    }

    @PostMapping("/devices/rename")
    void rename(@RequestBody Change body, HttpServletRequest req) {
        var s = access.browser(req);
        limits.take("device/rename", s.user(), 30, 600);
        devices.rename(s, body.id(), body.label(), body.expectedLabel());
    }

    @PostMapping("/devices/remove")
    void remove(@RequestBody Forget body, HttpServletRequest req) {
        devices.remove(access.browser(req), body.id(), body.expectedLabel(), body.expectedSessionId());
    }
}
