package com.example.v1;

import com.example.v1.engine.SocketClientConfig;
import com.example.v1.engine.SocketClientException;
import com.example.v1.engine.SocketClientITFImpl;
import com.example.v1.engine.SocketConnectionManager;
import com.example.v1.model.Command;
import com.example.v1.model.Response;
import com.example.v1.protocol.LengthFieldProtocol;
import com.example.v1.protocol.LineProtocol;
import org.junit.jupiter.api.*;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("SocketClient 集成测试")
class SocketClientTest {

    private static final String HOST = "127.0.0.1";
    private static int linePort;
    private static int binaryPort;
    private static final Duration SHORT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration MED_TIMEOUT = Duration.ofSeconds(5);

    @BeforeAll
    static void startServer() throws Exception {
        linePort = TestServer.startServer(0, false);
        binaryPort = TestServer.startServer(0, true);
    }

    @AfterAll
    static void stopServer() {
        TestServer.shutdownAll();
    }

    private static SocketClientConfig customConfig(
            int maxReconnect, Duration reconnectInterval, Duration responseTimeout) {
        return new SocketClientConfig(
                HOST,
                linePort,
                Duration.ofSeconds(3),
                responseTimeout,
                Duration.ofMillis(500),
                reconnectInterval,
                maxReconnect,
                true);
    }

    /** 收到最后一帧和读到 EOF 是两个独立事件，按状态等待，避免依赖线程调度顺序。 */
    private static void awaitRemoteClose(SocketClientITFImpl client) throws InterruptedException {
        long deadline = System.nanoTime() + SHORT_TIMEOUT.toNanos();
        while (client.isConnected() && System.nanoTime() < deadline) Thread.sleep(5);
        assertFalse(client.isConnected(), "接收线程应识别服务端关闭");
    }

    private static SocketClientConfig unreachableConfig(Socket reserved, int retries) throws Exception {
        // 绑定本机一个未监听的端口，测试结束前保持占用，避免误连其他进程。
        reserved.bind(new InetSocketAddress(HOST, 0));
        return new SocketClientConfig(HOST, reserved.getLocalPort(),
                Duration.ofMillis(200), SHORT_TIMEOUT, Duration.ofMillis(200),
                Duration.ofMillis(300), retries, false);
    }

    // ====================================================================
    //  基本连接测试
    // ====================================================================

    @Nested
    @DisplayName("基本连接测试")
    class ConnectionTests {

        private SocketClientITFImpl client;

        @BeforeEach
        void setUp() {
            client = new SocketClientITFImpl(SocketClientConfig.defaults(HOST, linePort), new LineProtocol());
        }

        @AfterEach
        void tearDown() {
            if (client != null) client.disconnect();
        }

        @Test
        @DisplayName("init → connect → isConnected → disconnect → !isConnected")
        void testLifecycle() {
            client.init();
            client.connect();
            assertTrue(client.isConnected());

            client.disconnect();
            assertFalse(client.isConnected());
        }

        @Test
        @DisplayName("多次 init 先关闭旧会话，重新建连后可正常收发")
        void testInitClosesOldSession() {
            client.init();
            client.connect();
            var previous = client.blockingListener();

            client.init();
            assertFalse(client.isConnected());
            assertThrows(SocketClientException.class, previous::take);
            client.connect();
            assertEquals("PONG\r\n", client.sendAndRegex("PING", "PONG.*", SHORT_TIMEOUT).text());
        }

        @Test
        @DisplayName("disconnect 后可重新 init + connect 恢复")
        void testRecoverAfterDisconnect() {
            client.init();
            client.connect();
            assertTrue(client.isConnected());

            client.disconnect();
            assertFalse(client.isConnected());

            client.init();
            client.connect();
            assertTrue(client.isConnected());
        }

        @Test
        @DisplayName("未 init 直接 connect 应抛 IllegalStateException")
        void testConnectWithoutInit() {
            assertThrows(IllegalStateException.class, () -> client.connect());
        }
    }

    // ====================================================================
    //  命令发送与响应测试
    // ====================================================================

    @Nested
    @DisplayName("命令发送与响应测试")
    class CommandTests {

        private SocketClientITFImpl client;

        @BeforeEach
        void setUp() {
            client = new SocketClientITFImpl(SocketClientConfig.defaults(HOST, linePort), new LineProtocol());
            client.init();
            client.connect();
        }

