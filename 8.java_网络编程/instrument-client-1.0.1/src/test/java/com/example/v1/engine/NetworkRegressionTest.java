package com.example.v1.engine;

import com.example.v1.model.Command;
import com.example.v1.model.Response;
import com.example.v1.protocol.LengthFieldProtocol;
import com.example.v1.protocol.LineProtocol;
import com.example.v1.protocol.Protocol;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.function.BooleanSupplier;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 直接控制模拟仪器的每一次读写。用实际收到命令、回调或 EOF 作为同步信号，
 * 使延迟响应、半帧和关连接的先后顺序明确可见。
 */
@Timeout(12)
class NetworkRegressionTest {
    private static final Duration LIMIT = Duration.ofSeconds(3);
    // 模拟业务线程并发调用。测试线程扮演仪器，独立控制命令到达、回复和断开的时序。
    private final ExecutorService callerExecutor = Executors.newCachedThreadPool();
    private final LineProtocol protocol = new LineProtocol();
    private ServerSocket server;
    private SocketClientITFImpl client;
    private Socket peer;

    @BeforeEach
    void connect() throws IOException {
        server = new ServerSocket();
        server.bind(new InetSocketAddress("127.0.0.1", 0));
        server.setSoTimeout(3000);
        client = new SocketClientITFImpl(SocketClientConfig.defaults("127.0.0.1", server.getLocalPort()), protocol);
        client.init();
        client.connect();
        accept();
    }

    private void accept() throws IOException {
        peer = server.accept();
        peer.setSoTimeout(3000);
    }

    @AfterEach
    void close() throws IOException {
        if (client != null) client.disconnect();
        callerExecutor.shutdownNow();
        if (peer != null) peer.close();
        if (server != null) server.close();
    }

    private void write(String data) throws IOException {
        peer.getOutputStream().write(data.getBytes(StandardCharsets.UTF_8));
        peer.getOutputStream().flush();
    }

    private String readCommand() throws IOException {
        var bytes = new ByteArrayOutputStream();
        while (true) {
            int b = peer.getInputStream().read();
            if (b < 0) throw new EOFException("命令未写完就断开了连接");
            bytes.write(b);
            if (b == '\n') return bytes.toString(StandardCharsets.UTF_8);
        }
    }

    private Future<Response> send(String command) {
        return callerExecutor.submit(() -> client.sendAndRegex(command, ".*", LIMIT));
    }

    private static void await(BooleanSupplier ready) throws InterruptedException {
        long end = System.nanoTime() + LIMIT.toNanos();
        while (!ready.getAsBoolean() && System.nanoTime() < end) Thread.sleep(5);
        assertTrue(ready.getAsBoolean(), "等待状态变化超时");
    }

    private static SocketClientException failure(Future<?> future) {
        var error = assertThrows(ExecutionException.class, () -> future.get(2, SECONDS));
        return assertInstanceOf(SocketClientException.class, error.getCause());
    }

    // 仅测试中访问底层连接以构造客户端单方向故障，业务接口无需暴露 Socket 或输出流。
    private Object currentSession() throws ReflectiveOperationException {
        var field = SocketClientITFImpl.class.getDeclaredField("session");
        field.setAccessible(true);
        return field.get(client);
    }

    @Test
    @DisplayName("本地输出半关闭后，在写入前换连接，原连接不发送命令")
    void reconnectBeforeWritingToHalfClosedSocket() throws Exception {
        Object session = currentSession();
        var field = session.getClass().getDeclaredField("socket");
        field.setAccessible(true);
        Socket socket = (Socket) field.get(session);
        socket.shutdownOutput();
        assertTrue(socket.isConnected(), "单看 isConnected 仍会误认为可用");
        assertFalse(client.isConnected());
        assertEquals(-1, peer.getInputStream().read());

        Future<Response> waiting = send("PING");
        try (Socket old = peer) {
            accept();
            assertTrue(socket.isClosed());
            assertEquals("PING\r\n", readCommand());
            write("PONG\r\n");
            assertEquals("PONG\r\n", waiting.get(2, SECONDS).text());
            assertEquals(1, client.getSendCount());
        }
    }

