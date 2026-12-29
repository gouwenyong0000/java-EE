package com.example.v2.integration;

import com.example.v2.api.*;
import com.example.v2.client.InstrumentClients;
import com.example.v2.config.ClientConfig;
import com.example.v2.exception.*;
import com.example.v2.model.*;
import com.example.v2.protocol.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.util.concurrent.*;
import java.util.function.Function;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class ClientResilienceTest {
    private static final Duration LIMIT = Duration.ofSeconds(3);
    private static final Protocol LINE = DelimiterProtocol.crlf(UTF_8);
    private static final RequestOptions ONCE = new RequestOptions(LIMIT, false, 0);

    @Test
    void invalidConfigAndUnsafeReplay() {
        assertThrows(IllegalArgumentException.class, () -> new RequestOptions(LIMIT, false, 1));
        assertThrows(IllegalArgumentException.class, () -> ClientConfig.builder().maxQueueBytes(0).build());
        assertThrows(IllegalArgumentException.class, () -> ClientConfig.builder().frameTimeout(Duration.ZERO).build());
        assertThrows(IllegalArgumentException.class, () -> ClientConfig.builder()
                .autoReconnect(true).reconnectInterval(Duration.ZERO).build());
        assertThrows(IllegalArgumentException.class, () -> ClientConfig.builder().stableConnectionTime(Duration.ZERO).build());
        assertEquals(ClientConfig.defaults(), ClientConfig.builder().build());
    }

    @Test
    void frameDeadlineRestoresPushOnlySession() throws Exception {
        var config = ClientConfig.builder().autoReconnect(true).frameTimeout(Duration.ofMillis(150))
                .reconnectInterval(Duration.ofMillis(30)).build();
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), LINE, config)) {
            server.onConnection(peer -> {
                peer.write("PART".getBytes(UTF_8));
                peer.expectDisconnect();
            });
            server.onConnection(peer -> {
                peer.reply("RESTORED");
                peer.expectDisconnect();
            });
            var states = new LinkedBlockingQueue<ConnectionState>();
            c.addConnectionListener(states::add);
            assertEquals(ConnectionState.NEW, c.state());
            c.connect();
            assertEquals("RESTORED", c.blockingDataListener().poll(LIMIT).text());
            assertEquals(1, c.metrics().timeouts());
            assertEquals(1, c.metrics().reconnects());
            c.disconnect();
            assertEquals(ConnectionState.DISCONNECTED, c.state());
            assertThrows(ConnectionException.class, () -> c.send(Command.text("NO")));
            c.close();
            for (var state : new ConnectionState[]{ConnectionState.CONNECTING, ConnectionState.CONNECTED,
                    ConnectionState.DISCONNECTED, ConnectionState.RECONNECTING, ConnectionState.CONNECTED,
                    ConnectionState.DISCONNECTED, ConnectionState.CLOSING, ConnectionState.CLOSED})
                assertEquals(state, states.poll(1, SECONDS));
        }
    }

    @Test
    void heartbeatUsesIdleConnectionAndDetectsSilentDevice() throws Exception {
        var config = ClientConfig.builder().heartbeat(Command.text("PING"), r -> r.text().equals("PONG"))
                .heartbeatInterval(Duration.ofMillis(80)).heartbeatTimeout(Duration.ofMillis(300)).build();
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), LINE, config)) {
            server.onConnection(peer -> {
                peer.expect("PING");
                peer.reply("PONG");
                peer.expect("PING");
                peer.expectDisconnect();
            });
            var lost = new CountDownLatch(1);
            c.addConnectionListener(s -> { if (s == ConnectionState.DISCONNECTED) lost.countDown(); });
            c.connect();
            assertTrue(lost.await(3, SECONDS));
            assertEquals(2, c.metrics().heartbeatSent());
            assertEquals(1, c.metrics().heartbeatFailures());
            assertEquals(1L, c.metrics().disconnectReasons().get(ErrorCode.HEARTBEAT_FAILED));
            assertFalse(c.isConnected());
            assertNull(c.blockingDataListener().poll(Duration.ZERO));
        }
    }

    @Test
    void onlyExplicitIdempotentRequestReplays() throws Exception {
        var policy = new RequestOptions(Duration.ofMillis(500), true, 1);
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), LINE, ClientConfig.defaults())) {
            server.onConnection(peer -> { peer.expect("GET"); peer.expectDisconnect(); });
            server.onConnection(peer -> { peer.expect("GET"); peer.reply("OK"); peer.expectDisconnect(); });
            c.connect();
            assertEquals("OK", c.sendWithOptions(Command.text("GET"), ResponseMatcher.any(), policy).text());
            assertEquals(2, c.getSendCount());
            assertEquals(1, c.metrics().retries());
            assertEquals(10, c.metrics().sentBytes());
            assertEquals(1, c.metrics().completed());
            assertEquals(0, c.metrics().inFlight());
            assertEquals(c.metrics().maxLatencyNanos(), c.metrics().p99LatencyNanos());
            assertEquals(c.metrics().p99LatencyNanos(), c.metrics().p95LatencyNanos());
            assertEquals(1L, c.metrics().disconnectReasons().get(ErrorCode.RESPONSE_TIMEOUT));
            assertThrows(UnsupportedOperationException.class, () -> c.metrics().disconnectReasons().clear());
        }
    }

    @Test
    void totalBudgetShortensResponseWait() throws Exception {
        var config = ClientConfig.builder().requestTotalTimeout(Duration.ofMillis(400)).build();
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), LINE, config)) {
            server.onConnection(peer -> { peer.expect("WAIT"); peer.expectDisconnect(); });
            c.connect();
            var e = assertThrows(RequestTimeoutException.class, () -> c.sendAndRegex("WAIT", "OK", LIMIT));
            assertEquals(ErrorCode.TOTAL_TIMEOUT, e.errorCode());
            assertTrue(e.isExecutionUncertain());
            assertFalse(c.isConnected());
        }
    }

    @Test
    void queuedAndRunningCancellation() throws Exception {
        var config = ClientConfig.builder().sendQueueTimeout(Duration.ofMillis(200)).asyncQueueCapacity(1).build();
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), LINE, config)) {
            var arrived = new CountDownLatch(1);
            var closed = new CountDownLatch(1);
            server.onConnection(peer -> {
                peer.expect("A");
                arrived.countDown();
                peer.expectDisconnect();
                closed.countDown();
            });
            server.onConnection(peer -> { peer.expect("NEXT"); peer.reply("OK"); });
            c.connect();
            var first = c.sendAsync(Command.text("A"), ResponseMatcher.any(), ONCE);
            assertTrue(arrived.await(2, SECONDS));
            var queued = c.sendAsync(Command.text("B"), ResponseMatcher.any(), ONCE);
            var full = c.sendAsync(Command.text("C"), ResponseMatcher.any(), ONCE);
            var rejection = assertInstanceOf(ConnectionException.class, assertThrows(CompletionException.class, full::join).getCause());
            assertEquals(3, rejection.requestId());
            assertEquals(ErrorCode.QUEUE_OVERFLOW, rejection.errorCode());
            assertEquals(1, c.metrics().rejected());
            assertEquals(1, c.metrics().asyncBacklog());
            assertTrue(queued.cancel(true));
            assertEquals(0, c.metrics().asyncBacklog());
            assertEquals(1, c.metrics().cancelled());
            var timeout = assertThrows(RequestTimeoutException.class, () -> c.send(Command.text("D")));
            assertEquals(ErrorCode.SEND_QUEUE_TIMEOUT, timeout.errorCode());
            assertFalse(timeout.isExecutionUncertain());
            assertTrue(first.cancel(true));
            assertTrue(closed.await(2, SECONDS));
            assertEquals("OK", c.sendAsync(Command.text("NEXT"), ResponseMatcher.any(), ONCE).get(2, SECONDS).text());
        }
    }

    @ParameterizedTest
    @EnumSource(ClientConfig.OverflowPolicy.class)
    void byteBudgetIndependentlyOfFrameCount(ClientConfig.OverflowPolicy policy) throws Exception {
        var config = ClientConfig.builder().maxQueueBytes(5).overflowPolicy(policy).build();
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), LINE, config)) {
            server.onConnection(peer -> {
                peer.expect("Q");
                peer.write("ONE\r\nTWO\r\nOK\r\n".getBytes(UTF_8));
                peer.expectDisconnect();
            });
            c.connect();
            if (policy == ClientConfig.OverflowPolicy.FAIL) {
                var e = assertThrows(ConnectionException.class, () -> c.sendAndRegex("Q", "OK", LIMIT));
                assertEquals(ErrorCode.QUEUE_OVERFLOW, e.errorCode());
            } else {
                assertEquals("OK", c.sendAndRegex("Q", "OK", LIMIT).text());
                assertEquals(1, c.metrics().dropped());
            }
            assertEquals(5, c.metrics().queuedBytes());
            assertEquals(policy == ClientConfig.OverflowPolicy.DROP_OLDEST ? "TWO" : "ONE",
                    c.blockingDataListener().poll(LIMIT).text());
            assertEquals(0, c.metrics().queuedBytes());
        }
    }

    @Test
    void outOfOrderRepliesAndUnnumberedPush() throws Exception {
        Protocol numbered = new Protocol() {
            public CommandEncoder newEncoder() { return LINE.newEncoder(); }
            public FrameDecoder newDecoder() { return LINE.newDecoder(); }
            public Function<Response, Long> correlation() {
                return r -> r.text().contains(":") ? Long.parseLong(r.text().split(":")[0]) : null;
            }
        };
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), numbered, ClientConfig.defaults())) {
            var first = new CountDownLatch(1);
            server.onConnection(peer -> {
                peer.expect("1:A");
                first.countDown();
                peer.expect("2:B");
                peer.write("2:OK-B\r\nEVENT\r\n1:OK-A\r\n".getBytes(UTF_8));
            });
            c.connect();
            var a = CompletableFuture.supplyAsync(() -> c.sendCorrelated(id -> Command.text(id + ":A"), LIMIT));
            assertTrue(first.await(2, SECONDS));
            assertEquals("2:OK-B", c.sendCorrelated(id -> Command.text(id + ":B"), LIMIT).text());
            assertEquals("1:OK-A", a.get(2, SECONDS).text());
            assertEquals("EVENT", c.blockingDataListener().poll(LIMIT).text());
        }
    }

    @Test
    @Timeout(60)
    void concurrentCallersAndRepeatedDisconnect() throws Exception {
        int count = 100;
        var pool = Executors.newFixedThreadPool(count);
        var ready = new CountDownLatch(count);
        var start = new CountDownLatch(1);
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), LINE, ClientConfig.defaults())) {
            server.onConnection(peer -> {
                var reader = peer.lines();
                for (int i = 0; i < count; i++) peer.reply("ACK-" + reader.readLine());
                peer.expectDisconnect();
            });
            c.connect();
            var replies = new java.util.ArrayList<Future<String>>();
            for (int i = 0; i < count; i++) {
                String cmd = "Q" + i;
                replies.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return c.sendAndRegex(cmd, "ACK-.*", LIMIT).text();
                }));
            }
            assertTrue(ready.await(3, SECONDS));
            start.countDown();
            for (int i = 0; i < count; i++) assertEquals("ACK-Q" + i, replies.get(i).get(5, SECONDS));
            assertEquals(count, c.metrics().completed());
            c.disconnect();
            for (int i = 0; i < Integer.getInteger("v2.cycles", 10); i++) {
                server.onConnection(TestInstrument.Peer::expectDisconnect);
                c.connect();
                c.disconnect();
            }
        } finally {
            start.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void queuedFutureExpiresBeforeActiveCommandEnds() throws Exception {
        var config = ClientConfig.builder().sendQueueTimeout(Duration.ofMillis(250)).build();
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), LINE, config)) {
            var arrived = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            server.onConnection(peer -> {
                peer.expect("LONG");
                arrived.countDown();
                assertTrue(release.await(3, SECONDS));
                peer.reply("DONE");
                peer.expectDisconnect();
            });
            c.connect();
            var active = c.sendAsync(Command.text("LONG"), ResponseMatcher.any(), ONCE);
            assertTrue(arrived.await(2, SECONDS));
            try {
                var queued = c.sendAsync(Command.text("EXPIRED"), ResponseMatcher.any(), ONCE);
                var failure = assertThrows(ExecutionException.class, () -> queued.get(2, SECONDS));
                var expired = assertInstanceOf(RequestTimeoutException.class, failure.getCause());
                assertEquals(ErrorCode.SEND_QUEUE_TIMEOUT, expired.errorCode());
                assertEquals(2, expired.requestId());
                assertEquals(0, c.metrics().asyncBacklog());
                assertFalse(active.isDone());
            } finally { release.countDown(); }
            assertEquals("DONE", active.get(2, SECONDS).text());
            assertEquals(0.5, c.metrics().successRate());
            assertTrue(c.metrics().averageLatencyNanos() > 0);
            assertEquals(1, c.getSendCount());
        }
    }

    @Test
    void sliceDoesNotExposeSourceAndEqualsCopiedBody() {
        byte[] source = {1, 2, 3, 4};
        var slice = new Response(source, 1, 2);
        var separate = new Response(source, new byte[]{2, 3});
        source[1] = 99;
        assertEquals(separate, slice);
        assertEquals(separate.hashCode(), slice.hashCode());
        assertArrayEquals(new byte[]{2, 3}, slice.body());
        assertEquals(4, slice.retainedBytes());
        assertEquals(6, separate.retainedBytes());
    }

    @Test
    void breakerRejectsNewCommandUntilExplicitReset() throws Exception {
        var config = ClientConfig.builder().circuitBreaker(1, Duration.ofMinutes(1)).build();
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), LINE, config)) {
            server.onConnection(peer -> peer.expect("A"));
            server.onConnection(peer -> { peer.expect("C"); peer.reply("OK"); });
            c.connect();
            assertThrows(ConnectionException.class, () -> c.sendAndRegex("A", "OK", LIMIT));
            var open = assertThrows(ConnectionException.class, () -> c.send(Command.text("B")));
            assertEquals(ErrorCode.CIRCUIT_OPEN, open.errorCode());
            assertFalse(open.isExecutionUncertain());
            c.disconnect();
            c.connect();
            assertEquals("OK", c.sendAndRegex("C", "OK", LIMIT).text());
        }
    }

    @Test
    void rateLimitUsesRemainingTotalBudget() throws Exception {
        var config = ClientConfig.builder().minSendInterval(Duration.ofSeconds(5))
                .requestTotalTimeout(Duration.ofMillis(300)).build();
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), LINE, config)) {
            server.onConnection(peer -> {
                peer.expect("FIRST");
                peer.expectDisconnect();
            });
            c.connect();
            c.send(Command.text("FIRST"));
            var timeout = assertThrows(RequestTimeoutException.class, () -> c.send(Command.text("SECOND")));
            assertEquals(ErrorCode.TOTAL_TIMEOUT, timeout.errorCode());
            assertFalse(timeout.isExecutionUncertain());
            assertEquals(1, c.getSendCount());
            assertTrue(c.isConnected());
        }
    }

    @Test
    void breakerDuringRetryPreservesUncertainDelivery() throws Exception {
        var config = ClientConfig.builder().circuitBreaker(1, Duration.ofMinutes(1)).build();
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), LINE, config)) {
            server.onConnection(peer -> peer.expect("GET"));
            c.connect();
            var failure = assertThrows(ConnectionException.class, () -> c.sendWithOptions(
                    Command.text("GET"), ResponseMatcher.any(), new RequestOptions(LIMIT, true, 1)));
            assertEquals(ErrorCode.CIRCUIT_OPEN, failure.errorCode());
            assertTrue(failure.isExecutionUncertain());
            assertEquals(1, failure.requestId());
            assertEquals(1, failure.getSuppressed().length);
            assertEquals(ErrorCode.CONNECTION_LOST,
                    assertInstanceOf(ConnectionException.class, failure.getSuppressed()[0]).errorCode());
            assertEquals(1, c.metrics().consecutiveFailures());
            assertEquals(0, c.metrics().retries());
            assertEquals(1, c.metrics().failed());
        }
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void reconnectKeepsSubscriptionsAndOptionallyClearsBacklog(boolean clear) throws Exception {
        var config = ClientConfig.builder().clearPushOnReconnect(clear).build();
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), LINE, config)) {
            var events = new LinkedBlockingQueue<String>();
            c.addDataListener(frame -> events.add(frame.text()));
            server.onConnection(peer -> { peer.reply("OLD"); peer.expectDisconnect(); });
            server.onConnection(peer -> { peer.reply("NEW"); peer.expectDisconnect(); });
            c.connect();
            assertEquals("OLD", events.poll(2, SECONDS));
            long clientId = c.metrics().clientId();
            c.disconnect();
            c.connect();
            assertEquals("NEW", events.poll(2, SECONDS));
            if (!clear) assertEquals("OLD", c.blockingDataListener().poll(LIMIT).text());
            assertEquals("NEW", c.blockingDataListener().poll(LIMIT).text());
            assertEquals(clear ? 1 : 0, c.metrics().dropped());
            assertEquals(0, c.metrics().queuedBytes());
            assertEquals(2, c.metrics().sessionId());
            assertEquals(clientId, c.metrics().clientId());
            assertEquals(2, c.metrics().connectAttempts());
        }
    }

    @Test
    void sharedDisconnectGivesEachWaitingRequestItsOwnId() throws Exception {
        Protocol numbered = new Protocol() {
            public CommandEncoder newEncoder() { return LINE.newEncoder(); }
            public FrameDecoder newDecoder() { return LINE.newDecoder(); }
            public Function<Response, Long> correlation() { return response -> null; }
        };
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), numbered, ClientConfig.defaults())) {
            var first = new CountDownLatch(1);
            server.onConnection(peer -> {
                peer.expect("1:A");
                first.countDown();
                peer.expect("2:B");
            });
            c.connect();
            var a = CompletableFuture.supplyAsync(() -> c.sendCorrelated(id -> Command.text(id + ":A"), LIMIT));
            assertTrue(first.await(2, SECONDS));
            var b = assertThrows(ConnectionException.class,
                    () -> c.sendCorrelated(id -> Command.text(id + ":B"), LIMIT));
            var failure = assertThrows(ExecutionException.class, () -> a.get(2, SECONDS));
            var firstError = assertInstanceOf(ConnectionException.class, failure.getCause());
            assertEquals(1, firstError.requestId());
            assertEquals(2, b.requestId());
            assertEquals(2, c.metrics().failed());
            assertTrue(firstError.isExecutionUncertain());
            assertTrue(b.isExecutionUncertain());
        }
    }

    @Test
    void slowTimeoutCallbackDoesNotBlockAnotherClientClock() throws Exception {
        var cfg = ClientConfig.builder().sendQueueTimeout(Duration.ofMillis(200)).build();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var ready = new CountDownLatch(2);
        var longWait = new RequestOptions(Duration.ofSeconds(7), false, 0);
        try (var x = new TestInstrument(); var y = new TestInstrument();
             var a = InstrumentClients.tcp(x.address(), LINE, cfg);
             var b = InstrumentClients.tcp(y.address(), LINE, cfg)) {
            for (var server : java.util.List.of(x, y)) server.onConnection(peer -> {
                peer.expect("HOLD");
                ready.countDown();
                peer.expectDisconnect();
            });
            a.connect();
            b.connect();
            for (var client : java.util.List.of(a, b)) client.sendAsync(Command.text("HOLD"), ResponseMatcher.any(), longWait);
            assertTrue(ready.await(2, SECONDS));
            assertEquals(1, b.metrics().inFlight());
            var callback = a.sendAsync(Command.text("NEVER"), ResponseMatcher.any(), ONCE).whenComplete((r, error) -> {
                entered.countDown();
                try { release.await(3, SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            try {
                assertTrue(entered.await(2, SECONDS));
                var next = b.sendAsync(Command.text("NEVER"), ResponseMatcher.any(), ONCE);
                var error = assertThrows(ExecutionException.class, () -> next.get(1, SECONDS));
                assertEquals(ErrorCode.SEND_QUEUE_TIMEOUT, assertInstanceOf(RequestTimeoutException.class,
                        error.getCause()).errorCode());
                assertFalse(callback.isDone());
                assertEquals(1, b.getSendCount());
            } finally { release.countDown(); }
        } finally { release.countDown(); }
    }
}
