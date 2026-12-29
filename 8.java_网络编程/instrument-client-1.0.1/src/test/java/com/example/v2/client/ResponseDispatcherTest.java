package com.example.v2.client;

import com.example.v2.api.DataListener;
import com.example.v2.api.ResponseMatcher;
import com.example.v2.core.model.Response;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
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
    @DisplayName("大帧推送时首个回调阻塞，两条队列独立淘汰最旧项，正常应答仍能完成")
    void slowConsumerKeepsNewestLargeFrames() throws Exception {
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var received = new LinkedBlockingQueue<Response>();
        try (var dispatcher = new ResponseDispatcher(2)) {
            dispatcher.addListener(response -> {
                entered.countDown();
                try {
                    if (resume.await(5, SECONDS)) received.add(response);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            var first = frame("BUSY");
            dispatcher.dispatch(requests, first);
            assertTrue(entered.await(2, SECONDS));
            // 测试按项数限流，无需填满默认 256 项或依赖 GC、堆大小及运行耗时。
            var data = new byte[64 * 1024];
            var newest = new Response[3];
            for (int i = 0; i < newest.length; i++) {
                data[0] = (byte) i;
                newest[i] = new Response(data, data);
                dispatcher.dispatch(requests, newest[i]);
            }
            var pending = requests.register(ResponseMatcher.equalsText("OK"));
            dispatcher.dispatch(requests, frame("OK"));
            assertEquals("OK", pending.future().get(1, SECONDS).text());
            var reader = dispatcher.reader();
            assertEquals(2, reader.size());
            assertEquals(newest[1], reader.poll(Duration.ZERO));
            assertEquals(newest[2], reader.poll(Duration.ZERO));
            assertNull(reader.poll(Duration.ZERO));
            resume.countDown();
            assertEquals(first, received.poll(2, SECONDS));
            assertEquals(newest[1], received.poll(2, SECONDS));
            assertEquals(newest[2], received.poll(2, SECONDS));
        } finally {
            resume.countDown();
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