    @Test
    @DisplayName("命令写入缓冲区后 flush 失败，默认重连并重新发送完整命令")
    void retryAfterFlushFailure() throws Exception {
        Object session = currentSession();
        var field = session.getClass().getDeclaredField("output");
        field.setAccessible(true);
        // 短命令可以正常写入内存缓冲区，刷新到底层已关闭的流时才抛 IOException。
        var closed = OutputStream.nullOutputStream();
        closed.close();
        field.set(session, new BufferedOutputStream(closed));

        Future<Response> waiting = send("QUERY");
        assertEquals(-1, peer.getInputStream().read());
        peer.close();
        accept();
        assertEquals("QUERY\r\n", readCommand());
        write("VALUE\r\n");
        assertEquals("VALUE\r\n", waiting.get(2, SECONDS).text());
        assertEquals(1, client.getSendCount(), "刷新失败的尝试不计入成功发送次数");
    }

    @ParameterizedTest(name = "对端已收到命令后 flush 失败，允许重发 = {0}")
    @ValueSource(booleans = {false, true})
    void flushFailureAfterPeerReceivedCommand(boolean retry) throws Exception {
        if (!retry) {
            client.close();
            peer.close();
            var config = new SocketClientConfig("127.0.0.1", server.getLocalPort(), LIMIT, LIMIT,
                    Duration.ZERO, Duration.ZERO, 0, false);
            client = new SocketClientITFImpl(config, protocol);
            client.init();
            client.connect();
            accept();
        }
        Object session = currentSession();
        var field = session.getClass().getDeclaredField("output");
        field.setAccessible(true);
        var received = new CountDownLatch(1);
        field.set(session, new FilterOutputStream((OutputStream) field.get(session)) {
            @Override public void flush() throws IOException {
                super.flush();
                try {
                    if (!received.await(3, SECONDS)) throw new AssertionError("仪器未收到首条命令");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
                throw new IOException("模拟命令送达后本地刷新失败");
            }
        });
        Future<Response> request = send("ACT");
        try {
            assertEquals("ACT\r\n", readCommand());
        } finally {
            received.countDown();
        }
        assertEquals(-1, peer.getInputStream().read());
        if (!retry) {
            assertInstanceOf(IOException.class, failure(request).getCause());
            assertFalse(client.isConnected());
            assertEquals(0, client.getSendCount());
            return;
        }
        peer.close();
        accept();
        assertEquals("ACT\r\n", readCommand(), "启用重发时设备可能收到两次同一命令");
        write("OK\r\n");
        assertEquals("OK\r\n", request.get(2, SECONDS).text());
        assertEquals(1, client.getSendCount(), "本地成功刷新一次不能证明设备只执行一次");
    }

    @Test
    @DisplayName("第二条命令发出后首条应答重复到达，按序号过滤并保留监听顺序")
    void lateDuplicateDoesNotMatchNextSequence() throws Exception {
        var first = callerExecutor.submit(() -> client.sendAndRegex("Q1", "1:.*", LIMIT));
        assertEquals("Q1\r\n", readCommand());
        write("1:OK\r\n");
        assertEquals("1:OK\r\n", first.get(2, SECONDS).text());

        var second = callerExecutor.submit(() -> client.sendAndRegex("Q2", "2:.*", LIMIT));
        assertEquals("Q2\r\n", readCommand());
        write("1:OK\r\nALARM\r\n2:OK\r\n");
        var response = second.get(2, SECONDS);
        assertFalse(response.isPartial());
        assertEquals("2:OK\r\n", response.text());
        for (String expected : List.of("1:OK", "1:OK", "ALARM", "2:OK")) {
            assertEquals(expected + "\r\n", client.blockingListener().poll(LIMIT).text());
        }
    }

    @Test
    @DisplayName("重复建连和关闭，每轮都由对端确认 EOF，回调线程退出且旧队列失效")
    void repeatedCloseReleasesSessionResources() throws Exception {
        var callbacks = new java.util.concurrent.LinkedBlockingQueue<Thread>();
        client.addListener(frame -> callbacks.add(Thread.currentThread()));
        for (int round = 0; round < 20; round++) {
            if (round > 0) {
                peer.close();
                client.init();
                client.connect();
                accept();
            }
            var reader = client.blockingListener();
            var result = send("Q" + round);
            assertEquals("Q" + round + "\r\n", readCommand());
            write("R" + round + "\r\n");
            assertEquals("R" + round + "\r\n", result.get(2, SECONDS).text());
            Thread listener = callbacks.poll(2, SECONDS);
            assertNotNull(listener);
            client.close();
            assertEquals(-1, peer.getInputStream().read());
            listener.join(2000);
            assertFalse(listener.isAlive());
            assertThrows(SocketClientException.class, () -> reader.poll(Duration.ZERO));
        }
    }

    @Test
    @DisplayName("一个汉字拆成两次读取，后续粘连多帧，按完整文本匹配并保留原始字节")
    void splitUtf8AndStickyFrames() throws Exception {
        var waiting = callerExecutor.submit(() -> client.sendAndRegex("MEAS?", "电压=\\d+\\r\\n", LIMIT));
        assertEquals("MEAS?\r\n", readCommand());
        byte[] data = "电压=12\r\nEVENT\r\n".getBytes(StandardCharsets.UTF_8);
        peer.getOutputStream().write(data, 0, 1);
        await(protocol::hasPartialFrame);
        assertFalse(waiting.isDone());
        peer.getOutputStream().write(data, 1, data.length - 1);
        Response result = waiting.get(2, SECONDS);
        assertFalse(result.isPartial());
        assertEquals("电压=12\r\n", result.text());
        assertArrayEquals("电压=12".getBytes(StandardCharsets.UTF_8), result.body());
        var listener = client.blockingListener();
        assertArrayEquals(result.bytes(), listener.poll(LIMIT).bytes());
        assertEquals("EVENT\r\n", listener.poll(LIMIT).text());

        // 上一批中的额外帧可能已发出应答信号。下一次发送必须清理旧信号和候选帧。
        var next = send("NEXT");
        assertEquals("NEXT\r\n", readCommand());
        write("NEXT-OK\r\n");
        assertEquals("NEXT-OK\r\n", next.get(2, SECONDS).text());
    }

    @Test
    @DisplayName("首次发送之前即可接收推送并识别远端关闭")
    void pushAndEofBeforeFirstCommand() throws Exception {
        var callback = new CountDownLatch(1);
        client.addListener(frame -> callback.countDown());
        write("BOOT\r\n");
        assertEquals("BOOT\r\n", client.blockingListener().poll(LIMIT).text());
        assertTrue(callback.await(2, SECONDS));
        assertEquals(0, client.getSendCount());

        peer.close();
        await(() -> !client.isConnected());
        Future<Response> ping = send("PING");
        accept();
        assertEquals("PING\r\n", readCommand());
        write("PONG\r\n");
        assertEquals("PONG\r\n", ping.get(2, SECONDS).text());
    }

    @Test
    @DisplayName("新命令保留未读推送，历史半帧只交给监听器")
    void preservePushAndPartialFrameAcrossRequests() throws Exception {
        var queue = client.blockingListener();
        write("EVENT\r\nOLD");
        await(protocol::hasPartialFrame);
        Future<Response> ping = send("PING");
        assertEquals("PING\r\n", readCommand());
        write("-EVENT\r\nPONG\r\n");

        assertEquals("PONG\r\n", ping.get(2, SECONDS).text());
        assertEquals("EVENT\r\n", queue.poll(LIMIT).text());
        assertEquals("OLD-EVENT\r\n", queue.poll(LIMIT).text());
        assertEquals("PONG\r\n", queue.poll(LIMIT).text());
    }

    @Test
    @DisplayName("A 超时后关闭旧连接，B 只接收新连接的应答")
    void timeoutIsolatesLateResponse() throws Exception {
        var first = callerExecutor.submit(() -> client.sendAndRegex("A", ".*", Duration.ofMillis(350)));
        assertEquals("A\r\n", readCommand());
        assertTrue(failure(first).getMessage().contains("not matched"));
        assertFalse(client.isConnected());
        assertEquals(-1, peer.getInputStream().read(), "旧 TCP 连接应已结束");

        try (Socket oldPeer = peer) {
            Future<Response> next = send("B");
            accept();
            assertEquals("B\r\n", readCommand());
            try {
                oldPeer.getOutputStream().write("A-LATE\r\n".getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // 有些系统在对端关闭后直接拒绝写入。
            }
            write("B-OK\r\n");
            assertEquals("B-OK\r\n", next.get(2, SECONDS).text());
            assertEquals(2, client.getSendCount());
        }
    }

    @Test
    @DisplayName("中断等待会保留线程中断标志并隔离旧连接")
    void interruptedRequestClosesSocket() throws Exception {
        var result = new FutureTask<Boolean>(() -> {
            assertThrows(SocketClientException.class, () -> client.sendAndRegex("A", ".*", LIMIT));
            return Thread.currentThread().isInterrupted();
        });
        Thread sender = new Thread(result);
        sender.start();
        assertEquals("A\r\n", readCommand());
        sender.interrupt();
        assertTrue(result.get(2, SECONDS));
        assertEquals(-1, peer.getInputStream().read());
        assertFalse(client.isConnected());
    }

    @Test
    @DisplayName("等待应答时收到 EOF，立即通知调用方，不能自动重复执行")
    void eofWakesSenderWithoutReplay() throws Exception {
        var waiting = callerExecutor.submit(() -> client.sendAndRegex("START", "OK.*", Duration.ofSeconds(30)));
        assertEquals("START\r\n", readCommand());
        peer.shutdownOutput();
        assertInstanceOf(EOFException.class, failure(waiting).getCause());
        assertFalse(client.isConnected());
        assertEquals(1, client.getSendCount());
    }

    @Test
    @DisplayName("无终止符的超长文本立即通知调用方，保留协议异常")
    void decodeFailureWakesSender() throws Exception {
        var waiting = callerExecutor.submit(() -> client.sendAndRegex("READ", ".*", Duration.ofSeconds(30)));
        assertEquals("READ\r\n", readCommand());
        peer.getOutputStream().write(new byte[1024 * 1024]);
        assertInstanceOf(IllegalArgumentException.class, failure(waiting).getCause());
        assertFalse(client.isConnected());
    }

    @Test
    @DisplayName("慢回调不阻塞后续请求，回调仍按收包顺序执行")
    void slowCallbackDoesNotBlockReceive() throws Exception {
        var started = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        client.addListener(frame -> {
            if (frame.text().startsWith("PONG")) {
                finished.countDown();
                return;
            }
            started.countDown();
            try {
                resume.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        write("PUSH\r\n");
        try {
            assertTrue(started.await(2, SECONDS));
            Future<Response> waiting = send("PING");
            assertEquals("PING\r\n", readCommand());
            write("PONG\r\n");
            assertEquals("PONG\r\n", waiting.get(2, SECONDS).text());
            assertEquals(1, finished.getCount());
        } finally {
            resume.countDown();
        }
        assertTrue(finished.await(2, SECONDS));
    }

    @Test
    @DisplayName("匹配器阻塞时仍可接收下一帧，已拒绝的帧只匹配一次")
    void matcherRunsOutsideReceiveLock() throws Exception {
        var started = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var seen = new ArrayList<String>();
        var result = callerExecutor.submit(() -> client.sendAndMatch(Command.of("READ"), frame -> {
            seen.add(frame.text());
            if (frame.text().startsWith("OK")) return true;
            started.countDown();
            try {
                resume.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return false;
        }, LIMIT));
        assertEquals("READ\r\n", readCommand());
        try {
            write("NO\r\n");
            assertTrue(started.await(2, SECONDS));
            write("OK\r\n");
            assertEquals("NO\r\n", client.blockingListener().poll(LIMIT).text());
            assertEquals("OK\r\n", client.blockingListener().poll(LIMIT).text());
        } finally {
            resume.countDown();
        }
        assertEquals("OK\r\n", result.get(2, SECONDS).text());
        assertEquals(List.of("NO\r\n", "OK\r\n"), seen);
    }

    @Test
    @DisplayName("主动关闭取消同步请求和阻塞监听，旧监听器不能消费新会话数据")
    void disconnectCancelsWaitsAndInvalidatesListener() throws Exception {
        var old = client.blockingListener();
        var listener = callerExecutor.submit(old::take);
        Future<Response> pending = send("A");
        assertEquals("A\r\n", readCommand());
        client.disconnect();
        client.init();
        client.connect();
        peer.close();
        accept();
        failure(listener);
        failure(pending);
        assertThrows(SocketClientException.class, old::take);
        write("NEW\r\n");
        assertEquals("NEW\r\n", client.blockingListener().poll(LIMIT).text());
    }

    @Test
    @DisplayName("等待发送许可时中断，不能写出排队命令或释放正在使用的许可")
    void interruptQueuedSender() throws Exception {
        var first = send("FIRST");
        assertEquals("FIRST\r\n", readCommand());
        var queued = new FutureTask<>(() -> {
            var error = assertThrows(SocketClientException.class, () -> client.sendAndRegex("CANCEL", ".*", LIMIT));
            assertInstanceOf(InterruptedException.class, error.getCause());
            return Thread.currentThread().isInterrupted();
        });
        Thread sender = new Thread(queued);
        sender.start();
        await(() -> sender.getState() == Thread.State.TIMED_WAITING);
        sender.interrupt();
        assertTrue(queued.get(2, SECONDS));
        assertEquals(1, client.getSendCount());
        write("OK\r\n");
        assertEquals("OK\r\n", first.get(2, SECONDS).text());
        var next = send("NEXT");
        assertEquals("NEXT\r\n", readCommand());
        write("DONE\r\n");
        assertEquals("DONE\r\n", next.get(2, SECONDS).text());
        assertEquals(2, client.getSendCount());
    }

    @Test
    @DisplayName("多个调用线程共享一个客户端，命令与返回值逐一对应")
    void concurrentCallersAreSerialized() throws Exception {
        var requests = new ArrayList<Future<Response>>();
        int count = Integer.getInteger("v1.callers", 12);
        assertTrue(count > 0 && count <= 64);
        for (int i = 0; i < count; i++) requests.add(send("Q" + i));
        for (int i = 0; i < requests.size(); i++) write("REPLY-" + readCommand());
        for (int i = 0; i < requests.size(); i++) {
            assertEquals("REPLY-Q" + i + "\r\n", requests.get(i).get(2, SECONDS).text());
        }
        assertEquals(count, client.getSendCount());
        client.resetSendCount();
        assertEquals(0, client.getSendCount());
    }

    @Test
    @DisplayName("主动断开后，排队的旧请求会被取消，即使立即重新初始化也不会写入新连接")
    void queuedRequestCannotCrossSessions() throws Exception {
        var matching = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        Future<Response> first = callerExecutor.submit(() -> client.sendAndMatch(Command.of("A"), frame -> {
            matching.countDown();
            try {
                resume.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return true;
        }, LIMIT));
        try {
            assertEquals("A\r\n", readCommand());
            write("OK\r\n");
            assertTrue(matching.await(2, SECONDS));

            var queued = new FutureTask<>(() -> client.sendAndRegex("OLD", ".*", LIMIT));
            Thread sender = new Thread(queued);
            sender.start();
            await(() -> sender.getState() == Thread.State.TIMED_WAITING);
            client.disconnect();
            client.init();
            failure(queued);

            peer.close();
            var fresh = send("NEW");
            accept();
            assertEquals("NEW\r\n", readCommand());
            write("NEW-OK\r\n");
            assertEquals("NEW-OK\r\n", fresh.get(2, SECONDS).text());
        } finally {
            resume.countDown();
        }
        failure(first);
    }

    @Test
    @DisplayName("自定义匹配器抛错后释放发送权，下一条命令使用新连接")
    void matcherFailureReleasesSender() throws Exception {
        var failed = callerExecutor.submit(() -> client.sendAndMatch(Command.of("A"), frame -> {
            // 同一线程尚未归还发送权，递归发送应立即拒绝，不能等自己释放占用。
            assertThrows(IllegalStateException.class, () -> client.sendAndRegex("NESTED", ".*", LIMIT));
            throw new IllegalArgumentException("bad matcher");
        }, LIMIT));
        assertEquals("A\r\n", readCommand());
        write("OK\r\n");
        var error = assertThrows(ExecutionException.class, () -> failed.get(2, SECONDS));
        assertInstanceOf(IllegalArgumentException.class, error.getCause());
        assertFalse(client.isConnected());
        peer.close();

        Future<Response> next = send("B");
        accept();
        assertEquals("B\r\n", readCommand());
        write("REPLY-B\r\n");
        assertEquals("REPLY-B\r\n", next.get(2, SECONDS).text());
    }

    @Test
    @DisplayName("超时保留未匹配帧和末尾半帧，排除上次推送并隔离迟到应答")
    void partialResponseBelongsToOneRequest() throws Exception {
        write("OLD");
        await(protocol::hasPartialFrame);
        var waiting = callerExecutor.submit(() -> client.sendAndRegex("READ", "OK.*", Duration.ofMillis(600)));
        assertEquals("READ\r\n", readCommand());
        write("-EVENT\r\nA\r\nB\r\nPA");
        await(() -> Arrays.equals("PA".getBytes(StandardCharsets.UTF_8), protocol.getBufferData()));
        write("RT");

        Response reply = waiting.get(2, SECONDS);
        assertTrue(reply.isPartial());
        assertFalse(reply.isTruncated());
        assertEquals("A\r\nB\r\nPART", reply.text());
        assertArrayEquals(reply.bytes(), reply.body());
        assertEquals("OLD-EVENT\r\n", client.blockingListener().poll(LIMIT).text());
        assertEquals(-1, peer.getInputStream().read());
        peer.close();

        var next = send("NEXT");
        accept();
        assertEquals("NEXT\r\n", readCommand());
        write("OK\r\n");
        Response complete = next.get(2, SECONDS);
        assertFalse(complete.isPartial());
        assertEquals("OK\r\n", complete.text());
    }

    @Test
    @DisplayName("匹配器尚未返回时到期，主动关闭连接并保留正在匹配的帧、排队帧和半帧")
    void deadlineWhileMatching() throws Exception {
        var started = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var waiting = callerExecutor.submit(() -> client.sendAndMatch(Command.of("Q"), frame -> {
            started.countDown();
            try {
                return resume.await(5, SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }, Duration.ofSeconds(1)));

        try {
            assertEquals("Q\r\n", readCommand());
            write("FIRST\r\n");
            assertTrue(started.await(2, SECONDS));
            write("SECOND\r\nTAIL");
            // 匹配器仍在等待。只有独立于发送线程的定时任务能在此时关闭连接。
            assertEquals(-1, peer.getInputStream().read());
            assertFalse(client.isConnected());
        } finally {
            resume.countDown();
        }
        Response reply = waiting.get(2, SECONDS);
        assertTrue(reply.isPartial(), "截止后匹配器即使返回 true，也不能当作成功的应答");
        assertEquals("FIRST\r\nSECOND\r\nTAIL", reply.text());
    }

    private void reconnectWith(Protocol selected) throws IOException {
        client.close();
        peer.close();
        client = new SocketClientITFImpl(SocketClientConfig.defaults("127.0.0.1", server.getLocalPort()), selected);
        client.init();
        client.connect();
        accept();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2, 6})
    @DisplayName("历史坏帧被丢弃，后续应答无论同批到齐还是跨批补齐都归本次请求")
    void invalidHistoryDoesNotStealReply(int prefixLength) throws Exception {
        var binary = new LengthFieldProtocol();
        reconnectWith(binary);
        var out = peer.getOutputStream();
        out.write(0xAA);
        await(binary::hasPartialFrame);

        var result = callerExecutor.submit(() -> client.sendAndRegex("Q", "OK", Duration.ofSeconds(1)));
        assertArrayEquals(binary.encode(Command.of("Q")), peer.getInputStream().readNBytes(5));
        byte[] ok = binary.encode(Command.of("OK"));
        // 00 00 00 补齐历史零长度帧，校验值应为 AA，实际为 00。
        byte[] batch = new byte[3 + prefixLength];
        System.arraycopy(ok, 0, batch, 3, prefixLength);
        out.write(batch);
        if (prefixLength < ok.length) {
            byte[] prefix = Arrays.copyOf(ok, prefixLength);
            await(() -> Arrays.equals(prefix, binary.getBufferData()));
            out.write(ok, prefixLength, ok.length - prefixLength);
        }
        assertEquals("OK", client.blockingListener().poll(LIMIT).text());
        Response reply = result.get(2, SECONDS);
        assertFalse(reply.isPartial());
        assertArrayEquals(ok, reply.bytes());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("sendAndRegex 按协议字符集写入命令，文本和二进制均能收发 UTF-16LE")
    void regexUsesProtocolCharset(boolean binary) throws Exception {
        var charset = StandardCharsets.UTF_16LE;
        Protocol selected = binary ? new LengthFieldProtocol(charset) : new LineProtocol(charset, "\r\n");
        reconnectWith(selected);
        var result = callerExecutor.submit(() -> client.sendAndRegex("测量?", "成功.*", LIMIT));
        byte[] expected = selected.encode(new Command("测量?".getBytes(charset)));
        assertArrayEquals(expected, peer.getInputStream().readNBytes(expected.length));
        peer.getOutputStream().write(selected.encode(new Command("成功".getBytes(charset))));
        Response reply = result.get(2, SECONDS);
        assertFalse(reply.isPartial());
        assertArrayEquals("成功".getBytes(charset), reply.body());
    }

    @Test
    @DisplayName("二进制超时保留有效完整帧和尾部半帧，已被校验丢弃的帧不进入快照")
    void binaryPartialPreservesWireBytes() throws Exception {
        var binary = new LengthFieldProtocol();
        reconnectWith(binary);

        var waiting = callerExecutor.submit(() -> client.sendAndRegex("Q", "MATCH", Duration.ofMillis(500)));
        byte[] query = binary.encode(Command.of("Q"));
        assertArrayEquals(query, peer.getInputStream().readNBytes(query.length));
        byte[] bad = binary.encode(Command.of("BAD"));
        bad[bad.length - 1] ^= 1;
        byte[] valid = binary.encode(Command.of("NOTE"));
        byte[] tail = Arrays.copyOf(binary.encode(Command.of("INCOMPLETE")), 5);
        var out = peer.getOutputStream();
        out.write(bad);
        out.write(valid);
        out.write(tail);

        var expected = new ByteArrayOutputStream();
        expected.writeBytes(valid);
        expected.writeBytes(tail);
        Response reply = waiting.get(2, SECONDS);
        assertTrue(reply.isPartial());
        assertFalse(reply.isTruncated());
        assertArrayEquals(expected.toByteArray(), reply.bytes());
        byte[] copy = reply.bytes();
        copy[0] = 0;
        assertArrayEquals(expected.toByteArray(), reply.body());
        assertFalse(client.isConnected());
    }

    @Test
    @DisplayName("连续不匹配帧超过 2 MiB 时保留前缀并标记截断")
    void boundedPartialSnapshot() throws Exception {
        var consumed = new Semaphore(0);
        var waiting = callerExecutor.submit(() -> client.sendAndMatch(Command.of("STREAM"), frame -> {
            consumed.release();
            return false;
        }, Duration.ofSeconds(3)));
        assertEquals("STREAM\r\n", readCommand());
        byte[] frame = new byte[64 * 1024];
        frame[frame.length - 2] = '\r';
        frame[frame.length - 1] = '\n';
        for (int i = 0; i < 33; i++) {
            frame[0] = (byte) i;
            peer.getOutputStream().write(frame);
            // 逐帧确认，独立验证超时快照上限，避免触发待匹配队列溢出。
            assertTrue(consumed.tryAcquire(2, SECONDS));
        }
        Response reply = waiting.get(4, SECONDS);
        assertTrue(reply.isPartial());
        assertTrue(reply.isTruncated());
        byte[] kept = reply.bytes();
        assertEquals(2 * 1024 * 1024, kept.length);
        for (int i = 0; i < 32; i++) assertEquals(i, kept[i * frame.length]);
    }

    @Test
    @DisplayName("重复 init 主动关闭旧连接，唤醒旧发送者并清除历史许可")
    void reinitDuringRequest() throws Exception {
        var waiting = send("OLD");
        assertEquals("OLD\r\n", readCommand());
        client.init();
        failure(waiting);
        assertEquals(-1, peer.getInputStream().read());
        peer.close();
        var next = send("NEW");
        accept();
        assertEquals("NEW\r\n", readCommand());
        write("NEW-OK\r\n");
        assertEquals("NEW-OK\r\n", next.get(2, SECONDS).text());
    }
}
