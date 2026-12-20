package com.example.v2.client;

import com.example.v2.api.ConnectionListener;
import com.example.v2.api.InstrumentClient;
import com.example.v2.api.ResponseMatcher;
import com.example.v2.core.config.ClientConfig;
import com.example.v2.core.config.ReconnectConfig;
import com.example.v2.core.exception.ConnectionException;
import com.example.v2.core.exception.RequestTimeoutException;
import com.example.v2.core.model.*;
import com.example.v2.protocol.FixedDelimiterProtocol;
import com.example.v2.transport.Connection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(8)
class SessionConcurrencyTest {
    private static final Command QUERY = Command.text("Q", UTF_8);
    private static final Duration WAIT = Duration.ofSeconds(3);
    private static final ResponseMatcher OK = ResponseMatcher.equalsText("OK", UTF_8);

    /** 通过队列控制每次读写的先后顺序，无需固定端口或 sleep。 */
    private static final class Wire implements Connection {
        final BlockingQueue<String> input = new LinkedBlockingQueue<>();
        final CountDownLatch written = new CountDownLatch(1);
        final AtomicInteger writes = new AtomicInteger();
        volatile ConnectionState state = ConnectionState.NEW;
        volatile boolean answer;

        @Override public void connect() { state = ConnectionState.CONNECTED; }
        @Override public boolean isConnected() { return state == ConnectionState.CONNECTED; }
        @Override public ConnectionState state() { return state; }
        @Override public void disconnect() { state = ConnectionState.DIS_CONNECTED; input.add(""); }
        @Override public void close() { state = ConnectionState.CLOSED; input.add(""); }

        @Override public int read(byte[] buffer) throws IOException {
            try {
                byte[] bytes = input.take().getBytes(UTF_8);
                if (bytes.length == 0) return -1;
                System.arraycopy(bytes, 0, buffer, 0, bytes.length);
                return bytes.length;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
        }

        @Override public void write(byte[] data) throws IOException {
            if (!isConnected()) throw new IOException("closed");
            writes.incrementAndGet();
            written.countDown();
            if (answer) input.add("OK\n");
        }
    }

    private InstrumentClient client(ClientConfig config, Supplier<Wire> factory) {
        return new InstrumentClientImpl(new InetSocketAddress("127.0.0.1", 1234),
                FixedDelimiterProtocol.lf(UTF_8), config, factory);
    }

    private ClientConfig config(Duration delay, int retries) {
        return ClientConfig.builder().reconnect(new ReconnectConfig(true, 3, delay, delay, 0))
                .requestMaxRetries(retries).build();
    }

    private CompletableFuture<Response> query(InstrumentClient client) {
        return client.requestAsync(QUERY, OK, WAIT, CommandIdempotency.IDEMPOTENT);
    }

    @Test
    void automaticRecoveryAndRequestUseOneNewConnection() throws Exception {
        Wire first = new Wire();
        Wire second = new Wire();
        second.answer = true;
        AtomicInteger created = new AtomicInteger();
        try (var client = client(config(Duration.ZERO, 1), () -> created.incrementAndGet() == 1 ? first : second)) {
            var result = query(client);
            assertTrue(first.written.await(2, SECONDS));
            first.input.add("");
            assertEquals("OK", result.get(2, SECONDS).text(UTF_8));
            assertEquals(2, created.get());
            assertEquals(1, second.writes.get());
            assertEquals(1, client.metrics().reconnects());
            assertEquals(client.metrics().reconnects(), client.diagnostics().reconnectCount());
            assertEquals(ConnectionState.CONNECTED, client.diagnostics().currentState());
        }
    }

    @Test
    void manualDisconnectFailsPendingAndQueuedRequestsUntilExplicitConnect() throws Exception {
        Wire first = new Wire();
        AtomicInteger created = new AtomicInteger();
        try (var client = client(config(Duration.ZERO, 2), () -> created.incrementAndGet() == 1 ? first : new Wire())) {
            var result = query(client);
            assertTrue(first.written.await(2, SECONDS));
            var queued = query(client);
            client.disconnect();
            for (var response : java.util.List.of(result, queued, query(client))) {
                var error = assertThrows(ExecutionException.class, () -> response.get(2, SECONDS));
                assertInstanceOf(ConnectionException.class, error.getCause());
            }
            assertEquals(1, created.get());
            assertEquals(ConnectionState.DIS_CONNECTED, client.diagnostics().currentState());
            client.connect();
            assertEquals(2, created.get());
        }
    }

    @Test
    void disconnectCancelsBackoffAndReleasesWaitingRequest() throws Exception {
        Wire wire = new Wire();
        CountDownLatch scheduled = new CountDownLatch(1);
        try (var client = client(config(Duration.ofMinutes(1), 1), () -> wire)) {
            client.addConnectionListener(new ConnectionListener() {
                @Override public void onReconnecting(int attempt, Duration delay, Throwable cause) {
                    scheduled.countDown();
                }
            });
            var result = query(client);
            assertTrue(wire.written.await(2, SECONDS));
            wire.input.add("");
            assertTrue(scheduled.await(2, SECONDS));
            assertEquals(ConnectionState.DIS_CONNECTED, client.diagnostics().currentState());
            client.disconnect();
            assertThrows(ExecutionException.class, () -> result.get(2, SECONDS));
            assertEquals(0, client.metrics().reconnects());
        }
    }

