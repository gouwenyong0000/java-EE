package com.example.v2.testing;

import com.example.v2.api.InstrumentClient;
import com.example.v2.bootstrap.InstrumentClients;
import com.example.v2.core.config.ClientConfig;
import com.example.v2.core.exception.ConnectionException;
import com.example.v2.core.exception.RequestTimeoutException;
import com.example.v2.core.model.Command;
import com.example.v2.protocol.FixedDelimiterProtocol;
import com.example.v2.protocol.ProtocolException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

@DisplayName("异常处理：超时、断线与恢复")
@Timeout(10)
class ConnectionFailureTest {
    private static final ClientConfig CONFIG = new ClientConfig(
            Duration.ofSeconds(2), Duration.ofMillis(250), Duration.ZERO, 0, 8);

    private InstrumentClient client(TestInstrument device) {
        return InstrumentClients.tcp(device.address(), FixedDelimiterProtocol.crlf(UTF_8), CONFIG);
    }

    @Test
    @DisplayName("仪器不答：使用配置的默认超时，丢弃旧会话，下一条命令重新连接")
    void timeoutDoesNotReuseOldConnection() throws Exception {
        try (var device = new TestInstrument(); var client = client(device)) {
            device.onConnection(peer -> {
                peer.expect("SILENT?");
                peer.expectDisconnect();
            });
            device.onConnection(peer -> {
                peer.expect("PING");
                peer.reply("PONG");
            });

            client.connect();
            assertThrows(RequestTimeoutException.class, () -> client.sendAndRegex("SILENT?", "OK"));
            assertFalse(client.isConnected());
            assertEquals("PONG", client.sendAndRegex("PING", "PONG", Duration.ofSeconds(2)).text());
            assertEquals(2, client.getSendCount());
        }
    }

    @Test
    @DisplayName("执行中断线：不重发触发命令，新连接不能读到旧连接残留的半帧")
    void partialFrameAndDisconnect() throws Exception {
        try (var device = new TestInstrument(); var client = client(device)) {
            device.onConnection(peer -> {
                peer.expect("TRIGGER");
                peer.write("PARTIAL".getBytes(UTF_8));
            });
            device.onConnection(peer -> {
                peer.expect("STATUS?");
                peer.reply("DONE");
            });

            client.connect();
            assertThrows(ConnectionException.class,
                    () -> client.sendAndRegex("TRIGGER", "OK", Duration.ofSeconds(2)));
            assertEquals(1, client.getSendCount());
            assertEquals("DONE", client.sendAndRegex("STATUS?", "DONE", Duration.ofSeconds(2)).text());
        }
    }

    @Test
    @DisplayName("主动断开：不必等到响应超时，正在等待的请求立即结束")
    void disconnectDuringRequest() throws Exception {
        try (var device = new TestInstrument(); var client = client(device)) {
            var received = new CompletableFuture<Void>();
            device.onConnection(peer -> {
                peer.expect("WAIT?");
                received.complete(null);
                peer.expectDisconnect();
            });
            client.connect();
            var waiting = CompletableFuture.supplyAsync(
                    () -> client.sendAndRegex("WAIT?", "READY", Duration.ofSeconds(30)));

            received.get(2, SECONDS);
            client.disconnect();
            var failure = assertThrows(ExecutionException.class, () -> waiting.get(2, SECONDS));
            assertInstanceOf(ConnectionException.class, failure.getCause());
        }
    }

    @Test
    @DisplayName("匹配器抛异常：只有当前请求失败，接收线程仍能处理下一帧")
    void badMatcherDoesNotBreakConnection() throws Exception {
        try (var device = new TestInstrument(); var client = client(device)) {
            device.onConnection(peer -> {
                peer.expect("READ?");
                peer.reply("ERR");
                peer.expect("PING");
                peer.reply("PONG");
            });
            client.connect();
            assertThrows(IllegalArgumentException.class, () -> client.sendAndMatch(
                    Command.text("READ?"), r -> { throw new IllegalArgumentException("未知格式"); },
                    Duration.ofSeconds(2)));
            assertEquals("PONG", client.sendAndRegex("PING", "PONG", Duration.ofSeconds(2)).text());
        }
    }

    @Test
    @DisplayName("非法超长帧：接收循环停止，等待者可以看到解码失败的原因")
    void oversizedFrame() throws Exception {
        var protocol = FixedDelimiterProtocol.crlf(UTF_8).withMaxFrameLength(4);
        try (var device = new TestInstrument();
             var client = InstrumentClients.tcp(device.address(), protocol, CONFIG)) {
            device.onConnection(peer -> {
                peer.expect("READ");
                peer.reply("TOO-LONG");
            });
            client.connect();
            var error = assertThrows(ConnectionException.class,
                    () -> client.sendAndRegex("READ", ".*", Duration.ofSeconds(2)));
            assertInstanceOf(ProtocolException.class, error.getCause());
            assertFalse(client.isConnected());
        }
    }

    @Test
    @DisplayName("连续 30 轮 TCP 收发和断开，服务端逐条确认 EOF")
    void repeatedTcpSessionsReleaseSockets() throws Exception {
        try (var device = new TestInstrument(); var client = client(device)) {
            for (int i = 0; i < 30; i++) {
                String value = "PONG" + i;
                device.onConnection(peer -> {
                    peer.expect("PING");
                    peer.reply(value);
                    peer.expectDisconnect();
                });
                client.connect();
                assertEquals(value, client.sendAndRegex("PING", "PONG[0-9]+", Duration.ofSeconds(2)).text());
                client.disconnect();
            }
            assertEquals(30, client.getSendCount());
        }
    }
}