        @AfterEach
        void tearDown() {
            if (client != null) client.disconnect();
        }

        @Test
        @Timeout(10)
        @DisplayName("PING → PONG")
        void testPingPong() {
            Response resp = client.sendAndRegex("PING", "PONG.*", MED_TIMEOUT);
            assertAll(
                    () -> assertNotNull(resp),
                    () -> assertEquals("PONG\r\n", resp.text())
            );
        }

        @Test
        @Timeout(10)
        @DisplayName("MEAS:VOLT? → VOLT:1.234")
        void testMeasureVoltage() {
            Response resp = client.sendAndRegex("MEAS:VOLT?", "VOLT:[0-9.]+.*", MED_TIMEOUT);
            assertAll(
                    () -> assertNotNull(resp),
                    () -> assertEquals("VOLT:1.234\r\n", resp.text())
            );
        }

        @Test
        @Timeout(10)
        @DisplayName("同一个测量操作通过 ClientITF 读取文本和二进制仪器的电压")
        void measureAcrossProtocols() {
            try (var binary = new SocketClientITFImpl(SocketClientConfig.defaults(HOST, binaryPort),
                    new LengthFieldProtocol())) {
                binary.init();
                assertEquals(1.234, Demo.readVoltage(client));
                assertEquals(1.234, Demo.readVoltage(binary));
            }
        }

        @Test
        @Timeout(10)
        @DisplayName("STATUS? → READY")
        void testStatus() {
            Response resp = client.sendAndRegex("STATUS?", "READY.*", MED_TIMEOUT);
            assertEquals("READY\r\n", resp.text());
        }

        @Test
        @Timeout(10)
        @DisplayName("连续 5 次串行 PING 全部成功")
        void testSequentialCommands() {
            for (int i = 0; i < 5; i++) {
                Response resp = client.sendAndRegex("PING", "PONG.*", SHORT_TIMEOUT);
                assertTrue(resp.text().contains("PONG"), "第 " + (i + 1) + " 次失败");
            }
        }

        @Test
        @Timeout(15)
        @DisplayName("延迟命令超过 responseTimeout 应抛 SocketClientException")
        void testResponseTimeout() {
            SocketClientITFImpl slowClient = new SocketClientITFImpl(
                    customConfig(3, Duration.ofSeconds(1), Duration.ofMillis(300)), new LineProtocol());
            slowClient.init();
            slowClient.connect();

            try {
                SocketClientException ex = assertThrows(SocketClientException.class, () ->
                        slowClient.sendAndRegex("MEAS:VOLT? #1000", "VOLT:[0-9.]+.*", null)
                );
                assertTrue(ex.getMessage().contains("not matched"), "异常信息应包含超时描述");
            } finally {
                slowClient.disconnect();
            }
        }
    }

    // ====================================================================
    //  异步推送测试
    // ====================================================================

    @Nested
    @DisplayName("异步推送测试")
    class AsyncPushTests {

        private SocketClientITFImpl client;

        @BeforeEach
        void setUp() {
            client = new SocketClientITFImpl(SocketClientConfig.defaults(HOST, linePort), new LineProtocol());
            client.init();
            client.connect();
        }

        @AfterEach
        void tearDown() {
            if (client != null) client.disconnect();
        }

        @Test
        @Timeout(10)
        @DisplayName("addListener 回调模式应收到全部 3 条推送")
        void testAsyncPushViaListener() throws Exception {
            CopyOnWriteArrayList<Response> received = new CopyOnWriteArrayList<>();
            CountDownLatch latch = new CountDownLatch(3);

            client.addListener(resp -> {
                received.add(resp);
                latch.countDown();
            });

            client.sendAndRegex("PUSH", "ASYNC:DATA1.*", MED_TIMEOUT);

            assertTrue(latch.await(3, TimeUnit.SECONDS), "3 秒内应收到 3 条推送");
            assertAll(
                    () -> assertEquals(3, received.size()),
                    () -> assertTrue(received.get(0).text().contains("ASYNC:DATA1")),
                    () -> assertTrue(received.get(1).text().contains("ASYNC:DATA2")),
                    () -> assertTrue(received.get(2).text().contains("ASYNC:DATA3"))
            );
        }

