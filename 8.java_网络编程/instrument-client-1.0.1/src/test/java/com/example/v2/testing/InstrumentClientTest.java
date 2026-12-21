package com.example.v2.testing;

import com.example.v2.api.InstrumentClient;
import com.example.v2.api.ResponseMatcher;
import com.example.v2.bootstrap.InstrumentClients;
import com.example.v2.core.config.ClientConfig;
import com.example.v2.core.exception.ConnectionException;
import com.example.v2.core.model.Command;
import com.example.v2.core.model.Response;
import com.example.v2.protocol.FixedDelimiterProtocol;
import com.example.v2.protocol.LengthFieldProtocol;
import org.junit.jupiter.api.*;

import java.io.IOException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 从这里开始阅读。每个用例先写出仪器的行为，再调用客户端，最后检查结果。
 * 各测试独立启动本机仪器，不需要提前启动 Demo 或按顺序执行。
 */
@DisplayName("基本用法：一台仪器，一条连接")
@Timeout(10)
class InstrumentClientTest {
    private TestInstrument device;

    @BeforeEach
    void startDevice() throws IOException {
        device = new TestInstrument();
    }

    @AfterEach
    void verifyDevice() throws Exception {
        device.close();
    }

    private InstrumentClient textClient() {
        return InstrumentClients.tcp("127.0.0.1", device.address().getPort());
    }

    @Test
    @DisplayName("连接后发送 PING，读取 PONG，最后释放连接")
    void pingPong() {
        device.onConnection(peer -> {
            peer.expect("PING");
            peer.reply("PONG");
            peer.expectDisconnect();
        });

        var client = textClient();
        try (client) {
            assertFalse(client.isConnected());
            client.connect();
            assertTrue(client.isConnected());

            Response reply = client.sendAndRegex("PING", "PONG");
            assertEquals("PONG", reply.text());
            assertArrayEquals("PONG\r\n".getBytes(UTF_8), reply.bytes());
        }
        assertFalse(client.isConnected());
    }

    @Test
    @DisplayName("电压查询：先到的告警进入推送队列，正则只匹配电压正文")
    void voltageWithAlarm() throws InterruptedException {
        device.onConnection(peer -> {
            peer.expect("MEAS:VOLT?");
            peer.reply("ALARM:HOT");
            peer.reply("VOLT:3.30");
        });

        try (var client = textClient()) {
            client.connect();
            Response voltage = client.sendAndRegex("MEAS:VOLT?", "VOLT:[0-9]+\\.[0-9]+");
            assertEquals("VOLT:3.30", voltage.text());

            var messages = client.blockingDataListener();
            assertEquals("ALARM:HOT", messages.poll(Duration.ofSeconds(1)).text());
            assertNull(messages.poll(Duration.ZERO), "已经匹配的响应不应再次进入推送队列");
        }
    }

    @Test
    @DisplayName("只写与查询：设置量程不等应答，随后读取量程并核对发送计数")
    void configureThenQuery() {
        device.onConnection(peer -> {
            peer.expect("RANGE 10");
            peer.expect("RANGE?");
            peer.reply("RANGE:10");
        });

        try (var client = textClient()) {
            client.connect();
            client.send(Command.text("RANGE 10"));
            Response value = client.sendAndMatch(Command.text("RANGE?"),
                    response -> response.text().startsWith("RANGE:"));
            assertEquals("RANGE:10", value.text());
            assertEquals(2, client.getSendCount());
            client.resetSendCount();
            assertEquals(0, client.getSendCount());
        }
    }

    @Test
    @DisplayName("主动上报：没有发出任何命令也能收到监听回调")
    void listenBeforeSending() throws Exception {
        device.onConnection(peer -> peer.reply("TEMP:25"));

        try (var client = textClient()) {
            var pushed = new CompletableFuture<String>();
            client.addDataListener(frame -> pushed.complete(frame.text()));
            client.connect();

            assertEquals("TEMP:25", pushed.get(2, SECONDS));
            assertEquals(0, client.getSendCount());
        }
    }

    @Test
    @DisplayName("二进制查询：检查完整帧，按正文首字节匹配")
    void binaryQuery() {
        // 帧格式：AA | 两字节长度 | 正文 | 异或校验。直接使用已知字节，避免编解码互相掩盖错误。
        var hex = HexFormat.ofDelimiter(" ");
        device.onConnection(peer -> {
            peer.expectBytes(hex.parseHex("aa 00 02 01 02 ab"));
            peer.write(hex.parseHex("aa 00 02 ff 00 57"));
        });

        try (var client = InstrumentClients.tcp(device.address(),
                LengthFieldProtocol.defaults(UTF_8), ClientConfig.defaults())) {
            client.connect();
            Response result = client.sendAndMatch(Command.of(hex.parseHex("01 02")),
                    r -> r.body().length == 2 && r.body()[0] == (byte) 0xff);
            assertArrayEquals(hex.parseHex("ff 00"), result.body());
        }
    }

    @Test
    @DisplayName("自定义文本协议：命令和响应按同一字符集处理，行尾为 LF")
    void customCharsetAndDelimiter() {
        var charset = java.nio.charset.Charset.forName("GBK");
        device.onConnection(peer -> {
            peer.expectBytes("状态?\n".getBytes(charset));
            peer.write("正常\n".getBytes(charset));
        });

        try (var client = InstrumentClients.tcp(device.address(),
                FixedDelimiterProtocol.lf(charset), ClientConfig.defaults())) {
            client.connect();
            assertEquals("正常", client.sendAndRegex("状态?", "正常").text(charset));
        }
    }

    @Test
    @DisplayName("生命周期：手动断开后需显式连接，永久关闭后拒绝重新连接")
    void disconnectAndClose() {
        device.onConnection(TestInstrument.Peer::expectDisconnect);
        device.onConnection(peer -> {
            peer.expect("PING");
            peer.reply("PONG");
        });

        var client = textClient();
        try (client) {
            client.connect();
            client.connect();
            client.disconnect();
            assertThrows(ConnectionException.class, () -> client.send(Command.text("PING")));
            client.connect();
            assertEquals("PONG", client.request(Command.text("PING"), ResponseMatcher.any(),
                    Duration.ofSeconds(2)).text());
        }
        assertDoesNotThrow(client::close);
        assertThrows(ConnectionException.class, client::connect);
    }
}
