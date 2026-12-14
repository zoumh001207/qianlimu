package cn.qianlimu.account;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class WechatResponseTest {
    // 使用固定响应验证解析规则，不发送授权请求。
    private final WechatProvider provider = new WechatProvider(mock(AccountSettings.class), new ObjectMapper());

    WechatProvider.Identity read(String json) throws IOException {
        return provider.readIdentity(json.getBytes(StandardCharsets.UTF_8));
    }

    @Test void acceptsOnlyTextIdentitiesAndDoesNotExposeThemInDiagnostics() throws Exception {
        var single = read("""
                {"openid":"sample_user","access_token":"irrelevant","expires_in":7200}
                """);
        assertThat(single.openId()).isEqualTo("sample_user");
        assertThat(single.unionId()).isEmpty();
        assertThat(single.toString()).doesNotContain("sample_user", "irrelevant");
        var linked = read("""
                {"errcode":0,"openid":"sample-user","unionid":"sample_union","access_token":"ignored"}
                """);
        assertThat(linked.unionId()).isEqualTo("sample_union");
        assertThat(linked.toString()).doesNotContain("sample_union", "ignored");
    }

    @Test void rejectsAmbiguousExchanges() {
        String prefix = "{\"openid\":\"qa_user_1\",\"access_token\":\"test\"";
        for (String bad : List.of("", "[]", "null", "{}", prefix + "}{}",
                prefix + ",\"errcode\":\"fault\"}", prefix + ",\"errcode\":40030}",
                prefix + ",\"errcode\":18446744073709551616}", prefix + ",\"unionid\":98765432}",
                prefix + ",\"unionid\":null}", prefix + ",\"openid\":\"qa_user_2\"}",
                "{\"openid\":12345678,\"access_token\":\"abc\"}",
                "{\"openid\":\"sample_user\",\"access_token\":false}",
                "{\"openid\":\"sample_user\",\"access_token\":\" \"}")) {
            assertThatThrownBy(() -> read(bad)).isInstanceOfAny(IOException.class, Problem.class);
        }
    }

    private WechatProvider local(WechatTestExchange exchange) {
        AccountSettings settings = mock(AccountSettings.class);
        when(settings.wechat()).thenReturn(true);
        when(settings.wechatId()).thenReturn(WechatTestExchange.APP);
        when(settings.wechatSecret()).thenReturn(WechatTestExchange.SECRET);
        return new WechatProvider(settings, new ObjectMapper(), exchange.client());
    }

    @Test void fullHttpsExchangeDoesNotFollowRedirectsOrLeakFailedResponses(@TempDir Path directory) throws Exception {
        try (var exchange = new WechatTestExchange(TestTls.create(directory))) {
            var client = local(exchange);
            assertThat(client.exchange("synthetic-code-a").unionId()).isEqualTo("qa_union_a");
            for (String suffix : List.of("redirect", "busy", "rate", "wrong", "invalid", "large")) {
                String code = "synthetic-code-" + suffix;
                var failure = catchThrowableOfType(Problem.class, () -> client.exchange(code));
                assertThat(failure).as(suffix).isNotNull().hasNoCause();
                assertThat(failure.getMessage()).doesNotContain(code, "http", "access_token", WechatTestExchange.SECRET);
                assertThat(failure.status).isEqualTo(List.of("busy","rate","invalid","large").contains(suffix) ? 502 : 404);
            }
            assertThatThrownBy(() -> client.exchange("invalid space")).isInstanceOf(Problem.class);
            assertThat(exchange.count()).isEqualTo(7);
            assertThat(exchange.redirects()).isZero();
        }
    }

    @Test void exchangeDeadlineAlsoCoversAStalledResponseBody(@TempDir Path directory) throws Exception {
        try (var exchange = new WechatTestExchange(TestTls.create(directory))) {
            var client = local(exchange);
            long start = System.nanoTime();
            var failure = catchThrowableOfType(Problem.class, () -> client.exchange("synthetic-code-slow"));
            assertThat(failure).isNotNull().hasNoCause();
            assertThat(failure.status).isEqualTo(502);
            assertThat(failure.error).isEqualTo("wechat_failed");
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofSeconds(6),Duration.ofSeconds(12));
            assertThat(exchange.count()).isOne();
        }
    }

    @Test void acceptsMultipleReadOnlyChunksUpToTheLimit() {
        var body = new BoundedBody();
        var subscription = mock(Flow.Subscription.class);
        body.onSubscribe(subscription);
        var first = ByteBuffer.wrap(new byte[]{8, 4, 2}).position(1).asReadOnlyBuffer();
        body.onNext(List.of(first, ByteBuffer.allocate(0)));
        body.onNext(List.of(ByteBuffer.allocateDirect(BoundedBody.LIMIT - 2)));
        assertThat(body.getBody().toCompletableFuture()).isNotCompleted();
        body.onComplete();
        assertThat(body.getBody().toCompletableFuture().join()).hasSize(BoundedBody.LIMIT).startsWith(4, 2);
        verify(subscription, times(3)).request(1);
        verify(subscription, never()).cancel();
    }

    @Test void abortsOversizedBodyBeforeCompletionAndPreservesTransportErrors() {
        var body = new BoundedBody();
        var subscription = mock(Flow.Subscription.class);
        body.onSubscribe(subscription);
        body.onNext(List.of(ByteBuffer.allocate(1), ByteBuffer.allocate(BoundedBody.LIMIT)));
        verify(subscription).cancel();
        body.onComplete();
        assertThatThrownBy(() -> body.getBody().toCompletableFuture().join())
                .isInstanceOf(CompletionException.class).hasCauseInstanceOf(IOException.class);
        var other = new BoundedBody();
        other.onSubscribe(mock(Flow.Subscription.class));
        other.onError(new IOException());
        assertThatThrownBy(() -> other.getBody().toCompletableFuture().join())
                .isInstanceOf(CompletionException.class).hasCauseInstanceOf(IOException.class);
    }
}
