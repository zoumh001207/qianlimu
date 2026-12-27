package cn.crossdesk.mobile;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import javax.net.ssl.SSLHandshakeException;
import org.json.JSONObject;

/** 与账号服务的隔离 HTTPS 联测。只在标准输出传递临时设备码和进度，绝不输出令牌。 */
public final class MobileAccountClientTest {
    private static final String INSTALLATION = UUID.randomUUID().toString();

    private static void check(boolean value) {
        if (!value) throw new AssertionError("手机端账号流程校验失败");
    }

    @FunctionalInterface interface Action { void execute() throws Exception; }

    private static void fails(int status, Action call) throws Exception {
        try {
            call.execute();
            throw new AssertionError("异常输入被接受");
        } catch (MobileAccountClient.Failure expected) {
            check(expected.status == status);
        }
    }

    private static void methods(String origin) throws Exception {
        var config = new JSONObject();
        var client = new MobileAccountClient(origin, (url, request, token) -> {
            check(url.equals(origin + "/api/v1/config") && request == null && token == null);
            return config;
        });
        // 按邮箱、限 QQ、微信、测试信箱四个开关逐个组合，冲突的组合必须拒绝。
        String[] modes = {"DISABLED", "EMAIL", "DISABLED", "QQ", "WECHAT", "EMAIL_WECHAT",
                "WECHAT", "QQ_WECHAT", null, "PREVIEW", null, "PREVIEW", null, null, null, null};
        for (int i = 0; i < modes.length; i++) {
            config.put("email", (i & 1) != 0).put("qqOnly", (i & 2) != 0)
                    .put("wechat", (i & 4) != 0).put("testMailbox", (i & 8) != 0);
            if (modes[i] == null) fails(0, client::checkService);
            else check(client.checkService().name().equals(modes[i]));
        }
        config.put("testMailbox", false);
        for (String key : List.of("email", "qqOnly", "wechat", "testMailbox")) {
            Object saved = config.remove(key);
            fails(0, client::checkService);
            for (Object bad : List.of("true", "false", 1, 0, JSONObject.NULL, new JSONObject())) {
                config.put(key, bad);
                fails(0, client::checkService);
            }
            config.put(key, saved);
        }
        check(client.checkService() == MobileAccountClient.LoginMethods.QQ_WECHAT);
    }

