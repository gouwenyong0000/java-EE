package com.example.v1;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.Socket;
import java.util.HexFormat;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** shutdownAll 操作全局注册表，不能与使用同一测试服务的其他用例并行运行。 */
@Isolated
@Timeout(8)
class TestServerShutdownTest {
    @ParameterizedTest(name = "停服时主动关闭已接入的空闲连接，二进制协议 = {0}")
    @ValueSource(booleans = {false, true})
    void shutdownClosesAcceptedClients(boolean binary) throws Exception {
        var hex = HexFormat.ofDelimiter(" ");
        byte[] request = binary ? hex.parseHex("aa 00 04 50 49 4e 47 be") : "PING\r\n".getBytes(UTF_8);
        byte[] reply = binary ? hex.parseHex("aa 00 04 50 4f 4e 47 b8") : "PONG\r\n".getBytes(UTF_8);
        int port = TestServer.startServer(0, binary);
        try (var first = new Socket("127.0.0.1", port); var second = new Socket("127.0.0.1", port)) {
            // 应答证明两个连接都已 accept，首个处理线程有机会再次进入阻塞读。
            for (var peer : new Socket[]{first, second}) {
                peer.setSoTimeout(2000);
                peer.getOutputStream().write(request);
                assertArrayEquals(reply, peer.getInputStream().readNBytes(reply.length));
            }
            TestServer.shutdownAll();
            assertEquals(-1, first.getInputStream().read());
            assertEquals(-1, second.getInputStream().read());
        } finally {
            TestServer.shutdownAll();
        }
    }
}
