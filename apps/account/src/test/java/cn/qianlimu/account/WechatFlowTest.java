package cn.qianlimu.account;

import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.util.UriComponentsBuilder;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:wx;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "qlm.secret=unit-test-only-never-used-in-a-real-environment-02",
        "qlm.origin=https://account.qianlimu.test", "qlm.delivery=smtp", "qlm.smtp-host=127.0.0.1",
        "qlm.smtp-user=test", "qlm.smtp-from=qa@example.invalid", "qlm.smtp-password=unused", "qlm.smtp-port=1",
        "qlm.wechat-id=wx0000000000000000", "qlm.wechat-secret=only-for-placeholder-001", "qlm.operator=测试主体",
        "qlm.public-contact=contact@example.invalid"
})
@AutoConfigureMockMvc
class WechatFlowTest {
    static final String HOST = "account.qianlimu.test";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper mapper;
    @Autowired Accounts accounts;
    @Autowired WechatFlow flow;
    @MockitoSpyBean WechatProvider provider;
    @org.springframework.test.context.bean.override.mockito.MockitoBean MailDelivery delivery;
    record BrowserFlow(String state, Cookie browser) {}

    @BeforeEach void setup() {
        for (String table : List.of("qlm_user", "qlm_limit", "qlm_wechat_flow")) db.update("DELETE FROM " + table);
        // 始终替换兑换接口，整个测试套件均不接触真实微信账号或网络。
        doReturn(new WechatProvider.Identity("qa_open_01", "qa_union_01")).when(provider).exchange(anyString());
    }

    BrowserFlow begin(String purpose, Cookie login) throws Exception {
        var request = post("/api/v1/wechat/start").header("Origin", "https://" + HOST).header("Host", HOST)
                .header("X-Qlm-Request", "1").contentType("application/json")
                .content(mapper.writeValueAsBytes(Map.of("purpose", purpose, "agreement", AccountSettings.AGREEMENT)));
        if (login != null) request.cookie(login);
        var res = mvc.perform(request).andReturn().getResponse();
        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(res.getHeader("Set-Cookie")).contains("__Host-qlm_wx", "Secure", "HttpOnly", "SameSite=Lax");
        String url = mapper.readTree(res.getContentAsByteArray()).path("url").asText();
        assertThat(url).startsWith("https://open.weixin.qq.com/connect/qrconnect?").contains("scope=snsapi_login")
                .contains("https%3A%2F%2Faccount.qianlimu.test%2Fapi%2Fv1%2Fwechat%2Fcallback")
                .doesNotContain("only-for-placeholder");
        var state = UriComponentsBuilder.fromUri(URI.create(url)).build().getQueryParams().getFirst("state");
        assertThat(state).hasSize(43);
        return new BrowserFlow(state, res.getCookie("__Host-qlm_wx"));
    }

    MockHttpServletResponse callback(BrowserFlow start, Cookie login) throws Exception {
        var request = get("/api/v1/wechat/callback").header("Host", HOST).cookie(start.browser())
                .param("code", "stub_code").param("state", start.state());
        if (login != null) request.cookie(login);
        var response = mvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(303);
        assertThat(response.getHeader("Location")).startsWith("/#wechat-").doesNotContain("stub_code", start.state());
        return response;
    }

    MockHttpServletResponse cancelled(BrowserFlow started, Cookie login, boolean empty) throws Exception {
        var request = get("/api/v1/wechat/callback").header("Host", HOST).cookie(started.browser())
                .param("state", started.state()).param("purpose", "verify").param("next", "https://outside.invalid/");
        if (login != null) request.cookie(login);
        if (empty) request.param("code", "");
        var response = mvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(303);
        assertThat(response.getCookie("__Host-qlm")).isNull();
        assertThat(response.getHeader("Location")).doesNotContain(started.state(), "outside.invalid");
        return response;
    }

