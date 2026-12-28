package cn.qianlimu.account;

import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.internet.MimeMessage;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Base64;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 只在回环地址模拟邮件传输。任何明文认证、证书校验失败后降级、错误投递均使测试失败。 */
@Timeout(25)
class MailTransportTest {
    @TempDir static Path directory;
    private static SSLContext context;
    private static final String RECIPIENT = "demo@example.invalid";

    @BeforeAll static void certificates() throws Exception {
        var tls = TestTls.create(directory);
        var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(tls.keys(), tls.password().toCharArray());
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(KeyStore.getInstance(tls.trust().toFile(), tls.password().toCharArray()));
        context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), trust.getTrustManagers(), null);
    }

    private enum Mode { IMPLICIT, UPGRADE, NO_TLS, UNKNOWN_CERT }

    private record Stream(BufferedReader in, BufferedWriter out) {
        static Stream open(Socket socket) throws Exception {
            return new Stream(new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)),
                    new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.US_ASCII)));
        }
        void send(String message) throws Exception {
            out.write(message + "\r\n");
            out.flush();
        }
        void greet() throws Exception {
            send("220 localhost ESMTP");
            assertThat(in.readLine()).startsWith("EHLO ");
        }
    }

    private static String decode(String auth) {
        return new String(Base64.getDecoder().decode(auth), StandardCharsets.UTF_8);
    }

    private static MimeMessage receive(ServerSocket server, Mode mode, AtomicBoolean authenticated,
                                       AccountSettings settings) throws Exception {
        try (Socket peer = server.accept()) {
            peer.setSoTimeout(7500);
            if (mode != Mode.IMPLICIT) {
                Stream before = Stream.open(peer);
                before.greet();
                before.send("250-localhost");
                if (mode != Mode.NO_TLS) before.send("250-STARTTLS");
                before.send("250 AUTH LOGIN");
                String command = before.in.readLine();
                if (mode == Mode.NO_TLS) {
                    assertThat(command == null || command.equals("QUIT")).isTrue();
                    if (command != null) before.send("221 bye");
                    return null;
                }
                assertThat(command).isEqualTo("STARTTLS");
                before.send("220 ready");
            }
            try (var tls = (SSLSocket) context.getSocketFactory().createSocket(peer, "127.0.0.1", peer.getPort(), true)) {
                tls.setUseClientMode(false);
                tls.setSoTimeout(7500);
                try {
                    tls.startHandshake();
                } catch (SSLException failure) {
                    if (mode == Mode.UNKNOWN_CERT) return null;
                    throw failure;
                }
                assertThat(mode).isNotEqualTo(Mode.UNKNOWN_CERT);
                Stream after = Stream.open(tls);
                if (mode == Mode.IMPLICIT) after.greet();
                else assertThat(after.in.readLine()).startsWith("EHLO ");
                after.send("250-localhost");
                after.send("250 AUTH LOGIN");
                assertThat(after.in.readLine()).isEqualTo("AUTH LOGIN");
                after.send("334 VXNlcm5hbWU6");
                assertThat(decode(after.in.readLine())).isEqualTo(settings.smtpUser());
                after.send("334 UGFzc3dvcmQ6");
                assertThat(decode(after.in.readLine())).isEqualTo(settings.smtpPassword());
                authenticated.set(true);
                after.send("235 ok");
                assertThat(after.in.readLine()).startsWith("MAIL FROM:<" + settings.smtpFrom() + ">");
                after.send("250 ok");
                assertThat(after.in.readLine()).isEqualTo("RCPT TO:<" + RECIPIENT + ">");
                after.send("250 ok");
                assertThat(after.in.readLine()).isEqualTo("DATA");
                after.send("354 send");
                var body = new StringBuilder();
                for (String line; (line = after.in.readLine()) != null && !line.equals("."); ) {
                    if (body.length() > 16384) throw new IllegalArgumentException("测试邮件过长");
                    body.append(line.startsWith("..") ? line.substring(1) : line).append("\r\n");
                }
                after.send("250 queued");
                assertThat(after.in.readLine()).isEqualTo("QUIT");
                after.send("221 bye");
                return new MimeMessage(Session.getInstance(new Properties()),
                        new ByteArrayInputStream(body.toString().getBytes(StandardCharsets.US_ASCII)));
            }
        }
    }

    private void exercise(Mode mode, String purpose, String action) throws Exception {
        boolean success = mode == Mode.IMPLICIT || mode == Mode.UPGRADE;
        // 用虚构密钥模拟 Resend 的 2587 配置，SMTP 用户名与实际发件地址不同。
        boolean resend = mode == Mode.UPGRADE;
        var settings = new AccountSettings(URI.create("https://account.example.invalid"),
                "mail-transport-unit-test-only-never-used-in-production", "smtp", directory, true,
                "127.0.0.1", mode == Mode.IMPLICIT ? 465 : 2587, resend ? "resend" : "sender@example.invalid",
                resend ? "re_synthetic_test_only" : "synthetic-mail-password",
                "sender@example.invalid", "", "", "qa@example.invalid", "联测", "");
        var delivery = new MailDelivery(settings, java.time.Clock.systemUTC(), Optional.empty());
        var sender = (JavaMailSenderImpl) ReflectionTestUtils.getField(delivery, "sender");
        assertThat(sender).isNotNull();
        assertThat(sender.getJavaMailProperties()).containsEntry("mail.smtp.ssl.checkserveridentity", "true");
        if (mode != Mode.UNKNOWN_CERT) {
            // 仅为当前测试发件实例指定回环证书。系统与 JVM 默认信任库不改变。
            sender.getJavaMailProperties().put("mail.smtp.ssl.socketFactory", context.getSocketFactory());
        }
        var auth = new AtomicBoolean();
        try (var tasks = Executors.newVirtualThreadPerTaskExecutor();
             var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            socket.setSoTimeout(8000);
            sender.setPort(socket.getLocalPort());
            var received = tasks.submit(() -> receive(socket, mode, auth, settings));
            if (success) {
                delivery.deliver(RECIPIENT, "001793", purpose);
                var message = received.get(10, TimeUnit.SECONDS);
                assertThat(message.getSubject()).isEqualTo("千里目远程桌面 · " + action);
                assertThat(message.getFrom()).hasSize(1);
                var from = (InternetAddress) message.getFrom()[0];
                assertThat(from.getAddress()).isEqualTo(settings.smtpFrom());
                assertThat(message.getSubject()).doesNotContain("001793");
                assertThat(message.getAllRecipients()).hasSize(1);
                assertThat(message.getAllRecipients()[0].toString()).isEqualTo(RECIPIENT);
                String text;
                if (resend) {
                    assertThat(from.getPersonal()).isEqualTo("千里目远程桌面");
                    assertThat(message.isMimeType("multipart/alternative")).isTrue();
                    var alternatives = (MimeMultipart) message.getContent();
                    assertThat(alternatives.getCount()).isEqualTo(2);
                    assertThat(alternatives.getBodyPart(0).isMimeType("text/plain")).isTrue();
                    text = alternatives.getBodyPart(0).getContent().toString();
                    assertThat(alternatives.getBodyPart(1).isMimeType("text/html")).isTrue();
                    String html = alternatives.getBodyPart(1).getContent().toString();
                    assertThat(html).contains(action, "5 分钟", "仅可使用一次", "请勿转发")
                            .containsOnlyOnce("001793")
                            .doesNotContain("{{", "http:", "https:", "<script", "<img", "href=", RECIPIENT,
                                    settings.smtpPassword(), settings.secret());
                } else {
                    assertThat(message.isMimeType("text/plain")).isTrue();
                    text = message.getContent().toString();
                }
                assertThat(text).contains(action, "001793", "5 分钟")
                        .doesNotContain(settings.smtpPassword(), settings.secret());
            } else {
                assertThatThrownBy(() -> delivery.deliver(RECIPIENT, "001793", purpose))
                        .isInstanceOfSatisfying(Problem.class, e -> {
                            assertThat(e.status).isEqualTo(503);
                            assertThat(e.getMessage()).doesNotContain(RECIPIENT, "001793", settings.smtpPassword());
                        });
                assertThat(received.get(10, TimeUnit.SECONDS)).isNull();
            }
            assertThat(auth.get()).isEqualTo(success);
        }
    }

    @Test void implicitTlsDeliversLoginMessage() throws Exception {
        exercise(Mode.IMPLICIT, "login", "注册或登录千里目");
    }

    @Test void startTlsDeliversMessagesWithResendCredentials() throws Exception {
        exercise(Mode.UPGRADE, "login", "注册或登录千里目");
        exercise(Mode.UPGRADE, "close", "永久注销千里目账号");
        exercise(Mode.UPGRADE, "bind", "为当前账号绑定邮箱");
        exercise(Mode.UPGRADE, "change_old", "更换千里目登录邮箱并验证原邮箱");
        exercise(Mode.UPGRADE, "change_new", "更换千里目登录邮箱并验证新邮箱");
        exercise(Mode.UPGRADE, "verify", "重新验证千里目账号");
        exercise(Mode.UPGRADE, "password", "设置或重置千里目账号登录密码");
        exercise(Mode.UPGRADE, "recovery", "找回千里目账号密码");
    }

    @Test void noCredentialsSentToServerWithoutTls() throws Exception {
        exercise(Mode.NO_TLS, "login", "");
    }

    @Test void untrustedCertificateStopsDeliveryBeforeAuth() throws Exception {
        exercise(Mode.UNKNOWN_CERT, "login", "");
    }
}