        @Test
        @Timeout(10)
        @DisplayName("blockingListener 阻塞模式应按序收到推送")
        void testAsyncPushViaBlockingListener() throws Exception {
            var bl = client.blockingListener();

            client.sendAndRegex("PUSH", "ASYNC:DATA1.*", MED_TIMEOUT);

            Response r1 = bl.poll(SHORT_TIMEOUT);
            Response r2 = bl.poll(SHORT_TIMEOUT);
            Response r3 = bl.poll(SHORT_TIMEOUT);

            assertAll(
                    () -> assertNotNull(r1, "第 1 条不应为 null"),
                    () -> assertNotNull(r2, "第 2 条不应为 null"),
                    () -> assertNotNull(r3, "第 3 条不应为 null"),
                    () -> assertTrue(r1.text().contains("ASYNC:DATA1")),
                    () -> assertTrue(r2.text().contains("ASYNC:DATA2")),
                    () -> assertTrue(r3.text().contains("ASYNC:DATA3"))
            );
        }
    }

    // ====================================================================
    //  粘包与拆包测试
    // ====================================================================

    @Nested
    @DisplayName("粘包与拆包测试")
    class PacketTests {

        private SocketClientITFImpl client;

        @BeforeEach
        void setUp() {
            client = new SocketClientITFImpl(SocketClientConfig.defaults(HOST, linePort), new LineProtocol());
            client.init();
            client.connect();
        }

        @AfterEach
        void tearDown() {
            if (client != null) client.disconnect();
        }

        @Test
        @Timeout(10)
        @DisplayName("STICKY：一次写入 3 帧，客户端应正确切分为 3 条 Response")
        void testStickyPackets() throws Exception {
            CopyOnWriteArrayList<Response> received = new CopyOnWriteArrayList<>();
            CountDownLatch latch = new CountDownLatch(3);

            client.addListener(resp -> {
                received.add(resp);
                latch.countDown();
            });

            client.sendAndRegex("STICKY", "STICKY:FRAME1.*", MED_TIMEOUT);

            assertTrue(latch.await(2, TimeUnit.SECONDS), "应收到 3 帧粘包数据");
            assertAll(
                    () -> assertEquals(3, received.size()),
                    () -> assertTrue(received.get(0).text().contains("STICKY:FRAME1")),
                    () -> assertTrue(received.get(1).text().contains("STICKY:FRAME2")),
                    () -> assertTrue(received.get(2).text().contains("STICKY:FRAME3"))
            );
        }

        @Test
        @Timeout(10)
        @DisplayName("FRAG：5 次小 write，客户端应重组为完整帧")
        void testFragmentedPackets() {
            Response resp = client.sendAndRegex("FRAG", "FRAG:COMPLETE_RESPONSE.*", Duration.ofSeconds(10));
            assertTrue(resp.text().contains("FRAG:COMPLETE_RESPONSE"));
        }
    }

    // ====================================================================
    //  断连与重连测试
    // ====================================================================

    @Nested
    @DisplayName("断连与重连测试")
    class ReconnectTests {

        @RepeatedTest(3)
        @Timeout(20)
        @DisplayName("DISCONNECT 后客户端自动重连并发送下一条命令")
        void testAutoReconnect() throws Exception {
            SocketClientConfig cfg = customConfig(3, Duration.ofMillis(500), MED_TIMEOUT);
            SocketClientITFImpl client = new SocketClientITFImpl(cfg, new LineProtocol());

            try {
                client.init();
                client.connect();
                assertTrue(client.isConnected());

                Response resp1 = client.sendAndRegex("DISCONNECT", "OK.*", MED_TIMEOUT);
                assertTrue(resp1.text().contains("OK"));
                awaitRemoteClose(client);

                Response resp2 = client.sendAndRegex("PING", "PONG.*", Duration.ofSeconds(10));
                assertAll(
                        () -> assertTrue(resp2.text().contains("PONG")),
                        () -> assertTrue(client.isConnected(), "自动重连后应恢复连接")
                );
            } finally {
                client.disconnect();
            }
        }

        @Test
        @Timeout(15)
        @DisplayName("首次握手失败后，额外尝试之前执行退避")
        void testReconnectBackoff() throws Exception {
            try (Socket reserved = new Socket();
                 var client = new SocketClientITFImpl(unreachableConfig(reserved, 1), new LineProtocol())) {
                client.init();
                long start = System.nanoTime();
                assertThrows(SocketClientException.class, client::connect);
                long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                assertTrue(elapsed >= 290, "应执行 300ms 退避，实际用时 " + elapsed + "ms");
                assertFalse(client.isConnected());
            }
        }

