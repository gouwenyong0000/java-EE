package com.example.v2.integration;

import com.example.v2.api.InstrumentClient;
import com.example.v2.api.ResponseMatcher;
import com.example.v2.client.InstrumentClients;
import com.example.v2.config.ClientConfig;
import com.example.v2.exception.ConnectionException;
import com.example.v2.exception.ErrorCode;
import com.example.v2.model.*;
import com.example.v2.protocol.DelimiterProtocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.CountDownLatch;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(12)
class DeviceGroupTest {
    private static final RequestOptions ONCE = new RequestOptions(Duration.ofSeconds(3), false, 0);
    private static final ResponseMatcher ANY = ResponseMatcher.any();

    private InstrumentClient device(TestInstrument server) {
        return InstrumentClients.tcp(server.address(), DelimiterProtocol.crlf(UTF_8), ClientConfig.defaults());
    }

    @Test
    void registrationOwnershipAndEmptyGroup() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> InstrumentClients.group(2, 1));
        try (var server = new TestInstrument(); var group = InstrumentClients.group(2, 4);
             var other = device(server)) {
            assertTrue(group.connectAll().join().isEmpty());
            var original = device(server);
            group.register("A", original);
            assertThrows(IllegalArgumentException.class, () -> group.register("A", other));
            assertThrows(IllegalArgumentException.class, () -> group.register("alias", original));
            assertSame(original, group.client("A"));
            assertEquals(ConnectionState.NEW, other.state());
            assertTrue(group.remove("A"));
            assertFalse(group.remove("A"));
            assertEquals(ConnectionState.CLOSED, original.state());
            assertThrows(NoSuchElementException.class, () -> group.client("A"));
            group.close();
            assertThrows(IllegalStateException.class, group::connectAll);
            assertThrows(IllegalStateException.class, () -> group.register("B", other));
        }
    }

    @Test
    void independentDevicesRunConcurrentlyWithOrderedPartialResults() throws Exception {
        var both = new CountDownLatch(2);
        try (var left = new TestInstrument(); var right = new TestInstrument();
             var group = InstrumentClients.group(2, 4)) {
            left.onConnection(peer -> {
                peer.expect("A?");
                both.countDown();
                assertTrue(both.await(2, SECONDS));
                peer.reply("OK");
                peer.expectDisconnect();
            });
            right.onConnection(peer -> {
                peer.expect("B?");
                both.countDown();
                assertTrue(both.await(2, SECONDS));
                // 设备收到命令后直接断线，另一台设备仍应返回应答。
            });
            group.register("A", device(left));
            group.register("B", device(right));
            assertTrue(group.connectAll().join().values().stream().allMatch(r -> r.success()));
            Map<String, Command> commands = new LinkedHashMap<>();
            commands.put("B", Command.text("B?"));
            commands.put("missing", Command.text("NO"));
            commands.put("A", Command.text("A?"));
            var batch = group.query(commands, ANY, ONCE);
            commands.clear();
            var result = batch.get(4, SECONDS);
            assertEquals(List.of("B", "missing", "A"), List.copyOf(result.keySet()));
            assertEquals("OK", result.get("A").value().text());
            assertEquals(ErrorCode.DEVICE_NOT_FOUND,
                    assertInstanceOf(ConnectionException.class, result.get("missing").error()).errorCode());
            assertTrue(assertInstanceOf(ConnectionException.class, result.get("B").error()).isExecutionUncertain());
            assertEquals(ConnectionState.CONNECTED, group.states().get("A"));
            assertEquals(1, group.metrics().get("A").completed());
            assertEquals(1, group.metrics().get("B").failed());
            assertThrows(UnsupportedOperationException.class, result::clear);
        }
    }

    @Test
    void cancellationAndCompletionReleaseCapacityBeforeNextSubmission() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var server = new TestInstrument(); var group = InstrumentClients.group(1, 2)) {
            server.onConnection(peer -> {
                peer.expect("A");
                started.countDown();
                assertTrue(release.await(3, SECONDS));
                peer.reply("DONE");
                peer.expect("B");
                peer.expect("C");
                peer.expectDisconnect();
            });
            group.register("D", device(server));
            group.connectAll().join();
            var first = group.queryAll(Command.text("A"), ANY, ONCE);
            assertTrue(started.await(2, SECONDS));
            var cancelled = group.sendAll(Command.text("NEVER"));
            var rejected = group.sendAll(Command.text("FULL")).join().get("D");
            assertEquals(ErrorCode.QUEUE_OVERFLOW, assertInstanceOf(ConnectionException.class, rejected.error()).errorCode());
            assertTrue(cancelled.cancel(false));
            var second = group.sendAll(Command.text("B"));
            var third = first.thenCompose(done -> group.sendAll(Command.text("C")));
            release.countDown();
            assertTrue(second.get(3, SECONDS).get("D").success());
            assertTrue(third.get(3, SECONDS).get("D").success());
        } finally { release.countDown(); }
    }

    @Test
    void removalFailsWaitingJobsAndNeverReplaysOnReusedId() throws Exception {
        var arrived = new CountDownLatch(1);
        try (var old = new TestInstrument(); var fresh = new TestInstrument();
             var group = InstrumentClients.group(1, 4)) {
            old.onConnection(peer -> { peer.expect("WAIT"); arrived.countDown(); peer.expectDisconnect(); });
            fresh.onConnection(peer -> { peer.expect("NEW"); peer.reply("OK"); peer.expectDisconnect(); });
            group.register("D", device(old));
            group.connectAll().join();
            var active = group.queryAll(Command.text("WAIT"), ANY, ONCE);
            assertTrue(arrived.await(2, SECONDS));
            var queued = group.sendAll(Command.text("OLD"));
            assertTrue(group.remove("D"));
            group.register("D", device(fresh));
            group.connectAll().join();
            assertFalse(active.get(2, SECONDS).get("D").success());
            var failure = assertInstanceOf(ConnectionException.class, queued.get(2, SECONDS).get("D").error());
            assertEquals(ErrorCode.CLIENT_CLOSED, failure.errorCode());
            assertFalse(failure.isExecutionUncertain());
            assertEquals("OK", group.queryAll(Command.text("NEW"), ANY, ONCE).join().get("D").value().text());
        }
    }

    @Test
    void disconnectReconnectAndCloseWhileBusy() throws Exception {
        var arrived = new CountDownLatch(1);
        try (var server = new TestInstrument(); var group = InstrumentClients.group(1, 3)) {
            server.onConnection(TestInstrument.Peer::expectDisconnect);
            server.onConnection(peer -> { peer.expect("WAIT"); arrived.countDown(); peer.expectDisconnect(); });
            var client = device(server);
            group.register("D", client);
            group.connectAll().join();
            group.disconnectAll().join();
            assertEquals(ConnectionState.DISCONNECTED, group.states().get("D"));
            group.connectAll().join();
            assertEquals(2, group.metrics().get("D").sessionId());
            var active = group.queryAll(Command.text("WAIT"), ANY, ONCE);
            assertTrue(arrived.await(2, SECONDS));
            var queued = group.sendAll(Command.text("NEVER"));
            group.close();
            assertFalse(active.get(2, SECONDS).get("D").success());
            assertFalse(queued.get(2, SECONDS).get("D").success());
            assertEquals(ConnectionState.CLOSED, client.state());
            assertTrue(group.states().isEmpty());
        }
    }

    @Test
    void failedHandshakeDoesNotCloseSuccessfulDevice() throws Exception {
        try (var server = new TestInstrument(); var offline = new java.net.Socket();
             var group = InstrumentClients.group(2, 2)) {
            // 保留一个未监听的本机端口，避免依赖外部网络。
            offline.bind(new java.net.InetSocketAddress("127.0.0.1", 0));
            server.onConnection(peer -> { peer.expect("READ"); peer.reply("42"); peer.expectDisconnect(); });
            group.register("online", device(server));
            group.register("offline", InstrumentClients.tcp("127.0.0.1", offline.getLocalPort(),
                    DelimiterProtocol.crlf(UTF_8), ClientConfig.builder().maxReconnectAttempts(0)
                            .connectTimeout(Duration.ofSeconds(2)).build()));
            var results = group.connectAll().get(5, SECONDS);
            assertTrue(results.get("online").success());
            assertInstanceOf(ConnectionException.class, results.get("offline").error());
            var selected = group.query(Map.of("online", Command.text("READ")), ANY, ONCE).join();
            assertEquals("42", selected.get("online").value().text());
            assertEquals(1, group.metrics().get("offline").connectAttempts());
        }
    }

    @Test
    void cancelledDeviceCanBeScheduledAgainWithoutAnOldQueueEntry() throws Exception {
        var arrived = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var first = new TestInstrument(); var second = new TestInstrument();
             var group = InstrumentClients.group(1, 2)) {
            first.onConnection(peer -> {
                peer.expect("HOLD");
                arrived.countDown();
                assertTrue(release.await(3, SECONDS));
                peer.reply("OK");
                peer.expectDisconnect();
            });
            second.onConnection(peer -> { peer.expect("LAST"); peer.reply("DONE"); peer.expectDisconnect(); });
            group.register("A", device(first));
            group.register("B", device(second));
            group.connectAll().join();
            var active = group.query(Map.of("A", Command.text("HOLD")), ANY, ONCE);
            assertTrue(arrived.await(2, SECONDS));
            for (int i = 0; i < 50; i++) {
                assertTrue(group.query(Map.of("B", Command.text("SKIP")), ANY, ONCE).cancel(false));
            }
            var last = group.query(Map.of("B", Command.text("LAST")), ANY, ONCE);
            release.countDown();
            assertTrue(active.get(2, SECONDS).get("A").success());
            assertEquals("DONE", last.get(2, SECONDS).get("B").value().text());
        } finally { release.countDown(); }
    }
}
