package cn.qianlimu.account;

import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocalQqTest {
    // 测试值只在内存中使用，不作为用户配置，也不向任何真实邮箱投递。
    private static final String ADDRESS = "local-test@qq.com";
    private static final String PASSWORD = "test-authorization";
    private static final String KEY = "a".repeat(64);
    private static final String DATABASE = "b".repeat(64);
    private static final String INPUT = ADDRESS + "\n" + PASSWORD + "\n" + KEY + "\n" + DATABASE + "\n";

    private AccountSettings local(String origin, boolean qqOnly, String host, int port, String user, String from) {
        return new AccountSettings(URI.create(origin), KEY, "local-qq", Path.of("unused"), qqOnly,
                host, port, user, PASSWORD, from, "", "", "仅供测试", "千里目", "");
    }

    private AccountSettings local() {
        return local(LocalQq.ORIGIN, true, LocalQq.HOST, 465, ADDRESS, ADDRESS);
    }

    @Test void isolatedStartupOnly() {
        for (String extra : List.of("--local-preview", "--server.address=0.0.0.0", "--server.port=8500",
                "--spring.config.location=file:./application.properties", "--qlm.delivery=outbox")) {
            assertThatThrownBy(() -> LocalQq.run(new String[]{"--local-qq", extra}))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        var settings = local();
        assertThatThrownBy(() -> new IdentityEnvironment(null, null, settings, new Secrets(settings), Optional.empty()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(settings.toString()).doesNotContain(ADDRESS, PASSWORD, KEY);
        assertThat(settings.localQq() && settings.sendsMail() && !settings.wechat()).isTrue();
    }

    @Test void fixedLoopbackAndQqOnly() {
        for (String origin : List.of("http://127.0.0.1:18582", "http://localhost:18581", "https://account.invalid",
                "http://0.0.0.0:18581", "http://[::1]:18581")) {
            assertThatThrownBy(() -> local(origin, true, LocalQq.HOST, 465, ADDRESS, ADDRESS))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> local(LocalQq.ORIGIN, false, LocalQq.HOST, 465, ADDRESS, ADDRESS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> local(LocalQq.ORIGIN, true, "smtp.invalid", 465, ADDRESS, ADDRESS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> local(LocalQq.ORIGIN, true, LocalQq.HOST, 587, ADDRESS, ADDRESS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> local(LocalQq.ORIGIN, true, LocalQq.HOST, 465, ADDRESS, "other@qq.com"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void onlyAcceptCompletePipeAndIndependentKeys() throws Exception {
        for (String bad : List.of(INPUT.stripTrailing(), INPUT.replace("@qq.com", "@example.com"),
                INPUT.replace(PASSWORD, "short"), INPUT.replace(ADDRESS, "x\r\nx@qq.com"),
                INPUT.replace(KEY, "0".repeat(129)), INPUT.replace(KEY, DATABASE), INPUT.replace(DATABASE, "X"))) {
            assertThatThrownBy(() -> LocalQq.properties(new ByteArrayInputStream(bad.getBytes(StandardCharsets.US_ASCII))))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining(PASSWORD);
        }
        var props = LocalQq.properties(new ByteArrayInputStream(INPUT.getBytes(StandardCharsets.US_ASCII)));
        assertThat(props).containsEntry("server.address", "127.0.0.1").containsEntry("server.port", 18581)
                .containsEntry("qlm.qq-only", true).containsEntry("qlm.trusted-proxy", "")
                .containsEntry("qlm.wechat-id", "").containsEntry("qlm.wechat-secret", "")
                .containsEntry("qlm.smtp-host", "smtp.qq.com").containsEntry("qlm.smtp-port", 465);
        assertThat(props.get("spring.datasource.url").toString()).contains("CIPHER=AES").doesNotContain(DATABASE);
    }

    @Test void cookieRequiresMatchingOriginScopedBrowserValue() {
        var settings = local();
        var secrets = new Secrets(settings);
        var access = new WebAccess(settings, null, secrets);
        var req = new MockHttpServletRequest();
        var res = new MockHttpServletResponse();
        String raw = secrets.token();
        assertThatThrownBy(() -> access.set(req, res, "", raw, 10)).isInstanceOf(Problem.class);
        req.addHeader(WebAccess.LOCAL_BROWSER, KEY);
        access.set(req, res, "", raw, 10);
        assertThat(res.getHeader("Set-Cookie")).contains("SameSite=Strict", "HttpOnly");
        req.setCookies(res.getCookies());
        assertThat(access.cookie(req, "")).isEqualTo(raw);
        req.removeHeader(WebAccess.LOCAL_BROWSER);
        assertThat(access.cookie(req, "")).isNull();
        req.addHeader(WebAccess.LOCAL_BROWSER, DATABASE);
        assertThat(access.cookie(req, "")).isNull();
        var cookie = res.getCookies()[0];
        req.setCookies(cookie, cookie);
        assertThatThrownBy(() -> access.cookie(req, "")).isInstanceOf(Problem.class);
    }

    // 联测在本机固定端口运行，需要显式开启。使用当次编译结果，不要求制作发布包。
    @Test @EnabledIfSystemProperty(named = "qlm.localQq", matches = "true")
    void localQqBrowserAndRestart() throws Exception {
        Path output = Path.of("target", "qq-browser").toAbsolutePath();
        Files.createDirectories(output);
        var process = new ProcessBuilder(System.getProperty("qlm.python", "python"), "-B", "tests/local_qq.py",
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")), output.toString());
        process.environment().put("PYTHONUTF8", "1");
        Path log = output.resolve("verification.log");
        var run = process.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertThat(run.waitFor(210, TimeUnit.SECONDS)).as("本机邮箱联测超时").isTrue();
            assertThat(run.exitValue()).as(Files.readString(log)).isZero();
        } finally {
            if (run.isAlive()) {
                run.descendants().forEach(ProcessHandle::destroyForcibly);
                run.destroyForcibly();
            }
        }
    }

    // 测试进程先检查专用 hosts 是否生效，解析结果不是回环地址就不发起任何邮件请求。
    public static class CheckHosts {
        public static void main(String[] args) throws Exception {
            var hosts = InetAddress.getAllByName(LocalQq.HOST);
            if (hosts.length != 1 || !hosts[0].getHostAddress().equals("127.0.0.1")) System.exit(2);
        }
    }
}
