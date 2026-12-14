package cn.qianlimu.account;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.time.Duration;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/** 只在测试进程中转发合成请求。实际流量严格限定在回环 HTTPS 端口，生产代码没有可配置的兑换地址。 */
final class WechatTestExchange implements AutoCloseable {
    static final String APP = "wx0000000000000000";
    static final String SECRET = "only-for-test-no-real-credentials";
    private static final String PATH = "/sns/oauth2/access_token";
    private static final Pattern QUERY = Pattern.compile("appid=" + APP + "&secret=" + SECRET
            + "&code=(synthetic-code-[a-z-]+)&grant_type=authorization_code");
    private final HttpsServer server;
    private final HttpClient loopback;
    private final HttpClient test = mock(HttpClient.class);
    private final ConcurrentLinkedQueue<String> requests = new ConcurrentLinkedQueue<>();
    private final AtomicInteger redirects = new AtomicInteger();
    private final CountDownLatch finishSlowResponse = new CountDownLatch(1);

    WechatTestExchange(TestTls tls) throws Exception {
        var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(tls.keys(), tls.password().toCharArray());
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(KeyStore.getInstance(tls.trust().toFile(), tls.password().toCharArray()));
        var ssl = SSLContext.getInstance("TLS");
        ssl.init(keys.getKeyManagers(), trust.getTrustManagers(), null);
        loopback = HttpClient.newBuilder().sslContext(ssl).proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build();
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(ssl));
        server.createContext(PATH, this::respond);
        server.createContext("/redirected", exchange -> {
            redirects.incrementAndGet();
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        // 复用服务自身的请求方法、超时、分块接收器、解析与错误映射。仅为测试替换网络目的地。
        doAnswer(invocation -> {
            HttpRequest source = invocation.getArgument(0);
            HttpResponse.BodyHandler<byte[]> handler = invocation.getArgument(1);
            URI target = source.uri();
            if (!"https".equals(target.getScheme()) || !"api.weixin.qq.com".equals(target.getRawAuthority())
                    || !PATH.equals(target.getRawPath()) || target.getRawFragment() != null
                    || !"GET".equals(source.method()) || source.bodyPublisher().isPresent()
                    || !source.timeout().orElseThrow().equals(Duration.ofSeconds(7))
                    || target.getRawQuery() == null || !QUERY.matcher(target.getRawQuery()).matches()) {
                throw new AssertionError("微信兑换的请求参数与合成环境不匹配");
            }
            URI local = URI.create("https://127.0.0.1:" + server.getAddress().getPort()
                    + PATH + "?" + target.getRawQuery());
            var request = HttpRequest.newBuilder(source, (name,value) -> false).uri(local).build();
            return loopback.sendAsync(request, handler);
        }).when(test).sendAsync(any(HttpRequest.class), any());
        server.start();
    }

    private void respond(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
        try (exchange) {
            var query = QUERY.matcher(exchange.getRequestURI().getRawQuery());
            if (!"GET".equals(exchange.getRequestMethod()) || !query.matches()) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            String code = query.group(1);
            requests.add(code);
            if (code.equals("synthetic-code-redirect")) {
                exchange.getResponseHeaders().set("Location", "/redirected");
                exchange.sendResponseHeaders(302, -1);
                return;
            }
            if (code.equals("synthetic-code-busy") || code.equals("synthetic-code-rate")) {
                exchange.sendResponseHeaders(code.endsWith("-rate") ? 429 : 503, -1);
                return;
            }
            String text = switch (code) {
                case "synthetic-code-a" -> "{\"openid\":\"qa_browser_a\",\"unionid\":\"qa_union_a\",\"access_token\":\"test-value-a\"}";
                case "synthetic-code-b" -> "{\"openid\":\"qa_browser_b\",\"unionid\":\"qa_union_b\",\"access_token\":\"test-value-b\"}";
                case "synthetic-code-wrong" -> "{\"errcode\":40029,\"errmsg\":\"mock\"}";
                case "synthetic-code-invalid" -> "not-json-" + SECRET;
                case "synthetic-code-large" -> "x".repeat(BoundedBody.LIMIT + 1);
                default -> "{}";
            };
            byte[] data = text.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");
            exchange.sendResponseHeaders(200, 0);
            // 先送达首字节，其余部分稍后送达，覆盖连接成功后响应体迟迟读不完的情况。
            try (var out = exchange.getResponseBody()) {
                out.write(data, 0, 1);
                out.flush();
                if (code.equals("synthetic-code-slow")) {
                    try { finishSlowResponse.await(15, TimeUnit.SECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    return;
                }
                out.write(data, 1, data.length - 1);
            }
        }
    }

    HttpClient client() { return test; }
    int count() { return requests.size(); }
    int redirects() { return redirects.get(); }

    @Override public void close() {
        finishSlowResponse.countDown();
        server.stop(0);
        loopback.close();
    }
}
