package cn.qianlimu.account;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.server.PortInUseException;
import org.springframework.context.ApplicationContextException;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocalPreviewTest {
    @Test void cannotMixWithDeploymentArguments() {
        assertThatThrownBy(() -> LocalPreview.run(new String[]{"--local-preview", "--server.address=0.0.0.0"}))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void localOnlyInMemoryAndInteractiveTestMailbox() throws Exception {
        // 获取回环端口后，系统可能在 Tomcat 绑定前把同一端口分配给另一个连接。
        // 只在本次临时端口被占用时换端口，其他启动错误和任何断言失败均直接上报。
        for (int attempt = 1; ; attempt++) {
            int port = TestTls.port();
            try {
                verifyPreview(port);
                return;
            } catch (ApplicationContextException error) {
                if (attempt >= 3 || !(error.getCause() instanceof PortInUseException conflict)
                        || conflict.getPort() != port) throw error;
            }
        }
    }

    private static void verifyPreview(int port) throws Exception {
        String url;
        StringWriter mailbox = new StringWriter();
        var preview = new LocalPreview(new PrintWriter(mailbox));
        try (var context = preview.start(port); var http = HttpClient.newHttpClient()) {
            var settings = context.getBean(AccountSettings.class);
            url = context.getEnvironment().getProperty("spring.datasource.url");
            assertThat(url).startsWith("jdbc:h2:mem:preview");
            assertThat(context.getEnvironment().getProperty("server.address")).isEqualTo("127.0.0.1");
            assertThat(settings.origin().toString()).isEqualTo("http://127.0.0.1:" + port);
            assertThat(settings.delivery()).isEqualTo("outbox");
            assertThat(settings.wechat()).isFalse();
            assertThat(settings.smtpUser()).isEmpty();
            String base = settings.origin() + "/api/v1/email/";
            var factory = HttpRequest.newBuilder().header("Content-Type", "application/json")
                    .header("X-Qlm-Request", "1").header("Origin", settings.origin().toString());
            String request = "{\"purpose\":\"login\",\"email\":\"demo@qianlimu.test\"}";
            var builder = factory.uri(URI.create(base + "request"));
            var denied = http.send(builder.POST(HttpRequest.BodyPublishers.ofString(request.replace("qianlimu.test",
                    "qq.com"))).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(denied.statusCode()).isEqualTo(400);
            var response = http.send(builder.POST(HttpRequest.BodyPublishers.ofString(request)).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            var match = Pattern.compile("验证码  ([0-9]{6})").matcher(mailbox.toString());
            assertThat(match.find()).isTrue();
            assertThat(response.body()).doesNotContain(match.group(1));
            assertThat(mailbox.toString()).doesNotContain(settings.secret());
            String payload = "{\"email\":\"demo@qianlimu.test\",\"agreement\":\"" + AccountSettings.AGREEMENT
                    + "\",\"code\":\"" + match.group(1) + "\"}";
            var login = http.send(factory.uri(URI.create(base + "login")).POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertThat(login.statusCode()).isEqualTo(200);
            assertThat(context.getBean(JdbcTemplate.class).queryForObject("SELECT COUNT(*) FROM qlm_user", Integer.class))
                    .isOne();
        }
        // 退出预览后，旧的内存数据库不再存在。
        assertThatThrownBy(() -> DriverManager.getConnection(url + ";IFEXISTS=TRUE", "sa", ""))
                .isInstanceOf(SQLException.class);
    }
}
