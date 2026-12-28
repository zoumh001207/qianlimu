package cn.qianlimu.account;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
class HttpBoundary extends OncePerRequestFilter {
    private final AccountSettings settings;
    private final ObjectMapper mapper;

    HttpBoundary(AccountSettings settings, ObjectMapper mapper) {
        this.settings = settings;
        this.mapper = mapper;
    }

    @Override protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain next)
            throws ServletException, IOException {
        // 管理页与官网一样禁止代理插入统计脚本，接口沿用原来的缓存策略。
        res.setHeader("Cache-Control", "/admin".equals(req.getRequestURI()) ? "no-store, no-transform" : "no-store");
        res.setHeader("Referrer-Policy", "no-referrer");
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("X-Frame-Options", "DENY");
        res.setHeader("Cross-Origin-Resource-Policy", "same-origin");
        res.setHeader("Permissions-Policy", "camera=(), microphone=(), geolocation=(), payment=()");
        res.setHeader("Content-Security-Policy", "default-src 'self'; connect-src 'self'; script-src 'self'; " +
                "frame-ancestors 'none'; object-src 'none'; base-uri 'none'; form-action 'self'");
        if (settings.secure()) res.setHeader("Strict-Transport-Security", "max-age=31536000");

        // 防止恶意网站把本机服务当作跨域接口或利用 DNS 重绑定访问测试环境。
        if (!settings.origin().getRawAuthority().equalsIgnoreCase(req.getHeader(HttpHeaders.HOST))
                || repeated(req, HttpHeaders.HOST) || repeated(req, HttpHeaders.AUTHORIZATION)
                || repeated(req, HttpHeaders.CONTENT_TYPE) || repeated(req, "Origin")
                || repeated(req, WebAccess.LOCAL_BROWSER)
                || repeated(req, "X-Qlm-Request") || repeated(req, "X-Qlm-Session") || repeated(req, "Sec-Fetch-Site")) {
            reject(res, 400);
            return;
        }
        // 原生客户端使用独立票据或访问令牌，不能混用浏览器会话。
        boolean nativeClient = req.getRequestURI().startsWith("/api/v1/client/");
        if (settings.localQq() && (!"127.0.0.1".equals(req.getRemoteAddr())
                || !"127.0.0.1".equals(req.getLocalAddr()) || req.getLocalPort() != LocalQq.PORT
                || req.getRequestURI().startsWith("/api/v1/wechat/"))) {
            reject(res, 403);
            return;
        }
        if (nativeClient && req.getCookies() != null) {
            reject(res, 403);
            return;
        }
        if (req.getMethod().equals("POST")) {
            String origin = req.getHeader("Origin");
            String site = req.getHeader("Sec-Fetch-Site");
            if (settings.localQq() && !nativeClient && (origin == null || WebAccess.localBrowser(req) == null)) {
                reject(res, 403);
                return;
            }
            if (!"1".equals(req.getHeader("X-Qlm-Request"))
                    || (origin != null && !origin.equals(settings.origin().toString()))
                    || (site != null && !site.equals("same-origin") && !site.equals("none"))
                    || (origin == null && req.getCookies() != null)) {
                reject(res, 403);
                return;
            }
            if (req.getContentType() == null
                    || !req.getContentType().split(";", 2)[0].strip().equalsIgnoreCase(MediaType.APPLICATION_JSON_VALUE)) {
                reject(res, 415);
                return;
            }
            // 只有个人资料可能包含经过缩放的头像，其他接口仍保持原有上限。
            int maxBytes = switch (req.getRequestURI()) {
                case "/api/v1/client/profile", "/api/v1/me/avatar" -> 20 * 1024;
                default -> 4096;
            };
            if (req.getContentLengthLong() < 0 || req.getContentLengthLong() > maxBytes) {
                reject(res, 413);
                return;
            }
        } else if (!req.getMethod().equals("GET") && !req.getMethod().equals("HEAD")) {
            reject(res, 405);
            return;
        }
        next.doFilter(req, res);
    }

    private boolean repeated(HttpServletRequest request, String header) {
        return Collections.list(request.getHeaders(header)).size() > 1;
    }

    private void reject(HttpServletResponse response, int status) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        mapper.writeValue(response.getOutputStream(), Map.of("error", "rejected", "message", "请求来源或格式不符合要求"));
    }
}
