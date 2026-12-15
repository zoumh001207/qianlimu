package cn.qianlimu.account;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
class WechatProvider {
    private final AccountSettings settings;
    private final ObjectReader json;
    private final HttpClient http;

    @Autowired
    WechatProvider(AccountSettings settings, ObjectMapper json) {
        this(settings, json, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4))
                .followRedirects(HttpClient.Redirect.NEVER).build());
    }

    // 仅测试夹具注入隔离的传输层。授权及兑换的目标地址始终由本类固定。
    WechatProvider(AccountSettings settings, ObjectMapper json, HttpClient http) {
        this.http = http;
        this.settings = settings;
        this.json = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    }

    @jakarta.annotation.PreDestroy
    void shutdown() {
        http.shutdown();
    }

    String authorizationUrl(String state) {
        if (!settings.wechat()) throw Problem.disabled();
        String callback = settings.origin() + "/api/v1/wechat/callback";
        return "https://open.weixin.qq.com/connect/qrconnect?appid=" + settings.wechatId()
                + "&redirect_uri=" + URLEncoder.encode(callback, StandardCharsets.UTF_8)
                + "&response_type=code&scope=snsapi_login&state=" + state + "#wechat_redirect";
    }

    record Identity(String openId, String unionId) {
        @Override public String toString() { return "Identity[已隐藏身份标识]"; }
    }

    Identity readIdentity(byte[] payload) throws IOException {
        var data = json.readTree(payload);
        if (data == null || !data.isObject()) throw Problem.denied();
        var error = data.path("errcode");
        if (!error.isMissingNode() && (!error.isIntegralNumber() || error.bigIntegerValue().signum() != 0))
            throw Problem.denied();
        String open = data.path("openid").textValue();
        String union = data.has("unionid") ? data.get("unionid").textValue() : "";
        String token = data.path("access_token").textValue();
        if (open == null || !open.matches("[A-Za-z0-9_-]{8,128}") || union == null
                || (!union.isEmpty() && !union.matches("[A-Za-z0-9_-]{8,128}"))
                || token == null || token.isBlank()) throw Problem.denied();
        return new Identity(open, union);
    }

    Identity exchange(String code) {
        if (!settings.wechat() || code == null || !code.matches("[a-zA-Z0-9_-]{1,128}")) throw Problem.invalid();
        // 仅服务端向固定官方域名兑换，禁止跟随重定向，不将第三方令牌、昵称或头像落库。
        URI target = URI.create("https://api.weixin.qq.com/sns/oauth2/access_token?appid=" + settings.wechatId()
                + "&secret=" + settings.wechatSecret() + "&code=" + code + "&grant_type=authorization_code");
        try {
            HttpRequest request = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(7)).GET().build();
            // 同时约束连接、响应体读取和总等待时间，避免慢连接长期占用登录线程。
            var response = http.sendAsync(request, ignored -> new BoundedBody());
            try {
                var result = response.get(7, TimeUnit.SECONDS);
                if (result.statusCode() == 429 || result.statusCode() >= 500) throw unavailable();
                if (result.statusCode() != 200) throw Problem.denied();
                return readIdentity(result.body());
            } finally {
                if (!response.isDone()) response.cancel(true);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | ExecutionException | TimeoutException ignored) {
            // 原始网络错误可能包含请求地址和凭据，统一使用公开错误信息。
        }
        throw unavailable();
    }

    private static Problem unavailable() {
        return new Problem(502, "wechat_failed", "微信授权暂时不可用，请稍后再试");
    }
}
