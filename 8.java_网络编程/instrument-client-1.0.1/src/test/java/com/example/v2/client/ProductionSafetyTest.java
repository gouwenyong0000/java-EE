package com.example.v2.client;

import com.example.v2.api.ResponseMatcher;
import com.example.v2.core.config.ClientConfig;
import com.example.v2.core.exception.ConnectionException;
import com.example.v2.core.model.Command;
import com.example.v2.protocol.FixedDelimiterProtocol;
import com.example.v2.protocol.LengthFieldProtocol;
import com.example.v2.protocol.ProtocolException;
import com.example.v2.transport.Connection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(8)
class ProductionSafetyTest {
    private static final Command PING = Command.text("PING");

    /** 用队列控制一次 read 的边界，用闩锁确认接收线程已经进入下一次读取。 */
    private static class Wire implements Connection {
        final BlockingQueue<String> incoming = new LinkedBlockingQueue<>();
        final Semaphore reads = new Semaphore(0);
        final Semaphore writes = new Semaphore(0);
        final CountDownLatch closed = new CountDownLatch(1);
        final AtomicInteger attempts = new AtomicInteger();
        volatile Thread receiver;

        public void connect() {}
        public boolean isConnected() { return closed.getCount() != 0; }
        public void close() {
            closed.countDown();
            incoming.offer("");
        }
        public int read(byte[] buffer) throws IOException {
            receiver = Thread.currentThread();
            reads.release();
            try {
                byte[] data = incoming.take().getBytes(UTF_8);
                if (data.length == 0) return -1;
                System.arraycopy(data, 0, buffer, 0, data.length);
                return data.length;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
        }
        public void write(byte[] frame) throws IOException {
            attempts.incrementAndGet();
            writes.release();
        }
    }

    private InstrumentClientImpl client(Wire wire) {
        return new InstrumentClientImpl(FixedDelimiterProtocol.lf(UTF_8),
                ClientConfig.defaults(), () -> wire);
    }