    private static void boundary(String origin) throws Exception {
        check(MobileAccountClient.checkedOrigin(" HTTPS://Portal.Example:443/ ").equals("https://portal.example"));
        for (String bad : List.of("http://127.0.0.1", "https://username@example.com", "https://site.test/a",
                "https://site.test#code", "https://site.test?", "https://127.1", "https://127.00.0.1",
                "https://0x7f000001", "https://2130706433", "https://portal.example\r\n", "https://site.test:65536", "https://site.test:0",
                "https://a.test./", "https://site.test:", "https://a.test:0443", "https://a.test\\@b.test")) {
            try {
                MobileAccountClient.checkedOrigin(bad);
                throw new AssertionError("未拒绝不规范地址");
            } catch (IllegalArgumentException expected) {}
        }
        var reply = new JSONObject();
        var local = new MobileAccountClient(origin, (url, request, token) -> {
            throw new AssertionError("无效名称不得联网");
        });
        for (String value : List.of("  ", "　", "a\tb", "a\nb", "\u0000房间", "\ud800", "\udfff",
                "a\u202eb", "a\u200b", "a\u0600", "🌟".repeat(25), "书".repeat(25))) {
            fails(0, () -> local.start(INSTALLATION, value));
        }
        check(MobileAccountClient.checkedLabel("").equals("Android"));
        String longest = "🌟".repeat(24);
        check(MobileAccountClient.checkedLabel(longest).equals(longest));
        check(MobileAccountClient.checkedLabel("  家用平板  ").equals("家用平板"));
        var client = new MobileAccountClient(origin, (url, request, token) -> reply);
        check(client.portal(true).equals(origin + "/#activate") && client.portal(false).equals(origin + "/#devices"));
        String ticket = "o".repeat(43);
        reply.put("ticket", ticket).put("code", "ABCD-EFGH").put("expiresIn", "300");
        fails(0, () -> client.start(INSTALLATION));
        reply.put("expiresIn", 301);
        fails(0, () -> client.start(INSTALLATION));
        reply.put("expiresIn", 300).put("code", "ABCD-0I01");
        fails(0, () -> client.start(INSTALLATION));
        reply.put("code", "ABCD-EFGH");
        check(!client.start(INSTALLATION).toString().contains(ticket));
        check(client.start(INSTALLATION).interval() == 4);
        for (Object invalid : List.of(0, 61, "4", -1, 4.25, JSONObject.NULL)) {
            reply.put("interval", invalid);
            fails(0, () -> client.start(INSTALLATION));
        }
        reply.put("interval", 12);
        check(client.start(INSTALLATION).interval() == 12);
        check(new MobileAccountClient.Failure(429, "1").retryAfter == 1);
        check(new MobileAccountClient.Failure(429, "7200").retryAfter == 3600);
        check(new MobileAccountClient.Failure(429, "invalid").retryAfter == 60);
        check(new MobileAccountClient.Failure(503, "60").retryAfter == 0);
        fails(0, () -> client.start(null));
        fails(0, () -> client.cancel("unexpected\r\nvalue"));
        fails(0, () -> client.me(null));
        reply.put("status", "accepted").put("token", "invalid");
        fails(0, () -> client.poll(ticket));
        reply.put("token", ticket).remove("expiresIn");
        fails(0, () -> client.poll(ticket));
        for (Object invalid : List.of(-1, 0, 604801, "123", 2.25, JSONObject.NULL)) {
            reply.put("expiresIn", invalid);
            try {
                client.poll(ticket);
                throw new AssertionError("错误的客户端有效期被接受");
            } catch (MobileAccountClient.Failure e) {
                check(e.status == 0 && ticket.equals(e.discardToken) && !e.toString().contains(ticket));
            }
        }
        for (int valid : List.of(1, 3600, 604800)) {
            reply.put("expiresIn", valid);
            var grant = client.poll(ticket);
            check(grant.expiresIn() == valid && grant.token().equals(ticket) && grant.confirmWithin() == 0);
            check(!grant.toString().contains(ticket));
        }
        for (Object invalid : List.of(0, -1, 121, 3.45, "120", false, JSONObject.NULL)) {
            reply.put("confirmWithin", invalid);
            try {
                client.poll(ticket);
                throw new AssertionError("确认期限不合法");
            } catch (MobileAccountClient.Failure error) {
                check(error.status == 0 && ticket.equals(error.discardToken));
            }
        }
        reply.put("expiresIn", 60).put("confirmWithin", 61);
        fails(0, () -> client.poll(ticket));
        reply.put("confirmWithin", 60);
        check(client.poll(ticket).confirmWithin() == 60);
        reply.put("expiresIn", 604800).put("confirmWithin", 1);
        check(client.poll(ticket).confirmWithin() == 1);
        reply.put("userId", "ABCDEFGH23");
        for (Object invalid : List.of(99, " ", "\u00a0\u202f", "名字\u2028换行", "名称\u2066", "名".repeat(25))) {
            reply.put("nickname", invalid);
            fails(0, () -> client.me(ticket));
        }
        reply.put("nickname", "手机 🌟");
        check(client.me(ticket).nickname().equals("手机 🌟"));
        check(client.me(ticket).deviceLabel().isEmpty());
        for (Object invalid : List.of(99, "", " ", "名称\u202e", "手机\n电脑", "名".repeat(25), JSONObject.NULL)) {
            reply.put("deviceLabel", invalid);
            fails(0, () -> client.me(ticket));
        }
        reply.put("deviceLabel", "设备名称 🌟");
        check(client.me(ticket).deviceLabel().equals("设备名称 🌟"));
        check(!client.me(ticket).toString().contains("设备名称"));
        check(!client.me(ticket).toString().contains("手机") && !client.me(ticket).toString().contains("ABCDEFGH23"));
    }

    private static void waitForApproval(BufferedReader input, MobileAccountClient.Challenge challenge) throws Exception {
        System.out.println(challenge.code());
        check("ok".equals(input.readLine()));
    }

    // 两个客户端共享账号时，单独移除桌面端不应影响手机端，退出其他会话则应立即失效。
    private static void companion(MobileAccountClient client, BufferedReader input) throws Exception {
        var pending = client.start(INSTALLATION, "  随身平板 🌟  ");
        waitForApproval(input, pending);
        var grant = client.poll(pending.ticket());
        check(grant != null && grant.expiresIn() == 604800 && grant.confirmWithin() == 120);
        String token = grant.token();
        check(token != null);
        var profile = client.me(token);
        check(profile.nickname().equals("桌面联测 🌟"));
        check(profile.deviceLabel().equals("随身平板 🌟"));
        System.out.println("signed-in");
        check("refresh".equals(input.readLine()));
        var updated = client.me(token);
        check(updated.userId().equals(profile.userId()) && updated.nickname().equals("手机仍在线 🌙"));
        check(updated.deviceLabel().equals("网页改名后的平板"));
        System.out.println("updated");
        check("check".equals(input.readLine()));
        fails(401, () -> client.me(token));
        System.out.println("revoked");
    }

