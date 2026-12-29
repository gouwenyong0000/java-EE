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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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

    @ParameterizedTest(name = "第二条查询期间收到旧应答，第一条匹配器抛异常 = {0}")
    @ValueSource(booleans = {false, true})
    void lateResponseIsFilteredBySequence(boolean matcherFails) throws Exception {
        try (var device = new TestInstrument(); var client = client(device)) {
            device.onConnection(peer -> {
                peer.expect("Q1");
                peer.reply(matcherFails ? "UNEXPECTED" : "1:OK");
                // 等新命令真正写出，避免只覆盖同批快照隔离。
                peer.expect("Q2");
                peer.reply("1:OK");
                peer.reply("ALARM");
                peer.reply("2:OK");
            });
            client.connect();
            Duration limit = Duration.ofSeconds(2);
            if (matcherFails) {
                assertThrows(IllegalArgumentException.class, () -> client.sendAndMatch(Command.text("Q1"),
                        frame -> { throw new IllegalArgumentException("未知响应"); }, limit));
            } else {
                assertEquals("1:OK", client.sendAndRegex("Q1", "1:.*", limit).text());
            }
            assertEquals("2:OK", client.sendAndRegex("Q2", "2:.*", limit).text());
            var pushes = client.blockingDataListener();
            assertEquals("1:OK", pushes.poll(limit).text());
            assertEquals("ALARM", pushes.poll(limit).text());
            assertNull(pushes.poll(Duration.ZERO), "已匹配应答不能同时进入推送队列");
        }
    }

    @Test
    @DisplayName("读到命令后设备发出 TCP RST，当前请求失败，下一连接只接收新命令")
    void resetAfterCommandDoesNotReplay() throws Exception {
        try (var device = new TestInstrument(); var client = client(device)) {
            device.onConnection(peer -> {
                peer.expect("ACT");
                peer.socket().setSoLinger(true, 0);
            });
            device.onConnection(peer -> {
                peer.expect("STATUS?");
                peer.reply("READY");
            });
            client.connect();
            assertThrows(ConnectionException.class,
                    () -> client.sendAndRegex("ACT", "OK", Duration.ofSeconds(3)));
            assertFalse(client.isConnected());
            assertEquals("READY", client.sendAndRegex("STATUS?", "READY", Duration.ofSeconds(2)).text());
        }
    }

    @Test
    @DisplayName("发送线程在应答阶段被中断，旧链路关闭，下一条查询不能接收旧半帧")
    void interruptWaitingForReply() throws Exception {
        try (var device = new TestInstrument(); var client = client(device)) {
            var waiting = new CompletableFuture<Void>();
            device.onConnection(peer -> {
                peer.expect("FIRST");
                peer.write("EVENT\r\nOLD".getBytes(UTF_8));
                peer.expectDisconnect();
            });
            device.onConnection(peer -> {
                peer.expect("SECOND");
                peer.reply("NEW");
            });
            client.connect();
            var task = new java.util.concurrent.FutureTask<>(() -> {
                var error = assertThrows(ConnectionException.class, () -> client.sendAndMatch(
                        Command.text("FIRST"), frame -> {
                            waiting.complete(null);
                            return false;
                        }, Duration.ofSeconds(30)));
                assertInstanceOf(InterruptedException.class, error.getCause());
                return Thread.currentThread().isInterrupted();
            });
            Thread sender = new Thread(task);
            sender.start();
            waiting.get(2, SECONDS);
            sender.interrupt();
            assertTrue(task.get(2, SECONDS));
            assertFalse(client.isConnected());
            assertEquals("NEW", client.sendAndRegex("SECOND", ".*", Duration.ofSeconds(2)).text());
        }
    }

    @Test
    @DisplayName("手动重连保留订阅和积压推送，旧推送不能完成新请求，永久关闭清空积压")
    void reconnectKeepsPushChannelSeparateFromNewRequest() throws Exception {
        try (var device = new TestInstrument(); var client = client(device)) {
            device.onConnection(peer -> {
                peer.reply("OLD");
                peer.expectDisconnect();
            });
            device.onConnection(peer -> {
                peer.expect("Q");
                peer.reply("NEW");
                peer.reply("AFTER");
                peer.expectDisconnect();
            });
            var callbacks = new java.util.concurrent.LinkedBlockingQueue<String>();
            client.addDataListener(frame -> callbacks.add(frame.text()));
            var reader = client.blockingDataListener();
            client.connect();
            assertEquals("OLD", callbacks.poll(2, SECONDS));
            client.disconnect();
            client.connect();
            assertEquals("NEW", client.sendAndRegex("Q", ".*", Duration.ofSeconds(2)).text());
            assertEquals("AFTER", callbacks.poll(2, SECONDS));
            assertEquals("OLD", reader.poll(Duration.ZERO).text());
            assertEquals(1, reader.size());
            client.close();
            assertEquals(0, reader.size());
            assertThrows(ConnectionException.class, () -> reader.poll(Duration.ZERO));
        }
    }

    @Test
    @DisplayName("只收到未匹配推送和半帧后对端保持静默，应答仍按时超时，旧字节不会拼到下一连接")
    void silentPartialFrameExpiresWithRequest() throws Exception {
        try (var device = new TestInstrument(); var client = client(device)) {
            device.onConnection(peer -> {
                peer.expect("A");
                peer.write("ALARM\r\nHALF".getBytes(UTF_8));
                peer.expectDisconnect();
            });
            device.onConnection(peer -> {
                peer.expect("B");
                peer.reply("OK");
            });
            client.connect();
            assertThrows(RequestTimeoutException.class,
                    () -> client.sendAndRegex("A", "OK", Duration.ofSeconds(1)));
            assertFalse(client.isConnected());
            assertEquals("ALARM", client.blockingDataListener().poll(Duration.ZERO).text());
            assertNull(client.blockingDataListener().poll(Duration.ZERO));
            assertEquals("OK", client.sendAndRegex("B", ".*", Duration.ofSeconds(2)).text());
        }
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