    @Test void returningWithoutCodeConsumesOnlyTheMatchingLoginAndCreatesNoAccount() throws Exception {
        var first = begin("login", null);
        var second = begin("login", null);
        var wrong = cancelled(new BrowserFlow(first.state(), second.browser()), null, false);
        assertThat(wrong.getHeader("Location")).isEqualTo("/#wechat-error");
        assertThat(wrong.getHeader("Set-Cookie")).isNull();
        for (var attempt : List.of(first, second)) {
            var result = cancelled(attempt, null, attempt == second);
            assertThat(result.getHeader("Location")).isEqualTo("/#wechat-login-cancelled");
            assertThat(result.getCookie("__Host-qlm_wx").getMaxAge()).isZero();
            assertThat(callback(attempt, null).getHeader("Location")).isEqualTo("/#wechat-error");
        }
        assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_user", Integer.class)).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_wechat_flow", Integer.class)).isZero();
        verify(provider, never()).exchange(anyString());
    }

    @Test void cancelledBindingAndVerificationKeepExistingIdentitiesAndSession() throws Exception {
        var web = new Cookie("__Host-qlm", accounts.login("email", "qa@qq.com", null));
        var original = accounts.authorize(web.getValue(), true);
        var bind = begin("bind", web);
        assertThat(cancelled(bind, web, false).getHeader("Location")).isEqualTo("/#wechat-bind-cancelled");
        assertThat(accounts.identity(original.user(), "wechat")).isNull();
        assertThat(callback(bind, web).getHeader("Location")).isEqualTo("/#wechat-error");
        assertThat(callback(begin("bind", web), web).getHeader("Location")).isEqualTo("/#wechat-bound");
        db.update("UPDATE qlm_session SET started_at=started_at-660000 WHERE id=?", original.id());
        var stale = accounts.authorize(web.getValue(), true);
        var verifyFlow = begin("verify", web);
        assertThat(cancelled(verifyFlow, web, false).getHeader("Location")).isEqualTo("/#wechat-verify-cancelled");
        assertThat(accounts.authorize(web.getValue(), true)).isEqualTo(stale);
        assertThatThrownBy(() -> accounts.fresh(stale)).isInstanceOf(Problem.class);
        assertThat(accounts.identity(original.user(), "wechat")).isNotNull();
        assertThat(callback(verifyFlow, web).getHeader("Location")).isEqualTo("/#wechat-error");
        verify(provider, times(1)).exchange(anyString());
    }

    @Test void cancelledCallbackCannotClaimAnExpiredOrReplacedSession() throws Exception {
        var started = begin("login", null);
        var web = new Cookie("__Host-qlm", accounts.login("email", "u1@qq.com", null));
        assertThat(cancelled(started, web, false).getHeader("Location")).isEqualTo("/#wechat-error");
        var second = new Cookie("__Host-qlm", accounts.login("email", "u2@qq.com", null));
        assertThat(cancelled(begin("bind", web), second, false).getHeader("Location")).isEqualTo("/#wechat-error");
        var expired = begin("bind", web);
        db.update("UPDATE qlm_wechat_flow SET expires_at=0");
        assertThat(cancelled(expired, web, true).getHeader("Location")).isEqualTo("/#wechat-error");
        verify(provider, never()).exchange(anyString());
    }

    @Test void ambiguousCallbackIsRejectedWithoutExchangingCode() throws Exception {
        var first = begin("login", null);
        for (String name : java.util.List.of("state", "code")) {
            var request = get("/api/v1/wechat/callback").header("Host", HOST).cookie(first.browser())
                    .param("state", first.state()).param("code", "stub_code").param(name, "second");
            var response = mvc.perform(request).andReturn().getResponse();
            assertThat(response.getStatus()).isEqualTo(303);
            assertThat(response.getHeader("Location")).isEqualTo("/#wechat-error");
        }
        verify(provider, never()).exchange(anyString());
    }

    @Test void completingAnOlderLoginCannotReplaceANewerBrowserSession() throws Exception {
        var pending = begin("login", null);
        String signedIn = accounts.login("email", "active@example.invalid", null);
        var current = new Cookie("__Host-qlm", signedIn);
        var result = callback(pending, current);
        assertThat(result.getHeader("Location")).isEqualTo("/#wechat-error");
        assertThat(result.getCookie("__Host-qlm")).isNull();
        assertThat(result.getCookie("__Host-qlm_wx").getMaxAge()).isZero();
        assertThat(accounts.authorize(signedIn, true).method()).isEqualTo("email");
        assertThat(callback(pending, null).getHeader("Location")).isEqualTo("/#wechat-error");
        verify(provider, never()).exchange(anyString());
    }

    @Test void oneUseStateBoundToTheStartingBrowser() throws Exception {
        var first = begin("login", null);
        var second = begin("login", null);
        var forged = new BrowserFlow(first.state(), second.browser());
        var invalid = callback(forged, null);
        assertThat(invalid.getHeader("Location")).isEqualTo("/#wechat-error");
        assertThat(invalid.getHeader("Set-Cookie")).isNull();
        verify(provider, never()).exchange(anyString());
        var success = callback(first, null);
        assertThat(success.getHeader("Location")).isEqualTo("/#wechat-ok");
        String token = success.getCookie("__Host-qlm").getValue();
        var profile = accounts.profile(accounts.authorize(token, true));
        assertThat(profile.get("wechat")).isEqualTo(true);
        assertThat(profile.toString()).doesNotContain("qa_union", "qa_open");
        assertThat(callback(first, null).getHeader("Location")).isEqualTo("/#wechat-error");
        verify(provider, times(1)).exchange(anyString());
        assertThat(callback(second, null).getHeader("Location")).isEqualTo("/#wechat-ok");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_user", Integer.class)).isOne();
    }

    @Test void expiredFlowCannotCreateUserOrContactProvider() throws Exception {
        var flow = begin("login", null);
        db.update("UPDATE qlm_wechat_flow SET expires_at=0");
        assertThat(callback(flow, null).getHeader("Location")).isEqualTo("/#wechat-error");
        verify(provider, never()).exchange(anyString());
    }

    @Test void revalidationMustMatchBoundWechatAndReplacesTheCurrentSessionOnly() throws Exception {
        var web = callback(begin("login", null), null).getCookie("__Host-qlm");
        var subject = accounts.authorize(web.getValue(), true);
        db.update("UPDATE qlm_session SET started_at=started_at-660000 WHERE id=?", subject.id());
        var stale = accounts.authorize(web.getValue(), true);
        assertThatThrownBy(() -> accounts.fresh(stale)).isInstanceOf(Problem.class);
        var rejected = begin("verify", web);
        doReturn(new WechatProvider.Identity("other_open", "other_union")).when(provider).exchange(anyString());
        var mismatch = callback(rejected, web);
        assertThat(mismatch.getHeader("Location")).isEqualTo("/#wechat-error");
        assertThat(mismatch.getCookie("__Host-qlm")).isNull();
        assertThat(accounts.authorize(web.getValue(), true)).isEqualTo(stale);
        doReturn(new WechatProvider.Identity("qa_open_01", "qa_union_01")).when(provider).exchange(anyString());
        var flow = begin("verify", web);
        var renewed = callback(flow, web);
        assertThat(renewed.getHeader("Location")).isEqualTo("/#wechat-verified");
        var token = renewed.getCookie("__Host-qlm").getValue();
        assertThatThrownBy(() -> accounts.authorize(web.getValue(), true)).isInstanceOf(Problem.class);
        assertThat(accounts.authorize(token, true).user()).isEqualTo(subject.user());
        accounts.fresh(accounts.authorize(token, true));
        assertThat(callback(flow, web).getHeader("Location")).isEqualTo("/#wechat-error");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_user", Integer.class)).isOne();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_session", Integer.class)).isOne();
    }

    @Test void explicitBindingWorksAndUnlinkClearsUnionAndRevokesOtherSessions() throws Exception {
        String raw = accounts.login("email", "qa@qq.com", null);
        var session = accounts.authorize(raw, true);
        var cookie = new Cookie("__Host-qlm", raw);
        var flow = begin("bind", cookie);
        assertThat(callback(flow, cookie).getHeader("Location")).isEqualTo("/#wechat-bound");
        assertThat(accounts.identity(session.user(), "wechat_union")).isNotBlank();
        var login = callback(begin("login", null), null).getCookie("__Host-qlm");
        assertThat(accounts.authorize(login.getValue(), true).user()).isEqualTo(session.user());
        accounts.unlink(session, "wechat");
        assertThat(accounts.identity(session.user(), "wechat_union")).isNull();
        assertThat(accounts.identity(session.user(), "wechat")).isNull();
        assertThatThrownBy(() -> accounts.authorize(login.getValue(), true)).isInstanceOf(Problem.class);
        assertThatThrownBy(() -> accounts.unlink(session, "email")).isInstanceOf(Problem.class);
    }

    @Test void bindCannotMoveBetweenSessions() throws Exception {
        var first = new Cookie("__Host-qlm", accounts.login("email", "u1@qq.com", null));
        var second = new Cookie("__Host-qlm", accounts.login("email", "u2@qq.com", null));
        assertThat(callback(begin("bind", first), second).getHeader("Location")).isEqualTo("/#wechat-error");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_identity WHERE provider='wechat'", Integer.class)).isZero();
        verify(provider, never()).exchange(anyString());
    }

    @Test void unionAppearsLaterWithoutCreatingAnotherAccount() throws Exception {
        doReturn(new WechatProvider.Identity("qa_open_01", ""))
                .doReturn(new WechatProvider.Identity("qa_open_01", "qa_union_01"))
                .doReturn(new WechatProvider.Identity("qa_open_other", "qa_union_01")).when(provider).exchange(anyString());
        var login = callback(begin("login", null), null).getCookie("__Host-qlm");
        var s = accounts.authorize(login.getValue(), true);
        assertThat(accounts.identity(s.user(), "wechat_union")).isNull();
        assertThat(callback(begin("login", null), null).getHeader("Location")).isEqualTo("/#wechat-ok");
        assertThat(accounts.identity(s.user(), "wechat_union")).isNotNull();
        assertThat(callback(begin("login", null), null).getHeader("Location")).isEqualTo("/#wechat-error");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_user", Integer.class)).isOne();
    }

    @Test void failedUpstreamLeavesNoSessionOrReusableState() throws Exception {
        doThrow(Problem.denied()).when(provider).exchange(anyString());
        var challenge = begin("login", null);
        assertThat(callback(challenge, null).getHeader("Location")).isEqualTo("/#wechat-error");
        assertThat(callback(challenge, null).getHeader("Location")).isEqualTo("/#wechat-error");
        verify(provider, times(1)).exchange(anyString());
        assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_session",Integer.class)).isZero();
    }
}
