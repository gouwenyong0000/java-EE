package com.example.v2.client;

import com.example.v2.core.config.ClientConfig;
import com.example.v2.core.exception.ConnectionException;
import com.example.v2.core.model.Command;
import com.example.v2.protocol.FixedDelimiterProtocol;
import com.example.v2.transport.Connection;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(5)
@DisplayName("建连重试与命令重发是两件事")
class ConnectionLifecycleTest {
    private final AtomicInteger attempts = new AtomicInteger();
    private final AtomicInteger writes = new AtomicInteger();
    private final CompletableFuture<Void> attemptFailed = new CompletableFuture<>();

    /** 通过可控的传输对象制造故障，避免依赖某个网络端口恰好不可用。 */
    private InstrumentClientImpl client(int failures, Duration interval) {
        var config = new ClientConfig(Duration.ofSeconds(1), Duration.ofSeconds(1), interval, 2, 4);
        return new InstrumentClientImpl(FixedDelimiterProtocol.lf(UTF_8), config, () -> new Connection() {
            private final CompletableFuture<Void> closed = new CompletableFuture<>();

            @Override public void connect() {
                if (attempts.incrementAndGet() <= failures) {
                    attemptFailed.complete(null);
                    throw new ConnectionException("模拟连接拒绝");
                }
            }

            @Override public int read(byte[] buffer) {
                closed.join();
                return -1;
            }

            @Override public void write(byte[] data) throws IOException {
                writes.incrementAndGet();
                throw new IOException("设备可能已经收到部分数据");
            }

            @Override public boolean isConnected() { return !closed.isDone(); }
            @Override public void close() { closed.complete(null); }
        });
    }

    @Test
    @DisplayName("首次连接失败后最多再试两次，从未写出命令")
    void retryLimit() {
        try (var client = client(3, Duration.ZERO)) {
            assertThrows(ConnectionException.class, client::connect);
            assertEquals(3, attempts.get());
            assertEquals(0, writes.get());
            assertFalse(client.isConnected());
        }
    }

    @Test
    @DisplayName("第二次建连成功，写入失败时不再重发指令")
    void neverReplayAfterWriteFailure() {
        try (var client = client(1, Duration.ZERO)) {
            client.connect();
            assertTrue(client.isConnected());
            assertThrows(ConnectionException.class, () -> client.send(Command.text("TRIGGER")));
            assertEquals(2, attempts.get());
            assertEquals(1, writes.get());
            assertEquals(0, client.getSendCount());
            assertFalse(client.isConnected());
        }
    }

    @Test
    @DisplayName("重试间隔很长也能主动断开，旧任务不能重新建连")
    void cancelRetry() throws Exception {
        try (var client = client(1, Duration.ofMinutes(1))) {
            var connecting = CompletableFuture.runAsync(client::connect);
            attemptFailed.get(2, SECONDS);
            client.disconnect();
            var failure = assertThrows(ExecutionException.class, () -> connecting.get(2, SECONDS));
            assertInstanceOf(ConnectionException.class, failure.getCause());
            assertEquals(1, attempts.get());
            client.connect();
            assertTrue(client.isConnected());
        }
    }
}