        @Test
        @Timeout(10)
        @DisplayName("BYE 命令后客户端自动重连")
        void testReconnectAfterBye() throws Exception {
            SocketClientConfig cfg = customConfig(3, Duration.ofMillis(300), MED_TIMEOUT);
            SocketClientITFImpl client = new SocketClientITFImpl(cfg, new LineProtocol());

            try {
                client.init();
                client.connect();

                Response resp1 = client.sendAndRegex("BYE", "BYE.*", MED_TIMEOUT);
                assertTrue(resp1.text().contains("BYE"));
                awaitRemoteClose(client);

                Response resp2 = client.sendAndRegex("PING", "PONG.*", Duration.ofSeconds(10));
                assertTrue(resp2.text().contains("PONG"));
            } finally {
                client.disconnect();
            }
        }
    }

    // ====================================================================
    //  SocketConnectionManager 多连接测试
    // ====================================================================

    @Nested
    @DisplayName("SocketConnectionManager 多连接测试")
    class MultiConnectionTests {

        @Test
        @Timeout(10)
        @DisplayName("客户端和管理器可复用 JDK Predicate，从粘包中选出第二帧")
        void testPredicateMatching() {
            try (var manager = new SocketConnectionManager()) {
                UUID id = manager.createConnection(HOST, linePort, new LineProtocol());
                Predicate<Response> sticky = r -> r.text().startsWith("STICKY:");
                Predicate<Response> second = sticky.and(r -> r.text().endsWith("FRAME2\r\n"));
                Command command = Command.of("STICKY");

                assertEquals("STICKY:FRAME2\r\n", manager.sendAndMatch(id, command, second, SHORT_TIMEOUT).text());
                assertEquals("STICKY:FRAME2\r\n", manager.getConnection(id).sendAndMatch(command, second).text());
            }
        }

        @Test
        @Timeout(15)
        @DisplayName("创建 2 个连接，独立发送命令互不干扰")
        void testMultiConnection() {
            try (SocketConnectionManager mgr = new SocketConnectionManager()) {
                UUID c1 = mgr.createConnection(HOST, linePort, new LineProtocol());
                UUID c2 = mgr.createConnection(HOST, linePort, new LineProtocol());

                assertAll(
                        () -> assertEquals(2, mgr.size()),
                        () -> assertTrue(mgr.isConnected(c1)),
                        () -> assertTrue(mgr.isConnected(c2))
                );

                Response r1 = mgr.sendAndRegex(c1, "PING", "PONG.*", SHORT_TIMEOUT);
                Response r2 = mgr.sendAndRegex(c2, "MEAS:VOLT?", "VOLT:.*", SHORT_TIMEOUT);

                assertAll(
                        () -> assertTrue(r1.text().contains("PONG")),
                        () -> assertTrue(r2.text().contains("VOLT"))
                );
            }
        }

        @Test
        @Timeout(10)
        @DisplayName("断开 conn1 不影响 conn2")
        void testDisconnectOneDoesNotAffectOther() {
            try (SocketConnectionManager mgr = new SocketConnectionManager()) {
                UUID c1 = mgr.createConnection(HOST, linePort, new LineProtocol());
                UUID c2 = mgr.createConnection(HOST, linePort, new LineProtocol());

                mgr.disconnect(c1);

                assertAll(
                        () -> assertFalse(mgr.isConnected(c1)),
                        () -> assertTrue(mgr.isConnected(c2))
                );

                Response r2 = mgr.sendAndRegex(c2, "PING", "PONG.*", SHORT_TIMEOUT);
                assertTrue(r2.text().contains("PONG"));
            }
        }

        @Test
        @Timeout(15)
        @DisplayName("close() 断开所有连接")
        void testCloseDisconnectsAll() {
            SocketConnectionManager mgr = new SocketConnectionManager();
            UUID c1 = mgr.createConnection(HOST, linePort, new LineProtocol());
            UUID c2 = mgr.createConnection(HOST, linePort, new LineProtocol());

            assertTrue(mgr.isConnected(c1));
            assertTrue(mgr.isConnected(c2));

            mgr.close();

            assertAll(
                    () -> assertFalse(mgr.isConnected(c1)),
                    () -> assertFalse(mgr.isConnected(c2))
            );
        }
    }

    // ====================================================================
    //  错误处理测试
    // ====================================================================

