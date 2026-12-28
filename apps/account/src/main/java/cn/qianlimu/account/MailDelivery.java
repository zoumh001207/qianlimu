package cn.qianlimu.account;

import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMultipart;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

@Component
class MailDelivery {
    private static final Logger log = LoggerFactory.getLogger(MailDelivery.class);
    private final AccountSettings settings;
    private final Clock clock;
    private final JavaMailSenderImpl sender;
    private final LocalPreview preview;

    MailDelivery(AccountSettings settings, Clock clock, java.util.Optional<LocalPreview> preview) {
        this.preview = preview.orElse(null);
        this.settings = settings;
        this.clock = clock;
        sender = settings.sendsMail() ? mailer(settings.smtpHost(), settings.smtpPort(),
                settings.smtpUser(), settings.smtpPassword(), settings.localQq()) : null;
    }

    private static JavaMailSenderImpl mailer(String host, int port, String user, String password, boolean localQq) {
        var client = new JavaMailSenderImpl();
        client.setDefaultEncoding(StandardCharsets.UTF_8.name());
        client.setHost(host);
        client.setPort(port);
        client.setUsername(user);
        client.setPassword(password);
        var props = client.getJavaMailProperties();
        props.setProperty("mail.smtp.auth", "true");
        props.setProperty("mail.smtp.connectiontimeout", "4500");
        props.setProperty("mail.smtp.timeout", "6500");
        props.setProperty("mail.smtp.writetimeout", "6500");
        props.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        if (port == 465) {
            props.setProperty("mail.smtp.ssl.enable", "true");
        } else {
            props.setProperty("mail.smtp.starttls.enable", "true");
            props.setProperty("mail.smtp.starttls.required", "true");
        }
        if (localQq) {
            props.setProperty("mail.smtp.auth.mechanisms", "LOGIN");
            props.setProperty("mail.smtp.localhost", "[127.0.0.1]");
        }
        return client;
    }

    // 仅在本机首次配置或主动更新发信设置时核对授权。没有收件人，也不会调用发件方法。
    static void checkLocalSender(String address, String password) throws jakarta.mail.MessagingException {
        if (!LocalQq.validSender(address, password)) throw new IllegalArgumentException("发信配置无效");
        mailer(LocalQq.HOST, 465, address, password, true).testConnection();
    }

    void deliver(String address, String code, String purpose) {
        String action = switch (purpose) {
            case "bind" -> "为当前账号绑定邮箱";
            case "change_old" -> "更换千里目登录邮箱并验证原邮箱";
            case "change_new" -> "更换千里目登录邮箱并验证新邮箱";
            case "close" -> "永久注销千里目账号";
            case "verify" -> "重新验证千里目账号";
            case "password" -> "设置或重置千里目账号登录密码";
            case "recovery" -> "找回千里目账号密码";
            default -> "注册或登录千里目";
        };
        String subject = "千里目远程桌面 · " + action;
        String content = "您正在" + action + "。\n\n验证码为 " + code
                + "\n\n请在 5 分钟内使用，仅可使用一次。\n千里目工作人员不会向您索取验证码。"
                + "\n如果这不是您的操作，请忽略本邮件。";
        try {
            if (settings.delivery().equals("outbox")) {
                if (!address.endsWith("@qianlimu.test")) throw Problem.invalid();
                if (preview != null) preview.deliver(address, action, code);
                else writeTestMessage("收件人 " + address + "\n" + subject + "\n" + content);
            } else if (settings.sendsMail() && "resend".equals(settings.smtpUser())) {
                sendVerification(address, action, code, subject, content);
            } else if (settings.sendsMail()) {
                SimpleMailMessage message = new SimpleMailMessage();
                message.setFrom(settings.smtpFrom());
                message.setTo(address);
                message.setSubject(subject);
                message.setText(content);
                sender.send(message);
            } else {
                throw Problem.disabled();
            }
        } catch (Problem e) {
            throw e;
        } catch (Exception error) {
            log.warn("邮件提交失败，异常类型 {}", error.getClass().getSimpleName());
            throw new Problem(503, "mail_failed", "暂时无法投递验证码，请稍后重试");
        }
    }

    // 保留纯文本供不显示 HTML 的邮箱使用。模板不加载远程图片或脚本，也不包含用户资料。
    private void sendVerification(String address, String action, String code, String subject, String content)
            throws IOException, MessagingException {
        if (!code.matches("[0-9]{6}")) throw Problem.invalid();
        String encoding = StandardCharsets.UTF_8.name();
        String html = new ClassPathResource("mail/verification.html").getContentAsString(StandardCharsets.UTF_8)
                .replace("{{action}}", HtmlUtils.htmlEscape(action, encoding))
                .replace("{{code}}", code);
        var message = sender.createMimeMessage();
        message.setFrom(new InternetAddress(settings.smtpFrom(), "千里目远程桌面", encoding));
        message.setRecipient(Message.RecipientType.TO, new InternetAddress(address, true));
        message.setSubject(subject, encoding);
        var parts = new MimeMultipart("alternative");
        var textPart = new MimeBodyPart();
        textPart.setText(content, encoding);
        parts.addBodyPart(textPart);
        var htmlPart = new MimeBodyPart();
        htmlPart.setText(html, encoding, "html");
        parts.addBodyPart(htmlPart);
        message.setContent(parts);
        sender.send(message);
    }

    // 仅在本机演示模式写入专用测试信箱，不向浏览器或服务日志返回验证码。
    private void writeTestMessage(String content) throws IOException {
        Path dir = settings.outbox().toAbsolutePath().normalize();
        Files.createDirectories(dir);
        if (Files.isSymbolicLink(dir)) throw new IOException("不允许链接到其他目录");
        if (dir.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"));
        }
        Path file = dir.resolve("qlm-" + UUID.randomUUID() + ".mail");
        Files.writeString(file, content, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 1000)
    public void cleanTestMessages() {
        if (preview != null || !settings.delivery().equals("outbox")) return;
        Path dir = settings.outbox();
        if (!Files.isDirectory(dir) || Files.isSymbolicLink(dir)) return;
        try (var files = Files.newDirectoryStream(dir, "qlm-*.mail")) {
            for (Path path : files) {
                if (!Files.isSymbolicLink(path) && path.getFileName().toString().matches("qlm-[a-f0-9-]{36}\\.mail")
                        && Files.getLastModifiedTime(path).toMillis() < clock.millis() - 300000) Files.deleteIfExists(path);
            }
        } catch (IOException ignored) {
            log.warn("测试信箱过期邮件清理失败，请检查目录权限");
        }
    }
}
