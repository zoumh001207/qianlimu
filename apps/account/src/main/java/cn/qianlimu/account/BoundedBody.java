package cn.qianlimu.account;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

// 微信换票只需要很小的 JSON。直接限制读取的字节数，分块响应也不能绕过上限。
final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
    static final int LIMIT = 16 * 1024;
    private final CompletableFuture<byte[]> result = new CompletableFuture<>();
    private final byte[] buffer = new byte[LIMIT];
    private Flow.Subscription subscription;
    private int length;

    @Override public CompletionStage<byte[]> getBody() { return result; }

    @Override public void onSubscribe(Flow.Subscription next) {
        if (subscription != null || result.isDone()) {
            next.cancel();
            return;
        }
        subscription = next;
        next.request(1);
    }

    @Override public void onNext(List<ByteBuffer> chunks) {
        if (result.isDone()) return;
        for (ByteBuffer part : chunks) {
            int remaining = part.remaining();
            if (remaining > LIMIT - length) {
                result.completeExceptionally(new IOException("身份提供方响应过长"));
                subscription.cancel();
                return;
            }
            part.get(buffer, length, remaining);
            length += remaining;
        }
        subscription.request(1);
    }

    @Override public void onError(Throwable error) { result.completeExceptionally(error); }

    @Override public void onComplete() {
        if (!result.isDone()) result.complete(Arrays.copyOf(buffer, length));
    }
}
