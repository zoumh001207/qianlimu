package cn.qianlimu.account;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

// 仅用于限流。对外协议、来源、主机和 Cookie 策略始终以独立配置的站点地址为准。
@Component
class ClientAddress {
    private final String trustedProxy;

    ClientAddress(AccountSettings settings, @Value("${qlm.trusted-proxy:}") String configured) {
        if (configured == null || configured.isEmpty()) {
            trustedProxy = null;
            return;
        }
        trustedProxy = literal(configured);
        if (!settings.secure() || trustedProxy == null)
            throw new IllegalArgumentException("QLM_TRUSTED_PROXY 只允许 HTTPS 站点指定单个代理 IP 地址");
    }

    static String literal(String value) {
        if (value == null || value.isEmpty() || value.length() > 45) return null;
        if (value.contains(":")) {
            // 排除域名、端口、地址列表和网卡作用域，解析过程中不查询 DNS。
            if (!value.matches("[0-9a-fA-F:.]+")) return null;
            if (value.contains(".") && ipv4(value.substring(value.lastIndexOf(':') + 1)) == null) return null;
            try {
                return InetAddress.getByName(value).getHostAddress();
            } catch (UnknownHostException e) {
                return null;
            }
        }
        return ipv4(value);
    }

    private static String ipv4(String value) {
        if (!value.matches("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}")) return null;
        for (String part : value.split("\\.")) if (Integer.parseInt(part) > 255) return null;
        return value;
    }

    String resolve(HttpServletRequest request) {
        String peer = request.getRemoteAddr();
        if (trustedProxy == null || !trustedProxy.equals(literal(peer))) return peer;
        var values = request.getHeaders("X-Real-IP");
        if (!values.hasMoreElements()) return peer;
        String client = literal(values.nextElement());
        if (client == null || values.hasMoreElements()) throw Problem.invalid();
        return client;
    }
}
