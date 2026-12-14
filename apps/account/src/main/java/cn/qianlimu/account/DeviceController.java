package cn.qianlimu.account;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class DeviceController {
    private final WebAccess access;
    private final DeviceAuthorization devices;
    private final Limits limits;
    private final Accounts accounts;
    private final AccountSettings settings;
    private final ClientAddress clientAddress;

    DeviceController(WebAccess access, DeviceAuthorization devices, Limits limits, Accounts accounts,
                     AccountSettings settings, ClientAddress clientAddress) {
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
