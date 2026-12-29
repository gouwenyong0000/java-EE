package com.example.v2.integration;

import com.example.v2.client.InstrumentClients;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
@DisplayName("同一连接的并发收发")
class ConcurrentClientTest {
    @Test
    @DisplayName("两个调用者同时发起查询，先后顺序不限，各自收到自己的响应")
    void concurrentQueries() throws Exception {
        try (var device = new TestInstrument();
             var client = InstrumentClients.tcp("127.0.0.1", device.address().getPort())) {
            device.onConnection(peer -> {
                var lines = peer.lines();
                var commands = new HashSet<String>();
                for (int i = 0; i < 2; i++) {
                    String command = lines.readLine();
                    commands.add(command);
                    peer.reply("OK-" + command);
                }
                assertEquals(Set.of("A", "B"), commands);
            });
            client.connect();
            var callerExecutor = Executors.newFixedThreadPool(2);
            var start = new CountDownLatch(1);
            try {
                var first = callerExecutor.submit(() -> {
                    start.await();
                    return client.sendAndRegex("A", "OK-.*").text();
                });
                var second = callerExecutor.submit(() -> {
                    start.await();
                    return client.sendAndRegex("B", "OK-.*").text();
                });

                start.countDown();
                assertEquals("OK-A", first.get(3, SECONDS));
                assertEquals("OK-B", second.get(3, SECONDS));
                assertEquals(2, client.getSendCount());
            } finally {
                callerExecutor.shutdownNow();
            }
        }
    }

    @Test
    @DisplayName("收到告警后在监听器里查询详情，接收线程仍能读取查询响应")
    void queryFromCallback() throws Exception {
        try (var device = new TestInstrument();
             var client = InstrumentClients.tcp("127.0.0.1", device.address().getPort())) {
            device.onConnection(peer -> {
                peer.reply("ALARM");
                peer.expect("DETAIL?");
                peer.reply("OVERLOAD");
            });
            var detail = new CompletableFuture<String>();
            client.addDataListener(frame -> {
                if (!frame.text().equals("ALARM")) return;
                try {
                    detail.complete(client.sendAndRegex("DETAIL?", "OVERLOAD").text());
                } catch (RuntimeException failure) {
                    detail.completeExceptionally(failure);
                }
            });
            client.connect();
            assertEquals("OVERLOAD", detail.get(3, SECONDS));
        }
    }
}
