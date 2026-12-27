package cn.qianlimu.account;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfSystemProperty(named = "qlm.mobile", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:mobile;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "qlm.secret=unit-test-only-never-used-in-a-real-environment-04",
        "qlm.delivery=smtp", "qlm.qq-only=false", "qlm.smtp-host=127.0.0.1", "qlm.smtp-port=1", "qlm.smtp-password=unused",
        "qlm.smtp-from=test@example.invalid", "qlm.smtp-user=unused", "qlm.operator=本机联测",
        "qlm.public-contact=test@example.invalid", "qlm.wechat-id=", "qlm.wechat-secret=",
        "server.address=127.0.0.1", "server.ssl.enabled=true", "server.ssl.key-store-type=PKCS12"
})
@DirtiesContext
class MobileHttpsTest {
    @TempDir static Path directory;
    private static String origin;
    private static TestTls tls;
    @Autowired Accounts accounts;
    @Autowired DeviceAuthorization devices;
    @Autowired JdbcTemplate db;
    @MockitoBean MailDelivery delivery;

    @DynamicPropertySource
    static void prepare(DynamicPropertyRegistry registry) throws Exception {
        tls = TestTls.create(directory);
        int port = TestTls.port();
        origin = "https://127.0.0.1:" + port;
        registry.add("server.port", () -> port);
        registry.add("qlm.origin", () -> origin);
        registry.add("qlm.rtc-index", () -> directory.resolve("online").toString());
        registry.add("server.ssl.key-store", () -> tls.server().toUri().toString());
        registry.add("server.ssl.key-store-password", tls::password);
    }

    // 编译 Android 应用中实际使用的网络层，无需模拟设备。私钥和信任库不会安装到系统中。
    private String compileClient() throws Exception {
        Path json = Path.of(org.json.JSONObject.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path android = Path.of("..", "android");
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler).as("请使用 JDK 21 运行测试").isNotNull();
        int status = compiler.run(null, null, null, "--release", "17", "-encoding", "UTF-8", "-proc:none",
                "-d", directory.toString(), "-classpath", json.toString(),
                android.resolve("app/src/main/java/cn/crossdesk/mobile/MobileAccountClient.java").toString(),
                android.resolve("test/account/MobileAccountClientTest.java").toString());
        assertThat(status).isZero();
        return directory + File.pathSeparator + json;
    }

    private Process start(String classpath, String mode) throws Exception {
        var args = tls.javaArgs(!"untrusted".equals(mode));
        args.addAll(List.of("-cp", classpath, "cn.crossdesk.mobile.MobileAccountClientTest", origin, mode));
        Process client = new ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        // 即使子进程意外卡在握手或等待指令，父进程也能在有限时间内收回管道。
        client.onExit().orTimeout(45, TimeUnit.SECONDS).exceptionally(error -> client.destroyForcibly());
        return client;
    }

