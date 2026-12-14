package cn.qianlimu.account;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

@Component
class WebAccess {
    private final AccountSettings settings;
    private final Accounts accounts;

    private final Secrets secrets;
    static final String LOCAL_BROWSER = "X-Qlm-Local-Browser";

    WebAccess(AccountSettings settings, Accounts accounts, Secrets secrets) {
        this.secrets = secrets;
        this.settings = settings;
        this.accounts = accounts;
    }

    static String localBrowser(HttpServletRequest req) {
        var value = req.getHeader(LOCAL_BROWSER);
        return value != null && value.matches("[a-f0-9]{64}") ? value : null;
    }

    // Cookie 本身不区分端口。额外核对当前站点独有的浏览器随机值，其他回环端口拿到 Cookie 也无法复用。
    private String localProof(String browser, String token) {
        return secrets.hash("local-browser/" + browser, token);
    }

    String cookie(HttpServletRequest req, String suffix) {
        String name = settings.cookieName() + suffix;
        if (req.getCookies() != null) {
            String selected = null;
            for (Cookie cookie : req.getCookies()) {
                if (!name.equals(cookie.getName())) continue;
                if (selected != null) throw Problem.forbidden();
                selected = cookie.getValue();
            }
            if (settings.localQq() && selected != null) {
                String browser = localBrowser(req);
                if (browser == null || !selected.matches("[A-Za-z0-9_-]{43}\\.[0-9a-f]{64}")) return null;
                String token = selected.substring(0, 43);
                return Secrets.matches(localProof(browser, token), selected.substring(44)) ? token : null;
            }
            return selected;
        }
        return null;
    }

    void set(HttpServletRequest req, HttpServletResponse res, String suffix, String value, long seconds) {
        if (settings.localQq() && seconds > 0) {
            String browser = localBrowser(req);
            if (browser == null) throw Problem.forbidden();
            value = value + "." + localProof(browser, value);
        }
        res.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(settings.cookieName() + suffix, value)
                .path("/").sameSite(settings.localQq() ? "Strict" : "Lax")
                .secure(settings.secure()).httpOnly(true).maxAge(seconds).build().toString());
    }

    void loginPage(HttpServletRequest req) {
        // 兼容没有页面标记的既有 API 调用。新版登录页明确声明请求发起时未登录。
        String expected = req.getHeader("X-Qlm-Session");
        if (expected == null) return;
        if (!"anonymous".equals(expected)) throw Problem.sessionChanged();
        accounts.requireSignedOut(cookie(req, ""));
    }

    Accounts.Session browser(HttpServletRequest req) {
        var session = accounts.authorize(cookie(req, ""), true);
        String expected = req.getHeader("X-Qlm-Session");
        // 不同标签页共用 Cookie，已打开的旧页面不能把操作提交到刚切换的新账号。
        if (expected != null && !session.id().equals(expected))
            throw Problem.sessionChanged();
        return session;
    }

    Accounts.Session client(HttpServletRequest req) {
        String auth = req.getHeader("Authorization");
        if (auth == null || !auth.startsWith("Bearer ")) throw Problem.unauthorized();
        return accounts.authorize(auth.substring(7), false);
    }
}
