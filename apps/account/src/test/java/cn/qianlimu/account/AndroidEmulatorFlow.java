package cn.qianlimu.account;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/** 仅对显式指定的项目虚拟设备运行。短码通过测试状态管道传递，输出只保留校验结果。 */
final class AndroidEmulatorFlow {
    private final List<String> prefix;

    AndroidEmulatorFlow() {
        String serial = System.getenv("QLM_AVD_SERIAL");
        String port = System.getenv("QLM_AVD_PORT");
        assertThat(serial).matches("emulator-[0-9]{4}");
        assertThat(port).matches("[1-9][0-9]{3,4}");
        prefix = List.of(System.getenv("QLM_ADB"), "-P", port, "-s", serial);
    }

    private Process start(String... args) throws Exception {
        List<String> command = new ArrayList<>(prefix);
        command.addAll(List.of(args));
        return new ProcessBuilder(command).redirectErrorStream(true).start();
    }

    private String command(String... args) throws Exception {
        Process proc = start(args);
        try {
            assertThat(proc.waitFor(15, TimeUnit.SECONDS)).as("虚拟设备指令超时").isTrue();
            assertThat(proc.exitValue()).as("虚拟设备指令失败").isZero();
            return new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        } finally {
            if (proc.isAlive()) proc.destroyForcibly();
        }
    }

    void run(TestTls tls, String origin, Accounts.Session web, Accounts accounts, DeviceAuthorization devices,
             JdbcTemplate db) throws Exception {
        assertThat(command("emu", "avd", "name").lines().findFirst().orElse("")).isEqualTo("Qlm35");
        assertThat(command("shell", "getprop", "sys.boot_completed")).isEqualTo("1");
        URI uri = URI.create(origin);
        assertThat(uri.getHost()).isEqualTo("127.0.0.1");
        String endpoint = "tcp:" + uri.getPort();
        String cert = Base64.getUrlEncoder().withoutPadding().encodeToString(
                tls.keys().getCertificate("loopback").getEncoded());
        accounts.rename(web, "一川", null);
        command("reverse", "--no-rebind", endpoint, endpoint);
        try {
            Process test = start("shell", "am", "instrument", "-w", "-r",
                    "-e", "class", "cn.crossdesk.mobile.AccountPageTest#isolatedDeviceFlow",
                    "-e", "qlmOrigin", origin, "-e", "qlmCertificate", cert,
                    "-e", "qlmScreenshots", "1",
                    "cn.qianlimu.mobile.test/androidx.test.runner.AndroidJUnitRunner");
            test.onExit().orTimeout(100, TimeUnit.SECONDS).exceptionally(error -> test.destroyForcibly());
            boolean approved = false, renamed = false, removed = false, success = false;
            List<String> problems = new ArrayList<>();
            try (var reader = test.inputReader(StandardCharsets.UTF_8)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("INSTRUMENTATION_STATUS: qlmDeviceCode=")) {
                        String code = line.substring(line.indexOf('=') + 1).strip();
                        assertThat(devices.review(web, code).platform()).isEqualTo("android");
                        assertThat(devices.review(web, code).label()).isEqualTo("客厅平板 🌟");
                        devices.approve(web, code);
                        approved = true;
                    } else if (line.startsWith("INSTRUMENTATION_STATUS: qlmRename=yes")) {
                        assertThat(approved).isTrue();
                        String device = db.queryForObject("SELECT id FROM qlm_device WHERE user_id=?",
                                String.class, web.user());
                        devices.rename(web, device, "客厅平板 · 家庭", null);
                        renamed = true;
                    } else if (line.startsWith("INSTRUMENTATION_STATUS: qlmRemove=yes")) {
                        assertThat(approved).isTrue();
                        String device = db.queryForObject("SELECT id FROM qlm_device WHERE user_id=?",
                                String.class, web.user());
                        devices.remove(web, device, null, null);
                        removed = true;
                    } else if (line.contains("OK (1 test)") || line.equals("INSTRUMENTATION_CODE: -1")) {
                        success = true;
                    } else if (line.contains("AccountPageTest.java:") || line.contains("AssertionError")
                            || line.contains("INSTRUMENTATION_FAILED") || line.contains("Exception:")) {
                        if (problems.size() < 8) problems.add(line.replaceAll("[A-Za-z0-9_-]{36,}", "[已隐藏]"));
                    }
                }
                assertThat(test.waitFor(3, TimeUnit.SECONDS)).isTrue();
                assertThat(test.exitValue()).isZero();
            } finally {
                if (test.isAlive()) test.destroyForcibly();
            }
            assertThat(problems).as("虚拟设备联测异常").isEmpty();
            assertThat(approved && renamed && removed && success).as("预期完成确认、撤销及授权清理").isTrue();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM qlm_device WHERE user_id=?", Integer.class, web.user()))
                    .isZero();
            printResult();
        } finally {
            command("reverse", "--remove", endpoint);
        }
    }

    private void printResult() {
        System.out.println("Android 虚拟设备与 HTTPS 账号服务联测通过，已验证取消、后台暂停、登录、已登记名称更新、移除和撤回授权。");
    }
}
