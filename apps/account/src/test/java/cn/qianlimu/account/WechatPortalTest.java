package cn.qianlimu.account;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;


import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@EnabledIfSystemProperty(named = "qlm.browser", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:wechat_web;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "qlm.secret=unit-test-only-never-used-in-a-real-environment-05",
        "qlm.delivery=smtp", "qlm.smtp-host=127.0.0.1", "qlm.smtp-port=1", "qlm.smtp-password=not-sent",
        "qlm.smtp-from=test@example.invalid", "qlm.smtp-user=unused", "qlm.operator=自动化测试环境",
        "qlm.public-contact=qa@example.invalid", "qlm.wechat-id=wx0000000000000000",
        "qlm.wechat-secret=only-for-test-no-real-credentials", "qlm.qq-only=true",
        "server.address=127.0.0.1", "server.ssl.enabled=true", "server.ssl.key-store-type=PKCS12"
})
@DirtiesContext
class WechatPortalTest {
    @TempDir static Path directory;
    private static String origin;
    private static TestTls tls;
    @MockitoBean MailDelivery mail;
    @MockitoBean java.time.Clock clock;
    @MockitoBean WechatProvider provider;
    @Autowired AccountSettings settings;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper mapper;
    @Autowired JdbcTemplate db;

    @DynamicPropertySource
    static void prepare(DynamicPropertyRegistry registry) throws Exception {
        tls = TestTls.create(directory);
        int port = TestTls.port();
        origin = "https://127.0.0.1:" + port;
        registry.add("server.port", () -> port);
        registry.add("qlm.origin", () -> origin);
        registry.add("server.ssl.key-store", () -> tls.server().toUri().toString());
        registry.add("server.ssl.key-store-password", tls::password);
    }

    @Test void browserCompletesBothIdentityFlowsWithoutProviderNetwork() throws Exception {
        // 只改变本次测试注入的时钟。由测试进程跨过发信冷却期，不调整系统时间。
        Path afterBind = directory.resolve("after-bind");
        Path afterLogin = directory.resolve("after-login");
        Path afterChange = directory.resolve("after-change");
        when(clock.millis()).thenAnswer(call -> System.currentTimeMillis()
                + (Files.exists(afterLogin) ? 183000L : Files.exists(afterChange) ? 122000L
                        : Files.exists(afterBind) ? 61000L : 0L));
        // 邮件只写入本次测试的临时目录，微信提供方以回环 HTTPS 站点代替。
        doAnswer(invocation -> {
            String address = invocation.getArgument(0);
            String code = invocation.getArgument(1);
            assertThat(address).matches("q[ab][a-z0-9]+@qq\\.com");
            Files.writeString(directory.resolve(address + ".code"), code);
            return null;
        }).when(mail).deliver(anyString(), anyString(), anyString());
        try (var exchange = new WechatTestExchange(tls)) {
            var local = new WechatProvider(settings, mapper, exchange.client());
            doAnswer(call -> local.authorizationUrl(call.getArgument(0))).when(provider).authorizationUrl(anyString());
            doAnswer(call -> local.exchange(call.getArgument(0))).when(provider).exchange(anyString());
            runBrowser();
            assertThat(exchange.count()).isEqualTo(6);
            assertThat(exchange.redirects()).isZero();
        }
    }

    private void runBrowser() throws Exception {
        var key = tls.keys().getCertificate("loopback").getPublicKey().getEncoded();
        String pin = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(key));
        Path output = Path.of("target", "browser").toAbsolutePath();
        Files.createDirectories(output);
        Path log = output.resolve("wechat-test.log");
        var process = new ProcessBuilder(System.getProperty("qlm.python", "python"), "-B", "tests/wechat_portal.py",
                origin, directory.toString(), output.toString(), pin);
        process.environment().put("PYTHONUTF8", "1");
        process.redirectErrorStream(true);
        process.redirectOutput(log.toFile());
        var run = process.start();
        try {
            assertThat(run.waitFor(95, TimeUnit.SECONDS)).as("微信网页登录联测超时").isTrue();
            assertThat(run.exitValue()).as(Files.readString(log)).isZero();
        } finally {
            if (run.isAlive()) run.destroyForcibly();
        }
        verify(mail, times(2)).deliver(anyString(), anyString(), eq("login"));
        verify(mail, times(1)).deliver(anyString(), anyString(), eq("bind"));
        verify(mail, times(1)).deliver(anyString(), anyString(), eq("change_old"));
        verify(mail, times(1)).deliver(anyString(), anyString(), eq("change_new"));
        verify(mail, times(1)).deliver(anyString(), anyString(), eq("close"));
        verify(provider, times(3)).exchange("synthetic-code-a");
        verify(provider, times(1)).exchange("synthetic-code-b");
        verify(provider, times(2)).exchange("synthetic-code-busy");
        for (String table : new String[]{"qlm_user", "qlm_identity", "qlm_session", "qlm_event", "qlm_wechat_flow"}) {
            assertThat(db.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).as(table).isZero();
        }
    }
}
