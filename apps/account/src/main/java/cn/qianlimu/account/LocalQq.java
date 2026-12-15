package cn.qianlimu.account;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.PortInUseException;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.web.context.support.StandardServletEnvironment;

/** 单机账号中心。父进程负责当前用户的凭据保护，子进程固定使用回环地址和 QQ 加密发信。 */
final class LocalQq {
    static final int PORT = 18581;
    static final String ORIGIN = "http://127.0.0.1:" + PORT;
    static final String HOST = "smtp.qq.com";
    private static final String DATABASE = "jdbc:h2:file:./account;CIPHER=AES;MODE=MySQL;"
            + "DATABASE_TO_LOWER=TRUE;DB_CLOSE_ON_EXIT=FALSE;TRACE_LEVEL_FILE=0";

    private LocalQq() {}

    static boolean validSender(String address, String authorization) {
        return address != null && address.matches("[a-z0-9][a-z0-9._+-]{0,62}@qq\\.com")
                && authorization != null && authorization.matches("[a-zA-Z0-9_-]{12,128}");
    }

    // 凭据只允许由启动器逐行写入匿名管道，不读取命令行、环境变量、目录下的配置文件或交互输入。
    private static String field(InputStream input) throws IOException {
        var result = new StringBuilder();
        for (int ch; (ch = input.read()) != -1;) {
            if (ch == '\n') return result.toString();
            if (ch < 33 || ch > 126 || result.length() >= 128) break;
            result.append((char) ch);
        }
        throw new IllegalArgumentException("本机账号配置不完整");
    }

    static Map<String, Object> properties(InputStream input) throws IOException {
        String address = field(input);
        String authorization = field(input);
        String key = field(input);
        String databaseKey = field(input);
        if (!validSender(address, authorization) || !key.matches("[0-9a-f]{64}")
                || !databaseKey.matches("[0-9a-f]{64}") || key.equals(databaseKey)) {
            throw new IllegalArgumentException("请核对本机发信配置");
        }
        Map<String, Object> properties = new HashMap<>();
        properties.put("spring.config.location", "classpath:/application.properties");
        properties.put("server.address", "127.0.0.1");
        properties.put("server.port", PORT);
        properties.put("server.ssl.enabled", false);
        properties.put("server.forward-headers-strategy", "none");
        properties.put("qlm.origin", ORIGIN);
        properties.put("qlm.delivery", "local-qq");
        properties.put("qlm.qq-only", true);
        properties.put("qlm.secret", key);
        properties.put("qlm.smtp-host", HOST);
        properties.put("qlm.smtp-port", 465);
        properties.put("qlm.smtp-user", address);
        properties.put("qlm.smtp-from", address);
        properties.put("qlm.smtp-password", authorization);
        properties.put("qlm.wechat-id", "");
        properties.put("qlm.wechat-secret", "");
        properties.put("qlm.trusted-proxy", "");
        properties.put("qlm.operator", "千里目本机账号中心");
        properties.put("qlm.public-contact", "请联系本机管理员");
        properties.put("spring.datasource.url", DATABASE);
        properties.put("spring.datasource.hikari.jdbc-url", DATABASE);
        properties.put("spring.datasource.username", "qlm");
        // H2 的文件密钥和数据库口令由两个不同的随机段提供。
        properties.put("spring.datasource.password", databaseKey.substring(0, 32) + " " + databaseKey.substring(32));
        properties.put("spring.datasource.driver-class-name", "org.h2.Driver");
        properties.put("spring.sql.init.mode", "never");
        properties.put("spring.flyway.locations", "classpath:db/migration");
        properties.put("logging.level.root", "OFF");
        return properties;
    }

    private ConfigurableApplicationContext start(InputStream input) throws IOException {
        if (Files.isSymbolicLink(Path.of("account.mv.db"))) throw new IOException("不能使用链接数据库");
        var settings = properties(input);
        var app = new SpringApplication(QianlimuAccount.class);
        app.setAddCommandLineProperties(false);
        var env = new StandardServletEnvironment();
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        var source = new MapPropertySource("local-qq", settings);
        env.getPropertySources().addFirst(source);
        app.setEnvironment(env);
        app.addInitializers(context -> {
            context.getEnvironment().getPropertySources().addFirst(source);
            context.getBeanFactory().registerSingleton("localQqOwner", this);
        });
        return app.run();
    }

    private static void waitForInput(String[] args, String option) {
        if (args.length != 1 || !option.equals(args[0]) || System.console() != null) {
            throw new IllegalArgumentException("请使用本机 QQ 邮箱启动器，禁止混用部署参数");
        }
        // 启动前先握手。上层构建工具尚未完成或启动失败时，不向其写入任何配置。
        System.out.println("QLM_QQ_INPUT");
        System.out.flush();
    }

    static void check(String[] args) {
        waitForInput(args, "--local-qq-check");
        try {
            MailDelivery.checkLocalSender(field(System.in), field(System.in));
            System.out.println("QLM_QQ_VERIFIED");
        } catch (Exception e) {
            System.out.println(e instanceof jakarta.mail.AuthenticationFailedException
                    ? "QLM_QQ_AUTH_FAILED" : "QLM_QQ_CHECK_FAILED");
            System.exit(1);
        }
    }

    static void run(String[] args) {
        waitForInput(args, "--local-qq");
        try (var context = new LocalQq().start(System.in)) {
            System.out.println("QLM_QQ_READY");
            System.out.flush();
            // 正常关闭、启动器退出或管道中断均结束本次服务，不遗留未受管理的监听进程。
            System.in.read();
        } catch (Exception error) {
            // 仅返回固定状态。不要把启动异常、邮件配置或数据库连接参数输出给调用方。
            String result = "QLM_QQ_UNAVAILABLE";
            for (Throwable t = error; t != null; t = t.getCause()) {
                if (t instanceof PortInUseException) result = "QLM_QQ_PORT_BUSY";
            }
            System.out.println(result);
            System.out.flush();
            System.exit(1);
        }
    }
}
