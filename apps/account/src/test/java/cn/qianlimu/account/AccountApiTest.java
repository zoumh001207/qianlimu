package cn.qianlimu.account;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:qlmtest;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "qlm.secret=unit-test-only-never-used-in-a-real-environment-01",
    "qlm.origin=https://127.0.0.1:18581", "qlm.delivery=smtp", "qlm.smtp-host=mail.invalid",
    "qlm.smtp-user=qa", "qlm.smtp-password=placeholder", "qlm.smtp-from=qa@example.invalid",
    "qlm.operator=测试主体", "qlm.public-contact=qa@example.invalid", "qlm.qq-only=true",
    "qlm.wechat-id=", "qlm.wechat-secret="
})
@AutoConfigureMockMvc
class AccountApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired Limits limits;
    @Autowired Accounts accounts;
    @Autowired Secrets secrets;
    @MockitoBean MailDelivery delivery;
    @MockitoBean SignalDirectory signal;
    @MockitoBean Clock clock;
    private final AtomicLong time = new AtomicLong(1800000000000L);
    private final Map<String, String> inbox = new ConcurrentHashMap<>();
    static final String EMAIL = "demo123@qq.com";
    static final String ALT = "other22@qq.com";
    static final String ORIGIN = "https://127.0.0.1:18581";
    static final String BASE = "/api/v1/";

    @BeforeEach void setup() {
        when(clock.millis()).thenAnswer(call -> time.get());
        when(signal.read()).thenReturn(SignalDirectory.Snapshot.unavailable());
        for (String table : List.of("qlm_user", "qlm_limit", "qlm_email_code", "qlm_pairing", "qlm_wechat_flow"))
            db.update("DELETE FROM " + table);
        doAnswer(call -> {
            inbox.put(call.getArgument(0), call.getArgument(1));
            return null;
        }).when(delivery).deliver(anyString(), anyString(), anyString());
    }

    JsonNode parse(MockHttpServletResponse r) throws Exception { return json.readTree(r.getContentAsByteArray()); }

    MockHttpServletResponse run(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("Host", "127.0.0.1:18581")).andReturn().getResponse();
    }

    MockHttpServletRequestBuilder postJson(String path, Object data) throws Exception {
        return post(BASE + path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(data))
                .header("X-Qlm-Request", "1").header("Origin", ORIGIN);
    }

    MockHttpServletResponse call(String path, Object body, Cookie session) throws Exception {
        var builder = postJson(path, body);
        if (session != null) builder.cookie(session);
        return run(builder);
    }

    MockHttpServletResponse ok(String path, Object body, Cookie session) throws Exception {
        var response = call(path, body, session);
        assertThat(response.getStatus()).as(path + " " + response.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        return response;
    }

    String send(String email) throws Exception {
        ok("email/request", Map.of("email", email, "purpose", "login"), null);
        return inbox.get(email.toLowerCase(Locale.ROOT));
    }

    Map<String,String> credentials(String email, String code) {
        return Map.of("email", email, "code", code, "agreement", AccountSettings.AGREEMENT);
    }

    Cookie login(String email) throws Exception {
        return ok("email/login", credentials(email, send(email)), null).getCookie("__Host-qlm");
    }

    JsonNode me(Cookie s) throws Exception {
        var response = run(get(BASE + "me").cookie(s));
        assertThat(response.getStatus()).isEqualTo(200);
        return parse(response);
    }

    JsonNode start() throws Exception {
        return parse(ok("client/start", Map.of("platform", "windows", "label", "书房电脑",
                "installation", "random-installation-id-00"), null));
    }

    String accept(JsonNode pending, Cookie web) throws Exception {
        return accept(pending, web, "书房电脑");
    }

    String accept(JsonNode pending, Cookie web, String label) throws Exception {
        var input = Map.of("code", pending.get("code").asText());
        assertThat(parse(ok("devices/review", input, web)).get("label").asText()).isEqualTo(label);
        ok("devices/approve", input, web);
        var result = parse(ok("client/poll", Map.of("ticket", pending.get("ticket").asText()), null));
        assertThat(result.path("confirmWithin").asLong()).isEqualTo(120);
        assertThat(result.path("expiresIn").asLong()).isEqualTo(604800);
        return result.get("token").asText();
    }

    int count(String table) { return db.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class); }

    private Map<String,String> nativeLoginForm(String email, String platform, String install) throws Exception {
        var data = new HashMap<>(Map.of("email", email, "platform", platform, "installation", install));
        var reply = parse(ok("client/email/request", data, null));
        assertThat(reply.path("retryAfter").asInt()).isEqualTo(60);
        data.put("code", inbox.get(email));
        data.put("agreement", reply.path("agreement").asText());
        data.put("label", "测试终端");
        return data;
    }

    private String nativeToken(String email, String platform, String install) throws Exception {
        var response = ok("client/email/login", nativeLoginForm(email, platform, install), null);
        assertThat(response.getHeader("Set-Cookie")).isNull();
        var token = parse(response).get("token").asText();
        assertThat(clientMe(token).getStatus()).isEqualTo(200);
        return token;
    }

    private MockHttpServletResponse nativeCall(String token, String action, Object body) throws Exception {
        return run((body == null ? get(BASE + "client/computers") : postJson("client/computers/" + action, body))
                .header("Authorization", "Bearer " + token));
    }

    private JsonNode directory(String token) throws Exception {
        var r = nativeCall(token, "", null);
        assertThat(r.getStatus()).isEqualTo(200);
        return parse(r);
    }

    private record HostKey(java.security.KeyPair pair) {
        HostKey() throws Exception { this(java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair()); }
        String key() {
            var raw = pair.getPublic().getEncoded();
            return HexFormat.of().formatHex(raw, raw.length - 32, raw.length);
        }
        Map<String,String> sign(JsonNode listing, boolean join, String id, String state, String peer) throws Exception {
            String message = String.join("\n", "qianlimu.computer.v1", listing.get("context").asText(),
                    join ? "join" : "beat", id, state, peer, key());
            var signer = java.security.Signature.getInstance("Ed25519");
            signer.initSign(pair.getPrivate());
            signer.update(message.getBytes(StandardCharsets.US_ASCII));
            var data = new HashMap<>(Map.of("id", id, "state", state, "peer", peer, "key", key(),
                    "signature", HexFormat.of().formatHex(signer.sign())));
            if (join) data.put("label", "书房电脑");
            return data;
        }
    }

    private MockHttpServletResponse clientPost(String token, String action, Object body) throws Exception {
        return run(postJson("client/" + action, body).header("Authorization", "Bearer " + token));
    }

    private MockHttpServletResponse clientSessions(String token) throws Exception {
        return run(get(BASE + "client/sessions").header("Authorization", "Bearer " + token));
    }

    private String pairClient(Cookie web, String platform, String label) throws Exception {
        var pending = parse(ok("client/start", Map.of("platform", platform, "label", label,
                "installation", UUID.randomUUID().toString()), null));
        return accept(pending, web, label);
    }

    @Test void clientSessionsShowOnlyConfirmedNativeLoginsAndKeepCallerFirst() throws Exception {
        var web = login(EMAIL);
        var other = login(ALT);
        String current = accept(start(), web);
        assertThat(clientSessions(current).getStatus()).isEqualTo(403);
        assertThat(clientPost(current, "sessions/revoke", Map.of()).getStatus()).isEqualTo(403);
        assertThat(accounts.authorize(current, false).pendingReceipt()).isTrue();
        assertThat(clientMe(current).getStatus()).isEqualTo(200);
        var own = accounts.authorize(current, false);
        assertThat(clientSessions(web.getValue()).getStatus()).isEqualTo(403);
        assertThat(run(get(BASE + "client/sessions")).getStatus()).isEqualTo(401);
        assertThat(run(get(BASE + "client/sessions").cookie(web).header("Authorization", "Bearer " + current))
                .getStatus()).isEqualTo(403);
        assertThat(clientPost(web.getValue(), "sessions/revoke", Map.of()).getStatus()).isEqualTo(403);
        var webId = accounts.authorize(web.getValue(), true).id();
        String foreign = pairClient(other, "android", "其他账号");
        clientMe(foreign);
        String pending = pairClient(web, "ios", "尚未确认");
        String expired = pairClient(web, "linux", "已过期");
        clientMe(expired);
        var stale = accounts.authorize(expired, false);
        db.update("UPDATE qlm_session SET expires_at=? WHERE id=?", time.get(), stale.id());
        var confirmed = new ArrayList<String>();
        for (String platform : List.of("macos", "linux", "ios", "android", "harmony")) {
            time.addAndGet(1000);
            String token = pairClient(web, platform, "同名设备 🌟");
            clientMe(token);
            confirmed.add(accounts.authorize(token, false).id());
        }
        // 模拟读取快照时另一个请求已推进活动时间，客户端不应看到未来时间。
        db.update("UPDATE qlm_session SET seen_at=? WHERE id=?", time.get() + 10, confirmed.getLast());
        var reply = clientSessions(current);
        assertThat(reply.getStatus()).isEqualTo(200);
        assertThat(reply.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(reply.getContentAsString()).doesNotContain(EMAIL, ALT, current, pending, expired, foreign,
                own.device(), webId, web.getValue(), "random-installation-id-00");
        var result = parse(reply);
        assertThat(result.size()).isEqualTo(2);
        assertThat(result.path("serverTime").asLong()).isEqualTo(time.get());
        var rows = result.get("sessions");
        assertThat(rows).hasSize(6);
        assertThat(rows.get(0).get("id").asText()).isEqualTo(own.id());
        assertThat(rows.get(0).get("label").asText()).isEqualTo("书房电脑");
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            assertThat(row.size()).isEqualTo(5);
            assertThat(row.get("current").booleanValue()).isEqualTo(i == 0);
            assertThat(row.get("platform").asText()).isEqualTo(
                    List.of("windows", "harmony", "android", "ios", "linux", "macos").get(i));
            assertThat(row.get("id").asText()).isEqualTo(i == 0 ? own.id() : confirmed.get(5 - i));
            assertThat(row.get("seenAt").asLong()).isBetween(1L, time.get());
            if (i > 0) assertThat(row.get("label").asText()).isEqualTo("同名设备 🌟");
        }
        for (var target : List.of(Map.entry(webId, "网页"), Map.entry(accounts.authorize(foreign, false).id(), "其他账号"),
                Map.entry(accounts.authorize(pending, false).id(), "尚未确认"), Map.entry(stale.id(), "已过期"),
                Map.entry(own.device(), "书房电脑"))) {
            var denied = clientPost(current, "sessions/revoke",
                    Map.of("id", target.getKey(), "expectedLabel", target.getValue()));
            assertThat(denied.getStatus()).isEqualTo(409);
            assertThat(parse(denied).path("error").asText()).isEqualTo("profile_changed");
        }
        for (Object body : List.of(Map.of(), Map.of("id", confirmed.getFirst()),
                Map.of("id", own.id(), "expectedLabel", "书房电脑"), Map.of("id", "others", "expectedLabel", "同名设备 🌟"),
                Map.of("id", confirmed.getLast(), "expectedLabel", "同名设备 🌟", "userId", own.user()))) {
            assertThat(clientPost(current, "sessions/revoke", body).getStatus()).isEqualTo(400);
        }
        assertThat(me(web).get("sessions")).hasSize(8);
        assertThat(clientMe(foreign).getStatus()).isEqualTo(200);
        assertThat(accounts.authorize(pending, false).pendingReceipt()).isTrue();
        assertThat(clientSessions(current).getStatus()).isEqualTo(200);
    }

    @Test void nativeRevokeChecksTheOriginalNameAndLoginAndKeepsDeviceAndComputer() throws Exception {
        var web = login(EMAIL);
        var phone = pairClient(web, "android", "随身手机");
        clientMe(phone);
        String desktop = accept(start(), web);
        clientMe(desktop);
        var old = accounts.authorize(desktop, false);
        var selection = new HashMap<>(Map.of("id", old.id(), "expectedLabel", "书房电脑"));
        ok("devices/rename", Map.of("id", old.device(), "label", "Work PC"), web);
        assertThat(clientPost(phone, "sessions/revoke", selection).getStatus()).isEqualTo(409);
        selection.put("expectedLabel", "work pc");
        assertThat(clientPost(phone, "sessions/revoke", selection).getStatus()).isEqualTo(409);
        selection.put("expectedLabel", "Work PC");
        String replacement = accept(start(), web);
        assertThat(parse(clientMe(replacement)).get("deviceLabel").asText()).isEqualTo("Work PC");
        assertThat(clientPost(phone, "sessions/revoke", selection).getStatus()).isEqualTo(409);
        var report = new HostKey().sign(directory(replacement), true, "", "lan", "");
        assertThat(nativeCall(replacement, "join", report).getStatus()).isEqualTo(200);
        assertThat(directory(phone).get("computers").get(0).get("state").asText()).isEqualTo("lan");
        var listed = parse(clientSessions(phone)).get("sessions").get(1);
        selection.put("id", listed.get("id").asText());
        assertThat(selection.get("id")).isNotEqualTo(old.id());
        int events = count("qlm_event");
        // 两个确认窗口同时提交同一项。只记录一次退出，迟到的确认提示用户刷新。
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<MockHttpServletResponse> attempt = () -> {
                barrier.await(10, TimeUnit.SECONDS);
                return clientPost(phone, "sessions/revoke", selection);
            };
            var first = pool.submit(attempt);
            var second = pool.submit(attempt);
            var results = List.of(first.get(12, TimeUnit.SECONDS), second.get(12, TimeUnit.SECONDS));
            assertThat(results).extracting(MockHttpServletResponse::getStatus).containsExactlyInAnyOrder(200, 409);
            var success = results.stream().filter(r -> r.getStatus() == 200).findFirst().orElseThrow();
            assertThat(parse(success)).isEqualTo(parse(clientSessions(phone)));
            assertThat(parse(success).get("sessions")).hasSize(1);
        }
        assertThat(count("qlm_event")).isEqualTo(events + 1);
        assertThat(clientMe(replacement).getStatus()).isEqualTo(401);
        assertThat(clientSessions(replacement).getStatus()).isEqualTo(401);
        assertThat(clientPost(replacement, "sessions/revoke", selection).getStatus()).isEqualTo(401);
        assertThat(clientMe(phone).getStatus()).isEqualTo(200);
        assertThat(me(web).get("devices")).hasSize(2);
        assertThat(count("qlm_computer_status")).isZero();
        assertThat(directory(phone).get("computers").get(0).get("state").asText()).isEqualTo("offline");
        var again = accept(start(), web);
        assertThat(parse(clientMe(again)).get("deviceLabel").asText()).isEqualTo("Work PC");
        assertThat(clientPost(phone, "sessions/revoke", selection).getStatus()).isEqualTo(409);
        assertThat(clientMe(again).getStatus()).isEqualTo(200);
    }

    @Test void clientSessionReadAndRevokeLimitsAreIndependent() throws Exception {
        String token = nativeToken(EMAIL, "windows", "session-limit-installation");
        var caller = accounts.authorize(token, false);
        for (int i = 0; i < 60; i++) limits.take("client/sessions", caller.id(), 60, 60);
        assertThat(clientSessions(token).getStatus()).isEqualTo(429);
        var stale = Map.of("id", UUID.randomUUID().toString(), "expectedLabel", "旧登录");
        assertThat(clientPost(token, "sessions/revoke", stale).getStatus()).isEqualTo(409);
        for (int i = 1; i < 30; i++) limits.take("client/sessions/revoke", caller.user(), 30, 600);
        assertThat(clientPost(token, "sessions/revoke", stale).getStatus()).isEqualTo(429);
        time.addAndGet(61000);
        assertThat(clientSessions(token).getStatus()).isEqualTo(200);
        assertThat(clientPost(token, "sessions/revoke", stale).getStatus()).isEqualTo(429);
        assertThat(clientMe(token).getStatus()).isEqualTo(200);
    }

    private Map<String, String> passwordForm(String email, String password) {
        return Map.of("email", email, "password", password, "platform", "ios",
                "installation", "phone-password-installation", "label", "我的手机");
    }

    private static final String RECOVER = "client/password/recovery/request";
    private static final String RESET = "client/password/recovery/reset";

    private Map<String, String> recovery(String address) throws Exception {
        var sent = ok(RECOVER, Map.of("email", address), null);
        assertThat(sent.getHeader("Set-Cookie")).isNull();
        assertThat(sent.getHeader("Cache-Control")).isEqualTo("no-store");
        var receipt = parse(sent);
        assertThat(receipt.size()).isEqualTo(3);
        assertThat(receipt.path("expiresIn").asLong()).isEqualTo(300);
        assertThat(receipt.path("retryAfter").asLong()).isBetween(1L, 3600L);
        String challenge = receipt.path("challenge").asText();
        assertThat(challenge).matches("[A-Za-z0-9_-]{43}");
        verify(delivery, atLeastOnce()).deliver(eq(address), anyString(), eq("recovery"));
        return new HashMap<>(Map.of("email", address, "challenge", challenge, "code", inbox.get(address),
                "newPassword", "新密码-仅供测试-1234"));
    }

    private void invalidRecovery(Map<String, String> request) throws Exception {
        var rejected = call(RESET, request, null);
        assertThat(rejected.getStatus()).isEqualTo(400);
        assertThat(parse(rejected).path("error").asText()).isEqualTo("invalid_code");
        assertThat(rejected.getHeader("Set-Cookie")).isNull();
    }

    @Test void anonymousRecoveryRevokesAllLoginsAndOutstandingGrantsWithoutRegisteringADevice() throws Exception {
        var untouched = login(ALT);
        var web = login(EMAIL);
        var user = me(web).get("userId").asText();
        String desktop = accept(start(), web);
        clientMe(desktop);
        String pending = pairClient(web, "android", "待确认");
        var ticket = parse(ok("client/start", Map.of("platform", "ios", "label", "待领取",
                "installation", UUID.randomUUID().toString()), null));
        ok("devices/approve", Map.of("code", ticket.path("code").asText()), web);
        int devices = count("qlm_device");
        var request = Map.of("email", EMAIL);
        assertThat(call(RECOVER, request, null).getStatus()).isEqualTo(429);
        time.addAndGet(61000);
        var form = recovery(EMAIL);
        verify(delivery, times(1)).deliver(eq(EMAIL), anyString(), eq("recovery"));
        assertThat(call("email/request", Map.of("email", EMAIL, "purpose", "login"), null).getStatus()).isEqualTo(429);
        assertThat(clientPost(desktop, "password/request", Map.of()).getStatus()).isEqualTo(429);
        assertThat(run(postJson(RESET, form).header("Authorization", "Bearer " + desktop)).getStatus()).isEqualTo(403);
        assertThat(call(RESET, form, web).getStatus()).isEqualTo(403);
        assertThat(parse(call("email/login", credentials(EMAIL, form.get("code")), null)).path("error").asText())
                .isEqualTo("invalid_code");
        assertThat(parse(clientPost(desktop, "password/change", Map.of("code", form.get("code"),
                "newPassword", form.get("newPassword")))).path("error").asText()).isEqualTo("invalid_code");
        var malformed = new HashMap<>(form);
        malformed.put("newPassword", "短密码");
        assertThat(parse(call(RESET, malformed, null)).path("error").asText()).isEqualTo("invalid_password");
        malformed.put("newPassword", form.get("newPassword"));
        malformed.put("challenge", secrets.token());
        invalidRecovery(malformed);
        malformed.put("challenge", "格式不正确");
        invalidRecovery(malformed);
        assertThat(count("qlm_pairing")).isOne();
        assertThat(count("qlm_session")).isEqualTo(4);
        form.put("email", "  " + EMAIL.toUpperCase(Locale.ROOT) + " ");
        var success = ok(RESET, form, null);
        assertThat(success.getHeader("Set-Cookie")).isNull();
        assertThat(parse(success)).isEqualTo(json.valueToTree(Map.of("reset", true)));
        assertThat(count("qlm_device")).isEqualTo(devices);
        assertThat(count("qlm_user")).isEqualTo(2);
        assertThat(count("qlm_session")).isOne();
        assertThat(count("qlm_email_code")).isZero();
        assertThat(count("qlm_pairing")).isZero();
        assertThat(clientMe(desktop).getStatus()).isEqualTo(401);
        assertThat(clientMe(pending).getStatus()).isEqualTo(401);
        assertThat(call("client/poll", Map.of("ticket", ticket.path("ticket").asText()), null).getStatus()).isEqualTo(404);
        assertThat(run(get(BASE + "me").cookie(web)).getStatus()).isEqualTo(401);
        me(untouched);
        invalidRecovery(form);
        var next = parse(ok("client/password/login", passwordForm(EMAIL, form.get("newPassword")), null));
        assertThat(parse(clientMe(next.get("token").asText())).path("userId").asText()).isEqualTo(user);
    }

    @Test void recoveryNeverRegistersOrChangesAUserWhoseBindingWasNotActiveAtIssue() throws Exception {
        var form = recovery(EMAIL);
        invalidRecovery(form);
        assertThat(count("qlm_user")).isZero();
        assertThat(count("qlm_session")).isZero();
        assertThat(count("qlm_device")).isZero();
        // 在同一封邮件的有效时间内建立绑定，之前的请求仍无权设置这个账号的密码。
        String raw = accounts.login("email", EMAIL, null);
        var session = accounts.authorize(raw, true);
        invalidRecovery(form);
        time.addAndGet(61000);
        db.update("UPDATE qlm_user SET status='disabled' WHERE id=?", session.user());
        var inactive = recovery(EMAIL);
        invalidRecovery(inactive);
        db.update("UPDATE qlm_user SET status='active' WHERE id=?", session.user());
        invalidRecovery(inactive);
        time.addAndGet(61000);
        var bound = recovery(EMAIL);
        db.update("UPDATE qlm_identity SET linked_at=linked_at+1 WHERE user_id=?", session.user());
        invalidRecovery(bound);
        time.addAndGet(61000);
        var changed = recovery(EMAIL);
        db.update("UPDATE qlm_identity SET password_hash=? WHERE user_id=?", LoginPassword.create("新的测试密码-1234"), session.user());
        invalidRecovery(changed);
        time.addAndGet(61000);
        var priorOwner = recovery(EMAIL);
        db.update("DELETE FROM qlm_user WHERE id=?", session.user());
        String later = accounts.login("email", EMAIL, null);
        invalidRecovery(priorOwner);
        assertThat(accounts.summary(accounts.authorize(later, true))).containsEntry("passwordSet", false);
    }

    @Test void recoverySharesAttemptLimitAndExpiryAndBindsTheLatestRequest() throws Exception {
        String raw = accounts.login("email", EMAIL, null);
        var saved = recovery(EMAIL);
        var other = recovery(ALT);
        var wrong = new HashMap<>(saved);
        wrong.put("challenge", other.get("challenge"));
        for (int i = 0; i < 5; i++) invalidRecovery(wrong);
        invalidRecovery(saved);
        time.addAndGet(61000);
        var expired = recovery(EMAIL);
        time.addAndGet(300000);
        invalidRecovery(expired);
        var previous = recovery(EMAIL);
        time.addAndGet(61000);
        var replacement = recovery(EMAIL);
        assertThat(previous.get("challenge")).isNotEqualTo(replacement.get("challenge"));
        previous.put("code", replacement.get("code"));
        invalidRecovery(previous);
        time.addAndGet(61000);
        replacement.put("code", send(EMAIL));
        invalidRecovery(replacement);
        assertThat(accounts.summary(accounts.authorize(raw, true))).containsEntry("passwordSet", false);
        time.addAndGet(61000);
        var last = recovery(EMAIL);
        assertThat(call(RECOVER, Map.of("email", EMAIL), null).getHeader("Retry-After")).isNotBlank();
        ok(RESET, last, null);
    }

    @Test void recoverySendAndResetLimitsRemainIndependentAndFailedDeliveryInvalidatesTheReceipt() throws Exception {
        accounts.login("email", EMAIL, null);
        for (int i = 0; i < 75; i++) limits.take("check/ip", "127.0.0.1", 75, 600);
        time.addAndGet(590000);
        var form = recovery(EMAIL);
        var throttled = call(RESET, form, null);
        assertThat(throttled.getStatus()).isEqualTo(429);
        assertThat(throttled.getHeader("Retry-After")).isEqualTo("10");
        assertThat(parse(throttled).path("retryAfter").asLong()).isEqualTo(10);
        time.addAndGet(10000);
        assertThat(call(RECOVER, Map.of("email", EMAIL), null).getStatus()).isEqualTo(429);
        ok(RESET, form, null);
        time.addAndGet(51000);
        doThrow(new Problem(503, "mail_failed", "模拟投递失败")).when(delivery).deliver(eq(EMAIL), anyString(), eq("recovery"));
        var failed = call(RECOVER, Map.of("email", EMAIL), null);
        assertThat(failed.getStatus()).isEqualTo(503);
        assertThat(failed.getHeader("Retry-After")).isEqualTo("60");
        assertThat(parse(failed).path("error").asText()).isEqualTo("mail_failed");
        assertThat(failed.getContentAsString()).doesNotContain(EMAIL, "challenge", "模拟投递失败");
        assertThat(count("qlm_email_code")).isZero();
    }

    @Test void onlyOneConcurrentRecoveryCanConsumeAReceiptAndChangeThePassword() throws Exception {
        accounts.login("email", EMAIL, null);
        var form = recovery(EMAIL);
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<MockHttpServletResponse> attempt = () -> {
                barrier.await(10, TimeUnit.SECONDS);
                return call(RESET, form, null);
            };
            var first = pool.submit(attempt);
            var second = pool.submit(attempt);
            var results = List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
            assertThat(results).extracting(MockHttpServletResponse::getStatus).containsExactlyInAnyOrder(200, 400);
            var refused = results.stream().filter(r -> r.getStatus() == 400).findFirst().orElseThrow();
            assertThat(parse(refused).path("error").asText()).isEqualTo("invalid_code");
        }
        assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_event WHERE event_type='change_password'", Integer.class)).isOne();
        assertThat(count("qlm_session")).isZero();
    }

    @Test void recoveryRequiresAnonymousSameOriginWebPageAndNeverReturnsALogin() throws Exception {
        var web = login(EMAIL);
        time.addAndGet(61000);
        var input = Map.of("email", EMAIL);
        String request = "password/recovery/request";
        String reset = "password/recovery/reset";
        assertThat(parse(run(get(BASE + "config"))).path("passwordRecovery").asBoolean()).isTrue();
        assertThat(call(request, input, null).getStatus()).isEqualTo(403);
        assertThat(run(post(BASE + request).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(input))
                .header("X-Qlm-Request", "1").header("X-Qlm-Session", "anonymous")).getStatus()).isEqualTo(403);
        assertThat(run(postJson(request, input).header("X-Qlm-Session", "anonymous").cookie(web)).getStatus()).isEqualTo(409);
        assertThat(run(postJson(RECOVER, input).header("Authorization", "anything")).getStatus()).isEqualTo(403);
        assertThat(parse(call(RECOVER, Map.of("email", "bad"), null)).path("error").asText()).isEqualTo("invalid_email");
        assertThat(parse(call(RECOVER, Map.of("email", "name@other.com"), null)).path("error").asText()).isEqualTo("qq_only");
        var sent = run(postJson(request, input).header("X-Qlm-Session", "anonymous"));
        assertThat(sent.getHeader("Set-Cookie")).isNull();
        var form = Map.of("email", EMAIL, "challenge", parse(sent).get("challenge").asText(),
                "code", inbox.get(EMAIL), "newPassword", "测试重置密码123");
        assertThat(run(postJson(reset, form).header("X-Qlm-Session", "anonymous").cookie(web)).getStatus()).isEqualTo(409);
        assertThat(run(postJson(reset, form).header("X-Qlm-Session", "anonymous").header("Authorization", "x")).getStatus()).isEqualTo(403);
        var result = run(postJson(reset, form).header("X-Qlm-Session", "anonymous"));
        assertThat(result.getStatus()).isEqualTo(200);
        assertThat(result.getHeader("Set-Cookie")).isNull();
        assertThat(count("qlm_session")).isZero();
        assertThat(count("qlm_device")).isZero();
        assertThat(count("qlm_user_agreement")).isOne();
        invalidRecovery(form);
    }

    private String issuePasswordCode(String token) throws Exception {
        time.addAndGet(61000);
        var reply = clientPost(token, "password/request", Map.of());
        assertThat(reply.getStatus()).isEqualTo(200);
        assertThat(parse(reply).get("retryAfter").asInt()).isEqualTo(60);
        verify(delivery, atLeastOnce()).deliver(eq(EMAIL), anyString(), eq("password"));
        return inbox.get(EMAIL);
    }

    @Test void passwordNeedsVerifiedMailboxThenOldPasswordOrSessionBoundCode() throws Exception {
        String first = " 白帆12345🌊 ";
        String second = "星".repeat(64);
        var signin = passwordForm(EMAIL, first);
        assertThat(parse(call("client/password/login", signin, null)).path("error").asText()).isEqualTo("invalid_credentials");
        assertThat(count("qlm_user")).isZero();
        var web = login(EMAIL);
        String desktop = accept(start(), web);
        assertThat(clientPost(desktop, "password/request", Map.of()).getStatus()).isEqualTo(403);
        assertThat(clientMe(desktop).getStatus()).isEqualTo(200);
        assertThat(clientPost(desktop, "password/request", Map.of("email", ALT)).getStatus()).isEqualTo(400);
        assertThat(clientPost(desktop, "password/request", Map.of()).getStatus()).isEqualTo(429);
        time.addAndGet(61000);
        var phone = nativeToken(EMAIL, "android", "password-android-installation");
        var create = new HashMap<>(Map.of("newPassword", first, "code", issuePasswordCode(desktop), "currentPassword", ""));
        assertThat(parse(clientPost(phone, "password/change", create)).path("error").asText()).isEqualTo("invalid_code");
        assertThat(parse(call("client/password/login", signin, null)).path("error").asText()).isEqualTo("invalid_credentials");
        for (String bad : List.of("1234567", " ".repeat(8), "a".repeat(65), "1234567\n")) {
            var invalid = new HashMap<>(create);
            invalid.put("newPassword", bad);
            assertThat(parse(clientPost(desktop, "password/change", invalid)).path("error").asText()).isEqualTo("invalid_password");
        }
        var profile = parse(clientPost(desktop, "password/change", create));
        assertThat(profile.get("passwordSet").booleanValue()).isTrue();
        String hash = db.queryForObject("SELECT password_hash FROM qlm_identity", String.class);
        assertThat(hash).startsWith("pbkdf2-sha256$").doesNotContain(first);
        assertThat(profile.toString()).doesNotContain(first, hash, EMAIL, create.get("code"));
        assertThat(clientMe(phone).getStatus()).isEqualTo(401);
        assertThat(run(get(BASE + "me").cookie(web)).getStatus()).isEqualTo(401);
        assertThat(parse(clientPost(desktop, "password/change", create)).path("error").asText()).isEqualTo("invalid_code");
        var result = ok("client/password/login", signin, null);
        assertThat(result.getHeader("Set-Cookie")).isNull();
        assertThat(parse(result).get("confirmWithin").asInt()).isEqualTo(120);
        var ios = parse(result).get("token").asText();
        assertThat(parse(clientMe(ios)).get("userId")).isEqualTo(profile.get("userId"));
        assertThat(clientPost(ios, "password/login", signin).getStatus()).isEqualTo(403);
        var wrong = Map.of("currentPassword", first.strip(), "newPassword", second);
        assertThat(parse(clientPost(ios, "password/change", wrong)).path("error").asText()).isEqualTo("invalid_credentials");
        assertThat(clientPost(ios, "password/change", Map.of("currentPassword", first, "newPassword", second, "code", "")).getStatus()).isEqualTo(200);
        assertThat(clientMe(desktop).getStatus()).isEqualTo(401);
        assertThat(parse(call("client/password/login", signin, null)).path("error").asText()).isEqualTo("invalid_credentials");
        var next = passwordForm(EMAIL, second);
        String replacement = parse(ok("client/password/login", next, null)).get("token").asText();
        assertThat(clientMe(ios).getStatus()).isEqualTo(401);
        assertThat(clientMe(replacement).getStatus()).isEqualTo(200);
        var reset = Map.of("code", issuePasswordCode(replacement), "newPassword", first);
        assertThat(clientPost(replacement, "password/change", reset).getStatus()).isEqualTo(200);
        assertThat(db.queryForObject("SELECT password_hash FROM qlm_identity", String.class)).isNotEqualTo(hash);
        db.update("UPDATE qlm_user SET status='disabled'");
        assertThat(parse(call("client/password/login", signin, null)).path("error").asText()).isEqualTo("invalid_credentials");
    }

    @Test void passwordAttemptsAreLimitedBeforeAuthenticationAndNeverCreateAnAccount() throws Exception {
        var body = passwordForm(EMAIL, "bad");
        for (int i = 0; i < 10; i++)
            assertThat(parse(call("client/password/login", body, null)).path("error").asText()).isEqualTo("invalid_credentials");
        assertThat(call("client/password/login", body, null).getStatus()).isEqualTo(429);
        assertThat(call("client/password/login", body, login(ALT)).getStatus()).isEqualTo(403);
        assertThat(count("qlm_user")).isOne();
    }

    private static String jpeg(int size) throws Exception {
        var image = new java.awt.image.BufferedImage(size, size, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var random = new Random(100);
        for (int x = 0; x < size; x++) for (int y = 0; y < size; y++) image.setRGB(x, y, random.nextInt());
        var output = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "jpeg", output);
        return Base64.getEncoder().encodeToString(output.toByteArray());
    }

    @Test void nativeProfileUpdatesOnlyOwnDeviceAndValidatesAvatarAtomically() throws Exception {
        String desktop = nativeToken(EMAIL, "windows", "desktop-profile-install");
        var before = parse(clientMe(desktop));
        time.addAndGet(61000);
        String mobile = nativeToken(EMAIL, "android", "android-profile-install");
        var form = new HashMap<>(Map.of("nickname", "晨曦", "deviceLabel", "卧室主机",
                "expectedNickname", before.get("nickname").asText(), "expectedDeviceLabel", "测试终端"));
        for (String bad : List.of("avatar-7", "https://example.invalid/a.jpg", "abc=", jpeg(97), "a".repeat(16001))) {
            form.put("avatar", bad);
            assertThat(parse(clientPost(desktop, "profile", form)).path("error").asText()).isEqualTo("invalid_avatar");
            assertThat(parse(clientMe(desktop))).isEqualTo(before);
        }
        form.put("avatar", "a".repeat(20480));
        assertThat(clientPost(desktop, "profile", form).getStatus()).isEqualTo(413);
        form.put("avatar", "avatar-4");
        var saved = parse(clientPost(desktop, "profile", form));
        assertThat(saved).isEqualTo(parse(clientMe(desktop)));
        var other = parse(clientMe(mobile));
        assertThat(other.path("avatar").asText()).isEqualTo("avatar-4");
        assertThat(other.path("nickname").asText()).isEqualTo("晨曦");
        assertThat(other.path("deviceLabel").asText()).isEqualTo("测试终端");
        assertThat(saved.path("deviceLabel").asText()).isEqualTo("卧室主机");
        assertThat(parse(clientPost(desktop, "profile", form)).path("error").asText()).isEqualTo("profile_changed");
        form.put("expectedNickname", "晨曦");
        assertThat(clientPost(desktop, "profile", form).getStatus()).isEqualTo(409);
        form.put("expectedDeviceLabel", "卧室主机");
        form.put("avatar", jpeg(96));
        assertThat(json.writeValueAsBytes(form).length).isGreaterThan(4096);
        var response = clientPost(desktop, "profile", form);
        assertThat(response.getContentAsByteArray().length).isLessThan(8192);
        var avatar = parse(response).get("avatar").asText();
        var decoded = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(Base64.getDecoder().decode(avatar)));
        assertThat(decoded.getWidth()).isEqualTo(96);
        form.remove("avatar");
        assertThat(parse(clientPost(desktop, "profile", form)).get("avatar").asText()).isEqualTo(avatar);
        form.put("avatar", "");
        assertThat(parse(clientPost(desktop, "profile", form)).get("avatar").asText()).isEmpty();
    }

    @Test void staleAvatarCannotOverwriteAnotherDeviceOrPartiallyCommitNames() throws Exception {
        var web = login(EMAIL);
        var token = accept(start(), web);
        var initial = parse(clientMe(token));
        var edit = new HashMap<>(Map.of("nickname", "归舟", "deviceLabel", "新名称",
                "expectedNickname", initial.get("nickname").asText(),
                "expectedDeviceLabel", initial.get("deviceLabel").asText(), "avatar", "avatar-2"));
        // 与真实客户端一样，只有本次资料读取带版本时才回传，兼容旧服务。
        if (initial.has("avatarRevision")) edit.put("expectedAvatarRevision", initial.get("avatarRevision").asText());
        ok("me/avatar", Map.of("avatar", "avatar-1"), web);
        int events = count("qlm_event");
        var conflict = clientPost(token, "profile", edit);
        assertThat(conflict.getStatus()).isEqualTo(409);
        assertThat(parse(conflict).path("error").asText()).isEqualTo("profile_changed");
        var current = parse(clientMe(token));
        assertThat(current.get("nickname")).isEqualTo(initial.get("nickname"));
        assertThat(current.get("deviceLabel")).isEqualTo(initial.get("deviceLabel"));
        assertThat(current.get("avatar").asText()).isEqualTo("avatar-1");
        assertThat(current.get("avatarRevision").asText()).matches("[a-f0-9]{64}")
                .isNotEqualTo(initial.get("avatarRevision").asText());
        assertThat(count("qlm_event")).isEqualTo(events);

        // 重新打开后可上传本机图片。另一个旧网页不能用此前看到的版本清空新图。
        var previous = me(web).get("avatarRevision").asText();
        assertThat(previous).isEqualTo(current.get("avatarRevision").asText());
        edit.put("expectedAvatarRevision", previous);
        edit.put("avatar", jpeg(96));
        var saved = parse(clientPost(token, "profile", edit));
        assertThat(saved.get("nickname").asText()).isEqualTo("归舟");
        assertThat(saved.get("deviceLabel").asText()).isEqualTo("新名称");
        assertThat(saved.get("avatar").asText()).startsWith("/9j/");
        assertThat(saved.get("avatarRevision").asText()).isNotEqualTo(previous);
        assertThat(saved.get("avatarRevision")).isEqualTo(me(web).get("avatarRevision"));
        var clear = Map.of("avatar", "", "expectedAvatarRevision", previous);
        assertThat(call("me/avatar", clear, web).getStatus()).isEqualTo(409);
        assertThat(parse(clientMe(token))).isEqualTo(saved);
        ok("me/avatar", Map.of("avatar", "", "expectedAvatarRevision", saved.get("avatarRevision").asText()), web);
        assertThat(parse(clientMe(token)).get("avatar").asText()).isEmpty();
    }

    @Test void webAndNativeAvatarEditsFromTheSameVersionHaveOneWinner() throws Exception {
        var web = login(EMAIL);
        var token = accept(start(), web);
        var initial = parse(clientMe(token));
        String revision = initial.get("avatarRevision").asText();
        assertThat(revision).matches("[a-f0-9]{64}").isNotEqualTo(me(login(ALT)).get("avatarRevision").asText());
        String nickname = initial.get("nickname").asText();
        String label = initial.get("deviceLabel").asText();
        int events = count("qlm_event");
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var nativeEdit = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return clientPost(token, "profile", Map.of("avatar", "avatar-3", "expectedAvatarRevision", revision,
                        "nickname", nickname, "deviceLabel", label,
                        "expectedNickname", nickname, "expectedDeviceLabel", label)).getStatus();
            });
            var webEdit = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return call("me/avatar", Map.of("avatar", "avatar-5", "expectedAvatarRevision", revision), web).getStatus();
            });
            assertThat(List.of(nativeEdit.get(15, TimeUnit.SECONDS), webEdit.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(count("qlm_event")).isEqualTo(events + 1);
        assertThat(me(web).get("avatar").asText()).isIn("avatar-3", "avatar-5");
    }

    @Test void webPasswordUsesSameCredentialWithoutElevatingSessionOrCreatingAccount() throws Exception {
        String password = "真实测试密码123";
        var body = Map.of("email", EMAIL, "password", password, "agreement", AccountSettings.AGREEMENT);
        assertThat(call("password/login", body, null).getStatus()).isEqualTo(400);
        assertThat(count("qlm_user")).isZero();
        var web = login(EMAIL);
        var session = me(web).get("sessions").get(0).get("id").asText();
        assertThat(run(postJson("password/login", body).cookie(web)
                .header("X-Qlm-Session", "anonymous")).getStatus()).isEqualTo(409);
        time.addAndGet(61000);
        ok("password/request", Map.of(), web);
        var create = Map.of("newPassword", password, "code", inbox.get(EMAIL));
        assertThat(run(postJson("password/change", create).cookie(web)
                .header("X-Qlm-Session", "stale")).getStatus()).isEqualTo(409);
        assertThat(run(postJson("password/change", create).cookie(web)
                .header("X-Qlm-Session", session)).getStatus()).isEqualTo(200);
        assertThat(me(web).get("passwordSet").asBoolean()).isTrue();
        ok("me/avatar", Map.of("avatar", "avatar-3"), web);
        var client = parse(ok("client/password/login", passwordForm(EMAIL, password), null)).get("token").asText();
        assertThat(parse(clientMe(client)).get("avatar").asText()).isEqualTo("avatar-3");
        var credential = ok("password/login", body, null).getCookie("__Host-qlm");
        var me = me(credential);
        assertThat(me.get("loginMethod").asText()).isEqualTo("password");
        assertThat(me.get("freshUntil").asLong()).isZero();
        assertThat(call("account/export", Map.of("confirmed", true), credential).getStatus()).isEqualTo(403);
        assertThat(call("devices/review", Map.of("code", start().get("code").asText()), credential).getStatus()).isEqualTo(403);
        var change = Map.of("newPassword", "next-password-123", "currentPassword", password);
        ok("password/change", change, credential);
        assertThat(clientMe(client).getStatus()).isEqualTo(401);
        assertThat(run(get(BASE + "me").cookie(web)).getStatus()).isEqualTo(401);
        assertThat(me(credential).get("sessions")).hasSize(1);
        assertThat(call("password/login", body, null).getStatus()).isEqualTo(400);
        assertThat(call("password/login", Map.of("email", EMAIL, "password", "next-password-123", "agreement", "old"), null)
                .getStatus()).isEqualTo(400);
    }

    @Test void standaloneDocumentsUseLocalPortalAndDiscardQueryParameters() throws Exception {
        for (var document : List.of("terms", "privacy")) {
            var response = run(get("/" + document + "/").param("next", "https://example.invalid/"));
            assertThat(response.getStatus()).isEqualTo(302);
            assertThat(response.getHeader("Location")).isEqualTo("/#" + document);
            assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
            assertThat(response.getCookies()).isEmpty();
        }
    }

    @Test void nativeMailIsOneUseBoundToInstallationAndNeverBecomesWebLogin() throws Exception {
        var form = nativeLoginForm(EMAIL, "windows", "desktop-installation-user-1");
        assertThat(call("email/login", credentials(EMAIL, form.get("code")), null).getStatus()).isEqualTo(400);
        var other = new HashMap<>(form);
        other.put("installation", "desktop-installation-other-user");
        assertThat(call("client/email/login", other, null).getStatus()).isEqualTo(400);
        other = new HashMap<>(form);
        other.remove("agreement");
        assertThat(parse(call("client/email/login", other, null)).path("error").asText()).isEqualTo("agreement");
        var raw = parse(ok("client/email/login", form, null)).get("token").asText();
        assertThat(nativeCall(raw,"", null).getStatus()).isEqualTo(403);
        assertThat(call("client/email/login", form, null).getStatus()).isEqualTo(400);
        assertThat(count("qlm_session")).isOne();
        var user = parse(clientMe(raw)).get("userId");
        assertThat(directory(raw).get("computers")).isEmpty();
        time.addAndGet(61000);
        var web = login(EMAIL);
        assertThat(me(web).get("userId")).isEqualTo(user);
        assertThat(me(web).get("devices")).hasSize(1);
        assertThat(me(web).get("computers")).isEmpty();
        assertThat(count("qlm_user")).isOne();
        time.addAndGet(61000);
        var replacement = nativeToken(EMAIL, "windows", "desktop-installation-user-1");
        assertThat(clientMe(raw).getStatus()).isEqualTo(401);
        assertThat(directory(replacement).get("computers")).isEmpty();
        assertThat(me(web).get("devices")).hasSize(1);
        assertThat(call("client/email/request", Map.of("email", ALT, "installation", "short",
                "platform","windows"), null).getStatus()).isEqualTo(400);
        assertThat(inbox).doesNotContainKey(ALT);
        assertThat(run(postJson("client/email/request", Map.of("email", ALT, "platform", "android",
                "installation","second-android-installation")).header("Authorization","Bearer " + raw)).getStatus())
                .isEqualTo(403);
    }

    @Test void updatedTermsRequireExplicitConsentAndKeepTheOldRecord() throws Exception {
        var web = login(EMAIL);
        db.update("UPDATE qlm_user_agreement SET revision='old'");
        me(web);
        assertThat(count("qlm_user_agreement")).isOne();
        time.addAndGet(61000);
        var form = nativeLoginForm(EMAIL, "windows", "desktop-updated-terms");
        form.put("agreement", "old");
        assertThat(call("client/email/login", form, null).getStatus()).isEqualTo(400);
        assertThat(count("qlm_user_agreement")).isOne();
        form.put("agreement", AccountSettings.AGREEMENT);
        ok("client/email/login", form, null);
        time.addAndGet(61000);
        login(EMAIL);
        assertThat(db.queryForList("SELECT revision FROM qlm_user_agreement", String.class))
                .containsExactlyInAnyOrder("old", AccountSettings.AGREEMENT);
    }

    @Test void signedComputerNeedsLiveMatchingSignalAndConfirmedSameAccountController() throws Exception {
        var key = new HostKey();
        var desktop = nativeToken(EMAIL, "windows", "windows-computer-000001");
        var peer = "123456789";
        time.addAndGet(61000);
        var android = nativeToken(EMAIL, "android", "android-controller-0001");
        var unrelated = nativeToken(ALT, "android", "android-controller-0002");
        assertThat(nativeCall(android, "join", key.sign(directory(android), true, "", "lan","")).getStatus())
                .isEqualTo(403);
        var join = key.sign(directory(desktop), true, "", "online", peer);
        var bad = new HashMap<>(join);
        bad.put("peer", "987654321");
        assertThat(nativeCall(desktop, "join", bad).getStatus()).isEqualTo(403);
        assertThat(directory(android).get("computers")).isEmpty();
        when(signal.read()).thenReturn(new SignalDirectory.Snapshot(true, Set.of(
                SignalDirectory.digest(peer, new HostKey().key()))));
        var joined = parse(nativeCall(desktop, "join", join));
        var item = joined.get("computers").get(0);
        var id = item.get("id").asText();
        assertThat(item.get("self").asBoolean()).isTrue();
        assertThat(item.get("publishing").asBoolean()).isTrue();
        assertThat(item.get("state").asText()).isEqualTo("unverified");
        assertThat(directory(unrelated).get("computers")).isEmpty();
        var select = Map.of("id", id);
        assertThat(nativeCall(unrelated, "resolve", select).getStatus()).isEqualTo(404);
        assertThat(nativeCall(android, "resolve", select).getStatus()).isEqualTo(409);
        assertThat(nativeCall(desktop, "resolve", select).getStatus()).isEqualTo(403);
        when(signal.read()).thenReturn(new SignalDirectory.Snapshot(true, Set.of(SignalDirectory.digest(peer, key.key()))));
        var beat = key.sign(joined, false, id, "online", peer);
        clearInvocations(signal);
        assertThat(nativeCall(desktop, "heartbeat", beat).getStatus()).isEqualTo(200);
        verify(signal, times(1)).read();
        var phone = directory(android);
        assertThat(phone.get("computers").get(0).get("state").asText()).isEqualTo("online");
        assertThat(phone.toString()).doesNotContain(peer, key.key(), desktop, beat.get("signature"));
        assertThat(parse(nativeCall(android, "resolve", select)).get("peer").asText()).isEqualTo(peer);
        when(signal.read()).thenReturn(SignalDirectory.Snapshot.unavailable());
        assertThat(nativeCall(android, "resolve", select).getStatus()).isEqualTo(409);
        when(signal.read()).thenReturn(new SignalDirectory.Snapshot(true, Set.of(SignalDirectory.digest(peer, key.key()))));
        time.addAndGet(ComputerDirectory.LIVE_MS);
        assertThat(nativeCall(android, "resolve", select).getStatus()).isEqualTo(409);
        assertThat(nativeCall(desktop, "heartbeat", beat).getStatus()).isEqualTo(200);
        var web = login(EMAIL);
        assertThat(me(web).get("computers").toString()).doesNotContain(peer, key.key(), beat.get("signature"));
        var exported = parse(ok("account/export", Map.of("confirmed",true), web)).get("computers");
        assertThat(exported).hasSize(1);
        assertThat(exported.get(0).path("label").asText()).isEqualTo("书房电脑");
        assertThat(exported.toString()).doesNotContain(peer, key.key(), id, desktop, beat.get("signature"));
        var remove = Map.of("id", id, "expectedLabel", "书房电脑");
        assertThat(nativeCall(android, "leave", remove).getStatus()).isEqualTo(403);
        ok("computers/rename", Map.of("id", id, "label", "家里的电脑", "expectedLabel", "书房电脑"), web);
        assertThat(call("computers/remove", remove, web).getStatus()).isEqualTo(409);
        assertThat(directory(android).get("computers").get(0).path("label").asText()).isEqualTo("家里的电脑");
        ok("computers/remove", Map.of("id", id, "expectedLabel", "家里的电脑"), web);
        assertThat(count("qlm_computer_status")).isZero();
        assertThat(nativeCall(android, "resolve", select).getStatus()).isEqualTo(404);
        assertThat(nativeCall(desktop, "heartbeat", beat).getStatus()).isEqualTo(404);
        assertThat(nativeCall(desktop, "join", join).getStatus()).isEqualTo(403);
        assertThat(directory(android).get("computers")).isEmpty();
        assertThat(me(web).get("devices")).hasSize(2);
    }

    @Test void lanOnlyAndLogoutNeverOfferAConnectionAndRejoinNeedsOriginalKey() throws Exception {
        var key = new HostKey();
        var desktop = nativeToken(EMAIL, "windows", "windows-computer-000001");
        var data = key.sign(directory(desktop), true, "", "lan", "");
        var joined = parse(nativeCall(desktop, "join", data));
        var id = joined.get("computers").get(0).path("id").asText();
        assertThat(joined.get("computers").get(0).path("state").asText()).isEqualTo("lan");
        assertThat(nativeCall(desktop, "heartbeat", key.sign(joined,false,id,"paused","")).getStatus()).isEqualTo(200);
        time.addAndGet(61000);
        var phone = nativeToken(EMAIL, "android", "second-control-device");
        assertThat(nativeCall(phone, "resolve", Map.of("id",id)).getStatus()).isEqualTo(409);
        assertThat(count("qlm_computer_status")).isEqualTo(1);
        verify(signal, never()).read();
        assertThat(run(postJson("client/logout", Map.of()).header("Authorization","Bearer " + desktop)).getStatus()).isEqualTo(200);
        assertThat(directory(phone).get("computers").get(0).path("state").asText()).isEqualTo("offline");
        assertThat(count("qlm_computer_status")).isZero();
        assertThat(count("qlm_computer")).isEqualTo(1);
        time.addAndGet(61000);
        var again = nativeToken(EMAIL, "windows", "windows-computer-000001");
        var fresh = directory(again);
        assertThat(fresh.get("computers").get(0).get("publishing").asBoolean()).isFalse();
        assertThat(nativeCall(again,"heartbeat",key.sign(fresh,false,id,"lan","")).getStatus()).isEqualTo(403);
        assertThat(nativeCall(again,"join",new HostKey().sign(fresh,true,id,"lan","")).getStatus()).isEqualTo(403);
        assertThat(nativeCall(again,"join",key.sign(fresh,true,id,"lan","")).getStatus()).isEqualTo(200);
        assertThat(nativeCall(again, "leave", Map.of("id",id,"expectedLabel","书房电脑")).getStatus()).isEqualTo(200);
        assertThat(directory(phone).get("computers")).isEmpty();
    }

    @Test void signupUsesSingleUseCodeAndPrivateCookie() throws Exception {
        var send = ok("email/request", Map.of("email", " Demo123@QQ.COM ", "purpose", "login"), null);
        String code = inbox.get(EMAIL);
        assertThat(code).matches("[0-9]{6}");
        assertThat(send.getContentAsString()).doesNotContain(code);
        assertThat(db.queryForObject("SELECT code_hash FROM qlm_email_code", String.class)).hasSize(64);
        var data = credentials(EMAIL, code);
        var res = ok("email/login", data, null);
        assertThat(res.getContentAsString()).isEmpty();
        assertThat(res.getHeader("Set-Cookie")).contains("HttpOnly", "Secure", "SameSite=Lax", "Max-Age=43200");
        var s = res.getCookie("__Host-qlm");
        var profile = me(s);
        assertThat(profile.get("email").asText()).isEqualTo("de***@qq.com");
        assertThat(profile.toString()).doesNotContain(EMAIL, s.getValue(), "token_hash");
        assertThat(call("email/login", data, null).getStatus()).isEqualTo(400);
        assertThat(count("qlm_user")).isEqualTo(1);
        assertThat(count("qlm_user_agreement")).isEqualTo(1);
        time.addAndGet(61000);
        assertThat(me(login(EMAIL)).get("userId")).isEqualTo(profile.get("userId"));
        assertThat(count("qlm_user")).isOne();
    }

    @Test void rejectsMalformedOrDisallowedMailAndMissingConsent() throws Exception {
        for (String email : List.of("a@other.com", "a@qq.com.org", "foo..b@qq.com", "x@qq.com\r\nbcc:b@qq.com", "xx@.qq.com", "@qq.com")) {
            assertThat(call("email/request", Map.of("email", email, "purpose", "login"), null).getStatus()).isEqualTo(400);
        }
        // QQ 专用环境下，客户端不可绕开网页的收件范围限制。
        var rejected = call("client/email/request", Map.of("email", "member@163.com", "platform", "android",
                "installation", "mail-scope-fixture-001"), null);
        assertThat(rejected.getStatus()).isEqualTo(400);
        assertThat(parse(rejected).path("error").asText()).isEqualTo("qq_only");
        assertThat(inbox).isEmpty();
        String code = send(EMAIL);
        assertThat(call("email/login", Map.of("email", EMAIL, "code", code), null).getStatus()).isEqualTo(400);
        assertThat(count("qlm_user")).isZero();
        ok("email/login", credentials(EMAIL, code), null);
    }

    @Test void cooldownIgnoresSpoofedForwardingAndFailedMailIsRemoved() throws Exception {
        doThrow(new Problem(503, "mail_failed", "模拟失败")).when(delivery).deliver(eq(EMAIL), anyString(), anyString());
        Map<String, String> request = Map.of("email", EMAIL, "purpose", "login");
        var failed = call("email/request", request, null);
        assertThat(failed.getStatus()).isEqualTo(503);
        assertThat(failed.getHeader("Retry-After")).isEqualTo("60");
        assertThat(parse(failed).get("retryAfter").asInt()).isEqualTo(60);
        assertThat(parse(failed).get("error").asText()).isEqualTo("mail_failed");
        assertThat(failed.getContentAsString()).doesNotContain(EMAIL, "模拟失败");
        assertThat(count("qlm_email_code")).isZero();
        var r = run(postJson("email/request", request).header("X-Forwarded-For", "192.0.2.1"));
        assertThat(r.getStatus()).isEqualTo(429);
        assertThat(r.getHeader("Retry-After")).isEqualTo("60");
    }

    @Test void concurrentVerificationHasOneWinner() throws Exception {
        String code = send(EMAIL);
        var barrier = new CyclicBarrier(6);
        try (var pool = Executors.newFixedThreadPool(6)) {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 6; i++) results.add(pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return call("email/login", credentials(EMAIL, code), null).getStatus();
            }));
            List<Integer> statuses = new ArrayList<>();
            for (var f : results) statuses.add(f.get(12, TimeUnit.SECONDS));
            assertThat(statuses).containsExactlyInAnyOrder(200, 400, 400, 400, 400, 400);
        }
        assertThat(count("qlm_session")).isOne();
    }

    @Test void wrongCodeExhaustionAndExpiry() throws Exception {
        String code = send(EMAIL);
        String wrong = code.equals("000000") ? "111111" : "000000";
        for (int i = 0; i < 5; i++)
            assertThat(call("email/login", credentials(EMAIL, wrong), null).getStatus()).isEqualTo(400);
        assertThat(call("email/login", credentials(EMAIL, code), null).getStatus()).isEqualTo(400);
        time.addAndGet(60000);
        String next = send(EMAIL);
        time.addAndGet(300000);
        assertThat(call("email/login", credentials(EMAIL, next), null).getStatus()).isEqualTo(400);
        assertThat(count("qlm_user")).isZero();
    }

    @Test void webBrowserOriginAndContentRules() throws Exception {
        var req = post(BASE + "logout").contentType("application/json").content("{}");
        assertThat(run(req).getStatus()).isEqualTo(403);
        var hostile = post(BASE + "logout").header("Origin", "https://elsewhere.invalid")
                .header("X-Qlm-Request", "1").contentType("application/json").content("{}");
        assertThat(run(hostile).getStatus()).isEqualTo(403);
        assertThat(run(postJson("logout", Map.of()).contentType("text/plain")).getStatus()).isEqualTo(415);
        assertThat(run(postJson("logout", "x".repeat(4100))).getStatus()).isEqualTo(413);
        assertThat(run(get(BASE + "config").header("Host", "untrusted.invalid")).getStatus()).isEqualTo(400);
        assertThat(run(postJson("me/rename", Map.of("nickname", "X", "userId", "other"))).getStatus()).isEqualTo(400);
        var config = run(get(BASE + "config"));
        assertThat(config.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(config.getHeader("Content-Security-Policy")).contains("frame-ancestors 'none'");
        assertThat(parse(config).get("wechat").asBoolean()).isFalse();
        assertThat(call("wechat/start", Map.of("purpose", "login"), null).getStatus()).isEqualTo(503);
    }

    @Test void refusesAmbiguousJsonBeforeBusinessLogic() throws Exception {
        var web = login(EMAIL);
        String before = me(web).get("nickname").asText();
        for (String input : List.of("null", "{\"nickname\":true}", "{\"nickname\":123.5}",
                "{\"nickname\":123456}", "{\"nickname\":\"one\",\"nickname\":\"two\"}",
                "{\"nickname\":\"one\"}{}", "{\"nickname\":" + "[".repeat(20) + "]".repeat(20) + "}")) {
            var res = run(postJson("me/rename", Map.of()).content(input).cookie(web));
            assertThat(res.getStatus()).as(input).isEqualTo(400);
            assertThat(parse(res).get("error").asText()).isEqualTo("invalid_input");
        }
        assertThat(me(web).get("nickname").asText()).isEqualTo(before);
        var data = Map.of("email", EMAIL, "code", 123456, "agreement", AccountSettings.AGREEMENT);
        assertThat(call("email/login", data, null).getStatus()).isEqualTo(400);
        var malformed = postJson("client/poll", Map.of("ticket", "ok")).header("Origin", "https://other.invalid");
        assertThat(run(malformed).getStatus()).isEqualTo(400);
    }

    @Test void rejectsConflictingSessionsAndNativeCallsWithBrowserCookies() throws Exception {
        var web = login(EMAIL);
        var another = login(ALT);
        assertThat(run(get(BASE + "me").cookie(web, another)).getStatus()).isEqualTo(403);
        var raw = accept(start(), web);
        assertThat(run(get(BASE + "client/me").header("Authorization", "Bearer " + raw).cookie(web)).getStatus()).isEqualTo(403);
        assertThat(run(get(BASE + "client/me").header("Authorization", "Bearer " + raw, "Bearer " + raw))
                .getStatus()).isEqualTo(400);
        assertThat(call("client/cancel", Map.of("ticket", "a".repeat(43)), web).getStatus()).isEqualTo(403);
        assertThat(run(get(BASE + "client/me").header("Authorization", "Bearer " + raw)).getStatus()).isEqualTo(200);
    }

    @Test void onlyTheCurrentBrowserProfileReportsItsOwnAddressWait() throws Exception {
        var web = login(EMAIL);
        int limitsBefore = count("qlm_limit");
        assertThat(me(web).get("emailRetryAfter").asInt()).isEqualTo(60);
        assertThat(me(web).toString()).doesNotContain(EMAIL);
        assertThat(count("qlm_limit")).isEqualTo(limitsBefore);
        assertThat(parse(run(get(BASE + "config"))).has("emailRetryAfter")).isFalse();
        time.addAndGet(59500);
        assertThat(me(web).get("emailRetryAfter").asInt()).isEqualTo(1);
        var other = login(ALT);
        time.addAndGet(500);
        assertThat(me(web).get("emailRetryAfter").asInt()).isZero();
        assertThat(me(other).get("emailRetryAfter").asInt()).isEqualTo(60);
        ok("email/request", Map.of("purpose", "verify"), web);
        assertThat(me(web).get("emailRetryAfter").asInt()).isEqualTo(60);
        var limited = call("email/request", Map.of("purpose", "close"), web);
        assertThat(limited.getStatus()).isEqualTo(429);
        assertThat(parse(limited).get("retryAfter")).isEqualTo(me(web).get("emailRetryAfter"));
    }

    @Test void finalSendReportsTheFullWindowAndRejectedRequestsNeverPushItBack() throws Exception {
        Map<String, String> body = Map.of("email", EMAIL, "purpose", "login");
        for (int i = 0; i < 6; i++) {
            if (i > 0) time.addAndGet(60000);
            var result = parse(ok("email/request", body, null));
            assertThat(result.get("expiresIn").asInt()).isEqualTo(300);
            assertThat(result.get("retryAfter").asInt()).isEqualTo(i == 5 ? 3300 : 60);
        }
        // 分钟与小时窗口同时生效时，客户端一次就能拿到准确的下一次申请时间。
        var both = call("email/request", body, null);
        assertThat(both.getStatus()).isEqualTo(429);
        assertThat(both.getHeader("Retry-After")).isEqualTo("3300");
        time.addAndGet(3299999L);
        var tooEarly = call("email/request", body, null);
        assertThat(tooEarly.getStatus()).isEqualTo(429);
        assertThat(parse(tooEarly).get("retryAfter").asInt()).isEqualTo(1);
        time.incrementAndGet();
        var next = parse(ok("email/request", body, null));
        assertThat(next.get("retryAfter").asInt()).isEqualTo(60);
        verify(delivery, times(7)).deliver(eq(EMAIL), anyString(), eq("login"));
    }

    @Test void failedResendRetiresOldProofAndKeepsTheRemainingDeliveryWait() throws Exception {
        String oldCode = send(EMAIL);
        time.addAndGet(60000L);
        doAnswer(call -> {
            time.addAndGet(8700L);
            throw new Problem(503, "mail_failed", "模拟投递超时");
        }).when(delivery).deliver(eq(EMAIL), anyString(), eq("login"));
        var failed = call("email/request", Map.of("email", EMAIL, "purpose", "login"), null);
        assertThat(failed.getStatus()).isEqualTo(503);
        assertThat(failed.getHeader("Retry-After")).isEqualTo("52");
        assertThat(parse(failed).get("retryAfter").asInt()).isEqualTo(52);
        assertThat(count("qlm_email_code")).isZero();
        assertThat(call("email/login",credentials(EMAIL, oldCode), null).getStatus()).isEqualTo(400);
        assertThat(count("qlm_user")).isZero();
    }

    @Test void hourLimitOutlivesMinuteWithoutCreatingOrExtendingAnyWindow() throws Exception {
        var web = login(EMAIL);
        for (int i = 1; i < 6; i++) {
            time.addAndGet(60000);
            assertThat(me(web).get("emailRetryAfter").asInt()).isZero();
            ok("email/request", Map.of("purpose", "verify"), web);
        }
        assertThat(me(web).get("emailRetryAfter").asInt()).isEqualTo(3300);
        time.addAndGet(60000);
        assertThat(me(web).get("emailRetryAfter").asInt()).isEqualTo(3240);
        var limited = call("email/request", Map.of("purpose", "verify"), web);
        assertThat(limited.getStatus()).isEqualTo(429);
        assertThat(parse(limited).get("retryAfter").asInt()).isEqualTo(3240);
        time.addAndGet(3240000);
        assertThat(me(web).get("emailRetryAfter").asInt()).isZero();
        ok("email/request", Map.of("purpose", "verify"), web);
        assertThat(me(web).get("emailRetryAfter").asInt()).isEqualTo(60);
    }

    @Test void browserChangeAndExpiry() throws Exception {
        Cookie web = login(EMAIL);
        ok("me/rename", Map.of("nickname", "  晨光  "), web);
        assertThat(me(web).get("nickname").asText()).isEqualTo("晨光");
        String emojiName = "🌟".repeat(24);
        ok("me/rename", Map.of("nickname", emojiName), web);
        assertThat(me(web).get("nickname").asText()).isEqualTo(emojiName);
        for (String bad : List.of("", "  ", emojiName + "星", "太长".repeat(20), "\u00a0\u00a0", "带\u202e反向符", "分\n行"))
            assertThat(call("me/rename", Map.of("nickname", bad), web).getStatus()).isEqualTo(400);
        time.addAndGet(Accounts.FRESH_MS);
        assertThat(call("email/request", Map.of("purpose", "close"), web).getStatus()).isEqualTo(403);
        time.addAndGet(Accounts.WEB_SECONDS * 1000L);
        assertThat(run(get(BASE + "me").cookie(web)).getStatus()).isEqualTo(401);
        limits.clean();
        assertThat(count("qlm_session")).isZero();
    }

    @Test void emailVerificationCanRenewOnlyItsOwnBrowserAndCannotRegisterSomeoneElse() throws Exception {
        var original = login(EMAIL);
        var other = login(ALT);
        var me = me(original);
        assertThat(me.get("canVerifyEmail").asBoolean()).isTrue();
        assertThat(me.get("canVerifyWechat").asBoolean()).isFalse();
        time.addAndGet(Accounts.FRESH_MS + 1);
        var request = Map.of("purpose","verify");
        var pending = start();
        var approval = Map.of("code", pending.get("code").asText());
        assertThat(call("devices/review", approval, original).getStatus()).isEqualTo(403);
        assertThat(call("email/request", Map.of("purpose","verify", "email",ALT), original).getStatus()).isEqualTo(400);
        assertThat(call("email/request", request, null).getStatus()).isEqualTo(401);
        ok("email/request", request, original);
        String proof = inbox.get(EMAIL);
        var body = Map.of("code", proof);
        assertThat(call("email/verify-session", body, other).getStatus()).isEqualTo(400);
        assertThat(call("email/login", credentials(EMAIL, proof), null).getStatus()).isEqualTo(400);
        var renewed = ok("email/verify-session", body, original).getCookie("__Host-qlm");
        assertThat(renewed.getValue()).isNotEqualTo(original.getValue());
        assertThat(run(get(BASE + "me").cookie(original)).getStatus()).isEqualTo(401);
        assertThat(me(renewed).get("userId")).isEqualTo(me.get("userId"));
        assertThat(me(renewed).get("sessions")).hasSize(1);
        assertThat(me(renewed).get("freshUntil").asLong()).isGreaterThan(time.get());
        assertThat(me(renewed).get("events").toString()).contains("verify_email");
        ok("devices/review", approval, renewed);
        assertThat(call("email/verify-session", body, renewed).getStatus()).isEqualTo(400);
        assertThat(count("qlm_user")).isEqualTo(2);
    }

    @Test void verificationIsBoundToTheOriginalSessionEvenForTheSameAccount() throws Exception {
        var a = login(EMAIL);
        time.addAndGet(61000);
        var b = login(EMAIL);
        time.addAndGet(61000);
        ok("email/request", Map.of("purpose","verify"), a);
        var body = Map.of("code", inbox.get(EMAIL));
        assertThat(call("email/verify-session", body, b).getStatus()).isEqualTo(400);
        var renewed = ok("email/verify-session", body, a).getCookie("__Host-qlm");
        assertThat(me(renewed).get("sessions")).hasSize(2);
        assertThat(me(b).get("userId")).isEqualTo(me(renewed).get("userId"));
    }

    @Test void reviewUsesServerTimeAndOnlyCompleteAsciiDeviceCodes() throws Exception {
        var web = login(EMAIL);
        var pending = start();
        String code = pending.get("code").asText();
        String compact = code.replace("-", "");
        for (String malformed : java.util.List.of(compact + "0", compact + "-", compact.substring(0, 2)
                + "-" + compact.substring(2), "ABCß-234", "ABIO-0123", "ABCD---2345")) {
            assertThat(call("devices/review", Map.of("code",malformed), web).getStatus()).isEqualTo(400);
        }
        time.addAndGet(298900);
        var detail = parse(ok("devices/review", Map.of("code",compact.toLowerCase(java.util.Locale.ROOT)), web));
        assertThat(detail.get("expiresAt").asLong() - detail.get("serverTime").asLong()).isEqualTo(1100);
        time.addAndGet(1100);
        assertThat(call("devices/approve", Map.of("code",code), web).getStatus()).isEqualTo(404);
        assertThat(me(web).get("approvals")).isEmpty();
    }

    @Test void staleLoginPageCannotSendCodesOrConsumeProofForAnotherSession() throws Exception {
        var old = login(EMAIL);
        var request = Map.of("purpose","login", "email", ALT);
        var rejected = run(postJson("email/request", request).cookie(old).header("X-Qlm-Session","anonymous"));
        assertThat(rejected.getStatus()).isEqualTo(409);
        assertThat(parse(rejected).get("error").asText()).isEqualTo("session_changed");
        var data = credentials(ALT, send(ALT));
        var wrongTab = run(postJson("email/login", data).cookie(old).header("X-Qlm-Session","anonymous"));
        assertThat(wrongTab.getStatus()).isEqualTo(409);
        assertThat(wrongTab.getHeader("Set-Cookie")).isNull();
        assertThat(count("qlm_user")).isEqualTo(1);
        var firstId = me(old).get("userId");
        ok("logout", Map.of(), old);
        // 浏览器可能尚未清除已过期的 Cookie。退出后原验证码仍可用于正确的登录表单。
        var valid = run(postJson("email/login", data).cookie(old).header("X-Qlm-Session","anonymous"));
        assertThat(valid.getStatus()).isEqualTo(200);
        assertThat(me(valid.getCookie("__Host-qlm")).get("userId")).isNotEqualTo(firstId);
    }

    @Test void legacyPasswordLoginOnlyReplacesThePreviousBrowserSessionAfterSuccess() throws Exception {
        var original = login(EMAIL);
        var old = login(ALT);
        time.addAndGet(61000);
        ok("password/request", Map.of(), original);
        String next = "本地密码验证123";
        ok("password/change", Map.of("newPassword", next, "code", inbox.get(EMAIL)), original);
        var pending = start();
        ok("devices/approve", Map.of("code", pending.get("code").asText()), old);
        var data = Map.of("email", EMAIL, "password", next, "agreement", AccountSettings.AGREEMENT);
        // 带会话标记的过时登录页和失败的登录都不能影响已有登录与授权。
        assertThat(run(postJson("password/login", data).cookie(old)
                .header("X-Qlm-Session", "anonymous")).getStatus()).isEqualTo(409);
        assertThat(call("password/login", Map.of("email", EMAIL, "password", "不匹配的密码123",
                "agreement", AccountSettings.AGREEMENT), old).getStatus()).isEqualTo(400);
        assertThat(me(old).get("approvals")).hasSize(1);
        // 旧版调用不携带会话标记。成功写入新凭据时，旧浏览器会话和它批准的登录应一同失效。
        var replacement = ok("password/login", data, old).getCookie("__Host-qlm");
        assertThat(run(get(BASE + "me").cookie(old)).getStatus()).isEqualTo(401);
        assertThat(call("client/poll", Map.of("ticket", pending.get("ticket").asText()), null).getStatus())
                .isEqualTo(404);
        assertThat(me(replacement).get("userId")).isEqualTo(me(original).get("userId"));
        assertThat(me(original).get("sessions")).hasSize(2);
    }

    @Test void switchingBrowserAccountDoesNotApplyStaleActionsOrClearItsCookie() throws Exception {
        var old = login(EMAIL);
        String first = me(old).get("sessions").get(0).get("id").asText();
        var other = login(ALT);
        String before = me(other).get("nickname").asText();
        var rename = run(postJson("me/rename", Map.of("nickname","旧标签页"))
                .cookie(other).header("X-Qlm-Session",first));
        assertThat(rename.getStatus()).isEqualTo(409);
        assertThat(parse(rename).get("error").asText()).isEqualTo("session_changed");
        var logout = run(postJson("logout", Map.of()).cookie(other).header("X-Qlm-Session",first));
        assertThat(logout.getStatus()).isEqualTo(409);
        assertThat(logout.getHeader("Set-Cookie")).isNull();
        assertThat(me(other).get("nickname").asText()).isEqualTo(before);
    }

    @Test void privateSnapshotDoesNotContainCredentialsAndNeedsFreshVerification() throws Exception {
        var web = login(EMAIL);
        var other = login(ALT);
        String token = accept(start(), web);
        var current = me(web);
        var data = Map.of("confirmed", true);
        assertThat(call("account/export", data, null).getStatus()).isEqualTo(401);
        for (Object value : List.of("true", 1, false)) {
            assertThat(call("account/export", Map.of("confirmed",value), web).getStatus()).isEqualTo(400);
        }
        assertThat(call("account/export", Map.of("confirmed",true, "userId",me(other).get("userId").asText()), web)
                .getStatus()).isEqualTo(400);
        var response = ok("account/export", data, web);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        var snapshot = parse(response);
        assertThat(snapshot.get("userId")).isEqualTo(current.get("userId"));
        assertThat(snapshot.get("emailHint").asText()).isEqualTo("de***@qq.com");
        assertThat(snapshot.get("wechatLinked").asBoolean()).isFalse();
        assertThat(snapshot.get("devices").get(0).get("label").asText()).isEqualTo("书房电脑");
        assertThat(snapshot.get("agreements").get(0).get("revision").asText()).isEqualTo(AccountSettings.AGREEMENT);
        assertThat(snapshot.toString()).doesNotContain(EMAIL, ALT, web.getValue(), token, "sessions",
                me(other).get("userId").asText(), "random-installation", current.get("devices").get(0).get("id").asText());
        for (var logged : current.get("sessions")) assertThat(snapshot.toString()).doesNotContain(logged.get("id").asText());
        assertThat(me(web).get("events").toString()).contains("account_export");
        ok("account/export", data, web);
        ok("account/export", data, web);
        assertThat(call("account/export", data, web).getStatus()).isEqualTo(429);
        time.addAndGet(Accounts.FRESH_MS);
        assertThat(call("account/export", data, web).getStatus()).isEqualTo(403);
    }

    @Test void filtersActivityAtTheDatabaseBeforePagingAndKeepsTheExportComplete() throws Exception {
        var web = login(EMAIL);
        var other = login(ALT);
        String user = accounts.authorize(web.getValue(), true).user();
        String path = "account/activity";
        for (int i = 0; i < 27; i++) {
            accounts.event(user, "approved");
            if (i % 2 == 0) accounts.event(user, "nickname");
        }
        for (String type : List.of("verify_wechat", "login_device", "logout", "revoke")) accounts.event(user, type);
        db.update("INSERT INTO qlm_event(id,user_id,event_type,happened_at) VALUES(?,?,?,?)",
                UUID.randomUUID().toString(), user, "approved", time.get() - 30L * 86400000);
        var first = parse(ok(path, Map.of("category","devices"), web));
        assertThat(first.get("items")).hasSize(12);
        String cursor = first.get("cursor").textValue();
        assertThat(cursor).isNotBlank();
        assertThat(call(path, Map.of("category","account","cursor",cursor), web).getStatus()).isEqualTo(404);
        assertThat(call(path, Map.of("category","devices","cursor",cursor), other).getStatus()).isEqualTo(404);
        time.incrementAndGet();
        accounts.event(user, "remove_device");
        var second = parse(ok(path, Map.of("category","devices","cursor",cursor), web));
        assertThat(second.get("items")).hasSize(12);
        var third = parse(ok(path, Map.of("category","devices","cursor",second.get("cursor").asText()), web));
        assertThat(third.get("items")).hasSize(3);
        assertThat(third.get("cursor").isNull()).isTrue();
        for (var page : List.of(first, second, third)) {
            page.get("items").forEach(e -> assertThat(e.get("type").asText()).isEqualTo("approved"));
        }
        var loginEvents = parse(ok(path, Map.of("category","login"), web)).get("items");
        assertThat(loginEvents).hasSize(6);
        assertThat(loginEvents.toString()).contains("verify_wechat", "login_email", "login_device", "registered")
                .doesNotContain("approved", "nickname");
        var account = parse(ok(path, Map.of("category","account"),web)).get("items");
        assertThat(account).hasSize(12);
        account.forEach(e -> assertThat(e.get("type").asText()).isEqualTo("nickname"));
        assertThat(parse(ok(path, Map.of("category","all"), web)).get("items")).isEqualTo(me(web).get("events"));
        var exported = parse(ok("account/export", Map.of("confirmed",true), web));
        assertThat(exported.get("events")).hasSize(48);
    }

    @Test void emptyActivityCategoriesAndInvalidInputsStayDistinct() throws Exception {
        Cookie web = login(EMAIL);
        String path = "account/activity";
        assertThat(call(path, Map.of("category","devices"), null).getStatus()).isEqualTo(401);
        for (var category : List.of("devices","account")) {
            var page = parse(ok(path, Map.of("category",category), web));
            assertThat(page.get("items")).isEmpty();
            assertThat(page.get("cursor").isNull()).isTrue();
        }
        for (String bad : List.of("", "Devices", "newer", "login ", "all,account")) {
            assertThat(call(path, Map.of("category",bad), web).getStatus()).isEqualTo(400);
        }
        assertThat(call(path, Map.of(), web).getStatus()).isEqualTo(400);
        assertThat(call(path, Map.of("category","login","cursor","bad"), web).getStatus()).isEqualTo(400);
    }

    @Test void activityUsesScopedCursorEvenForTiedTimesAndExcludesExpiredEvents() throws Exception {
        var first = login(EMAIL);
        var second = login(ALT);
        var user = accounts.authorize(first.getValue(), true).user();
        for (int i=0; i<25; i++) accounts.event(user, "qa_" + i);
        db.update("INSERT INTO qlm_event(id,user_id,event_type,happened_at) VALUES(?,?,?,?)",
                UUID.randomUUID().toString(), user, "expired", time.get() - 30L*86400000);
        var initial = me(first);
        assertThat(initial.get("events")).hasSize(12);
        var cursor = initial.get("eventCursor").asText();
        assertThat(call("account/activity",Map.of("cursor",cursor), second).getStatus()).isEqualTo(404);
        assertThat(call("account/activity",Map.of("cursor","invalid"), first).getStatus()).isEqualTo(400);
        Set<String> seen = new HashSet<>();
        initial.get("events").forEach(event -> seen.add(event.get("type").asText()));
        time.incrementAndGet();
        accounts.event(user, "newer");
        int loaded = 0;
        while (cursor != null) {
            var page = parse(ok("account/activity",Map.of("cursor",cursor), first));
            assertThat(++loaded).isLessThanOrEqualTo(2);
            page.get("items").forEach(e -> assertThat(seen.add(e.get("type").asText())).isTrue());
            cursor = page.get("cursor").textValue();
        }
        assertThat(seen).hasSize(27).contains("registered","login_email","qa_24").doesNotContain("newer","expired");
        var summary = parse(ok("account/export", Map.of("confirmed",true), first));
        assertThat(summary.get("events")).hasSize(28);
        assertThat(summary.get("eventsTruncated").asBoolean()).isFalse();
    }

    @Test void logoutAndRevokeOtherSessions() throws Exception {
        var first = login(EMAIL);
        time.addAndGet(61000);
        var other = login(EMAIL);
        assertThat(me(first).get("sessions")).hasSize(2);
        ok("sessions/revoke", Map.of("id", "others"), first);
        assertThat(run(get(BASE + "me").cookie(other)).getStatus()).isEqualTo(401);
        assertThat(me(first).get("sessions")).hasSize(1);
        ok("logout", Map.of(), first);
        ok("logout", Map.of(), first);
        assertThat(run(get(BASE + "me").cookie(first)).getStatus()).isEqualTo(401);
    }

    @Test void webRevocationOnlyCountsLiveSessionsAndApprovals() throws Exception {
        var web = login(EMAIL);
        var device = accounts.authorize(accept(start(), web), false);
        var approval = start();
        long expiresAt = time.get() + approval.get("expiresIn").asLong() * 1000L;
        ok("devices/approve", Map.of("code", approval.get("code").asText()), web);
        // 未确认的登录刚好到期。后台清理前后，页面应当得到相同结果。
        time.set(device.end());
        assertThat(me(web).get("sessions")).hasSize(1);
        assertThat(call("sessions/revoke", Map.of("id", device.id()), web).getStatus()).isEqualTo(404);
        time.set(expiresAt);
        assertThat(me(web).get("approvals")).isEmpty();
        int before = count("qlm_event");
        ok("sessions/revoke", Map.of("id", "others"), web);
        assertThat(count("qlm_event")).isEqualTo(before);
        // 仅剩有效的待领取授权时仍可撤销。重复操作不再增加活动记录。
        var pending = start();
        ok("devices/approve", Map.of("code", pending.get("code").asText()), web);
        before = count("qlm_event");
        ok("sessions/revoke", Map.of("id", "others"), web);
        ok("sessions/revoke", Map.of("id", "others"), web);
        assertThat(count("qlm_event")).isEqualTo(before + 1);
        assertThat(call("client/poll", Map.of("ticket", pending.get("ticket").asText()), null)
                .getStatus()).isEqualTo(404);
        assertThat(me(web).get("devices")).hasSize(1);
    }

    @Test void unchangedNamesDoNotCreateActivityAndStillCheckOriginalValues() throws Exception {
        var web = login(EMAIL);
        String desktop = accept(start(), web);
        assertThat(clientMe(desktop).getStatus()).isEqualTo(200);
        var join = new HostKey().sign(directory(desktop), true, "", "lan", "");
        assertThat(nativeCall(desktop, "join", join).getStatus()).isEqualTo(200);
        var profile = me(web);
        String nickname = profile.get("nickname").asText();
        String device = profile.get("devices").get(0).get("id").asText();
        String computer = profile.get("computers").get(0).get("id").asText();
        int before = count("qlm_event");
        // 旧网页不传原值。新网页传入原值时，即使新名称与当前名称相同，也要先核对原值。
        ok("me/rename", Map.of("nickname", " " + nickname + " "), web);
        ok("me/rename", Map.of("nickname", nickname, "expectedNickname", nickname), web);
        ok("devices/rename", Map.of("id", device, "label", " 书房电脑 "), web);
        ok("devices/rename", Map.of("id", device, "label", "书房电脑", "expectedLabel", "书房电脑"), web);
        ok("computers/rename", Map.of("id", computer, "label", " 书房电脑 ", "expectedLabel", "书房电脑"), web);
        assertThat(call("me/rename", Map.of("nickname", nickname, "expectedNickname", "旧昵称"), web)
                .getStatus()).isEqualTo(409);
        assertThat(call("devices/rename", Map.of("id", device, "label", "书房电脑", "expectedLabel", "旧设备名"), web)
                .getStatus()).isEqualTo(409);
        assertThat(call("computers/rename", Map.of("id", computer, "label", "书房电脑", "expectedLabel", "旧备注"), web)
                .getStatus()).isEqualTo(409);
        assertThat(count("qlm_event")).isEqualTo(before);
    }

    @Test void clientProfileContainsOnlyItsOwnRegisteredLabelAndTracksWebChanges() throws Exception {
        var web = login(EMAIL);
        String local = accept(start(), web);
        var phone = parse(ok("client/start", Map.of("platform","android", "label","移动设备 🌟",
                "installation", "random-installation-id-01"), null));
        String mobile = accept(phone, web, "移动设备 🌟");
        var desktop = parse(run(get(BASE + "client/me").header("Authorization", "Bearer " + local)));
        assertThat(desktop.get("deviceLabel").asText()).isEqualTo("书房电脑");
        assertThat(desktop.toString()).doesNotContain("移动设备", "devices", "session", "installation", "email");
        assertThat(desktop.size()).isEqualTo(8);
        assertThat(desktop.get("avatarRevision").asText()).matches("[a-f0-9]{64}");
        assertThat(desktop.get("passwordSet").booleanValue()).isFalse();
        assertThat(desktop.get("avatar").asText()).isEmpty();
        var webProfile = me(web);
        assertThat(webProfile.has("deviceLabel")).isFalse();
        var id = db.queryForObject("SELECT id FROM qlm_device WHERE platform='android'", String.class);
        ok("devices/rename", Map.of("id",id,"label","手机工作台"), web);
        var updated = parse(run(get(BASE + "client/me").header("Authorization", "Bearer " + mobile)));
        assertThat(updated.get("deviceLabel").asText()).isEqualTo("手机工作台");
        assertThat(updated.get("userId")).isEqualTo(desktop.get("userId"));
        assertThat(updated.toString()).doesNotContain("书房电脑", "移动设备");
        assertThat(parse(run(get(BASE + "client/me").header("Authorization", "Bearer " + local))))
                .isEqualTo(desktop);
        var session = accounts.authorize(mobile, false);
        ok("devices/remove", Map.of("id",id), web);
        assertThatThrownBy(() -> accounts.summary(session)).isInstanceOf(Problem.class);
        assertThat(run(get(BASE + "client/me").header("Authorization", "Bearer " + local)).getStatus()).isEqualTo(200);
    }

    @Test void concurrentEditsWithTheSameOriginalNameHaveOneWinner() throws Exception {
        var web = login(EMAIL);
        String before = me(web).path("nickname").asText();
        int events = count("qlm_event");
        var barrier = new CyclicBarrier(3);
        try (var pool = Executors.newFixedThreadPool(3)) {
            List<Future<Integer>> results = new ArrayList<>();
            for (String value : List.of("晴天", "晴雨", "晴空")) {
                results.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    var response = call("me/rename", Map.of("nickname", value, "expectedNickname", before), web);
                    if (response.getStatus() == 409) {
                        assertThat(parse(response).path("error").asText()).isEqualTo("profile_changed");
                    }
                    return response.getStatus();
                }));
            }
            List<Integer> statuses = new ArrayList<>();
            for (var f : results) statuses.add(f.get(12, TimeUnit.SECONDS));
            assertThat(statuses).containsExactlyInAnyOrder(200, 409, 409);
        }
        assertThat(count("qlm_event")).isEqualTo(events + 1);
        assertThat(me(web).path("nickname").asText()).isIn("晴天","晴雨","晴空");
    }

    @Test void staleDeviceEditsCannotAlterRenamedDevicesOrRemoveReplacementSessions() throws Exception {
        var web = login(EMAIL);
        var other = login(ALT);
        String raw = accept(start(), web);
        var session = accounts.authorize(raw, false);
        String id = session.device();
        var removal = Map.of("id", id, "expectedLabel", "书房电脑", "expectedSessionId", session.id());
        assertThat(call("devices/remove", removal, other).getStatus()).isEqualTo(404);
        assertThat(call("devices/remove", Map.of("id",id,"expectedLabel","书房电脑"), web).getStatus()).isEqualTo(400);
        assertThat(call("devices/remove", Map.of("id",id,"expectedSessionId",""), web).getStatus()).isEqualTo(400);
        ok("devices/rename", Map.of("id", id, "expectedLabel", "书房电脑", "label", "Work PC"), web);
        int before = count("qlm_event");
        assertThat(call("devices/rename", Map.of("id", id, "expectedLabel", "work pc", "label", "不应生效"),
                web).getStatus()).isEqualTo(409);
        var changed = call("devices/remove", removal, web);
        assertThat(changed.getStatus()).isEqualTo(409);
        assertThat(parse(changed).path("error").asText()).isEqualTo("profile_changed");
        assertThat(changed.getContentAsString()).doesNotContain(session.id(), "Work PC");
        assertThat(count("qlm_event")).isEqualTo(before);
        var replacement = accept(start(), web);
        var next = accounts.authorize(replacement, false);
        assertThat(session.id()).isNotEqualTo(next.id());
        assertThat(next.device()).isEqualTo(id);
        for (String old : List.of("", session.id())) {
            assertThat(call("devices/remove", Map.of("id", id, "expectedLabel", "Work PC",
                    "expectedSessionId", old), web).getStatus()).isEqualTo(409);
        }
        assertThat(accounts.clientSummary(next).get("deviceLabel")).isEqualTo("Work PC");
        ok("devices/remove", Map.of("id", id, "expectedLabel", "Work PC", "expectedSessionId", next.id()), web);
        assertThat(count("qlm_device")).isZero();
        assertThat(run(get(BASE + "client/me").header("Authorization", "Bearer " + replacement)).getStatus()).isEqualTo(401);
    }

    @Test void staleActiveSelectionDoesNotDeleteAnAlreadySignedOutDevice() throws Exception {
        var web = login(EMAIL);
        String raw = accept(start(), web);
        var session = accounts.authorize(raw, false);
        accounts.logout(session);
        String id = session.device();
        assertThat(call("devices/remove", Map.of("id", id, "expectedLabel", "书房电脑",
                "expectedSessionId", session.id()), web).getStatus()).isEqualTo(409);
        assertThat(count("qlm_device")).isOne();
        ok("devices/remove", Map.of("id", id, "expectedLabel", "书房电脑", "expectedSessionId", ""), web);
        assertThat(count("qlm_device")).isZero();
    }

    @Test void authorizeDeviceOnceAndRevokeImmediately() throws Exception {
        var web = login(EMAIL);
        var p = start();
        var ticket = Map.of("ticket", p.get("ticket").asText());
        assertThat(parse(ok("client/poll", ticket, null)).get("status").asText()).isEqualTo("waiting");
        var raw = accept(p, web);
        assertThat(call("client/poll", ticket, null).getStatus()).isEqualTo(404);
        var cli = run(get(BASE + "client/me").header("Authorization", "Bearer " + raw));
        assertThat(cli.getStatus()).isEqualTo(200);
        assertThat(cli.getContentAsString()).doesNotContain("email", "sessions", "wechat", "\"password\"", "hash", "address");
        assertThat(parse(cli).get("passwordSet").isBoolean()).isTrue();
        assertThat(run(get(BASE + "me").cookie(new Cookie("__Host-qlm", raw))).getStatus()).isEqualTo(403);
        assertThat(run(get(BASE + "client/me").header("Authorization", "Bearer " + web.getValue())).getStatus()).isEqualTo(403);
        String id = me(web).get("devices").get(0).get("id").asText();
        ok("devices/rename", Map.of("label", "工作间", "id", id), web);
        assertThat(me(web).get("devices").get(0).get("label").asText()).isEqualTo("工作间");
        ok("devices/remove", Map.of("id", id), web);
        assertThat(run(get(BASE + "client/me").header("Authorization", "Bearer " + raw)).getStatus()).isEqualTo(401);
        assertThat(me(web).get("devices")).isEmpty();
    }

    @Test void reviewSeparatesThisRequestFromTheExistingAccountLocalAlias() throws Exception {
        var web = login(EMAIL);
        var other = login(ALT);
        var original = start();
        var input = Map.of("code", original.get("code").asText());
        assertThat(parse(ok("devices/review", input, web)).has("registeredLabel")).isFalse();
        accept(original, web);
        String id = me(web).get("devices").get(0).get("id").asText();
        ok("devices/rename", Map.of("id", id, "label", "私有备注 🌙"), web);

        var next = start();
        input = Map.of("code", next.get("code").asText());
        var detail = parse(ok("devices/review", input, web));
        assertThat(detail.path("label").asText()).isEqualTo("书房电脑");
        assertThat(detail.path("registeredLabel").asText()).isEqualTo("私有备注 🌙");
        assertThat(detail.toString()).doesNotContain("installation", "install_hash", id);
        var outside = parse(ok("devices/review", input, other));
        assertThat(outside.has("registeredLabel")).isFalse();
        assertThat(outside.toString()).doesNotContain("私有备注");
        accept(next, web);
        assertThat(me(web).get("devices")).hasSize(1);
        assertThat(me(web).get("devices").get(0).get("label").asText()).isEqualTo("私有备注 🌙");
        assertThat(me(other).get("devices")).isEmpty();
    }

    private MockHttpServletResponse clientMe(String raw) throws Exception {
        return run(get(BASE + "client/me").header("Authorization", "Bearer " + raw));
    }

    private JsonNode deviceSession(Cookie web) throws Exception {
        for (var session : me(web).get("sessions")) {
            if (!session.get("deviceId").asText().isEmpty()) return session;
        }
        throw new AssertionError("没有设备会话");
    }

    @Test void losingTheTicketReplyLeavesOnlyAShortUnconfirmedLogin() throws Exception {
        var web = login(EMAIL);
        long start = time.get();
        var raw = accept(start(), web);
        var pending = accounts.authorize(raw, false);
        assertThat(pending.pendingReceipt()).isTrue();
        var row = deviceSession(web);
        assertThat(row.path("pendingReceipt").asBoolean()).isTrue();
        assertThat(row.path("expiresAt").asLong()).isEqualTo(start + 120000L);
        assertThat(me(web).toString()).doesNotContain(raw, "login_device");
        // 网页和客户端的登录空间彼此隔离，误用 Cookie 不能确认设备凭据。
        assertThat(run(get(BASE + "me").cookie(new Cookie("__Host-qlm", raw))).getStatus()).isEqualTo(403);
        assertThatThrownBy(() -> accounts.clientSummary(accounts.authorize(web.getValue(), true)))
                .isInstanceOf(Problem.class);
        time.addAndGet(120000L);
        assertThat(clientMe(raw).getStatus()).isEqualTo(401);
        assertThatThrownBy(() -> accounts.clientSummary(pending)).isInstanceOf(Problem.class);
        assertThat(me(web).get("sessions")).hasSize(1);
        assertThat(me(web).get("devices")).hasSize(1);
        assertThat(me(web).toString()).doesNotContain("login_device");
    }

    @Test void delayedReceiptUpdatesBothActivityTimesBeforeRegularRefresh() throws Exception {
        var web = login(EMAIL);
        String raw = accept(start(), web);
        long confirmed = time.addAndGet(42000L);
        assertThat(clientMe(raw).getStatus()).isEqualTo(200);
        assertThat(deviceSession(web).get("seenAt").asLong()).isEqualTo(confirmed);
        assertThat(me(web).get("devices").get(0).get("seenAt").asLong()).isEqualTo(confirmed);
        // 确认后继续按分钟合并普通访问的时间更新。
        time.addAndGet(30000L);
        assertThat(parse(clientSessions(raw)).get("sessions").get(0).get("seenAt").asLong()).isEqualTo(confirmed);
        long next = time.addAndGet(31000L);
        assertThat(clientMe(raw).getStatus()).isEqualTo(200);
        assertThat(deviceSession(web).get("seenAt").asLong()).isEqualTo(next);
        assertThat(me(web).get("devices").get(0).get("seenAt").asLong()).isEqualTo(next);
    }

    @Test void onlySuccessfulReceiptRecordsTheSameInstantInActivityAndDeviceHistory() throws Exception {
        var web = login(EMAIL);
        String raw = accept(start(), web);
        long issued = time.get();
        time.addAndGet(61000L);
        // 超过普通访问的合并间隔，尚未确认的会话也不能通过一次失败的请求刷新访问时间。
        assertThat(clientSessions(raw).getStatus()).isEqualTo(403);
        assertThat(deviceSession(web).get("seenAt").asLong()).isEqualTo(issued);
        assertThat(me(web).get("devices").get(0).get("seenAt").asLong()).isEqualTo(issued);
        // 同一请求内时间会向前走。跨分钟时，活动列表不能显示登录晚于该设备的上次访问。
        when(clock.millis()).thenAnswer(call -> time.incrementAndGet());
        assertThat(clientMe(raw).getStatus()).isEqualTo(200);
        long confirmed = deviceSession(web).get("seenAt").asLong();
        assertThat(confirmed).isGreaterThan(issued + 61000L);
        assertThat(me(web).get("devices").get(0).get("seenAt").asLong()).isEqualTo(confirmed);
        assertThat(db.queryForObject("SELECT happened_at FROM qlm_event WHERE event_type='login_device'",
                Long.class)).isEqualTo(confirmed);
    }

    @Test void simultaneousReceiptsCommitOneLoginWithoutExtendingTheOriginalWeek() throws Exception {
        var web = login(EMAIL);
        long start = time.get();
        long end = start + 604800000L;
        var raw = accept(start(), web);
        var snapshot = accounts.authorize(raw, false);
        time.addAndGet(119999L);
        try (var pool = Executors.newFixedThreadPool(4)) {
            var sync = new CyclicBarrier(4);
            var calls = new ArrayList<Future<Map<String,Object>>>();
            // 复现四个请求都已通过鉴权，但尚未取得账号锁的情况。
            for (int i=0; i<4; i++) calls.add(pool.submit(() -> {
                sync.await(3, TimeUnit.SECONDS);
                return accounts.clientSummary(snapshot);
            }));
            for (var call : calls) assertThat(call.get(6, TimeUnit.SECONDS))
                    .containsEntry("expiresAt", end).doesNotContainKeys("pendingReceipt","email","sessions");
        }
        var row = deviceSession(web);
        assertThat(row.get("pendingReceipt").asBoolean()).isFalse();
        assertThat(row.get("seenAt").asLong()).isEqualTo(time.get());
        assertThat(me(web).get("devices").get(0).get("seenAt").asLong()).isEqualTo(time.get());
        assertThat(row.get("expiresAt").asLong()).isEqualTo(end);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_event WHERE event_type='login_device'",
                Integer.class)).isOne();
        time.set(end - 1L);
        assertThat(parse(clientMe(raw)).get("expiresAt").asLong()).isEqualTo(end);
        time.incrementAndGet();
        assertThat(clientMe(raw).getStatus()).isEqualTo(401);
    }

    @Test void revocationLogoutAndDeviceReplacementWinOverLateReceipt() throws Exception {
        var web = login(EMAIL);
        var first = accounts.authorize(accept(start(), web), false);
        ok("sessions/revoke", Map.of("id", first.id()), web);
        assertThatThrownBy(() -> accounts.clientSummary(first)).isInstanceOf(Problem.class);
        var old = accounts.authorize(accept(start(), web), false);
        var raw = accept(start(), web);
        assertThatThrownBy(() -> accounts.clientSummary(old)).isInstanceOf(Problem.class);
        var replacement = accounts.authorize(raw, false);
        assertThat(run(postJson("client/logout", Map.of()).header("Authorization", "Bearer " + raw))
                .getStatus()).isEqualTo(200);
        assertThatThrownBy(() -> accounts.clientSummary(replacement)).isInstanceOf(Problem.class);
        var last = accounts.authorize(accept(start(), web), false);
        ok("devices/remove", Map.of("id", last.device()), web);
        assertThatThrownBy(() -> accounts.clientSummary(last)).isInstanceOf(Problem.class);
        assertThat(me(web).get("sessions")).hasSize(1);
        assertThat(me(web).toString()).doesNotContain("login_device");
    }

    @Test void legacyClientSessionKeepsItsShorterExplicitExpiration() throws Exception {
        var web = login(EMAIL);
        var first = accounts.authorize(accept(start(), web), false);
        accounts.logout(first);
        var raw = "L".repeat(43);
        long expiry = time.get() + 340000L;
        // 旧应用写入的列清单不含新字段，读取资料不能将旧记录延期七天。
        db.update("INSERT INTO qlm_session(id,user_id,token_hash,login_method,device_id,started_at,seen_at,expires_at)"
                        + " VALUES (?,?,?,?,?,?,?,?)", UUID.randomUUID().toString(), first.user(),
                secrets.hash("session", raw), "device", first.device(), time.get(), time.get(), expiry);
        assertThat(accounts.authorize(raw, false).pendingReceipt()).isFalse();
        assertThat(parse(clientMe(raw)).path("expiresAt").asLong()).isEqualTo(expiry);
        time.set(expiry);
        assertThat(clientMe(raw).getStatus()).isEqualTo(401);
    }

    @Test void deviceReuseRotatesSessionAndPreservesAlias() throws Exception {
        var web = login(EMAIL);
        var first = accept(start(), web);
        String id = me(web).get("devices").get(0).get("id").asText();
        ok("devices/rename", Map.of("label", "教学机", "id", id), web);
        var second = accept(start(), web);
        assertThat(first).isNotEqualTo(second);
        assertThat(run(get(BASE + "client/me").header("Authorization", "Bearer " + first)).getStatus()).isEqualTo(401);
        assertThat(count("qlm_device")).isOne();
        assertThat(me(web).get("devices").get(0).get("label").asText()).isEqualTo("教学机");
        assertThat(run(postJson("client/logout", Map.of()).header("Authorization", "Bearer " + second)).getStatus()).isEqualTo(200);
        assertThat(count("qlm_session")).isOne();
    }

    @Test void cannotChangeOtherUsersDevicesOrSessions() throws Exception {
        var first = login(EMAIL);
        var other = login(ALT);
        accept(start(), first);
        var data = me(first);
        String id = data.get("devices").get(0).get("id").asText();
        var sid = data.get("sessions").get(0).get("id").asText();
        assertThat(call("devices/rename", Map.of("label", "修改", "id", id), other).getStatus()).isEqualTo(404);
        assertThat(call("devices/remove", Map.of("id", id), other).getStatus()).isEqualTo(404);
        assertThat(call("sessions/revoke", Map.of("id", sid), other).getStatus()).isEqualTo(404);
        assertThat(me(first).get("devices")).hasSize(1);
        assertThat(me(first).get("sessions")).hasSize(2);
        assertThat(me(other).get("devices")).isEmpty();
    }

    @Test void cancelAndExpirePairingAndRevokePendingApproval() throws Exception {
        var web = login(EMAIL);
        var first = start();
        ok("client/cancel", Map.of("ticket", first.get("ticket").asText()), null);
        assertThat(call("devices/approve", Map.of("code", first.get("code").asText()), web).getStatus()).isEqualTo(404);
        var second = start();
        time.addAndGet(300000);
        assertThat(call("devices/review", Map.of("code", second.get("code").asText()), web).getStatus()).isEqualTo(404);
        var third = start();
        ok("devices/approve", Map.of("code", third.get("code").asText()), web);
        ok("logout", Map.of(), web);
        assertThat(call("client/poll", Map.of("ticket", third.get("ticket").asText()), null).getStatus()).isEqualTo(404);
        assertThat(count("qlm_device")).isZero();
    }

    @Test void pendingApprovalUsesSeparateHandleAndOnlyItsOwnerCanCancel() throws Exception {
        var web = login(EMAIL);
        var stranger = login(ALT);
        var first = start();
        var second = start();
        ok("devices/approve", Map.of("code",first.get("code").asText()), web);
        String id = me(web).get("approvals").get(0).get("id").asText();
        ok("devices/approve", Map.of("code",second.get("code").asText()), web);
        var grants = me(web).get("approvals");
        assertThat(grants).hasSize(2);
        assertThat(id).matches("[a-f0-9]{32}");
        assertThat(grants.toString()).doesNotContain(first.get("code").asText(), first.get("ticket").asText(),
                second.get("ticket").asText(), "random-installation-id", web.getValue(), "poll_hash");
        assertThat(me(stranger).get("approvals")).isEmpty();
        assertThat(call("client/poll", Map.of("ticket",id), null).getStatus()).isEqualTo(400);
        var cancel = Map.of("id",id);
        assertThat(call("devices/cancel-approval", cancel, stranger).getStatus()).isEqualTo(404);
        ok("devices/cancel-approval", cancel, web);
        assertThat(call("devices/cancel-approval", cancel, web).getStatus()).isEqualTo(404);
        assertThat(call("client/poll", Map.of("ticket",first.get("ticket").asText()), null).getStatus()).isEqualTo(404);
        assertThat(me(web).get("approvals")).hasSize(1);
        ok("client/poll", Map.of("ticket",second.get("ticket").asText()), null);
        assertThat(me(web).get("approvals")).isEmpty();
        assertThat(me(web).get("events").toString()).contains("cancel_approval");
        assertThat(me(web).get("devices")).hasSize(1);
    }

    @Test void reserveLastDeviceSlotBeforeApprovalAndAllowPreviouslyPairedDevices() throws Exception {
        var web = login(EMAIL);
        var user = accounts.authorize(web.getValue(), true).user();
        accept(start(), web);
        for (int i = 1; i < DeviceAuthorization.MAX_DEVICES - 1; ++i) {
            db.update("INSERT INTO qlm_device(id,user_id,install_hash,label,platform,paired_at,seen_at) VALUES (?,?,?,?,?,?,?)",
                    UUID.randomUUID().toString(), user, String.format("%064x", i), "测试设备", "android", time.get(), time.get());
        }
        assertThat(me(web).get("devices")).hasSize(29);
        var one = parse(ok("client/start",Map.of("platform","android","label","手机",
                "installation","different-installation-01"),null));
        var two = parse(ok("client/start",Map.of("platform","windows","label","电脑",
                "installation","different-installation-02"),null));
        var approve = Map.of("code", one.get("code").asText());
        var another = Map.of("code", two.get("code").asText());
        ok("devices/review", approve, web);
        ok("devices/review", another, web);
        ok("devices/approve", approve, web);
        assertThat(call("devices/approve", another, web).getStatus()).isEqualTo(409);
        assertThat(parse(call("devices/review", another, web)).get("error").asText()).isEqualTo("limit");
        assertThat(me(web).get("approvals")).hasSize(1);
        assertThat(me(web).get("reservedUntil")).hasSize(1);
        accept(start(), web);
        assertThat(me(web).get("reservedUntil")).hasSize(1);
        ok("client/cancel", Map.of("ticket", one.get("ticket").asText()), null);
        ok("devices/approve", another, web);
        ok("client/poll", Map.of("ticket",two.get("ticket").asText()), null);
        assertThat(me(web).get("devices")).hasSize(30);
        assertThat(me(web).get("maxDevices").asInt()).isEqualTo(30);
        assertThat(me(web).get("reservedUntil")).isEmpty();
        accept(start(), web);
        assertThat(me(web).get("devices")).hasSize(30);
    }

    @Test void reservedSlotsCountEachNewInstallationUpToItsLastApprovalOnly() throws Exception {
        var web = login(EMAIL);
        var other = login(ALT);
        var first = start();
        ok("devices/approve", Map.of("code", first.get("code").asText()), web);
        var profile = me(web);
        assertThat(profile.get("reservedUntil")).hasSize(1);
        assertThat(profile.get("reservedUntil").get(0).asLong()).isEqualTo(time.get() + 300000);
        time.addAndGet(12000);
        var second = start();
        ok("devices/approve", Map.of("code",second.get("code").asText()), web);
        profile = me(web);
        assertThat(profile.get("approvals")).hasSize(2);
        assertThat(profile.get("reservedUntil")).hasSize(1);
        assertThat(profile.get("reservedUntil").get(0).asLong()).isEqualTo(time.get() + 300000);
        assertThat(profile.toString()).doesNotContain("random-installation-id", "install_hash", "reservation");
        assertThat(me(other).get("reservedUntil")).isEmpty();
        var independent = start();
        ok("devices/approve", Map.of("code",independent.get("code").asText()), other);
        ok("client/poll", Map.of("ticket",first.get("ticket").asText()), null);
        assertThat(me(web).get("devices")).hasSize(1);
        assertThat(me(web).get("approvals")).hasSize(1);
        assertThat(me(web).get("reservedUntil")).isEmpty();
        assertThat(me(other).get("reservedUntil")).hasSize(1);
        ok("client/cancel", Map.of("ticket",independent.get("ticket").asText()), null);
        assertThat(me(other).get("reservedUntil")).isEmpty();
        time.addAndGet(300000);
        assertThat(me(web).get("approvals")).isEmpty();
        assertThat(me(web).get("devices")).hasSize(1);
    }

    @Test void removingDeviceCancelsItsPendingReentryOnlyForCurrentUser() throws Exception {
        var web = login(EMAIL);
        var other = login(ALT);
        accept(start(), web);
        String device = me(web).get("devices").get(0).get("id").asText();
        var again = start();
        var independent = start();
        ok("devices/approve", Map.of("code", again.get("code").asText()), web);
        ok("devices/approve", Map.of("code", independent.get("code").asText()), other);
        ok("devices/remove", Map.of("id", device), web);
        assertThat(call("client/poll", Map.of("ticket", again.get("ticket").asText()), null).getStatus()).isEqualTo(404);
        assertThat(parse(ok("client/poll", Map.of("ticket", independent.get("ticket").asText()), null))
                .get("status").asText()).isEqualTo("accepted");
        assertThat(me(web).get("devices")).isEmpty();
        assertThat(me(other).get("devices")).hasSize(1);
    }

    @Test void revokingOtherSessionsIsFinalEvenWhenADeviceRedeemsAtTheSameTime() throws Exception {
        var web = login(EMAIL);
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int attempt = 0; attempt < 6; attempt++) {
                var pending = start();
                var ticket = Map.of("ticket", pending.get("ticket").asText());
                ok("devices/approve", Map.of("code", pending.get("code").asText()), web);
                var barrier = new CyclicBarrier(2);
                var poll = pool.submit(() -> {
                    barrier.await(3, TimeUnit.SECONDS);
                    return call("client/poll", ticket, null);
                });
                var revoke = pool.submit(() -> {
                    barrier.await(3, TimeUnit.SECONDS);
                    return call("sessions/revoke", Map.of("id", "others"), web);
                });
                assertThat(revoke.get(6, TimeUnit.SECONDS).getStatus()).isEqualTo(200);
                var claimed = poll.get(6, TimeUnit.SECONDS);
                assertThat(claimed.getStatus()).isIn(200, 404);
                if (claimed.getStatus() == 200) {
                    String raw = parse(claimed).get("token").asText();
                    assertThat(run(get(BASE + "client/me").header("Authorization", "Bearer " + raw)).getStatus())
                            .isEqualTo(401);
                }
                assertThat(call("client/poll", ticket, null).getStatus()).isEqualTo(404);
                assertThat(me(web).get("sessions")).hasSize(1);
            }
        }
    }

    private Map<String, String> changeCodes(Cookie web, String oldMail, String nextMail) throws Exception {
        ok("email/request", Map.of("purpose", "change_old", "email", nextMail), web);
        ok("email/request", Map.of("purpose", "change_new", "email", nextMail), web);
        return Map.of("email", nextMail, "oldCode", inbox.get(oldMail), "newCode", inbox.get(nextMail));
    }

    @Test void changingEmailKeepsOwnershipAndRotatesAllCredentials() throws Exception {
        var previous = login(EMAIL);
        time.addAndGet(61000);
        var web = login(EMAIL);
        var oldId = me(web).get("userId");
        ok("me/rename", Map.of("nickname", "听雨"), web);
        var bearer = accept(start(), web);
        String device = me(web).get("devices").get(0).get("id").asText();
        ok("devices/rename", Map.of("label", "居家电脑", "id", device), web);
        var pending = start();
        ok("devices/approve", Map.of("code", pending.get("code").asText()), previous);
        time.addAndGet(61000);
        var data = changeCodes(web, EMAIL, ALT);
        verify(delivery).deliver(eq(EMAIL), eq(data.get("oldCode")), eq("change_old"));
        verify(delivery).deliver(eq(ALT), eq(data.get("newCode")), eq("change_new"));
        var response = ok("email/change", data, web);
        assertThat(response.getContentAsString()).isEmpty();
        var updated = response.getCookie("__Host-qlm");
        assertThat(updated).isNotNull();
        assertThat(updated.getValue()).isNotEqualTo(web.getValue());
        assertThat(response.getHeader("Set-Cookie")).contains("HttpOnly", "Secure", "SameSite=Lax");
        for (Cookie old : List.of(web, previous))
            assertThat(run(get(BASE + "me").cookie(old)).getStatus()).isEqualTo(401);
        assertThat(run(get(BASE + "client/me").header("Authorization", "Bearer " + bearer)).getStatus()).isEqualTo(401);
        assertThat(call("client/poll", Map.of("ticket", pending.get("ticket").asText()), null).getStatus()).isEqualTo(404);
        var after = me(updated);
        assertThat(after.get("userId")).isEqualTo(oldId);
        assertThat(after.get("email").asText()).isEqualTo("ot***@qq.com");
        assertThat(after.get("nickname").asText()).isEqualTo("听雨");
        assertThat(after.get("events").toString()).contains("change_email");
        assertThat(after.get("devices").get(0).get("label").asText()).isEqualTo("居家电脑");
        assertThat(after.get("sessions")).hasSize(1);
        assertThat(after.toString()).doesNotContain(EMAIL, ALT);
        assertThat(count("qlm_email_code")).isZero();
        assertThat(count("qlm_user_agreement")).isOne();
        assertThat(call("email/change", data, web).getStatus()).isEqualTo(401);
        assertThat(call("email/login", credentials(ALT, data.get("newCode")), null).getStatus()).isEqualTo(400);
        time.addAndGet(61000);
        assertThat(me(login(ALT)).get("userId")).isEqualTo(oldId);
        assertThat(me(login(EMAIL)).get("userId")).isNotEqualTo(oldId);
    }

    @Test void changingEmailRequiresBothCodesForThisSessionAndTarget() throws Exception {
        var other = login(EMAIL);
        time.addAndGet(61000);
        var web = login(EMAIL);
        time.addAndGet(61000);
        var data = changeCodes(web, EMAIL, ALT);
        assertThat(call("email/change", data, null).getStatus()).isEqualTo(401);
        assertThat(call("email/change", data, other).getStatus()).isEqualTo(400);
        // 对同一个原邮箱，旧地址验证码不能跨目标地址使用。
        String third = "third33@qq.com";
        ok("email/request", Map.of("purpose", "change_new", "email", third), web);
        var substituted = Map.of("email", third, "oldCode", data.get("oldCode"), "newCode", inbox.get(third));
        assertThat(call("email/change", substituted, web).getStatus()).isEqualTo(400);
        assertThat(call("email/login", credentials(ALT, data.get("newCode")), null).getStatus()).isEqualTo(400);
        assertThat(call("email/verify-session", Map.of("code", data.get("oldCode")), web).getStatus()).isEqualTo(400);
        assertThat(me(web).get("email").asText()).isEqualTo("de***@qq.com");
        var bad = new java.util.HashMap<>(data);
        bad.put("newCode", data.get("newCode").equals("000000") ? "000001" : "000000");
        assertThat(parse(call("email/change", bad, web)).get("error").asText()).isEqualTo("invalid_code");
        // 只输错其中一项时，另一项在有效期内仍能使用。
        ok("email/change", data, web);
    }

    @Test void changingEmailRejectsIncompleteExpiredAndReusedProofs() throws Exception {
        var web = login(EMAIL);
        time.addAndGet(61000);
        for (String target : List.of("  DEMO123@qq.com ", "qa@example.net", "qq.com", "bad")) {
            for (String purpose : List.of("change_new", "change_old"))
                assertThat(call("email/request", Map.of("purpose", purpose, "email", target), web).getStatus()).isEqualTo(400);
        }
        var data = changeCodes(web, EMAIL, ALT);
        assertThat(call("email/change", Map.of("email", ALT, "newCode", data.get("newCode")), web).getStatus())
                .isEqualTo(400);
        var bad = new java.util.HashMap<>(data);
        bad.put("oldCode", data.get("oldCode").equals("000000") ? "000001" : "000000");
        for (int i = 0; i < 5; i++) assertThat(call("email/change", bad, web).getStatus()).isEqualTo(400);
        assertThat(call("email/change", data, web).getStatus()).isEqualTo(400);
        time.addAndGet(61000);
        data = changeCodes(web, EMAIL, ALT);
        time.addAndGet(300000);
        assertThat(call("email/change", data, web).getStatus()).isEqualTo(400);
        data = changeCodes(web, EMAIL, ALT);
        time.addAndGet(Accounts.FRESH_MS - 422000);
        assertThat(call("email/change", data, web).getStatus()).isEqualTo(403);
        assertThat(call("email/request", Map.of("purpose", "change_old", "email", ALT), web).getStatus()).isEqualTo(403);
        assertThat(me(web).get("email").asText()).isEqualTo("de***@qq.com");
    }

    @Test void changingEmailCannotMergeExistingAccountsOrClaimTheirDevices() throws Exception {
        var web = login(EMAIL);
        var other = login(ALT);
        var id = me(other).get("userId");
        var bearer = accept(start(), other);
        time.addAndGet(61000);
        var data = changeCodes(web, EMAIL, ALT);
        assertThat(call("email/change", data, web).getStatus()).isEqualTo(409);
        assertThat(call("email/change", data, web).getStatus()).isEqualTo(400);
        assertThat(count("qlm_identity")).isEqualTo(2);
        assertThat(me(web).get("email").asText()).isEqualTo("de***@qq.com");
        assertThat(me(other).get("userId")).isEqualTo(id);
        assertThat(me(web).get("devices")).isEmpty();
        assertThat(parse(run(get(BASE + "client/me").header("Authorization", "Bearer " + bearer))).get("userId"))
                .isEqualTo(id);
    }

    @Test void competingEmailChangesHaveOneWinner() throws Exception {
        var web = login(EMAIL);
        time.addAndGet(61000);
        var data = changeCodes(web, EMAIL, ALT);
        try (var pool = Executors.newFixedThreadPool(3)) {
            var start = new CyclicBarrier(3);
            var changes = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
            for (int i = 0; i < 3; i++) changes.add(pool.submit(() -> {
                start.await(4, TimeUnit.SECONDS);
                return call("email/change", data, web).getStatus();
            }));
            var statuses = new java.util.ArrayList<Integer>();
            for (var request : changes) statuses.add(request.get(8, TimeUnit.SECONDS));
            assertThat(statuses).containsOnlyOnce(200).allMatch(s -> s == 200 || s == 400 || s == 401);
        }
        assertThat(count("qlm_session")).isOne();
        assertThat(count("qlm_user")).isOne();
        assertThat(count("qlm_email_code")).isZero();
    }

    @Test void closeRequiresFreshScopedVerificationAndRemovesData() throws Exception {
        var web = login(EMAIL);
        accept(start(), web);
        time.addAndGet(61000);
        String loginCode = send(EMAIL);
        assertThat(call("account/close", Map.of("code", loginCode, "confirmation", "注销账号"), web).getStatus()).isEqualTo(400);
        time.addAndGet(61000);
        ok("email/request", Map.of("purpose", "close", "email", ALT), web);
        assertThat(inbox).doesNotContainKey(ALT);
        String proof = inbox.get(EMAIL);
        assertThat(call("account/close", Map.of("code", proof, "confirmation", "取消"), web).getStatus()).isEqualTo(400);
        ok("account/close", Map.of("code", proof, "confirmation", "注销账号"), web);
        for (String table : List.of("qlm_user","qlm_identity","qlm_session","qlm_user_agreement","qlm_event","qlm_device","qlm_email_code"))
            assertThat(count(table)).as(table).isZero();
        assertThat(run(get(BASE + "me").cookie(web)).getStatus()).isEqualTo(401);
        assertThat(call("email/login", credentials(EMAIL, loginCode), null).getStatus()).isEqualTo(400);
        assertThat(count("qlm_user")).isZero();
    }

    @Test void newCodeSupersedesAllPurposesAndRemainsBoundToBrowser() throws Exception {
        Cookie first = login(EMAIL);
        time.addAndGet(61000);
        Cookie second = login(EMAIL);
        time.addAndGet(61000);
        String old = send(EMAIL);
        time.addAndGet(61000);
        ok("email/request", Map.of("purpose", "close"), first);
        var close = Map.of("confirmation", "注销账号", "code", inbox.get(EMAIL));
        assertThat(count("qlm_email_code")).isOne();
        assertThat(call("email/login", credentials(EMAIL, old), null).getStatus()).isEqualTo(400);
        assertThat(call("account/close", close, second).getStatus()).isEqualTo(400);
        ok("account/close", close, first);
        assertThat(count("qlm_user")).isZero();
    }

    @Test void disabledLoginMethodCannotBecomeTheLastOne() throws Exception {
        var token = accounts.login("wechat", "former-test-subject", null);
        var session = accounts.authorize(token, true);
        accounts.bind(session, "email", EMAIL);
        assertThatThrownBy(() -> accounts.unlink(session, "email")).isInstanceOfSatisfying(Problem.class,
                error -> assertThat(error.error).isEqualTo("keep_identity"));
        assertThat(accounts.identity(session.user(), "email")).isEqualTo(EMAIL);
    }
}
