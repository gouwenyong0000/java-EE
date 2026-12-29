package com.example.v2.integration;

import com.example.v2.api.ResponseMatcher;
import com.example.v2.client.InstrumentClients;
import com.example.v2.config.ClientConfig;
import com.example.v2.exception.*;
import com.example.v2.model.*;
import com.example.v2.protocol.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.concurrent.*;
import java.util.function.Function;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class CorrelatedAsyncTest {
    private static final Duration LIMIT = Duration.ofSeconds(3);
    private static final Protocol NUMBERED = new Protocol() {
        private final Protocol line = DelimiterProtocol.crlf(UTF_8);
        public CommandEncoder newEncoder() { return line.newEncoder(); }
        public FrameDecoder newDecoder() { return line.newDecoder(); }
        public Function<Response, Long> correlation() {
            return frame -> {
                String text = frame.text();
                int split = text.indexOf(':');
                return split < 0 ? null : Long.valueOf(text.substring(0, split));
            };
        }
    };

    @Test
    void secondAnswerCanArriveBeforeFirstWithoutBlockingTheSender() throws Exception {
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), NUMBERED, ClientConfig.defaults())) {
            var release = new CountDownLatch(1);
            server.onConnection(peer -> {
                peer.expect("1:A");
                peer.expect("2:B");
                peer.reply("2:B-OK");
                assertTrue(release.await(3, SECONDS));
                peer.reply("1:A-OK");
                peer.reply("1:DUPLICATE");
                peer.reply("EVENT");
                peer.expectDisconnect();
            });
            c.connect();
            var a = c.sendCorrelatedAsync(id -> Command.text(id + ":A"), null);
            var b = c.sendCorrelatedAsync(id -> Command.text(id + ":B"), LIMIT);
            try {
                assertEquals("2:B-OK", b.get(2, SECONDS).text());
                assertFalse(a.isDone());
            } finally { release.countDown(); }
            assertEquals("1:A-OK", a.get(2, SECONDS).text());
            assertEquals("EVENT", c.blockingDataListener().poll(LIMIT).text());
            assertEquals(1, c.metrics().dropped());
            assertEquals(2, c.metrics().completed());
        }
    }

    @Test
    void expiredReplyCannotCompleteOrdinaryMatcher() throws Exception {
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), NUMBERED, ClientConfig.defaults())) {
            server.onConnection(peer -> {
                peer.expect("1:SLOW");
                peer.expect("NEXT");
                peer.reply("1:LATE");
                peer.reply("OK");
                peer.expectDisconnect();
            });
            c.connect();
            var slow = c.sendCorrelatedAsync(id -> Command.text(id + ":SLOW"), Duration.ofMillis(200));
            var failure = assertThrows(ExecutionException.class, () -> slow.get(2, SECONDS));
            var expired = assertInstanceOf(RequestTimeoutException.class, failure.getCause());
            assertEquals(1, expired.requestId());
            assertEquals(ErrorCode.RESPONSE_TIMEOUT, expired.errorCode());
            assertEquals("OK", c.sendAndMatch(Command.text("NEXT"), ResponseMatcher.any(), LIMIT).text());
            assertEquals(1, c.metrics().dropped());
            assertEquals(1, c.metrics().timeouts());
            assertTrue(c.isConnected());
        }
    }

    @Test
    void cancellingOneWaitReleasesCapacityWithoutReconnecting() throws Exception {
        var config = ClientConfig.builder().asyncQueueCapacity(1).build();
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), NUMBERED, config)) {
            var written = new CountDownLatch(1);
            server.onConnection(peer -> {
                peer.expect("1:A");
                written.countDown();
                peer.expect("3:C");
                peer.reply("1:CANCELLED");
                peer.reply("3:OK");
                peer.expectDisconnect();
            });
            c.connect();
            var first = c.sendCorrelatedAsync(id -> Command.text(id + ":A"), LIMIT);
            assertTrue(written.await(2, SECONDS));
            var full = c.sendCorrelatedAsync(id -> Command.text(id + ":B"), LIMIT);
            var error = assertThrows(ExecutionException.class, () -> full.get(2, SECONDS));
            var rejected = assertInstanceOf(ConnectionException.class, error.getCause());
            assertEquals(ErrorCode.QUEUE_OVERFLOW, rejected.errorCode());
            assertEquals(2, rejected.requestId());
            assertFalse(rejected.isExecutionUncertain());
            assertTrue(first.cancel(true));
            assertEquals("3:OK", c.sendCorrelatedAsync(id -> Command.text(id + ":C"), LIMIT).get(2, SECONDS).text());
            assertEquals(1, c.metrics().rejected());
            assertEquals(1, c.metrics().cancelled());
            assertEquals(1, c.metrics().dropped());
            assertEquals(1, c.metrics().connectAttempts());
        }
    }

    @Test
    void malformedIdFailsAllWaitersAndPreservesCause() throws Exception {
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), NUMBERED, ClientConfig.defaults())) {
            server.onConnection(peer -> {
                peer.expect("1:A");
                peer.expect("2:B");
                peer.reply("BAD:ANSWER");
                peer.expectDisconnect();
            });
            c.connect();
            var a = c.sendCorrelatedAsync(id -> Command.text(id + ":A"), LIMIT);
            var b = c.sendCorrelatedAsync(id -> Command.text(id + ":B"), LIMIT);
            for (var result : java.util.List.of(a, b)) {
                var failure = assertThrows(ExecutionException.class, () -> result.get(2, SECONDS));
                var bad = assertInstanceOf(ConnectionException.class, failure.getCause());
                assertEquals(ErrorCode.DECODE_FAILED, bad.errorCode());
                assertInstanceOf(NumberFormatException.class, bad.getCause());
                assertEquals(result == a ? 1 : 2, bad.requestId());
            }
            assertEquals(1, c.metrics().decodeFailures());
            assertFalse(c.isConnected());
        }
    }

    @Test
    void closingWhileWaitingFailsBothRequestsBeforeTheirDeadline() throws Exception {
        var bothWritten = new CountDownLatch(1);
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), NUMBERED, ClientConfig.defaults())) {
            server.onConnection(peer -> {
                peer.expect("1:A");
                peer.expect("2:B");
                bothWritten.countDown();
                peer.expectDisconnect();
            });
            c.connect();
            var a = c.sendCorrelatedAsync(id -> Command.text(id + ":A"), Duration.ofMinutes(1));
            var b = c.sendCorrelatedAsync(id -> Command.text(id + ":B"), Duration.ofMinutes(1));
            assertTrue(bothWritten.await(2, SECONDS));
            c.close();
            for (var result : java.util.List.of(a, b)) {
                var failure = assertThrows(ExecutionException.class, () -> result.get(2, SECONDS));
                var closed = assertInstanceOf(ConnectionException.class, failure.getCause());
                assertEquals(ErrorCode.CLIENT_CLOSED, closed.errorCode());
                assertEquals(result == a ? 1 : 2, closed.requestId());
            }
            assertEquals(0, c.metrics().timeouts());
        }
    }

    @Test
    void totalDeadlineOnlyExpiresTheSlowRequest() throws Exception {
        var config = ClientConfig.builder().requestTotalTimeout(Duration.ofMillis(500)).build();
        try (var server = new TestInstrument(); var c = InstrumentClients.tcp(server.address(), NUMBERED, config)) {
            server.onConnection(peer -> {
                peer.expect("1:SLOW");
                peer.expect("2:FAST");
                peer.reply("2:OK");
                peer.expectDisconnect();
            });
            c.connect();
            var slow = c.sendCorrelatedAsync(id -> Command.text(id + ":SLOW"), LIMIT);
            assertEquals("2:OK", c.sendCorrelatedAsync(id -> Command.text(id + ":FAST"), LIMIT).get(2, SECONDS).text());
            var failure = assertThrows(ExecutionException.class, () -> slow.get(2, SECONDS));
            var expired = assertInstanceOf(RequestTimeoutException.class, failure.getCause());
            assertEquals(ErrorCode.TOTAL_TIMEOUT, expired.errorCode());
            assertTrue(expired.isExecutionUncertain());
            assertTrue(c.isConnected());
        }
    }
}
