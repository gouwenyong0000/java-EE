package com.example.v2.client;

import com.example.v2.api.ResponseMatcher;
import com.example.v2.core.model.Response;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

@DisplayName("一个连接最多有一个等待响应的请求")
class RequestManagerTest {
    private final RequestManager manager = new RequestManager();
    private final Response frame = new Response(new byte[]{1}, new byte[]{1});

    @Test
    @DisplayName("未完成时不能覆盖原请求，断线后等待者收到原始异常")
    void failPending() {
        var first = manager.register(ResponseMatcher.any());
        assertThrows(IllegalStateException.class, () -> manager.register(ResponseMatcher.any()));

        var reason = new IllegalStateException("断线");
        manager.fail(reason);
        assertFalse(manager.hasPending());
        assertSame(reason, first.future().handle((value, error) -> error).join());
        assertFalse(manager.dispatch(frame));
    }

    @Test
    @DisplayName("先释放请求槽再通知等待者，完成回调可以立即注册下一个请求")
    void clearBeforeWakeup() {
        var first = manager.register(ResponseMatcher.any());
        var next = first.future().thenApply(reply -> manager.register(ResponseMatcher.any()));

        assertTrue(manager.dispatch(frame));
        assertTrue(manager.remove(next.join()));
    }

    @Test
    @DisplayName("匹配期间发生超时，旧匹配结果不能移除新请求")
    void lateMatchCannotStealNextRequest() throws Exception {
        var entered = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        var old = manager.register(reply -> {
            entered.complete(null);
            release.join();
            return true;
        });
        var matching = CompletableFuture.supplyAsync(() -> manager.dispatch(frame));
        try {
            entered.get(2, SECONDS);
            assertTrue(manager.remove(old));  // 模拟等待线程先超时
            var next = manager.register(ResponseMatcher.any());
            release.complete(null);          // 接收线程现在才完成上一次匹配

            assertFalse(matching.get(2, SECONDS));
            assertFalse(next.future().isDone());
            assertTrue(manager.dispatch(frame));
            assertSame(frame, next.future().get(2, SECONDS));
        } finally {
            release.complete(null);
        }
    }
}
