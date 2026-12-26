package cn.qianlimu.account;

import jakarta.servlet.http.Cookie;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:qlmadmin;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "qlm.secret=unit-test-only-never-used-in-a-real-environment-01",
    "qlm.origin=https://127.0.0.1:18581", "qlm.delivery=smtp", "qlm.smtp-host=mail.invalid",
    "qlm.smtp-user=qa", "qlm.smtp-password=placeholder", "qlm.smtp-from=qa@example.invalid",
    "qlm.operator=测试主体", "qlm.public-contact=qa@example.invalid", "qlm.qq-only=true",
    "qlm.admin-emails=admin123@qq.com"
})
@AutoConfigureMockMvc
class AdminConsoleTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @MockitoBean MailDelivery delivery;
    private final Map<String, String> inbox = new ConcurrentHashMap<>();
    private static final String ORIGIN = "https://127.0.0.1:18581";

    @BeforeEach void setup() {
        for (String table : new String[]{"qlm_user", "qlm_limit", "qlm_email_code", "qlm_session", "qlm_identity", "qlm_event"})
            db.update("DELETE FROM " + table);
        doAnswer(call -> {
            inbox.put(call.getArgument(0), call.getArgument(1));
            return null;
        }).when(delivery).deliver(anyString(), anyString(), anyString());
    }

    @Test void adminPageUsesExternalAssetsAndAdminSession() throws Exception {
        var page = mvc.perform(get("/admin").header("Host", "127.0.0.1:18581")).andReturn().getResponse();
        assertThat(page.getStatus()).isEqualTo(200);
        assertThat(page.getContentAsString()).contains("/admin.css", "/admin.js").doesNotContain("<style", "<script>");
        assertThat(page.getHeader("Cache-Control")).contains("no-store", "no-transform");
        assertThat(page.getHeader("Content-Security-Policy")).contains("script-src 'self'");

        var css = mvc.perform(get("/admin.css").header("Host", "127.0.0.1:18581")).andReturn().getResponse();
        var js = mvc.perform(get("/admin.js").header("Host", "127.0.0.1:18581")).andReturn().getResponse();
        assertThat(css.getStatus()).isEqualTo(200);
        assertThat(js.getStatus()).isEqualTo(200);
        assertThat(js.getContentAsString()).contains("X-Qlm-Request");

        Cookie admin = login("admin123@qq.com");
        Cookie user = login("other22@qq.com");
        assertThat(mvc.perform(get("/api/v1/admin/me").header("Host", "127.0.0.1:18581").cookie(user))
                .andReturn().getResponse().getStatus()).isEqualTo(403);
        var me = mvc.perform(get("/api/v1/admin/me").header("Host", "127.0.0.1:18581").cookie(admin))
                .andReturn().getResponse();
        assertThat(me.getStatus()).isEqualTo(200);
        assertThat(me.getContentAsString()).contains("admin123@qq.com");

        String userId = db.queryForObject(
                "SELECT u.id FROM qlm_user u JOIN qlm_identity i ON i.user_id=u.id WHERE i.subject_key=?",
                String.class, "other22@qq.com");
        var disabled = mvc.perform(post("/api/v1/admin/users/" + userId + "/status")
                .header("Host", "127.0.0.1:18581").header("Origin", ORIGIN).header("X-Qlm-Request", "1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"disabled\"}").cookie(admin))
                .andReturn().getResponse();
        assertThat(disabled.getStatus()).isEqualTo(200);
        var filtered = mvc.perform(get("/api/v1/admin/users?status=disabled")
                .header("Host", "127.0.0.1:18581").cookie(admin)).andReturn().getResponse();
        assertThat(filtered.getContentAsString()).contains("other22@qq.com").doesNotContain("admin123@qq.com");
    }

    private Cookie login(String email) throws Exception {
        mvc.perform(post("/api/v1/email/request").header("Host", "127.0.0.1:18581").header("Origin", ORIGIN)
                .header("X-Qlm-Request", "1").contentType(MediaType.APPLICATION_JSON)
                .content("{\"purpose\":\"login\",\"email\":\"" + email + "\"}")).andReturn();
        String code = inbox.get(email.toLowerCase(Locale.ROOT));
        var response = mvc.perform(post("/api/v1/email/login").header("Host", "127.0.0.1:18581").header("Origin", ORIGIN)
                .header("X-Qlm-Request", "1").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"code\":\"" + code + "\",\"agreement\":\""
                        + AccountSettings.AGREEMENT + "\"}")).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        return response.getCookie("__Host-qlm");
    }
}
