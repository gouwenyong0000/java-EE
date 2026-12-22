package com.example.v1.engine;

import com.example.v1.model.Command;
import com.example.v1.model.Response;
import com.example.v1.protocol.LineProtocol;
import com.example.v1.protocol.Protocol;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeoutException;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(12)
class LifecycleAndLimitsTest {
    private static final String HOST = "127.0.0.1";

    private static ServerSocket listen() throws IOException {
        var server = new ServerSocket();
        server.setReceiveBufferSize(4096);
        server.bind(new InetSocketAddress(HOST, 0));
        server.setSoTimeout(3000);
        return server;
    }

    // 直接发送原始字节，便于制造超过 TCP 发送缓冲区的写入。
    private static class RawProtocol implements Protocol {
        public void clearCache() {}
        public byte[] encode(Command command) { return command.payload(); }
        public List<Response> decode(byte[] data, int offset, int length) { return List.of(); }
        public Charset charset() { return StandardCharsets.UTF_8; }
        public byte[] getBufferData() { return new byte[0]; }
    }

    @Test
    @DisplayName("管理器在握手完成、UUID 尚未登记时关闭，必须取消正在创建的连接")
    void closeDuringRegistration() throws Exception {
        var preparing = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        // 借助协议重置稳定地暂停建连线程，避免用 sleep 猜测注册时机。
        Protocol protocol = new RawProtocol() {
            @Override
            public void clearCache() {
                preparing.countDown();
                try {
                    if (!resume.await(5, SECONDS)) throw new AssertionError("关闭管理器超时");
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            }
        };

        try (var server = listen(); var manager = new SocketConnectionManager()) {
            var create = new FutureTask<>(() -> manager.createConnection(HOST, server.getLocalPort(), protocol));
            new Thread(create).start();
            try (var peer = server.accept()) {
                peer.setSoTimeout(2000);
                try {
                    assertTrue(preparing.await(2, SECONDS));
                    manager.close();
                    assertEquals(-1, peer.getInputStream().read(), "关闭时就要释放尚未登记的 TCP 连接");
                } finally {
                    resume.countDown();
                }
                var failure = assertThrows(ExecutionException.class, () -> create.get(2, SECONDS));
                assertInstanceOf(SocketClientException.class, failure.getCause());
                assertEquals(0, manager.size());
                assertTrue(manager.activeConnections().isEmpty());
            }
        }
    }

    @Test
    @DisplayName("断开能立即唤醒处于长时间退避的连接线程")
    void disconnectCancelsBackoff() throws Exception {
        try (Socket reserved = new Socket()) {
            reserved.bind(new InetSocketAddress(HOST, 0));
            var config = new SocketClientConfig(HOST, reserved.getLocalPort(), Duration.ofMillis(200),
                    Duration.ofSeconds(2), Duration.ZERO, Duration.ofSeconds(30), 3, false);
            try (var client = new SocketClientITFImpl(config, new LineProtocol())) {
                client.init();
                var connect = new FutureTask<>(client::connect, null);
                Thread caller = new Thread(connect);
                caller.start();
                // 重连退避时线程在信号量上限时等待。等到该状态再断开，避免抢在首次建连之前。
                long end = System.nanoTime() + SECONDS.toNanos(4);
                while (caller.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < end) {
                    Thread.sleep(5);
                }
                assertEquals(Thread.State.TIMED_WAITING, caller.getState());
                client.disconnect();
                var failure = assertThrows(ExecutionException.class, () -> connect.get(2, SECONDS));
                assertInstanceOf(SocketClientException.class, failure.getCause());
                assertFalse(client.isConnected());
            }
        }
    }

    @Test
    @DisplayName("读超时为 0 时，空闲推送半帧仍有独立的组装时限")
    void incompleteFrameExpiresEvenWithInfiniteReadTimeout() throws Exception {
        try (var server = listen()) {
            var config = new SocketClientConfig(HOST, server.getLocalPort(), Duration.ofSeconds(2),
                    Duration.ofSeconds(2), Duration.ZERO, Duration.ZERO, 0, false);
            try (var client = new SocketClientITFImpl(config, new LineProtocol(), Duration.ofMillis(250))) {
                client.init();
                client.connect();
                try (var peer = server.accept()) {
                    peer.setSoTimeout(2500);
                    peer.getOutputStream().write("UNFINISHED".getBytes(StandardCharsets.UTF_8));
                    assertEquals(-1, peer.getInputStream().read());
                    assertFalse(client.isConnected());
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("写入中途被对端重置，启用时最多重发一次，禁用时立即失败")
    void resetDuringWrite(boolean retry) throws Exception {
        try (var server = listen()) {
            var config = new SocketClientConfig(HOST, server.getLocalPort(), Duration.ofSeconds(2),
                    Duration.ofSeconds(4), Duration.ZERO, Duration.ZERO, 0, retry);
            try (var client = new SocketClientITFImpl(config, new RawProtocol())) {
                client.init();
                var large = new Command(new byte[8 * 1024 * 1024]);
                var request = new FutureTask<>(() -> client.sendAndMatch(large, frame -> true));
                new Thread(request).start();
                for (int attempt = 0; attempt < (retry ? 2 : 1); attempt++) {
                    // 确认写入已经开始再发送 TCP RST，避免把建连失败当成写失败。
                    try (var peer = server.accept()) {
                        peer.setSoTimeout(2000);
                        peer.setSoLinger(true, 0);
                        assertEquals(0, peer.getInputStream().read());
                    }
                }
                var error = assertThrows(ExecutionException.class, () -> request.get(2, SECONDS));
                var failure = assertInstanceOf(SocketClientException.class, error.getCause());
                assertEquals("send failed", failure.getMessage());
                assertInstanceOf(IOException.class, failure.getCause());
                assertEquals(0, client.getSendCount());
                assertFalse(client.isConnected());
            }
        }
    }

    @Test
    @DisplayName("对端停止读取时，阻塞写入在请求时限到达后取消")
    void writeDeadlineClosesBlockedSocket() throws Exception {
        try (var server = listen();
             var client = new SocketClientITFImpl(SocketClientConfig.defaults(HOST, server.getLocalPort()), new RawProtocol())) {
            client.init();
            client.connect();
            try (var peer = server.accept()) {
                // 不调用 peer.read()，让实际的 sendAndMatch 阻塞在写入阶段。
                var large = new Command(new byte[8 * 1024 * 1024]);
                var failure = assertThrows(SocketClientException.class, () ->
                        client.sendAndMatch(large, r -> true, Duration.ofMillis(300)));
                assertTrue(failure.getMessage().contains("write timed out"), failure::getMessage);
                assertEquals(0, client.getSendCount());
                assertFalse(client.isConnected());
            }
        }
    }

    @Test
    @DisplayName("监听队列按条数淘汰最早的帧，保留顺序")
    void listenerQueueDropsOldest() throws Exception {
        try (var server = listen();
             var client = new SocketClientITFImpl(SocketClientConfig.defaults(HOST, server.getLocalPort()), new LineProtocol())) {
            client.init();
            client.connect();
            try (var peer = server.accept()) {
                var last = new CountDownLatch(1);
                client.addListener(frame -> {
                    if (frame.text().equals("256\r\n")) last.countDown();
                });
                var data = new StringBuilder();
                for (int i = 0; i <= 256; i++) data.append(i).append("\r\n");
                peer.getOutputStream().write(data.toString().getBytes(StandardCharsets.UTF_8));
                assertTrue(last.await(3, SECONDS));

                var queue = client.blockingListener();
                for (int i = 1; i <= 256; i++) {
                    assertEquals(i + "\r\n", queue.poll(Duration.ZERO).text());
                }
                assertThrows(TimeoutException.class, () -> queue.poll(Duration.ZERO));
            }
        }
    }

    @Test
    @DisplayName("按字节容量限制大帧，监听淘汰旧帧，请求溢出显式失败")
    void frameByteLimitAndRequestOverflow() throws Exception {
        try (var server = listen();
             var client = new SocketClientITFImpl(SocketClientConfig.defaults(HOST, server.getLocalPort()), new LineProtocol())) {
            client.init();
            client.connect();
            try (var peer = server.accept()) {
                peer.setSoTimeout(4000);
                // 第一帧进入匹配器后暂停消费，让候选队列和监听队列同时填满。
                var started = new CountDownLatch(1);
                var resume = new CountDownLatch(1);
                var request = new FutureTask<>(() -> client.sendAndMatch(Command.of("READ"), frame -> {
                    started.countDown();
                    try {
                        resume.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return false;
                }, Duration.ofSeconds(8)));
                new Thread(request).start();
                try {
                    byte[] command = "READ\r\n".getBytes(StandardCharsets.UTF_8);
                    assertArrayEquals(command, peer.getInputStream().readNBytes(command.length));
                    var out = peer.getOutputStream();
                    out.write("HOLD\r\n".getBytes(StandardCharsets.UTF_8));
                    assertTrue(started.await(2, SECONDS));

                    byte[] large = new byte[1024 * 1024];
                    large[large.length - 2] = '\r';
                    large[large.length - 1] = '\n';
                    out.write("S\r\n".getBytes(StandardCharsets.UTF_8));
                    out.write(large);
                    out.write(large);
                    assertEquals(-1, peer.getInputStream().read(), "请求队列溢出后应关闭连接");
                    var queue = client.blockingListener();
                    assertEquals(large.length, queue.poll(Duration.ZERO).frameLength());
                    assertEquals(large.length, queue.poll(Duration.ZERO).frameLength());
                    assertThrows(TimeoutException.class, () -> queue.poll(Duration.ZERO));
                } finally {
                    resume.countDown();
                }
                var error = assertThrows(ExecutionException.class, () -> request.get(2, SECONDS));
                assertInstanceOf(SocketClientException.class, error.getCause());
                assertTrue(error.getCause().getMessage().contains("response queue overflow"));
                assertFalse(client.isConnected());
            }
        }
    }

    @Test
    @DisplayName("配置和调用超时都很长且 SO_TIMEOUT 为 0，静默请求仍受硬上限约束")
    void hardDeadlineOnSilentPeer() throws Exception {
        try (var server = listen()) {
            var config = new SocketClientConfig(HOST, server.getLocalPort(), Duration.ofSeconds(2),
                    Duration.ofHours(2), Duration.ZERO, Duration.ZERO, 0, false);
            try (var client = new SocketClientITFImpl(config, new LineProtocol(), Duration.ofMillis(300))) {
                client.init();
                client.connect();
                try (var peer = server.accept()) {
                    peer.setSoTimeout(2000);
                    var waiting = new FutureTask<>(() -> client.sendAndRegex("Q", "OK.*", Duration.ofHours(1)));
                    new Thread(waiting).start();
                    assertArrayEquals("Q\r\n".getBytes(StandardCharsets.UTF_8), peer.getInputStream().readNBytes(3));
                    var error = assertThrows(ExecutionException.class, () -> waiting.get(2, SECONDS));
                    assertInstanceOf(SocketClientException.class, error.getCause());
                    assertInstanceOf(TimeoutException.class, error.getCause().getCause());
                    assertTrue(error.getCause().getMessage().contains("300 ms"));
                    assertEquals(-1, peer.getInputStream().read());
                    assertFalse(client.isConnected());
                }
            }
        }
    }

    @Test
    @DisplayName("接收完整推送和多次分片不能延长请求硬期限，超时返回已有字节")
    void trafficDoesNotExtendDeadline() throws Exception {
        try (var server = listen()) {
            var config = new SocketClientConfig(HOST, server.getLocalPort(), Duration.ofSeconds(2),
                    Duration.ofHours(1), Duration.ZERO, Duration.ZERO, 0, false);
            try (var client = new SocketClientITFImpl(config, new LineProtocol(), Duration.ofMillis(600))) {
                client.init();
                client.connect();
                try (var peer = server.accept()) {
                    peer.setSoTimeout(2000);
                    var waiting = new FutureTask<>(() -> client.sendAndRegex("Q", "OK.*"));
                    new Thread(waiting).start();
                    assertArrayEquals("Q\r\n".getBytes(StandardCharsets.UTF_8), peer.getInputStream().readNBytes(3));
                    var stream = peer.getOutputStream();
                    stream.write("EVENT\r\nPART".getBytes(StandardCharsets.UTF_8));
                    long end = System.nanoTime() + SECONDS.toNanos(2);
                    while (!waiting.isDone() && System.nanoTime() < end) {
                        Thread.sleep(40);
                        try {
                            stream.write('X');
                        } catch (IOException closed) {
                            break;
                        }
                    }
                    Response result = waiting.get(1, SECONDS);
                    assertTrue(result.isPartial());
                    assertTrue(result.text().startsWith("EVENT\r\nPARTX"));
                    assertFalse(client.isConnected());
                }
            }
        }
    }

    @Test
    @DisplayName("只收到半帧时直接返回原始部分数据，不伪造终止符")
    void incompleteReplyAtUserTimeout() throws Exception {
        try (var server = listen();
             var client = new SocketClientITFImpl(SocketClientConfig.defaults(HOST, server.getLocalPort()), new LineProtocol())) {
            client.init();
            client.connect();
            try (var peer = server.accept()) {
                peer.setSoTimeout(2000);
                var waiting = new FutureTask<>(() -> client.sendAndRegex("Q", ".*", Duration.ofMillis(350)));
                new Thread(waiting).start();
                assertArrayEquals("Q\r\n".getBytes(StandardCharsets.UTF_8), peer.getInputStream().readNBytes(3));
                peer.getOutputStream().write("FRAGMENT\r".getBytes(StandardCharsets.UTF_8));
                Response result = waiting.get(2, SECONDS);
                assertTrue(result.isPartial());
                assertFalse(result.isTruncated());
                assertEquals("FRAGMENT\r", result.text());
                assertEquals(-1, peer.getInputStream().read());
            }
        }
    }
}