    @Test
    void closeReleasesAllReadersAndRejectsLateSubscriptions() throws Exception {
        var client = client(new Wire());
        var reader = client.blockingDataListener();
        var pool = Executors.newFixedThreadPool(3);
        try {
            var first = pool.submit(reader::take);
            var second = pool.submit(client.blockingDataListener()::take);
            var third = pool.submit(() -> reader.poll(Duration.ofMinutes(1)));
            client.close();
            client.close();
            for (var f : java.util.List.of(first, second, third)) {
                var failure = assertThrows(ExecutionException.class, () -> f.get(1, SECONDS));
                assertInstanceOf(ConnectionException.class, failure.getCause());
            }
            assertEquals(0, reader.size());
            assertThrows(ConnectionException.class, () -> reader.poll(Duration.ZERO));
            assertThrows(IllegalStateException.class, () -> client.addDataListener(frame -> {}));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void partialPushStartedBeforeRegistrationCannotAnswerRequest() throws Exception {
        var wire = new Wire();
        try (var client = client(wire)) {
            client.connect();
            wire.incoming.add("OLD");
            assertTrue(wire.reads.tryAcquire(2, 2, SECONDS));
            var reply = CompletableFuture.supplyAsync(() -> client.sendAndMatch(PING, ResponseMatcher.any()));
            assertTrue(wire.writes.tryAcquire(2, SECONDS));
            wire.incoming.add("\nNEW\n");
            assertEquals("NEW", reply.get(2, SECONDS).text());
            assertEquals("OLD", client.blockingDataListener().poll(Duration.ZERO).text());
        }
        wire.receiver.join(1000);
        assertFalse(wire.receiver.isAlive());
    }

    @Test
    void matcherCannotWaitOnItsOwnSender() throws Exception {
        var wire = new Wire();
        try (var client = client(wire)) {
            client.connect();
            var reply = CompletableFuture.supplyAsync(() -> client.sendAndMatch(PING, frame -> {
                client.send(PING);
                return true;
            }, Duration.ofMillis(500)));
            assertTrue(wire.writes.tryAcquire(2, SECONDS));
            wire.incoming.add("OK\n");
            var failure = assertThrows(ExecutionException.class, () -> reply.get(2, SECONDS));
            assertInstanceOf(IllegalStateException.class, failure.getCause());
            assertTrue(client.isConnected());
            assertEquals(1, wire.attempts.get());
        }
    }

    @Test
    void failingTransportCloseStillReleasesPendingRequest() throws Exception {
        var wire = new Wire() {
            public void close() {
                super.close();
                throw new IllegalStateException("模拟清理失败");
            }
        };
        var client = client(wire);
        client.connect();
        var reply = CompletableFuture.supplyAsync(() -> client.sendAndMatch(PING, ResponseMatcher.any()));
        assertTrue(wire.writes.tryAcquire(2, SECONDS));
        try {
            client.close();
        } catch (IllegalStateException expected) {
            assertEquals("模拟清理失败", expected.getMessage());
        }
        var failure = assertThrows(ExecutionException.class, () -> reply.get(1, SECONDS));
        assertInstanceOf(ConnectionException.class, failure.getCause());
        assertThrows(ConnectionException.class, () -> client.blockingDataListener().poll(Duration.ZERO));
    }

    @Test
    void stalledWriteClosesOnlyItsOwnSessionAndNeverReplays() throws Exception {
        var stalled = new Wire() {
            public void write(byte[] data) throws IOException {
                super.write(data);
                try {
                    if (!closed.await(3, SECONDS)) throw new AssertionError("超时任务没有解除阻塞写入");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
            }
        };
        var fresh = new Wire();
        var transports = new ConcurrentLinkedQueue<>(java.util.List.of(stalled, fresh));
        var config = new ClientConfig(Duration.ofSeconds(1), Duration.ofSeconds(3), Duration.ZERO,
                0, 4, Duration.ofMillis(150));
        try (var client = new InstrumentClientImpl(FixedDelimiterProtocol.lf(UTF_8), config, transports::remove)) {
            client.connect();
            var failure = assertThrows(ConnectionException.class, () -> client.send(PING));
            assertTrue(failure.getMessage().contains("写入超时"));
            assertEquals(1, stalled.attempts.get());
            assertFalse(client.isConnected());
            assertEquals(0, client.getSendCount());
            client.send(PING);
            assertEquals(1, client.getSendCount());
            assertEquals(1, fresh.attempts.get());
            assertTrue(client.isConnected());
        }
    }

    @Test
    void sameBatchCannotSatisfyNextRequest() throws Exception {
        try (var dispatcher = new ResponseDispatcher(2)) {
            var requests = new RequestManager();
            var first = requests.register(ResponseMatcher.any());
            var next = first.future().thenApply(r -> requests.register(ResponseMatcher.any()));
            var batch = requests.snapshot();
            var frames = FixedDelimiterProtocol.lf(UTF_8).newDecoder().decode("A\nB\n".getBytes(UTF_8), 0, 4);
            for (var frame : frames) dispatcher.dispatch(requests, batch, frame);
            assertEquals("A", first.future().join().text());
            assertFalse(next.join().future().isDone());
            assertEquals("B", dispatcher.reader().poll(Duration.ZERO).text());
        }
    }

    @Test
    void callbackCanCloseItsOwnClientAndStopsFurtherNotifications() throws Exception {
        var wire = new Wire();
        var stopped = new CompletableFuture<Thread>();
        var later = new AtomicInteger();
        try (var client = client(wire)) {
            client.addDataListener(frame -> {
                client.close();
                stopped.complete(Thread.currentThread());
            });
            client.addDataListener(frame -> later.incrementAndGet());
            client.connect();
            wire.incoming.add("ALARM\n");
            Thread callback = stopped.get(2, SECONDS);
            callback.join(1000);
            assertFalse(callback.isAlive());
            assertEquals(0, later.get());
            assertEquals(0, client.blockingDataListener().size());
        }
    }

    @Test
    void manyCyclesReleaseReceiversAndSockets() throws Exception {
        var wires = new java.util.ArrayList<Wire>();
        try (var client = new InstrumentClientImpl(FixedDelimiterProtocol.lf(UTF_8),
                ClientConfig.defaults(), () -> {
                    Wire next = new Wire();
                    wires.add(next);
                    return next;
                })) {
            for (int i = 0; i < 50; i++) {
                client.connect();
                Wire wire = wires.get(i);
                assertTrue(wire.reads.tryAcquire(1, SECONDS));
                client.disconnect();
            }
        }
        for (var wire : wires) {
            wire.receiver.join(1000);
            assertFalse(wire.receiver.isAlive());
            assertFalse(wire.isConnected());
        }
    }

    @Test
    void invalidWriteTimeoutIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new ClientConfig(Duration.ofSeconds(1),
                Duration.ofSeconds(1), Duration.ZERO, 1, 1, Duration.ZERO));
    }

    @Test
    void stalledMatcherIsInterruptedAndCannotPublishOldFrame() throws Exception {
        var wire = new Wire();
        var matching = new CountDownLatch(1);
        try (var client = client(wire)) {
            client.connect();
            var reply = CompletableFuture.supplyAsync(() -> client.sendAndMatch(PING, frame -> {
                matching.countDown();
                try {
                    new CountDownLatch(1).await(4, SECONDS);
                } catch (InterruptedException expected) {
                    Thread.currentThread().interrupt();
                }
                return false;
            }));
            assertTrue(wire.writes.tryAcquire(2, SECONDS));
            wire.incoming.add("OLD\n");
            assertTrue(matching.await(2, SECONDS));
            client.disconnect();
            assertThrows(ExecutionException.class, () -> reply.get(1, SECONDS));
            wire.receiver.join(1000);
            assertFalse(wire.receiver.isAlive());
            assertNull(client.blockingDataListener().poll(Duration.ZERO));
        }
    }

    @Test
    void closeWakesAllBlockedReadersWithOneQueueSlot() throws Exception {
        var config = new ClientConfig(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ZERO, 0, 1);
        var client = new InstrumentClientImpl(FixedDelimiterProtocol.lf(UTF_8), config, Wire::new);
        int count = 32;
        var ready = new CountDownLatch(count);
        var pool = Executors.newFixedThreadPool(count);
        try {
            var tasks = new java.util.ArrayList<Future<?>>();
            for (int i = 0; i < count; i++) {
                tasks.add(pool.submit(() -> {
                    var reader = client.blockingDataListener();
                    ready.countDown();
                    assertThrows(ConnectionException.class, reader::take);
                }));
            }
            assertTrue(ready.await(3, SECONDS));
            client.close();
            for (var task : tasks) task.get(2, SECONDS);
        } finally {
            client.close();
            pool.shutdownNow();
        }
    }

    @Test
    void fatalReceiverFailureRetiresSessionAndRestoresOnNextSend() throws Exception {
        var fatal = new AssertionError("模拟接收线程意外终止");
        var uncaught = new CompletableFuture<Throwable>();
        var broken = new Wire() {
            public int read(byte[] buffer) {
                Thread.currentThread().setUncaughtExceptionHandler((thread, error) -> uncaught.complete(error));
                throw fatal;
            }
        };
        var healthy = new Wire();
        var transports = new ConcurrentLinkedQueue<Wire>(java.util.List.of(broken, healthy));
        try (var client = new InstrumentClientImpl(FixedDelimiterProtocol.lf(UTF_8),
                ClientConfig.defaults(), transports::remove)) {
            client.connect();
            assertSame(fatal, uncaught.get(2, SECONDS));
            assertFalse(client.isConnected());
            assertFalse(broken.isConnected());
            client.send(PING);
            assertEquals(1, healthy.attempts.get());
        }
    }

    @Test
    void encodingFailureDoesNotHoldLockOrRegisterRequest() throws Exception {
        var wire = new Wire();
        var protocol = LengthFieldProtocol.builder(UTF_8, 1)
                .prefix().lengthField(1, java.nio.ByteOrder.BIG_ENDIAN).xorChecksum(false).build();
        try (var client = new InstrumentClientImpl(protocol, ClientConfig.defaults(), () -> wire)) {
            client.connect();
            assertThrows(ProtocolException.class, () -> client.sendAndMatch(PING, ResponseMatcher.any()));
            assertThrows(ProtocolException.class, () -> client.send(PING));
            assertEquals(0, wire.attempts.get());

            // 让另一个调用线程写出，防止可重入锁掩盖上一次发送未释放锁的问题。
            var pool = Executors.newSingleThreadExecutor();
            try {
                pool.submit(() -> client.send(Command.text("A"))).get(2, SECONDS);
                assertTrue(wire.writes.tryAcquire());
                // 再走一次请求路径。残留登记会阻止注册，只有成功登记并写出后才注入响应。
                var reply = pool.submit(() -> client.sendAndMatch(Command.text("B"), ResponseMatcher.any()));
                assertTrue(wire.writes.tryAcquire(2, SECONDS));
                wire.incoming.add("\001B"); // 一字节长度 1，紧跟正文 B
                assertEquals("B", reply.get(2, SECONDS).text());
                assertEquals(2, client.getSendCount());
            } finally {
                pool.shutdownNow();
            }
        }
    }
}
