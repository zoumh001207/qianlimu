package cn.qianlimu.account;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfSystemProperty(named = "qlm.browser", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:browser;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "qlm.secret=unit-test-only-never-used-in-a-real-environment-03",
        "qlm.delivery=outbox", "qlm.wechat-id=", "qlm.wechat-secret=", "server.address=127.0.0.1"
})
@DirtiesContext
class PortalBrowserTest {
    @org.springframework.test.context.bean.override.mockito.MockitoBean java.time.Clock clock;
    private static String origin;
    private static Path inbox;
    private static final Path artifacts = Path.of("target", "browser").toAbsolutePath();

    // 浏览器仅连接本次测试临时创建的回环地址。测试结束后自动释放内存数据库和监听端口。
    @DynamicPropertySource
    static void local(DynamicPropertyRegistry registry) throws IOException {
        Files.createDirectories(artifacts);
        inbox = Files.createTempDirectory(artifacts, "outbox-");
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            int port = socket.getLocalPort();
            origin = "http://127.0.0.1:" + port;
            registry.add("server.port", () -> port);
            registry.add("qlm.origin", () -> origin);
            registry.add("qlm.outbox", inbox::toString);
        }
    }

    @Test void browserFlow() throws Exception {
        // 时间推进只作用于本次 Spring 测试，不改动系统时钟，也不向生产服务添加测试接口。
        Path aged = inbox.resolve("test-session-aged");
        Path recovery = inbox.resolve("test-recovery-aged");
        org.mockito.Mockito.when(clock.millis()).thenAnswer(call ->
                System.currentTimeMillis() + (Files.exists(recovery) ? 22 * 60000 : Files.exists(aged) ? 11 * 60000 : 0));
        String python = System.getProperty("qlm.python", "python");
        var command = new ProcessBuilder(python, "-B", "tests/portal.py", origin, inbox.toString(), artifacts.toString());
        command.environment().put("PYTHONUTF8","1");
        command.environment().put("PYTHONUNBUFFERED","1");
        command.redirectErrorStream(true);
        Path log = artifacts.resolve("verification.log");
        command.redirectOutput(log.toFile());
        var run = command.start();
        try {
            // 完整联测包含密码登录及跨端资料核对。并行构建较慢时可单独调整整套用例的等待时长。
            long timeout = Long.getLong("qlm.browser.timeoutSeconds", 240L);
            assertThat(run.waitFor(timeout, TimeUnit.SECONDS)).as("浏览器联测超时").isTrue();
            assertThat(run.exitValue()).as(Files.readString(log)).isZero();
        } finally {
            if (run.isAlive()) run.destroyForcibly();
            try (var files = Files.newDirectoryStream(inbox, "qlm-*.mail")) {
                for (Path file : files) Files.deleteIfExists(file);
            }
            Files.deleteIfExists(aged);
            Files.deleteIfExists(recovery);
            Files.deleteIfExists(inbox);
        }
    }
}
