package cn.qianlimu.account;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class ComputerController {
    private final WebAccess access;
    private final ComputerDirectory computers;
    private final Limits limits;

    ComputerController(WebAccess access, ComputerDirectory computers, Limits limits) {
        this.access = access;
        this.computers = computers;
        this.limits = limits;
    }

    record Selection(String id) {
        @Override public String toString() { return "Selection[已隐藏电脑编号]"; }
    }
    record Removal(String id, String expectedLabel) {
        @Override public String toString() { return "Removal[已隐藏电脑资料]"; }
    }

    private Accounts.Session client(HttpServletRequest req) {
        var s = access.client(req);
        limits.take("computer/client", s.id(), 60, 60);
        return s;
    }

    @GetMapping("/client/computers")
    Map<String,Object> list(HttpServletRequest req) {
        return computers.read(client(req));
    }

    @PostMapping("/client/computers/join")
    Map<String,Object> join(@RequestBody ComputerDirectory.Report report, HttpServletRequest req) {
        var s = client(req);
        limits.take("computer/join", s.device(), 12, 300);
        return computers.publish(s, report, true);
    }

    @PostMapping("/client/computers/heartbeat")
    Map<String,Object> heartbeat(@RequestBody ComputerDirectory.Report report, HttpServletRequest req) {
        return computers.publish(client(req), report, false);
    }

    @PostMapping("/client/computers/resolve")
    Map<String,String> resolve(@RequestBody Selection body, HttpServletRequest req) {
        return computers.resolve(client(req), body.id());
    }

    @PostMapping("/client/computers/leave")
    void leave(@RequestBody Removal body, HttpServletRequest req) {
        computers.leave(client(req), body.id(), body.expectedLabel());
    }

    @PostMapping("/computers/rename")
    void rename(@RequestBody DeviceController.Change body, HttpServletRequest req) {
        var s = access.browser(req);
        limits.take("computer/change", s.user(), 60, 600);
        computers.rename(s, body.id(), body.expectedLabel(), body.label());
    }

    @PostMapping("/computers/remove")
    void remove(@RequestBody Removal body, HttpServletRequest req) {
        var s = access.browser(req);
        limits.take("computer/change", s.user(), 60, 600);
        computers.leave(s, body.id(), body.expectedLabel());
    }
}
