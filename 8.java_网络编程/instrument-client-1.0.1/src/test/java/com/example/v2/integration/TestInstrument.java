package com.example.v2.integration;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 只负责本机 TCP 收发，不实现生产端的编码或匹配逻辑。
 * 每个用例声明自己的仪器行为，关闭时检查服务端的断言，避免后台异常被忽略。
 */
final class TestInstrument implements AutoCloseable {
    private final ServerSocket server;
    // 按登记顺序运行每次连接的脚本。单线程保证重连时不会由下一段脚本抢先 accept。
    private final ExecutorService sessionExecutor = Executors.newSingleThreadExecutor();
    private final List<Future<?>> sessions = new ArrayList<>();

    TestInstrument() throws IOException {
        server = new ServerSocket();
        server.bind(new InetSocketAddress("127.0.0.1", 0)); // 由系统分配端口
    }

    InetSocketAddress address() {
        return (InetSocketAddress) server.getLocalSocketAddress();
    }

    @FunctionalInterface
    interface Script {
        void run(Peer peer) throws Exception;
    }

    /** 每次调用安排一次连接。脚本返回时模拟仪器主动断线。 */
    void onConnection(Script script) {
        sessions.add(sessionExecutor.submit(() -> {
            try (Socket socket = server.accept()) {
                socket.setSoTimeout(4000);
                script.run(new Peer(socket));
            }
            return null;
        }));
    }

    record Peer(Socket socket) {
        /** 并发用例需要读取未知顺序的文本命令。一个连接只使用一个读取端。 */
        BufferedReader lines() throws IOException {
            return new BufferedReader(new InputStreamReader(socket.getInputStream(), UTF_8));
        }

        void expect(String command) throws IOException {
            expectBytes((command + "\r\n").getBytes(UTF_8));
        }

        void expectBytes(byte[] expected) throws IOException {
            assertArrayEquals(expected, socket.getInputStream().readNBytes(expected.length));
        }

        void reply(String line) throws IOException {
            write((line + "\r\n").getBytes(UTF_8));
        }

        void write(byte[] bytes) throws IOException {
            socket.getOutputStream().write(bytes);
        }

        void expectDisconnect() throws IOException {
            assertEquals(-1, socket.getInputStream().read(), "客户端应关闭连接，不应继续发送");
        }
    }

    @Override
    public void close() throws Exception {
        try {
            // 在测试线程核对所有脚本，避免服务端断言失败后用例仍然通过。
            for (Future<?> session : sessions) session.get(5, TimeUnit.SECONDS);
        } catch (ExecutionException failure) {
            throw new AssertionError("模拟仪器交互未按预期完成", failure.getCause());
        } finally {
            sessionExecutor.shutdownNow();
            server.close();
        }
    }
}