    @Test @Timeout(value = 85, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @EnabledIfEnvironmentVariable(named = "QLM_TEST_NATIVE", matches = "1")
    void desktopClientChecksCertificatesAndUsesRealApi() throws Exception {
        DesktopHttpsFlow.run(tls, origin, accounts, devices, db);
        Mockito.verifyNoInteractions(delivery);
    }

    @Test @Timeout(value = 90, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @EnabledIfEnvironmentVariable(named = "QLM_TEST_NATIVE", matches = "1")
    void desktopAndPhoneShareAnAccountButNotACredential() throws Exception {
        var web = accounts.authorize(accounts.login("email", "both@example.invalid", null), true);
        accounts.rename(web, "桌面联测 🌟", null);
        String platform = System.getProperty("os.name").startsWith("Windows") ? "windows" : "linux";
        String classpath = compileClient();
        Process desktop = DesktopHttpsFlow.trusted(tls, origin);
        Process phone = null;
        try {
            phone = start(classpath, "companion");
            try (var desktopOut = desktop.inputReader(StandardCharsets.US_ASCII);
                 var desktopIn = desktop.outputWriter(StandardCharsets.US_ASCII);
                 var phoneOut = phone.inputReader(StandardCharsets.US_ASCII);
                 var phoneIn = phone.outputWriter(StandardCharsets.US_ASCII)) {
                String desktopCode = desktopOut.readLine();
                String phoneCode = phoneOut.readLine();
                assertThat(devices.review(web, desktopCode).platform()).isEqualTo(platform);
                assertThat(devices.review(web, desktopCode).label()).isEqualTo("书房电脑 🌟");
                assertThat(devices.review(web, phoneCode).platform()).isEqualTo("android");
                assertThat(devices.review(web, phoneCode).label()).isEqualTo("随身平板 🌟");
                devices.approve(web, desktopCode);
                devices.approve(web, phoneCode);
                assertThat(devices.approvals(web).items()).hasSize(2);
                desktopIn.write("continue\n");
                desktopIn.flush();
                phoneIn.write("ok\n");
                phoneIn.flush();
                assertThat(desktopOut.readLine()).isEqualTo("signed-in");
                assertThat(phoneOut.readLine()).isEqualTo("signed-in");
                assertThat(devices.approvals(web).items()).isEmpty();
                assertThat(activePlatforms(web)).containsExactlyInAnyOrder(platform, "android");

                // 接口只移除桌面设备。手机仍能读取更新后的昵称，且沿用之前的账号与凭据。
                String desktopId = db.queryForObject("SELECT id FROM qlm_device WHERE user_id=? AND platform=?",
                        String.class, web.user(), platform);
                devices.remove(web, desktopId, null, null);
                String phoneId = db.queryForObject("SELECT id FROM qlm_device WHERE user_id=? AND platform='android'",
                        String.class, web.user());
                devices.rename(web, phoneId, "网页改名后的平板", null);
                accounts.rename(web, "手机仍在线 🌙", null);
                desktopIn.write("continue\n");
                desktopIn.flush();
                phoneIn.write("refresh\n");
                phoneIn.flush();
                assertThat(desktopOut.readLine()).isEqualTo("revoked");
                assertThat(phoneOut.readLine()).isEqualTo("updated");
                assertThat(activePlatforms(web)).containsExactly("android");

                accounts.revoke(web, "others");
                phoneIn.write("check\n");
                phoneIn.flush();
                assertThat(phoneOut.readLine()).isEqualTo("revoked");
                assertThat(activePlatforms(web)).isEmpty();
                assertThat(db.queryForList("SELECT id FROM qlm_session WHERE user_id=?",
                        String.class, web.user())).containsExactly(web.id());
                for (Process process : List.of(desktop, phone)) {
                    assertThat(process.waitFor(6, TimeUnit.SECONDS)).isTrue();
                    assertThat(process.exitValue()).isZero();
                }
            }
        } finally {
            if (desktop.isAlive()) desktop.destroyForcibly();
            if (phone != null && phone.isAlive()) phone.destroyForcibly();
        }
        Mockito.verifyNoInteractions(delivery);
    }

    @Test @Timeout(value = 105, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @EnabledIfEnvironmentVariable(named = "QLM_TEST_NATIVE", matches = "1")
    void signedDesktopPublishesToPhoneAndDesktopAndUnbindingInvalidatesBoth() throws Exception {
        var codes = new java.util.concurrent.LinkedBlockingQueue<String>();
        Mockito.doAnswer(call -> codes.offer(call.getArgument(1)))
                .when(delivery).deliver(Mockito.eq("host+fixture@sub.example.org"), Mockito.anyString(), Mockito.eq("login"));
        String classpath = compileClient();
        Process desktop = DesktopHttpsFlow.directory(tls, origin);
        Process phone = null, controller = null;
        try (var desktopOut = desktop.inputReader(StandardCharsets.US_ASCII);
             var desktopIn = desktop.outputWriter(StandardCharsets.US_ASCII)) {
            String publicKey = desktopOut.readLine();
            assertThat(publicKey).matches("[0-9a-f]{64}");
            String proof = SignalDirectory.digest("123456789", publicKey);
            var file = directory.resolve("online");
            java.nio.file.Files.writeString(file, System.currentTimeMillis() + "\n" + proof + "\n");
            String code = codes.poll(5, TimeUnit.SECONDS);
            assertThat(code != null).isTrue();
            desktopIn.write(code + "\n");
            desktopIn.flush();
            assertThat(desktopOut.readLine()).isEqualTo("joined");
            var web = accounts.authorize(accounts.login("email", "host+fixture@sub.example.org", null), true);
            assertThat(activePlatforms(web)).containsExactly(
                    System.getProperty("os.name").startsWith("Windows") ? "windows" : "linux");
            // 三个客户端各有独立的安装标识、凭据和临时目录。仅在本测试库中跳过再次发信前的冷却。
            db.update("DELETE FROM qlm_limit");
            controller = DesktopHttpsFlow.controller(tls, origin);
            try (var controlOut = controller.inputReader(StandardCharsets.US_ASCII);
                 var controlIn = controller.outputWriter(StandardCharsets.US_ASCII)) {
                assertThat(controlOut.readLine()).isEqualTo("requested");
                code = codes.poll(5, TimeUnit.SECONDS);
                assertThat(code != null).isTrue();
                java.nio.file.Files.writeString(file, System.currentTimeMillis() + "\n" + proof + "\n");
                controlIn.write(code + "\n");
                controlIn.flush();
                assertThat(controlOut.readLine()).isEqualTo("resolved");
                assertThat(activePlatforms(web)).hasSize(2);
                db.update("DELETE FROM qlm_limit");
                phone = start(classpath, "directory");
                try (var phoneOut = phone.inputReader(StandardCharsets.US_ASCII);
                     var phoneIn = phone.outputWriter(StandardCharsets.US_ASCII)) {
                    assertThat(phoneOut.readLine()).isEqualTo("requested");
                    code = codes.poll(5, TimeUnit.SECONDS);
                    assertThat(code != null).isTrue();
                    java.nio.file.Files.writeString(file, System.currentTimeMillis() + "\n" + proof + "\n");
                    phoneIn.write(code + "\n");
                    phoneIn.flush();
                    assertThat(phoneOut.readLine()).isEqualTo("resolved");
                    assertThat(activePlatforms(web)).hasSize(3).contains("android");
                    desktopIn.write("leave\n");
                    desktopIn.flush();
                    assertThat(desktopOut.readLine()).isEqualTo("removed");
                    controlIn.write("removed\n");
                    controlIn.flush();
                    assertThat(controlOut.readLine()).isEqualTo("logged-out");
                    phoneIn.write("refresh\n");
                    phoneIn.flush();
                    assertThat(phoneOut.readLine()).isEqualTo("logged-out");
                    for (Process process : List.of(desktop, controller, phone)) {
                        assertThat(process.waitFor(6, TimeUnit.SECONDS)).isTrue();
                        assertThat(process.exitValue()).isZero();
                    }
                    assertThat(activePlatforms(web)).isEmpty();
                }
            }
        } finally {
            if (desktop.isAlive()) desktop.destroyForcibly();
            if (phone != null && phone.isAlive()) phone.destroyForcibly();
            if (controller != null && controller.isAlive()) controller.destroyForcibly();
            java.nio.file.Files.deleteIfExists(directory.resolve("online"));
        }
    }

    private List<String> activePlatforms(Accounts.Session web) {
        return db.queryForList("SELECT d.platform FROM qlm_device d JOIN qlm_session s "
                        + "ON s.user_id=d.user_id AND s.device_id=d.id WHERE s.user_id=? AND s.receipt_pending=FALSE",
                String.class, web.user());
    }

    @Test @Timeout(value = 80, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mobileSignsInWithItsOwnCodeWithoutBrowserCookies() throws Exception {
        var codes = new java.util.concurrent.LinkedBlockingQueue<String>();
        Mockito.doAnswer(call -> codes.offer(call.getArgument(1)))
                .when(delivery).deliver(Mockito.eq("phonefixture@qq.com"), Mockito.anyString(), Mockito.eq("login"));
        Mockito.doThrow(new Problem(503, "mail_failed", "模拟投递失败"))
                .when(delivery).deliver(Mockito.eq("undelivered@example.org"), Mockito.anyString(), Mockito.eq("login"));
        var phone = start(compileClient(), "mail");
        try (var output = phone.inputReader(StandardCharsets.US_ASCII);
             var input = phone.outputWriter(StandardCharsets.US_ASCII)) {
            assertThat(output.readLine()).isEqualTo("requested");
            String code = codes.poll(4, TimeUnit.SECONDS);
            assertThat(code != null).isTrue();
            input.write(code + "\n");
            input.flush();
            assertThat(output.readLine()).isEqualTo("logged-out");
            assertThat(phone.waitFor(6, TimeUnit.SECONDS)).isTrue();
            assertThat(phone.exitValue()).isZero();
        } finally {
            if (phone.isAlive()) phone.destroyForcibly();
        }
    }

    @Test @Timeout(value = 170, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void androidClientChecksCertificatesAndUsesRealApi() throws Exception {
        String classpath = compileClient();
        Process invalid = start(classpath, "untrusted");
        try {
            assertThat(invalid.waitFor(12, TimeUnit.SECONDS)).isTrue();
            assertThat(invalid.exitValue()).isZero();
            assertThat(invalid.inputReader().readLine()).isEqualTo("certificate-rejected");
            assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_pairing", Integer.class)).isZero();
        } finally {
            if (invalid.isAlive()) invalid.destroyForcibly();
        }

        var web = accounts.authorize(accounts.login("email", "mobile@example.invalid", null), true);
        accounts.rename(web, "手机联测 🌟", null);
        Process client = start(classpath, "trusted");
        try (var output = client.inputReader(StandardCharsets.US_ASCII);
             var input = client.outputWriter(StandardCharsets.US_ASCII)) {
            for (int i = 0; i < 2; i++) {
                String code = output.readLine();
                assertThat(code).isNotNull();
                var reviewed = devices.review(web, code);
                assertThat(reviewed.platform()).isEqualTo("android");
                assertThat(reviewed.label()).isEqualTo("Android");
                devices.approve(web, code);
                input.write("ok\n");
                input.flush();
            }
            assertThat(output.readLine()).isEqualTo("signed-in");
            String device = db.queryForObject("SELECT id FROM qlm_device WHERE user_id=?", String.class, web.user());
            devices.remove(web, device, null, null);
            input.write("ok\n");
            input.flush();
            assertThat(output.readLine()).isEqualTo("revoked");
            assertThat(client.waitFor(10, TimeUnit.SECONDS)).isTrue();
            assertThat(client.exitValue()).isZero();
        } finally {
            if (client.isAlive()) client.destroyForcibly();
        }
        if ("1".equals(System.getenv("QLM_EMULATOR"))) {
            new AndroidEmulatorFlow().run(tls, origin, web, accounts, devices, db);
        }
        Mockito.verifyNoInteractions(delivery);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_session WHERE device_id IS NOT NULL", Integer.class))
                .isZero();
    }
}
