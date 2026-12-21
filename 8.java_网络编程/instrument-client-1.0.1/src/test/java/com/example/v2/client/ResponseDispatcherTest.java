package com.example.v2.client;

import com.example.v2.api.DataListener;
import com.example.v2.api.ResponseMatcher;
import com.example.v2.core.model.Response;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class ResponseDispatcherTest {
    private final RequestManager requests = new RequestManager();

    private Response frame(String text) {
        byte[] data = text.getBytes(UTF_8);
        return new Response(data, data);
    }

    @Test
    @DisplayName("请求匹配成功后只唤醒发送者，未匹配的帧进入推送队列")
    void separateReplyAndPush() throws Exception {
        try (var dispatcher = new ResponseDispatcher(2)) {
            var pending = requests.register(ResponseMatcher.equalsText("PONG"));
            dispatcher.dispatch(requests, frame("ALARM"));
            assertFalse(pending.future().isDone());
            dispatcher.dispatch(requests, frame("PONG"));

            assertEquals("PONG", pending.future().get(1, SECONDS).text());
            var reader = dispatcher.reader();
            assertEquals("ALARM", reader.poll(Duration.ZERO).text());
            assertNull(reader.poll(Duration.ZERO));
        }
    }

    @Test
    @DisplayName("容量为 2 时连续收到三条读数，保留最新两条")
    void keepTwoNewestReadings() throws Exception {
        try (var dispatcher = new ResponseDispatcher(2)) {
            dispatcher.dispatch(requests, frame("1"));
            dispatcher.dispatch(requests, frame("2"));
            dispatcher.dispatch(requests, frame("3"));

            var reader = dispatcher.reader();
            assertEquals(2, reader.size());
            assertEquals("2", reader.poll(Duration.ZERO).text());
            assertEquals("3", reader.poll(Duration.ZERO).text());
        }
    }

    @Test
    @DisplayName("移除的监听器不再执行，一个回调抛异常也不影响其他监听器")
    void independentListeners() throws Exception {
        try (var dispatcher = new ResponseDispatcher(4)) {
            var removedCalls = new AtomicInteger();
            DataListener removed = response -> removedCalls.incrementAndGet();
            dispatcher.addListener(removed);
            dispatcher.removeListener(removed);
            dispatcher.addListener(response -> { throw new IllegalStateException("模拟回调错误"); });
            var received = new CompletableFuture<Response>();
            dispatcher.addListener(received::complete);

            dispatcher.dispatch(requests, frame("ALARM"));
            assertEquals("ALARM", received.get(2, SECONDS).text());
            assertEquals(0, removedCalls.get());
        }
    }
}
