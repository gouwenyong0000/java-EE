package com.example.v2.engine;

import com.example.v2.api.ResponseMatcher;
import com.example.v2.config.ClientConfig;
import com.example.v2.exception.ConnectionException;
import com.example.v2.model.Command;
import com.example.v2.protocol.DelimiterProtocol;
import com.example.v2.protocol.LengthFieldProtocol;
import com.example.v2.protocol.Protocol;
import com.example.v2.protocol.FrameDecoder;
import com.example.v2.protocol.CommandEncoder;
import com.example.v2.protocol.ProtocolException;
import com.example.v2.transport.Connection;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(8)
class ClientConcurrencyTest {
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

    private DefaultInstrumentClient client(Wire wire) {
        return new DefaultInstrumentClient(DelimiterProtocol.lf(UTF_8),
                ClientConfig.defaults(), () -> wire);
    }

    /** 验证线程已经进入锁等待。用截止时间防止发送逻辑提前返回时测试一直空等。 */
    private static void awaitQueued(Thread sender) throws InterruptedException {
        long deadline = System.nanoTime() + SECONDS.toNanos(2);
        while (sender.getState() != Thread.State.WAITING && sender.getState() != Thread.State.BLOCKED) {
            if (!sender.isAlive() || System.nanoTime() >= deadline) fail("发送者未进入锁等待");
            Thread.sleep(1);
        }
    }

    @ParameterizedTest(name = "等待另一线程建连时取消，握手完成前就应退出，等待应答 = {0}")
    @ValueSource(booleans = {false, true})
    void interruptWhileQueuedForConnect(boolean query) throws Exception {
        var connecting = new CountDownLatch(1);
        var finish = new CompletableFuture<Void>();
        var wire = new Wire() {
            @Override public void connect() {
                connecting.countDown();
                finish.orTimeout(5, SECONDS).join();
            }
        };
        try (var client = client(wire)) {
            var handshake = CompletableFuture.runAsync(client::connect);
            var cancelled = new FutureTask<>(() -> {
                var failure = assertThrows(ConnectionException.class, () -> {
                    if (query) client.sendAndMatch(PING, ResponseMatcher.any());
                    else client.send(PING);
                });
                assertInstanceOf(InterruptedException.class, failure.getCause());
                return Thread.currentThread().isInterrupted();
            });
            Thread sender = new Thread(cancelled);
            try {
                assertTrue(connecting.await(2, SECONDS));
                sender.start();
                // 握手停在传输层，发送者必须先进入锁等待，避免只测到进入方法前的中断。
                awaitQueued(sender);
                sender.interrupt();
                assertTrue(cancelled.get(1, SECONDS), "调用方应保留中断标记");
            } finally {
                finish.complete(null);
                sender.join(2000);
            }
            handshake.get(2, SECONDS);
            assertEquals(0, wire.attempts.get());
            assertEquals(0, client.getSendCount());
            client.send(PING);
            assertEquals(1, wire.attempts.get(), "取消排队不能破坏其他线程建立的连接");
        }
    }

    @Test
    @DisplayName("主动断开并重连后，正在编码和排队的旧命令都不能借用新连接")
    void queuedCommandsCannotCrossDisconnect() throws Exception {
        var old = new Wire();
        var fresh = new Wire();
        var transports = new ConcurrentLinkedQueue<>(java.util.List.of(old, fresh));
        var encoding = new CountDownLatch(1);
        var resume = new CompletableFuture<Void>();
        var line = DelimiterProtocol.lf(UTF_8);
        var protocol = new Protocol() {
            public FrameDecoder newDecoder() { return line.newDecoder(); }
            public CommandEncoder newEncoder() {
                return command -> {
                    encoding.countDown();
                    resume.orTimeout(5, SECONDS).join();
                    return line.newEncoder().encode(command);
                };
            }
        };
        try (var client = new DefaultInstrumentClient(protocol, ClientConfig.defaults(), transports::remove)) {
            client.connect();
            var first = CompletableFuture.supplyAsync(() -> client.sendAndMatch(PING, ResponseMatcher.any()));
            var queued = new FutureTask<Void>(() -> client.send(Command.text("OLD")), null);
            Thread sender = new Thread(queued);
            try {
                // 第一条持有发送锁但尚未登记请求。第二条排在发送锁上，两者均已记录旧会话代次。
                assertTrue(encoding.await(2, SECONDS));
                sender.start();
                awaitQueued(sender);
                client.disconnect();
                client.connect();
            } finally {
                resume.complete(null);
            }
            for (var task : java.util.List.<Future<?>>of(first, queued)) {
                var error = assertThrows(ExecutionException.class, () -> task.get(2, SECONDS));
                assertInstanceOf(ConnectionException.class, error.getCause());
            }
            assertFalse(old.isConnected());
            assertEquals(0, old.attempts.get());
            assertEquals(0, fresh.attempts.get());
            client.send(Command.text("NEW"));
            assertEquals(1, fresh.attempts.get());
            assertEquals(1, client.getSendCount());
        }
    }

