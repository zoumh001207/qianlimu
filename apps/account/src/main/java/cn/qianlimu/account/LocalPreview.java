package cn.qianlimu.account;

import java.io.PrintWriter;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.web.context.support.StandardServletEnvironment;

/** 用户在交互式终端主动启动的一次性预览。没有真实投递、文件数据库、固定密钥或后台安装。 */
final class LocalPreview {
    private final PrintWriter console;

    LocalPreview(PrintWriter console) {
        this.console = console;
    }

    static void run(String[] args) {
        if (args.length != 1 || !"--local-preview".equals(args[0])) {
            throw new IllegalArgumentException("本地演示不允许与其他启动参数混用");
        }
        var console = System.console();
        if (console == null) {
            throw new IllegalStateException("请在可交互的终端中启动本地演示，不要将测试信箱重定向到文件");
        }
        new LocalPreview(console.writer()).start(18581);
    }

    ConfigurableApplicationContext start(int port) {
        String origin = "http://127.0.0.1:" + port;
        byte[] key = new byte[48];
        new SecureRandom().nextBytes(key);
        String database = "jdbc:h2:mem:preview" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE";
        var app = new SpringApplication(QianlimuAccount.class);
        app.setAddCommandLineProperties(false);
        // 演示程序只读包内配置。启动目录中的部署文件与调用方设置的数据库、邮件或微信变量均不应生效。
        var env = new StandardServletEnvironment();
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        env.getPropertySources().addFirst(new MapPropertySource("preview-config",
                Map.of("spring.config.location", "classpath:/application.properties")));
        app.setEnvironment(env);
        Map<String, Object> settings = new HashMap<>();
        settings.put("qlm.secret", Base64.getUrlEncoder().withoutPadding().encodeToString(key));
        settings.put("qlm.origin", origin);
        settings.put("qlm.delivery", "outbox");
        settings.put("qlm.qq-only", true);
        for (String name : new String[]{"smtp-user", "smtp-password", "smtp-host", "smtp-from",
                "wechat-id", "wechat-secret", "operator", "public-contact", "trusted-proxy"}) settings.put("qlm." + name, "");
        settings.put("qlm.smtp-port", 465);
        settings.put("server.address", "127.0.0.1");
        settings.put("server.port", port);
        settings.put("server.ssl.enabled", false);
        settings.put("spring.datasource.url", database);
        settings.put("spring.datasource.username", "sa");
        settings.put("spring.datasource.password", "");
        settings.put("spring.datasource.driver-class-name", "org.h2.Driver");
        settings.put("spring.datasource.hikari.jdbc-url", database);
        settings.put("spring.flyway.locations", "classpath:db/migration");
        settings.put("spring.flyway.enabled", true);
        settings.put("spring.sql.init.mode", "never");
        settings.put("logging.level.root", "WARN");
        app.addInitializers(context -> {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("local-preview", settings));
            context.getBeanFactory().registerSingleton("previewMailbox", this);
        });
        var context = app.run();
        console.println();
        console.println("    千里目远程桌面  ·  账号中心本机演示");
        console.println("    浏览器访问  " + origin + "/");
        console.println("    测试邮箱    demo@qianlimu.test");
        console.println("    选择「获取验证码」，在此窗口查看模拟邮件。");
        console.println("    本机预览只使用内存。按 Ctrl+C 结束并清空本次演示数据。");
        console.println();
        console.flush();
        return context;
    }

    synchronized void deliver(String address, String purpose, String code) {
        if (!address.endsWith("@qianlimu.test") || !code.matches("[0-9]{6}")) throw Problem.invalid();
        console.println("    ── 测试信箱 ─────────────────────");
        console.println("    " + address + "  ·  " + purpose);
        console.println("    验证码  " + code + "    5 分钟内有效");
        console.println();
        console.flush();
    }
}
