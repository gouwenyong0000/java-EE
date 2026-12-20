package com.example.v2.client;

import static org.junit.jupiter.api.Assertions.*;

import com.example.v2.api.DataListener;
import com.example.v2.core.config.ClientConfig;
import com.example.v2.core.metrics.ClientMetrics;
import com.example.v2.core.model.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * ResponseDispatcher 单元测试。
 */
class ResponseDispatcherTest {
    private ResponseDispatcher d;

    @AfterEach
    void closeDispatcher() {
        if (d != null) d.close();
    }


    @Test
    @DisplayName("响应分发给注册的监听器")
    void dispatchesToListeners() {
        RequestManager rm = new RequestManager();
        ClientMetrics m = new ClientMetrics();
        d = new ResponseDispatcher(ClientConfig.defaults(), m);

        CompletableFuture<Response> received = new CompletableFuture<>();
        d.addListener(received::complete);

        Response r = new Response(
                "TEST\r\n".getBytes(StandardCharsets.UTF_8),
                "TEST".getBytes(StandardCharsets.UTF_8)
        );
        d.dispatch(rm, r);

        assertEquals("TEST", received.orTimeout(2, TimeUnit.SECONDS).join().text(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("多个监听器都能收到同一份响应")
    void multipleListeners() {
        RequestManager rm = new RequestManager();
        ClientMetrics m = new ClientMetrics();
        d = new ResponseDispatcher(ClientConfig.defaults(), m);

        CompletableFuture<Response> first = new CompletableFuture<>();
        CompletableFuture<Response> second = new CompletableFuture<>();

        d.addListener(first::complete);
        d.addListener(second::complete);

        Response r = new Response(
                "DATA\r\n".getBytes(StandardCharsets.UTF_8),
                "DATA".getBytes(StandardCharsets.UTF_8)
        );
        d.dispatch(rm, r);

        assertEquals("DATA", first.orTimeout(2, TimeUnit.SECONDS).join().text(StandardCharsets.UTF_8));
        assertEquals("DATA", second.orTimeout(2, TimeUnit.SECONDS).join().text(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("移除监听器后不再接收响应")
    void removeListener() {
        RequestManager rm = new RequestManager();
        ClientMetrics m = new ClientMetrics();
        d = new ResponseDispatcher(ClientConfig.defaults(), m);

        CompletableFuture<Response> received = new CompletableFuture<>();
        DataListener listener = received::complete;

        d.addListener(listener);
        d.removeListener(listener);
        var delivered = new CompletableFuture<Response>();
        d.addListener(delivered::complete);

        Response r = new Response(
                "TEST\r\n".getBytes(StandardCharsets.UTF_8),
                "TEST".getBytes(StandardCharsets.UTF_8)
        );
        d.dispatch(rm, r);

        assertSame(r, delivered.orTimeout(2, TimeUnit.SECONDS).join());
        assertFalse(received.isDone());
    }

    @Test
    @DisplayName("一个监听器抛异常不影响其他监听器")
    void listenerExceptionDoesNotAffectOthers() {
        RequestManager rm = new RequestManager();
        ClientMetrics m = new ClientMetrics();
        d = new ResponseDispatcher(ClientConfig.defaults(), m);

        CompletableFuture<Response> working = new CompletableFuture<>();

        d.addListener(r -> {
            throw new RuntimeException("Listener error");
        });
        d.addListener(working::complete);

        Response r = new Response(
                "OK\r\n".getBytes(StandardCharsets.UTF_8),
                "OK".getBytes(StandardCharsets.UTF_8)
        );
        d.dispatch(rm, r);

        assertEquals("OK", working.orTimeout(2, TimeUnit.SECONDS).join().text(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("dispatch 同时写入阻塞队列供 BlockingDataListener 消费")
    void blockingQueue() {
        RequestManager rm = new RequestManager();
        ClientMetrics m = new ClientMetrics();
        d = new ResponseDispatcher(ClientConfig.defaults(), m);

        BlockingQueue<Response> queue = d.queue();

        Response r = new Response(
                "BLOCKING\r\n".getBytes(StandardCharsets.UTF_8),
                "BLOCKING".getBytes(StandardCharsets.UTF_8)
        );
        d.dispatch(rm, r);

        assertEquals(r, queue.poll());
    }

    @Test
    @DisplayName("队列为空时 poll 返回 null")
    void emptyQueuePoll() {
        RequestManager rm = new RequestManager();
        ClientMetrics m = new ClientMetrics();
        d = new ResponseDispatcher(ClientConfig.defaults(), m);

        BlockingQueue<Response> queue = d.queue();

        assertNull(queue.poll());
    }

    @Test
    @DisplayName("队列容量由 ClientConfig.asyncQueueCapacity 决定")
    void queueHasCapacity() {
        ClientConfig config = ClientConfig.builder()
                .asyncQueueCapacity(5)
                .build();

        RequestManager rm = new RequestManager();
        ClientMetrics m = new ClientMetrics();
        d = new ResponseDispatcher(config, m);

        BlockingQueue<Response> queue = d.queue();

        assertTrue(queue.isEmpty());
        assertEquals(5, queue.remainingCapacity());
    }
}