    @Nested
    @DisplayName("错误处理测试")
    class ErrorHandlingTests {

        @Test
        @Timeout(10)
        @DisplayName("正则不匹配但已有完整帧，超时返回带标记的原始数据")
        void testRegexNotMatched() {
            SocketClientITFImpl client = new SocketClientITFImpl(
                    SocketClientConfig.defaults(HOST, linePort), new LineProtocol());

            try {
                client.init();
                client.connect();

                Response result = client.sendAndRegex("PING", "NEVER_MATCH", Duration.ofMillis(300));
                assertTrue(result.isPartial());
                assertFalse(result.isTruncated());
                assertEquals("PONG\r\n", result.text());
                assertFalse(client.isConnected());
            } finally {
                client.disconnect();
            }
        }

        @Test
        @Timeout(5)
        @DisplayName("连接不可达服务器 → SocketClientException")
        void testConnectToUnreachableServer() throws Exception {
            try (Socket reserved = new Socket();
                 var client = new SocketClientITFImpl(unreachableConfig(reserved, 0), new LineProtocol())) {
                client.init();
                assertThrows(SocketClientException.class, client::connect);
                assertFalse(client.isConnected());
            }
        }

        @Test
        @Timeout(5)
        @DisplayName("未 init 就 send → IllegalStateException")
        void testSendWithoutInit() {
            SocketClientITFImpl client = new SocketClientITFImpl(
                    SocketClientConfig.defaults(HOST, linePort), new LineProtocol());

            assertThrows(IllegalStateException.class, () ->
                    client.sendAndRegex("PING", "PONG.*", SHORT_TIMEOUT)
            );
            client.disconnect();
        }

        @Test
        @Timeout(10)
        @DisplayName("监听器抛异常不影响后续命令")
        void testListenerExceptionIsolation() throws Exception {
            SocketClientITFImpl client = new SocketClientITFImpl(
                    SocketClientConfig.defaults(HOST, linePort), new LineProtocol());

            try {
                client.init();
                client.connect();

                AtomicInteger callCount = new AtomicInteger();
                CountDownLatch secondCallback = new CountDownLatch(1);
                client.addListener(resp -> {
                    callCount.incrementAndGet();
                    if (callCount.get() == 1) throw new RuntimeException("Listener error");
                    secondCallback.countDown();
                });

                Response r1 = client.sendAndRegex("PING", "PONG.*", SHORT_TIMEOUT);
                assertTrue(r1.text().contains("PONG"));

                Response r2 = client.sendAndRegex("PING", "PONG.*", SHORT_TIMEOUT);
                assertTrue(r2.text().contains("PONG"));

                assertTrue(secondCallback.await(2, TimeUnit.SECONDS), "第一次回调异常后，应继续收到第二条消息");
            } finally {
                client.disconnect();
            }
        }

        @Test
        @Timeout(10)
        @DisplayName("disconnect 后 send → IllegalStateException")
        void testSendAfterDisconnect() {
            SocketClientITFImpl client = new SocketClientITFImpl(
                    SocketClientConfig.defaults(HOST, linePort), new LineProtocol());

            client.init();
            client.connect();
            client.disconnect();

            assertThrows(IllegalStateException.class, () ->
                    client.sendAndRegex("PING", "PONG.*", SHORT_TIMEOUT)
            );
        }
    }

    // ====================================================================
    //  LengthFieldProtocol 二进制协议集成测试
    // ====================================================================

    @Nested
    @DisplayName("LengthFieldProtocol 二进制协议集成测试")
    class BinaryProtocolTests {

        private static SocketClientConfig binaryConfig(int maxReconnect, Duration responseTimeout) {
            return new SocketClientConfig(
                    HOST, binaryPort,
                    Duration.ofSeconds(3), responseTimeout,
                    Duration.ofMillis(500), Duration.ofMillis(300),
                    maxReconnect, true);
        }

        @Test
        @Timeout(10)
        @DisplayName("二进制 PING 命令返回 PONG 响应")
        void testBinaryPingPong() {
            SocketClientITFImpl client = new SocketClientITFImpl(
                    binaryConfig(3, MED_TIMEOUT), new LengthFieldProtocol());

            try {
                client.init();
                client.connect();

                Response resp = client.sendAndMatch(
                        Command.of("PING"),
                        r -> r.text().startsWith("PONG"),
                        MED_TIMEOUT);
                assertTrue(resp.text().contains("PONG"));
            } finally {
                client.disconnect();
            }
        }

