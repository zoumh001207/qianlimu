package cn.qianlimu.account;

import java.net.URI;
import java.nio.file.Path;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("qlm")
record AccountSettings(URI origin, String secret, String delivery, Path outbox, boolean qqOnly,
                       String smtpHost, int smtpPort, String smtpUser, String smtpPassword, String smtpFrom,
                       String wechatId, String wechatSecret, String publicContact, String operator, String adminEmails) {
    static final String AGREEMENT = "2026-12-15.1";

    AccountSettings {
        if (secret == null || !secret.matches("[A-Za-z0-9_+/=-]{43,256}")) {
            throw new IllegalArgumentException("请为本环境独立生成至少 32 个随机字节并把 Base64 值设置为 QLM_SECRET");
        }
        if (origin == null || origin.getHost() == null || origin.getRawUserInfo() != null
                || !origin.toString().equals(origin.getScheme() + "://" + origin.getRawAuthority())
                || origin.getPort() == 0 || origin.getPort() > 65535) {
            throw new IllegalArgumentException("QLM_ORIGIN 只能包含协议、主机和可选端口");
        }
        String authority = origin.getHost().toLowerCase(java.util.Locale.ROOT)
                + (origin.getPort() == -1 ? "" : ":" + origin.getPort());
        if (!authority.equals(origin.getRawAuthority()) || origin.getHost().endsWith(".")
                || ("https".equals(origin.getScheme()) && origin.getPort() == 443)
                || ("http".equals(origin.getScheme()) && origin.getPort() == 80)) {
            throw new IllegalArgumentException("QLM_ORIGIN 请使用小写主机名并省略默认端口");
        }
        boolean local = "http".equals(origin.getScheme())
                && Set.of("127.0.0.1", "localhost", "[::1]").contains(origin.getHost());
        if (!local && !"https".equals(origin.getScheme())) {
            throw new IllegalArgumentException("非回环地址必须使用 HTTPS");
        }
        if (!Set.of("disabled", "outbox", "smtp", "local-qq").contains(delivery)
                || ("outbox".equals(delivery) && !local)) {
            throw new IllegalArgumentException("模拟邮箱只允许使用本机回环地址");
        }
        // 只有专用本机入口可以使用真实发信的回环地址。公网 SMTP 仍要求 HTTPS。
        if ("local-qq".equals(delivery) && (!LocalQq.ORIGIN.equals(origin.toString()) || !qqOnly
                || !LocalQq.HOST.equals(smtpHost) || smtpPort != 465 || !smtpUser.equals(smtpFrom)
                || !LocalQq.validSender(smtpUser, smtpPassword) || !wechatId.isEmpty() || !wechatSecret.isEmpty())) {
            throw new IllegalArgumentException("本机 QQ 邮箱设置与固定入口不匹配");
        }
        if ("smtp".equals(delivery) && local) {
            throw new IllegalArgumentException("真实邮箱登录需要 HTTPS 站点");
        }
        if ("smtp".equals(delivery) && (smtpHost.isBlank() || smtpUser.isBlank() || smtpPassword.isBlank()
                || smtpFrom.isBlank() || smtpPort < 1 || smtpPort > 65535)) {
            throw new IllegalArgumentException("请补齐 SMTP 配置");
        }
        if (wechatId.isBlank() != wechatSecret.isBlank()
                || (!wechatId.isBlank() && (local || !wechatId.matches("wx[a-zA-Z0-9]{16}")
                || !wechatSecret.matches("[a-zA-Z0-9_-]{16,128}")))) {
            throw new IllegalArgumentException("微信登录需要有效的网站应用凭据及 HTTPS 回调域");
        }
        if ((!wechatId.isBlank() || "smtp".equals(delivery)) && (publicContact.isBlank() || operator.isBlank())) {
            throw new IllegalArgumentException("启用真实身份前需提供运营主体和用户联系方式");
        }
    }

    boolean localQq() { return delivery.equals("local-qq"); }
    boolean isAdminEmail(String email) {
        if (email == null || adminEmails == null || adminEmails.isBlank()) return false;
        for (String item : adminEmails.split(",")) {
            if (item.trim().equalsIgnoreCase(email.trim())) return true;
        }
        return false;
    }
    // 本机版的存储位置、可访问范围和登录方式独立，协议记录也与正式站点区分。
    String agreement() { return localQq() ? "2026-12-15.qq-local.1" : AGREEMENT; }
    boolean sendsMail() { return localQq() || delivery.equals("smtp"); }
    boolean wechat() { return !wechatId.isBlank(); }
    boolean secure() { return "https".equals(origin.getScheme()); }
    String cookieName() { return secure() ? "__Host-qlm" : localQq() ? "qlm_qq_local" : "qlm_local"; }

    @Override public String toString() { return "AccountSettings[已隐藏凭据]"; }
}