    @Test
    @DisplayName("编码完成前收到中断，不能继续写出，后续请求仍能登记")
    void interruptDuringEncoding() throws Exception {
        var wire = new Wire();
        var line = DelimiterProtocol.lf(UTF_8);
        var protocol = new Protocol() {
            public FrameDecoder newDecoder() { return line.newDecoder(); }
            public CommandEncoder newEncoder() {
                return command -> {
                    if (command == PING) Thread.currentThread().interrupt();
                    return line.newEncoder().encode(command);
                };
            }
        };
        try (var client = new DefaultInstrumentClient(protocol, ClientConfig.defaults(), () -> wire)) {
            client.connect();
            var interrupted = new FutureTask<>(() -> {
                assertThrows(ConnectionException.class, () -> client.sendAndMatch(PING, ResponseMatcher.any()));
                return Thread.currentThread().isInterrupted();
            });
            new Thread(interrupted).start();
            assertTrue(interrupted.get(2, SECONDS));
            assertEquals(0, wire.attempts.get());
            assertTrue(client.isConnected());
            var next = CompletableFuture.supplyAsync(() -> client.sendAndRegex("NEXT", "OK"));
            assertTrue(wire.writes.tryAcquire(2, SECONDS));
            wire.incoming.add("OK\n");
            assertEquals("OK", next.get(2, SECONDS).text());
        }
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
    @DisplayName("两段数据之间出现一次读超时，保留半帧并继续等待同一请求")
    void readTimeoutPreservesPartialFrame() throws Exception {
        var wire = new Wire() {
            int readsStarted;
            @Override public int read(byte[] data) throws IOException {
                if (++readsStarted == 2) throw new java.net.SocketTimeoutException("空闲读超时");
                return super.read(data);
            }
        };
        try (var client = client(wire)) {
            client.connect();
            var reply = CompletableFuture.supplyAsync(() -> client.sendAndRegex("PING", "PONG"));
            assertTrue(wire.writes.tryAcquire(2, SECONDS));
            wire.incoming.add("PO");
            wire.incoming.add("NG\n");
            assertEquals("PONG", reply.get(2, SECONDS).text());
            assertTrue(client.isConnected());
            assertEquals(1, wire.attempts.get());
            assertEquals(0, client.blockingDataListener().size());
        }
    }

    @Test
    @DisplayName("阻塞传输异常返回零字节，接收循环立即退出并唤醒请求，避免空转")
    void zeroByteReadFailsPendingRequest() throws Exception {
        var wire = new Wire() {
            int readsStarted;
            @Override public int read(byte[] data) throws IOException {
                if (++readsStarted > 1) throw new AssertionError("零字节后仍在重复读取");
                super.read(data);
                return 0;
            }
        };
        try (var client = client(wire)) {
            client.connect();
            var reply = CompletableFuture.supplyAsync(() -> client.sendAndMatch(PING, ResponseMatcher.any()));
            assertTrue(wire.writes.tryAcquire(2, SECONDS));
            wire.incoming.add("触发零字节读取");
            var failure = assertThrows(ExecutionException.class, () -> reply.get(2, SECONDS));
            var cause = assertInstanceOf(ConnectionException.class, failure.getCause());
            assertInstanceOf(IOException.class, cause.getCause());
            assertTrue(wire.closed.await(2, SECONDS));
            assertFalse(client.isConnected());
            assertEquals(1, wire.readsStarted);
        }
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
        try (var client = new DefaultInstrumentClient(DelimiterProtocol.lf(UTF_8), config, transports::remove)) {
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
        try (var dispatcher = new ResponseRouter(2)) {
            var requests = new PendingRequests();
            var first = requests.register(ResponseMatcher.any());
            var next = first.future().thenApply(r -> requests.register(ResponseMatcher.any()));
            var batch = requests.snapshot();
            var frames = DelimiterProtocol.lf(UTF_8).newDecoder().decode("A\nB\n".getBytes(UTF_8), 0, 4);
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
        try (var client = new DefaultInstrumentClient(DelimiterProtocol.lf(UTF_8),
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
        var client = new DefaultInstrumentClient(DelimiterProtocol.lf(UTF_8), config, Wire::new);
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
        try (var client = new DefaultInstrumentClient(DelimiterProtocol.lf(UTF_8),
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
        try (var client = new DefaultInstrumentClient(protocol, ClientConfig.defaults(), () -> wire)) {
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

    @Test
    @DisplayName("取消已阻塞的异步写入时，关闭对应连接，不等待写入时限")
    void cancelBlockedAsyncWrite() throws Exception {
        var wire = new Wire() {
            @Override public void write(byte[] data) throws IOException {
                super.write(data);
                // 模拟普通 Socket 阻塞写。单独中断线程不能替代 close。
                var end = System.nanoTime() + SECONDS.toNanos(4);
                while (closed.getCount() != 0 && System.nanoTime() < end) {
                    try { closed.await(100, TimeUnit.MILLISECONDS); }
                    catch (InterruptedException ignored) { }
                }
                throw new IOException("write closed");
            }
        };
        try (var client = client(wire)) {
            client.connect();
            var future = client.sendAsync(PING, ResponseMatcher.any(),
                    new com.example.v2.model.RequestOptions(Duration.ofSeconds(5), false, 0));
            assertTrue(wire.writes.tryAcquire(2, SECONDS));
            assertTrue(future.cancel(true));
            assertTrue(wire.closed.await(1, SECONDS));
            assertFalse(client.isConnected());
            assertEquals(0, client.getSendCount());
        }
    }

    @Test
    void foregroundTakeoverDoesNotConsumeBackgroundRecoveryBudget() throws Exception {
        var config = ClientConfig.builder().autoReconnect(true).maxReconnectAttempts(1)
                .reconnectInterval(Duration.ofSeconds(1)).build();
        var first = new Wire();
        var second = new Wire();
        var third = new Wire();
        var wires = new ArrayBlockingQueue<Wire>(3);
        wires.add(first);
        wires.add(second);
        wires.add(third);
        var scheduled = new CountDownLatch(1);
        try (var client = new DefaultInstrumentClient(DelimiterProtocol.lf(UTF_8), config, wires::remove)) {
            client.addConnectionListener(state -> {
                if (state == com.example.v2.model.ConnectionState.RECONNECTING) scheduled.countDown();
            });
            client.connect();
            first.incoming.add("");
            assertTrue(scheduled.await(2, SECONDS));
            // 前台立即接管，第二条连接也随即断开。仍应有一次后台恢复机会。
            client.send(PING);
            assertEquals(1, second.attempts.get());
            second.incoming.add("");
            assertTrue(third.reads.tryAcquire(3, SECONDS));
            assertEquals(3, client.metrics().connectAttempts());
            assertEquals(2, client.metrics().reconnects());
            assertTrue(client.isConnected());
        }
    }

    @Test
    void failedConnectAttemptsReleaseEveryTransport() {
        var config = ClientConfig.builder().maxReconnectAttempts(1).reconnectInterval(Duration.ZERO).build();
        var closeCount = new AtomicInteger();
        try (var client = new DefaultInstrumentClient(DelimiterProtocol.lf(UTF_8), config, () -> new Wire() {
            @Override public void connect() { throw new ConnectionException("offline"); }
            @Override public void close() { super.close(); closeCount.incrementAndGet(); }
        })) {
            assertThrows(ConnectionException.class, client::connect);
            assertEquals(2, client.metrics().connectAttempts());
            assertEquals(2, client.metrics().connectFailures());
            assertEquals(2, closeCount.get());
            assertFalse(client.isConnected());
        }
    }
}