    @Test
    void requestBudgetCanDisableReplayWithoutDisablingRecovery() throws Exception {
        Wire first = new Wire();
        Wire second = new Wire();
        AtomicInteger count = new AtomicInteger();
        try (var client = client(config(Duration.ZERO, 0), () -> count.incrementAndGet() == 1 ? first : second)) {
            var result = query(client);
            assertTrue(first.written.await(2, SECONDS));
            first.input.add("");
            assertThrows(ExecutionException.class, () -> result.get(2, SECONDS));
            client.connect();
            assertTrue(second.isConnected());
            assertEquals(0, second.writes.get());
        }
    }

    @Test
    void fullBlockingQueueAndReentrantListenerDoNotStopReception() throws Exception {
        Wire wire = new Wire();
        wire.answer = true;
        var config = ClientConfig.builder().asyncQueueCapacity(1).overflowPolicy(ClientConfig.OverflowPolicy.BLOCK).build();
        try (var client = client(config, () -> wire)) {
            CompletableFuture<Response> nested = new CompletableFuture<>();
            client.addDataListener(data -> {
                if (!data.text(UTF_8).equals("A")) return;
                try {
                    nested.complete(client.request(QUERY, OK, WAIT));
                } catch (RuntimeException failure) {
                    nested.completeExceptionally(failure);
                }
            });
            client.connect();
            wire.input.add("A\nB\nC\nD\nE\n");
            assertEquals("OK", nested.get(2, SECONDS).text(UTF_8));
            assertTrue(client.metrics().droppedAsync() > 0);
        }
    }

    @Test
    void connectedListenerCanWaitForAsyncRequest() throws Exception {
        Wire wire = new Wire();
        wire.answer = true;
        try (var client = client(ClientConfig.defaults(), () -> wire)) {
            var callback = new CompletableFuture<Response>();
            client.addConnectionListener(new ConnectionListener() {
                @Override public void onConnected() {
                    try {
                        callback.complete(query(client).get(2, SECONDS));
                    } catch (Exception error) {
                        callback.completeExceptionally(error);
                    }
                }
            });
            client.connect();
            assertEquals("OK", callback.get(3, SECONDS).text(UTF_8));
        }
    }

    @Test
    void timeoutAndBrokenMatcherDoNotPoisonNextRequest() throws Exception {
        Wire wire = new Wire();
        try (var client = client(ClientConfig.defaults(), () -> wire)) {
            client.connect();
            assertThrows(RequestTimeoutException.class, () -> client.request(QUERY, OK, Duration.ofMillis(20)));
            assertEquals(1, client.metrics().timeouts());
            wire.answer = true;
            assertThrows(IllegalArgumentException.class, () -> client.request(QUERY, r -> {
                throw new IllegalArgumentException("matcher");
            }, WAIT));
            assertEquals("OK", query(client).get(2, SECONDS).text(UTF_8));
            assertEquals(0, client.metrics().reconnects());
        }
    }

    @Test
    void completionCallbackCanImmediatelyRegisterNextRequest() {
        RequestManager manager = new RequestManager();
        PendingRequest first = manager.register(ResponseMatcher.any());
        var next = first.future().thenApply(r -> manager.register(OK));
        assertTrue(manager.dispatch(new Response(new byte[]{1}, new byte[]{1})));
        assertTrue(manager.remove(next.join()));
    }

    @Test
    void oldMatcherCannotConsumeReplacementRequest() throws Exception {
        RequestManager manager = new RequestManager();
        var entered = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        PendingRequest old = manager.register(response -> {
            entered.complete(null);
            release.join();
            return true;
        });
        var dispatch = CompletableFuture.supplyAsync(() ->
                manager.dispatch(new Response(new byte[]{1}, new byte[]{1})));
        try {
            entered.get(2, SECONDS);
            assertTrue(manager.remove(old));
            PendingRequest next = manager.register(ResponseMatcher.any());
            release.complete(null);
            assertFalse(dispatch.get(2, SECONDS));
            assertFalse(next.future().isDone());
            assertTrue(manager.remove(next));
        } finally {
            release.complete(null);
        }
    }

    @Test
    void closeResolvesActiveAndQueuedFuturesAndRejectsMoreWork() throws Exception {
        Wire wire = new Wire();
        var config = ClientConfig.builder().asyncRequestQueueCapacity(1).build();
        try (var client = client(config, () -> wire)) {
            var active = query(client);
            assertTrue(wire.written.await(2, SECONDS));
            var queued = query(client);
            var overflow = query(client);
            var rejection = assertThrows(ExecutionException.class, () -> overflow.get(2, SECONDS));
            assertInstanceOf(RejectedExecutionException.class, rejection.getCause());
            client.close();
            for (var future : java.util.List.of(active, queued, query(client))) {
                assertThrows(ExecutionException.class, () -> future.get(2, SECONDS));
            }
            assertEquals(1, wire.writes.get());
            assertEquals(ConnectionState.CLOSED, client.diagnostics().currentState());
            assertThrows(ConnectionException.class, client::connect);
        }
    }
}
