package cn.qianlimu.account;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/** 只运行独立的 C++ 网络模块测试。临时证书不导入操作系统，且没有关闭主机或证书验证。 */
final class DesktopHttpsFlow {
    private static Process start(TestTls tls, String origin, String mode) throws Exception {
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        String system = windows ? "windows" : "linux";
        String name = windows ? "account_client_test.exe" : "account_client_test";
        Path program = Path.of("..", "..", "build", system, "x64", "release", name)
                .toAbsolutePath().normalize();
        assertThat(program).as("请先构建独立的 account_client_test").isRegularFile();
        Path work = Files.createTempDirectory(tls.directory(), "desktop-");
        if (!mode.equals("--https-system")) {
            // 只写出公钥证书，测试程序使用相对路径，也能覆盖带有非 ASCII 字符的构建目录。
            var certificate = tls.keys().getCertificate("loopback").getEncoded();
            String pem = Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(certificate);
            Files.writeString(work.resolve("loopback.pem"),
                    "-----BEGIN CERTIFICATE-----\n" + pem + "\n-----END CERTIFICATE-----\n",
                    StandardCharsets.US_ASCII);
        }
        Process client = new ProcessBuilder(program.toString(), mode, origin)
                .directory(work.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        client.onExit().orTimeout(30, TimeUnit.SECONDS).exceptionally(error -> client.destroyForcibly());
        return client;
    }

    static Process directory(TestTls tls, String origin) throws Exception {
        return start(tls, origin, "--https-directory");
    }

    static Process controller(TestTls tls, String origin) throws Exception {
        return start(tls, origin, "--https-controller");
    }

    static Process trusted(TestTls tls, String origin) throws Exception {
        return start(tls, origin, "--https-trusted");
    }

    private static void expectRefusal(TestTls tls, String origin, String mode) throws Exception {
        Process rejected = start(tls, origin, mode);
        try (var output = rejected.inputReader(StandardCharsets.US_ASCII)) {
            assertThat(rejected.waitFor(12, TimeUnit.SECONDS)).isTrue();
            assertThat(rejected.exitValue()).isZero();
            assertThat(output.readLine()).isEqualTo("certificate-rejected");
        } finally {
            if (rejected.isAlive()) rejected.destroyForcibly();
        }
    }

    private static void mismatchedHostname(Path directory) throws Exception {
        // 信任同一张证书，但仅允许 DNS 名 localhost。访问回环 IP 时不应发出 HTTP 请求。
        TestTls dns = TestTls.dnsOnly(directory.resolve("dns"));
        var factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        factory.init(dns.keys(), dns.password().toCharArray());
        var context = SSLContext.getInstance("TLS");
        context.init(factory.getKeyManagers(), null, null);
        var reached = new AtomicInteger();
        var endpoint = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 1);
        endpoint.setHttpsConfigurator(new HttpsConfigurator(context));
        endpoint.createContext("/", request -> {
            reached.incrementAndGet();
            request.sendResponseHeaders(403, -1);
            request.close();
        });
        endpoint.start();
        try {
            expectRefusal(dns, "https://127.0.0.1:" + endpoint.getAddress().getPort(), "--https-mismatch");
            assertThat(reached).hasValue(0);
        } finally {
            endpoint.stop(0);
        }
    }

    static void run(TestTls tls, String origin, Accounts accounts, DeviceAuthorization devices,
                    JdbcTemplate db) throws Exception {
        expectRefusal(tls, origin, "--https-system");
        mismatchedHostname(tls.directory());
        assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_pairing", Integer.class)).isZero();
        var web = accounts.authorize(accounts.login("email", "desktop@example.invalid", null), true);
        accounts.rename(web, "桌面联测 🌟", null);
        Process client = trusted(tls, origin);
        try (var output = client.inputReader(StandardCharsets.US_ASCII);
             var input = client.outputWriter(StandardCharsets.US_ASCII)) {
            String code = output.readLine();
            assertThat(code != null && code.matches("[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}")).isTrue();
            var review = devices.review(web, code);
            assertThat(review.platform()).isEqualTo(System.getProperty("os.name").startsWith("Windows")
                    ? "windows" : "linux");
            devices.approve(web, code);
            input.write("continue\n");
            input.flush();
            assertThat(output.readLine()).isEqualTo("signed-in");
            assertThat(db.queryForObject("SELECT expires_at-started_at FROM qlm_session WHERE user_id=? "
                    + "AND device_id IS NOT NULL AND receipt_pending=FALSE", Long.class, web.user()))
                    .isEqualTo(604800000L);
            String device = db.queryForObject("SELECT id FROM qlm_device WHERE user_id=?", String.class, web.user());
            devices.remove(web, device, null, null);
            input.write("continue\n");
            input.flush();
            assertThat(output.readLine()).isEqualTo("revoked");
            assertThat(client.waitFor(6, TimeUnit.SECONDS)).isTrue();
            assertThat(client.exitValue()).isZero();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_session WHERE device_id IS NOT NULL",
                    Integer.class)).isZero();
        } finally {
            if (client.isAlive()) client.destroyForcibly();
        }
    }
}