        @Test
        @Timeout(10)
        @DisplayName("二进制 ECHO 命令回显 payload")
        void testBinaryEcho() {
            SocketClientITFImpl client = new SocketClientITFImpl(
                    binaryConfig(3, MED_TIMEOUT), new LengthFieldProtocol());

            try {
                client.init();
                client.connect();

                byte[] payload = "ECHO:hello".getBytes(StandardCharsets.UTF_8);
                Response resp = client.sendAndMatch(
                        new Command(payload),
                        r -> r.text().startsWith("ECHO:hello"),
                        MED_TIMEOUT);
                assertTrue(resp.text().startsWith("ECHO:hello"));
            } finally {
                client.disconnect();
            }
        }

        @Test
        @Timeout(10)
        @DisplayName("二进制 STICKY 粘包响应应正确拆分")
        void testBinaryStickyResponse() {
            SocketClientITFImpl client = new SocketClientITFImpl(
                    binaryConfig(3, MED_TIMEOUT), new LengthFieldProtocol());

            try {
                client.init();
                client.connect();

                Response resp = client.sendAndMatch(
                        Command.of("STICKY"),
                        r -> new String(r.text()).startsWith("STICKY:F1"),
                        MED_TIMEOUT);
                assertTrue(new String(resp.text()).startsWith("STICKY:F1"));
            } finally {
                client.disconnect();
            }
        }

        @Test
        @Timeout(10)
        @DisplayName("二进制 CRC 错误的响应应被丢弃，最终超时")
        void testBinaryCrcErrorDiscarded() {
            SocketClientITFImpl client = new SocketClientITFImpl(
                    binaryConfig(3, Duration.ofSeconds(3)), new LengthFieldProtocol());

            try {
                client.init();
                client.connect();

                assertThrows(SocketClientException.class, () ->
                        client.sendAndMatch(
                                Command.of("BADCRC"),
                                r -> true,
                                Duration.ofMillis(300)));
            } finally {
                client.disconnect();
            }
        }
    }

    // ====================================================================
    //  SocketConnectionManager 生命周期测试
    // ====================================================================

    @Nested
    @DisplayName("SocketConnectionManager 生命周期测试")
    class ManagerLifecycleTests {

        @Test
        @Timeout(10)
        @DisplayName("shutdown 后 createConnection 应抛 IllegalStateException")
        void testCreateConnectionAfterShutdown() {
            SocketConnectionManager mgr = new SocketConnectionManager();
            mgr.disconnectAll();

            assertThrows(IllegalStateException.class, () ->
                    mgr.createConnection(HOST, linePort, new LineProtocol()));
        }

        @Test
        @Timeout(10)
        @DisplayName("isConnected 查询不存在的 id 返回 false")
        void testIsConnectedUnknownId() {
            SocketConnectionManager mgr = new SocketConnectionManager();
            assertFalse(mgr.isConnected(UUID.randomUUID()));
            mgr.disconnectAll();
        }

        @Test
        @Timeout(10)
        @DisplayName("disconnect 不存在的 id 不抛异常")
        void testDisconnectUnknownId() {
            SocketConnectionManager mgr = new SocketConnectionManager();
            assertDoesNotThrow(() -> mgr.disconnect(UUID.randomUUID()));
            mgr.disconnectAll();
        }

        @Test
        @Timeout(10)
        @DisplayName("close() 幂等：多次调用不抛异常")
        void testCloseIdempotent() {
            SocketConnectionManager mgr = new SocketConnectionManager();
            assertDoesNotThrow(mgr::close);
            assertDoesNotThrow(mgr::close);
        }

        @Test
        @Timeout(10)
        @DisplayName("size() 在创建和断开连接后正确反映数量")
        void testSizeReflectsConnections() {
            SocketConnectionManager mgr = new SocketConnectionManager();
            assertEquals(0, mgr.size());

            UUID c1 = mgr.createConnection(HOST, linePort, new LineProtocol());
            assertEquals(1, mgr.size());

            UUID c2 = mgr.createConnection(HOST, linePort, new LineProtocol());
            assertEquals(2, mgr.size());

            mgr.disconnect(c1);
            assertEquals(1, mgr.size());

            mgr.close();
            assertEquals(0, mgr.size());
        }
    }
}
