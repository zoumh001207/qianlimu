package cn.qianlimu.account;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 通过内存收件箱覆盖官网和原生客户端的验证码流程，不连接实际邮件服务。
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:generalmail;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "qlm.secret=local-fixture-only-no-external-traffic-00001",
    "qlm.origin=https://127.0.0.1:18581", "qlm.delivery=smtp", "qlm.smtp-host=mail.invalid",
    "qlm.smtp-user=resend", "qlm.smtp-password=placeholder", "qlm.smtp-from=test@example.invalid",
    "qlm.operator=测试主体", "qlm.public-contact=contact@example.invalid", "qlm.qq-only=false",
    "qlm.wechat-id=", "qlm.wechat-secret="
})
@AutoConfigureMockMvc
class GeneralEmailLoginTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @MockitoBean MailDelivery delivery;
    @MockitoBean Clock clock;
    private static final String HOST = "127.0.0.1:18581";
    private final AtomicLong now = new AtomicLong(1800000000000L);
    private final Map<String,String> inbox = new HashMap<>();

    @BeforeEach void prepare() {
        when(clock.millis()).thenAnswer(call -> now.get());
        for (String name : List.of("qlm_user", "qlm_limit", "qlm_email_code"))
            db.update("DELETE FROM " + name);
        doAnswer(call -> {
            inbox.put(call.getArgument(0), call.getArgument(1));
            return null;
        }).when(delivery).deliver(anyString(), anyString(), anyString());
    }

    private org.springframework.mock.web.MockHttpServletResponse submit(
            String path, Map<String,String> data, Cookie cookie, int expected) throws Exception {
        var request = post("/api/v1/" + path).header("Host", HOST).header("Origin", "https://" + HOST)
                .header("X-Qlm-Request", "1").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(data));
        if (cookie != null) request.cookie(cookie);
        return mvc.perform(request).andExpect(status().is(expected)).andReturn().getResponse();
    }

    private JsonNode read(String path, Cookie session) throws Exception {
        var request = get("/api/v1/" + path).header("Host", HOST);
        if (session != null) request.cookie(session);
        return json.readTree(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }

    private Cookie login(String email) throws Exception {
        submit("email/request", Map.of("email", email, "purpose", "login"), null, 200);
        return submit("email/login", Map.of("email", email, "code", inbox.get(email),
                "agreement", AccountSettings.AGREEMENT), null, 200).getCookie("__Host-qlm");
    }

    @Test void verifiedMailIsSharedAcrossWebAndAllPlatforms() throws Exception {
        assertThat(read("config", null).get("qqOnly").booleanValue()).isFalse();
        String address = "studio+pc@sub.example.org";
        for (String platform : List.of("windows", "macos", "linux", "android", "ios", "harmony")) {
            var fields = new HashMap<>(Map.of("email", " Studio+PC@Sub.Example.ORG ", "platform", platform,
                    "installation", "general-mail-test-device-001"));
            submit("client/email/request", fields, null, 200);
            assertThat(inbox).containsOnlyKeys(address);
            fields.put("email", address);
            fields.put("code", inbox.get(address));
            fields.put("agreement", AccountSettings.AGREEMENT);
            fields.put("label", "测试设备");
            submit("client/email/login", fields, null, 200);
            submit("client/email/login", fields, null, 400);
            now.addAndGet(61000);
        }
        // 第七封需等小时窗口重置，跨端仍然共用一个地址限额。
        submit("email/request", Map.of("email", address, "purpose", "login"), null, 429);
        now.addAndGet(3600001);
        var web = read("me", login(address));
        assertThat(web.get("devices").size()).isEqualTo(6);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_user", Integer.class)).isOne();
    }

    @Test void existingQqUserCanChangeEmailWithoutCreatingAnotherAccount() throws Exception {
        String old = "12345678@qq.com", next = "mailbox@163.com";
        var session = login(old);
        var id = read("me", session).get("userId");
        now.addAndGet(61000);
        for (String purpose : List.of("change_old", "change_new"))
            submit("email/request", Map.of("purpose", purpose, "email", next), session, 200);
        submit("email/change", Map.of("email", next, "oldCode", inbox.get(old),
                "newCode", inbox.get(next)), session, 200);
        now.addAndGet(61000);
        assertThat(read("me", login(next)).get("userId")).isEqualTo(id);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_user", Integer.class)).isOne();
    }

    @Test void bothEntryPointsRejectBadOrTestAddressesBeforeDelivery() throws Exception {
        for (String email : List.of("a@qianlimu.test", "a@b.invalid", "a@b.localhost", "a@b.example",
                "a@-host.org", "a@a..org", "a..b@host.org", "a@b.org\r\nBcc: x@b.org", "x".repeat(65) + "@host.org")) {
            submit("client/email/request", Map.of("platform", "android", "installation",
                    "general-mail-test-device-001", "email", email), null, 400);
            submit("email/request", Map.of("email", email, "purpose", "login"), null, 400);
        }
        assertThat(inbox).isEmpty();
    }
}