    public static void main(String[] args) throws Exception {
        String origin = MobileAccountClient.checkedOrigin(args[0]);
        if (!origin.startsWith("https://127.0.0.1:")) throw new AssertionError();
        var client = new MobileAccountClient(origin);
        if ("untrusted".equals(args[1])) {
            try {
                client.checkService();
                throw new AssertionError("检查服务没有拒绝未知证书");
            } catch (SSLHandshakeException expected) {}
            try {
                client.start(INSTALLATION);
                throw new AssertionError("未拒绝未知证书");
            } catch (SSLHandshakeException expected) {
                System.out.println("certificate-rejected");
                return;
            }
        }

        var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.US_ASCII));
        if ("mail".equals(args[1]) || "directory".equals(args[1])) {
            check(MobileAccountClient.mailbox("1234567").equals("1234567@qq.com"));
            fails(0, () -> MobileAccountClient.mailbox("abc@other.example"));
            check(MobileAccountClient.mailbox(" Studio+one@Sub.Example.ORG ").equals("studio+one@sub.example.org"));
            check(MobileAccountClient.mailbox("a@163.com").equals("a@163.com"));
            check(MobileAccountClient.mailbox("demo@qianlimu.test").equals("demo@qianlimu.test"));
            for (var invalid : List.of("a..b@host.org", "a@host-.org", "a@host", "a@host.invalid", "a@host.test",
                    "a@@host.org", "a@host.org\r\n", "a".repeat(65) + "@host.org")) {
                fails(0, () -> MobileAccountClient.mailbox(invalid));
            }
            if ("mail".equals(args[1])) {
                // 本机模拟投递失败，移动端应读取等待时间并允许给另一个地址申请。
                try {
                    client.requestCode("undelivered@example.org", INSTALLATION);
                    throw new AssertionError("投递失败却获得了成功回执");
                } catch (MobileAccountClient.Failure failure) {
                    check(failure.status == 503 && failure.mailIssue == MobileAccountClient.MailIssue.DELIVERY_FAILED);
                    check(failure.retryAfter > 0 && failure.retryAfter <= 60);
                }
            }
            String address = "directory".equals(args[1]) ? "host+fixture@sub.example.org" : "phonefixture@qq.com";
            var request = client.requestCode(address, INSTALLATION);
            check(!request.toString().contains(address));
            check(request.retryAfter() > 0 && request.expiresIn() == 300);
            System.out.println("requested");
            String code = input.readLine();
            fails(0, () -> client.login(request, INSTALLATION, "", code, false));
            var grant = client.login(request, INSTALLATION, "手机控制端", code, true);
            fails(403, () -> client.computers(grant.token()));
            check(client.me(grant.token()).deviceLabel().equals("手机控制端"));
            var rows = client.computers(grant.token());
            if ("mail".equals(args[1])) {
                check(rows.isEmpty());
                fails(400, () -> client.login(request, INSTALLATION, "", code, true));
            } else {
                check(rows.size() == 1 && rows.get(0).available() && rows.get(0).label().equals("家里电脑"));
                check(rows.get(0).reportedAt() > 0);
                check(client.resolve(grant.token(), rows.get(0)).equals("123456789"));
                System.out.println("resolved");
                check("refresh".equals(input.readLine()));
                fails(404, () -> client.resolve(grant.token(), rows.get(0)));
                check(client.computers(grant.token()).isEmpty());
            }
            client.logout(grant.token());
            fails(401, () -> client.computers(grant.token()));
            System.out.println("logged-out");
            return;
        }
        if ("companion".equals(args[1])) {
            companion(client, input);
            return;
        }
        check("trusted".equals(args[1]));
        methods(origin);
        boundary(origin);
        check(client.checkService() == MobileAccountClient.LoginMethods.EMAIL);
        var abandoned = client.start(INSTALLATION);
        client.cancel(abandoned.ticket());
        fails(404, () -> client.poll(abandoned.ticket()));

        var first = client.start(INSTALLATION);
        check(first.expiresIn() == 300 && first.interval() == 4 && client.poll(first.ticket()) == null);
        waitForApproval(input, first);
        var grant = client.poll(first.ticket());
        check(grant != null && grant.expiresIn() == 604800 && grant.confirmWithin() == 120);
        String token = grant.token();
        check(token != null);
        fails(404, () -> client.poll(first.ticket()));
        var profile = client.me(token);
        check(profile.nickname().equals("手机联测 🌟"));
        client.logout(token);
        fails(401, () -> client.me(token));

        var second = client.start(INSTALLATION);
        waitForApproval(input, second);
        String next = client.poll(second.ticket()).token();
        check(!next.equals(token) && client.me(next).userId().equals(profile.userId()));
        System.out.println("signed-in");
        check("ok".equals(input.readLine()));
        fails(401, () -> client.me(next));
        System.out.println("revoked");
    }
}
