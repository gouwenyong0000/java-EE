package com.example.v1;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 多功能测试服务器 —— 模拟真实仪器，支持多端口、多协议、可配置的异常场景。
 *
 * <h2>设计目标</h2>
 * <p>这个服务器不是简单的 echo，而是专门为了测试客户端的**各种边界情况**而设计的：
 * <ul>
 *   <li>✅ 正常的 SCPI 文本请求-响应（LineProtocol，端口 5025）</li>
 *   <li>✅ 二进制 LengthField 帧请求-响应（LengthFieldProtocol，端口 9000）</li>
 *   <li>✅ 粘包场景：服务端一次写多帧，测试客户端能否正确切分</li>
 *   <li>✅ 拆包场景：服务端把一帧拆成多次小 write，测试客户端能否重组</li>
 *   <li>✅ 延迟响应：模拟慢仪器，测试客户端超时/等待机制</li>
 *   <li>✅ 自动推送：服务端主动发数据，测试客户端异步监听</li>
 *   <li>✅ 断连模拟：服务端处理完一个命令后主动关 socket，测试客户端重连</li>
 *   <li>✅ 同时多端口：配合 SocketConnectionManager 测试多连接管理</li>
 * </ul>
 *
 * <h2>启动方式</h2>
 * <pre>
 *   // 启动全部端口（推荐）
 *   TestServer.startAll();
 *
 *   // 或者单独启动
 *   TestServer.startLineProtocol(5025);
 *   TestServer.startLengthField(9000);
 *
 *   // 应用退出时关闭所有
 *   TestServer.shutdownAll();
 * </pre>
 *
 * <h2>测试命令速查（LineProtocol 端口 5025）</h2>
 * <pre>
 *   MEAS:VOLT?        → 正常返回 "VOLT:1.234\r\n"
 *   MEAS:VOLT? #delay → 延迟 3s 后返回（测试 responseTimeout）
 *   PING              → "PONG\r\n"
 *   PUSH              → 服务端主动推送 3 条异步数据（测试 addListener）
 *   STICKY            → 服务端一次写 3 帧粘在一起（测试粘包处理）
 *   FRAG              → 服务端把一帧拆成 5 次小 write（测试拆包处理）
 *   DISCONNECT        → 处理完后主动关闭 socket（测试自动重连）
 *   BYE               → 服务端关闭（只影响当前连接）
 * </pre>
 */
public final class TestServer {

    // ====================================================================
    //  端口常量（默认端口，可被覆盖）
    // ====================================================================

    /**
     * LineProtocol（CRLF 文本 SCPI）默认端口。
     */
    public static final int LINE_PORT = 5025;
    /**
     * LengthFieldProtocol（二进制帧）默认端口。
     */
    public static final int BINARY_PORT = 9000;

    // ====================================================================
    //  全局注册表 —— 跟踪所有活跃的 ServerSocket，支持一次性 shutdownAll
    // ====================================================================

    private static final Map<Integer, ServerSocket> REGISTRY = new LinkedHashMap<>();
    // 与监听端口使用同一把锁，停服时也能关闭阻塞在 read 的已接入连接。
    private static final Set<Socket> CLIENTS = new HashSet<>();
    private static final AtomicBoolean GLOBAL_RUNNING = new AtomicBoolean(true);
    private static final java.util.concurrent.CountDownLatch SHUTDOWN_LATCH = new java.util.concurrent.CountDownLatch(1);

    private TestServer() {
    }

    // ====================================================================
    //  启动入口
    // ====================================================================

    /**
     * 启动所有协议端口（5025 文本 + 9000 二进制），阻塞式。
     * 适合 main 方法直接跑，或测试里启动后通过 shutdownAll 关闭。
     */
    public static void startAll() throws IOException {
        startLineProtocol(LINE_PORT);
        startLengthField(BINARY_PORT);
        System.out.println("[TestServer] All ports started.");
        System.out.println("[TestServer]   LineProtocol    → 127.0.0.1:" + LINE_PORT);
        System.out.println("[TestServer]   LengthField     → 127.0.0.1:" + BINARY_PORT);
        System.out.println("[TestServer]   Type 'EXIT' to stop...");

        // 阻塞主线程等退出指令
        try {
            SHUTDOWN_LATCH.await();
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } finally {
            shutdownAll();
        }
    }

    /**
     * 启动 LineProtocol CRLF 文本服务端，非阻塞（后台线程）。
     *
     * @param port 本机回环地址的监听端口，范围为 0 至 65535，传 0 由系统分配
     */
    public static void startLineProtocol(int port) throws IOException {
        startServer(port, false);
    }

    /**
     * 启动 LengthFieldProtocol 二进制服务端。
     *
     * @param port 本机回环地址的监听端口，范围为 0 至 65535，传 0 由系统分配
     */
    public static void startLengthField(int port) throws IOException {
        startServer(port, true);
    }

    /**
     * 两种协议共用监听和接入流程。传入 0 时返回系统分配的端口，供集成测试使用。
     *
     * @param port   本机回环地址的监听端口，范围为 0 至 65535，传 0 由系统分配
     * @param binary 为 {@code true} 时处理长度字段二进制帧，否则处理 CRLF 文本行
     */
    static int startServer(int port, boolean binary) throws IOException {
        ServerSocket server = new ServerSocket(port, 50, InetAddress.getByName("127.0.0.1"));
        synchronized (REGISTRY) {
            GLOBAL_RUNNING.set(true);
            REGISTRY.put(server.getLocalPort(), server);
        }

        String name = binary ? "Binary" : "Line";
        // 每个端口用一个线程阻塞在 accept，连接交给独立线程，避免慢客户端挡住后续接入。
        // 这是本机测试服务，线程数随连接数增长，部署到外部网络前需要限制并发连接数。
        Thread listener = new Thread(() -> {
            while (!server.isClosed() && GLOBAL_RUNNING.get()) {
                try {
                    Socket client = server.accept();
                    synchronized (REGISTRY) {
                        // 旧端口可能刚刚停服甚至已重启，用具体监听对象判断这次接入是否仍有效。
                        if (server.isClosed() || REGISTRY.get(server.getLocalPort()) != server) {
                            client.close();
                            break;
                        }
                        CLIENTS.add(client);
                    }
                    new Thread(() -> {
                        try {
                            if (binary) handleBinaryClient(client);
                            else handleLineClient(client);
                        } finally {
                            synchronized (REGISTRY) {
                                CLIENTS.remove(client);
                            }
                        }
                    }, name + "Client-" + client.getRemoteSocketAddress()).start();
                } catch (IOException e) {
                    if (!server.isClosed()) System.err.println("[" + name + "] Accept error: " + e.getMessage());
                }
            }
        }, "TestServer-" + name + "-" + server.getLocalPort());
        listener.setDaemon(true);
        listener.start();
        System.out.println("[TestServer] Listening on 127.0.0.1:" + server.getLocalPort());
        return server.getLocalPort();
    }

    /**
     * 关闭所有已启动的服务端口。
     * 同时解除监听线程的 accept 和已接入处理线程的 read 阻塞。
     */
    public static void shutdownAll() {
        synchronized (REGISTRY) {
            GLOBAL_RUNNING.set(false);
            SHUTDOWN_LATCH.countDown();
            for (ServerSocket ss : REGISTRY.values()) {
                try {
                    ss.close();
                } catch (IOException ignored) { /* NOP */ }
            }
            REGISTRY.clear();
            for (Socket client : CLIENTS) {
                try {
                    client.close();
                } catch (IOException ignored) { /* 继续关闭其他连接 */ }
            }
            CLIENTS.clear();
        }
        System.out.println("[TestServer] All ports shutdown.");
    }

    // ====================================================================
    //  LineProtocol 处理 —— 逐行读文本命令 → 返回 CRLF 结尾文本响应
    // ====================================================================

    /**
     * 读取并处理一条连接上的文本命令。
     *
     * @param client 服务端已接入的客户端 Socket，处理结束后由本方法关闭
     */
    private static void handleLineClient(Socket client) {
        try (InputStream in = client.getInputStream();
             OutputStream out = client.getOutputStream()) {
            client.setTcpNoDelay(true);

            // 小缓冲：逐字符积累直到遇到 \n，保证正确切分 CRLF 帧
            ByteArrayOutputStream lineBuf = new ByteArrayOutputStream();
            byte[] readBuf = new byte[1024];
            boolean shouldDisconnectAfterResponse = false;

            while (!client.isClosed() && GLOBAL_RUNNING.get()) {
                int n = in.read(readBuf);
                if (n < 0) break;  // 对端关闭

                // 把收到的字节追加到行缓冲
                for (int i = 0; i < n; i++) {
                    byte b = readBuf[i];
                    lineBuf.write(b);

                    if (b == '\n') {
                        // 凑齐一帧（CRLF 结尾）
                        String cmd = lineBuf.toString(StandardCharsets.UTF_8).trim();
                        lineBuf.reset();

                        boolean keepAlive = handleLineCommand(cmd, out);
                        if (!keepAlive) {
                            shouldDisconnectAfterResponse = true;
                            break;
                        }
                    }
                }

                // 防止客户端发送大量无换行符数据导致 OOM
                if (lineBuf.size() > 1024 * 1024) {
                    System.err.println("[Line ] Line buffer overflow (>1MB), disconnecting");
                    break;
                }

                if (shouldDisconnectAfterResponse) break;
            }
        } catch (IOException e) {
            System.err.println("[Line ] Client error: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("[Line ] Client interrupted");
        } finally {
            try {
                client.close();
            } catch (IOException ignored) { /* NOP */ }
            System.out.println("[Line ] Disconnected: " + client.getRemoteSocketAddress());
        }
    }

    /**
     * 处理一条 LineProtocol 命令。
     *
     * @param cmd 已去除行尾和首尾空白的 UTF-8 命令文本
     * @param out 当前连接的响应输出流，由连接处理方法负责关闭
     * @return true 表示保持连接，false 表示命令要求断连
     */
    private static boolean handleLineCommand(String cmd, OutputStream out) throws IOException, InterruptedException {
        System.out.println("[Line ] CMD: " + cmd);

        // ---------- 正常命令 ----------
        if (cmd.equalsIgnoreCase("MEAS:VOLT?")) {
            writeAll(out, "VOLT:1.234\r\n".getBytes(StandardCharsets.UTF_8));
            return true;
        }

        // 带延迟版本 —— 模拟慢仪器
        if (cmd.startsWith("MEAS:VOLT?")) {
            // 格式 "MEAS:VOLT? #3" 或 "MEAS:VOLT? #3000"
            String[] parts = cmd.split("#", 2);
            if (parts.length == 2) {
                try {
                    int delayMs = Integer.parseInt(parts[1].trim());
                    Thread.sleep(Math.min(delayMs, 60_000));  // 最多等 60s 防 hang
                } catch (NumberFormatException ignored) {
                    // 格式不对就不加延迟
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            writeAll(out, "VOLT:1.234\r\n".getBytes(StandardCharsets.UTF_8));
            return true;
        }

        if (cmd.equalsIgnoreCase("PING")) {
            writeAll(out, "PONG\r\n".getBytes(StandardCharsets.UTF_8));
            return true;
        }

        if (cmd.equalsIgnoreCase("STATUS?")) {
            writeAll(out, "READY\r\n".getBytes(StandardCharsets.UTF_8));
            return true;
        }

        // ---------- 测试场景命令 ----------

        // PUSH → 服务端主动推 3 条异步数据
        if (cmd.equalsIgnoreCase("PUSH")) {
            String[] pushes = {"ASYNC:DATA1\r\n", "ASYNC:DATA2\r\n", "ASYNC:DATA3\r\n"};
            for (String p : pushes) {
                writeAll(out, p.getBytes(StandardCharsets.UTF_8));
                Thread.sleep(200);  // 间隔让客户端有机会分别收到
            }
            return true;
        }

        // STICKY → 一次 write 粘 3 帧（测试粘包处理）
        if (cmd.equalsIgnoreCase("STICKY")) {
            byte[] sticky = (
                    "STICKY:FRAME1\r\n" +
                            "STICKY:FRAME2\r\n" +
                            "STICKY:FRAME3\r\n"
            ).getBytes(StandardCharsets.UTF_8);
            writeAll(out, sticky);
            return true;
        }

        // FRAG → 把一帧拆成 5 次小 write（测试拆包处理）
        if (cmd.equalsIgnoreCase("FRAG")) {
            String full = "FRAG:COMPLETE_RESPONSE\r\n";
            byte[] bytes = full.getBytes(StandardCharsets.UTF_8);
            // 故意按 2 字节一段拆开
            for (int i = 0; i < bytes.length; i += 2) {
                int end = Math.min(i + 2, bytes.length);
                out.write(bytes, i, end - i);
                out.flush();
                Thread.sleep(30);  // 每次间隔 30ms，模拟网络分片
            }
            return true;
        }

        // DISCONNECT → 处理完后主动关 socket（测试客户端自动重连）
        if (cmd.equalsIgnoreCase("DISCONNECT")) {
            writeAll(out, "OK, disconnecting...\r\n".getBytes(StandardCharsets.UTF_8));
            return false;  // 返回 false → 外层循环 break → socket 关闭
        }

        // BYE → 正常断开
        if (cmd.equalsIgnoreCase("BYE")) {
            writeAll(out, "BYE\r\n".getBytes(StandardCharsets.UTF_8));
            return false;
        }

        // EXIT → 关闭整个 TestServer（调试用）
        if (cmd.equalsIgnoreCase("EXIT")) {
            writeAll(out, "SHUTTING_DOWN\r\n".getBytes(StandardCharsets.UTF_8));
            GLOBAL_RUNNING.set(false);
            SHUTDOWN_LATCH.countDown();
            return false;
        }

        // ---------- 默认 ----------
        writeAll(out, ("OK\r\n").getBytes(StandardCharsets.UTF_8));
        return true;
    }

    // ====================================================================
    //  LengthFieldProtocol 处理 —— 解析 AA LEN_H LEN_L PAYLOAD CRC 二进制帧
    // ====================================================================

    private static final byte BIN_STX = (byte) 0xAA;

    /**
     * 读取并处理一条连接上的二进制命令。
     *
     * @param client 服务端已接入的客户端 Socket，处理结束后由本方法关闭
     */
    private static void handleBinaryClient(Socket client) {
        try (InputStream in = client.getInputStream();
             OutputStream out = client.getOutputStream()) {
            client.setTcpNoDelay(true);

            ByteArrayOutputStream frameBuf = new ByteArrayOutputStream();
            byte[] readBuf = new byte[2048];

            while (!client.isClosed() && GLOBAL_RUNNING.get()) {
                int n = in.read(readBuf);
                if (n < 0) break;

                // 追加到跨帧缓存
                frameBuf.write(readBuf, 0, n);

                // 防止恶意客户端发送大量无帧数据导致 OOM
                if (frameBuf.size() > 1024 * 1024) {
                    System.err.println("[Bin  ] Frame buffer overflow (>1MB), disconnecting");
                    break;
                }

                // 从缓存里切出完整二进制帧
                byte[] all = frameBuf.toByteArray();
                int cursor = 0;
                List<byte[]> frames = new ArrayList<>();

                while (cursor < all.length) {
                    // 找 STX
                    while (cursor < all.length && all[cursor] != BIN_STX) cursor++;
                    if (cursor + 4 > all.length) break;  // STX + LEN_H + LEN_L 都没凑齐

                    int payloadLen = ((all[cursor + 1] & 0xFF) << 8) | (all[cursor + 2] & 0xFF);
                    int frameLen = 1 + 2 + payloadLen + 1;
                    if (cursor + frameLen > all.length) break;  // 整帧没凑齐

                    byte expected = xorChecksum(all, cursor, frameLen - 1);
                    byte actual = all[cursor + frameLen - 1];
                    if (expected != actual) {
                        cursor++;  // CRC 不对 → resync，找下一个 STX
                        continue;
                    }

                    frames.add(java.util.Arrays.copyOfRange(all, cursor, cursor + frameLen));
                    cursor += frameLen;
                }

                // 残余写回 frameBuf
                frameBuf.reset();
                if (cursor < all.length)
                    frameBuf.writeBytes(java.util.Arrays.copyOfRange(all, cursor, all.length));

                // 处理每个完整帧
                for (byte[] frame : frames) {
                    handleBinaryFrame(frame, out);
                }
            }
        } catch (IOException e) {
            System.err.println("[Bin  ] Client error: " + e.getMessage());
        } finally {
            try {
                client.close();
            } catch (IOException ignored) { /* NOP */ }
            System.out.println("[Bin  ] Disconnected: " + client.getRemoteSocketAddress());
        }
    }

    /**
     * 处理一帧二进制请求 → 构造响应帧写回。
     *
     * <p>响应帧格式和请求帧相同：AA LEN_H LEN_L PAYLOAD XOR。
     * 响应正文由命令决定，校验值覆盖帧头、长度和正文。
     *
     * @param requestFrame 已组装完整的请求帧，包含起始标记、两字节长度、正文和校验位
     * @param out          用于写出响应帧的当前连接输出流
     */
    private static void handleBinaryFrame(byte[] requestFrame, OutputStream out) throws IOException {
        // 解析 request payload（跳过 STX 1 + LEN 2）
        int payloadLen = ((requestFrame[1] & 0xFF) << 8) | (requestFrame[2] & 0xFF);
        byte[] reqPayload = java.util.Arrays.copyOfRange(requestFrame, 3, 3 + payloadLen);

        String cmd = new String(reqPayload, StandardCharsets.UTF_8).trim();
        System.out.println("[Bin  ] CMD: " + cmd);

        // 根据命令决定响应 payload
        byte[] respPayload;
        if (cmd.equalsIgnoreCase("MEAS:VOLT?")) {
            respPayload = "VOLT:1.234".getBytes(StandardCharsets.UTF_8);
        } else if (cmd.equalsIgnoreCase("PING")) {
            respPayload = "PONG".getBytes(StandardCharsets.UTF_8);
        } else if (cmd.equalsIgnoreCase("STICKY")) {
            // 一次写入多帧粘包响应，验证客户端拆包
            byte[] f1 = buildBinaryFrame("STICKY:F1".getBytes(StandardCharsets.UTF_8));
            byte[] f2 = buildBinaryFrame("STICKY:F2".getBytes(StandardCharsets.UTF_8));
            byte[] f3 = buildBinaryFrame("STICKY:F3".getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[f1.length + f2.length + f3.length];
            System.arraycopy(f1, 0, combined, 0, f1.length);
            System.arraycopy(f2, 0, combined, f1.length, f2.length);
            System.arraycopy(f3, 0, combined, f1.length + f2.length, f3.length);
            writeAll(out, combined);
            return;
        } else if (cmd.equalsIgnoreCase("BADCRC")) {
            // 故意构造 CRC 错误的帧，验证客户端丢弃并最终超时
            respPayload = "BADCRC_RESP".getBytes(StandardCharsets.UTF_8);
            byte[] resp = buildBinaryFrame(respPayload);
            resp[resp.length - 1] ^= 0xFF; // 破坏 CRC
            writeAll(out, resp);
            return;
        } else if (cmd.toUpperCase().startsWith("ECHO:")) {
            respPayload = cmd.getBytes(StandardCharsets.UTF_8);
        } else {
            respPayload = ("OK:" + cmd).getBytes(StandardCharsets.UTF_8);
        }

        // 构造响应帧
        writeAll(out, buildBinaryFrame(respPayload));
    }

    // ====================================================================
    //  工具方法
    // ====================================================================

    /**
     * 构造一个完整的二进制响应帧：AA LEN_H LEN_L PAYLOAD XOR。
     *
     * @param payload 原始响应正文，长度应能用两字节无符号整数表示
     */
    private static byte[] buildBinaryFrame(byte[] payload) {
        int len = payload.length;
        byte[] frame = new byte[1 + 2 + len + 1];
        frame[0] = BIN_STX;
        frame[1] = (byte) (len >>> 8);
        frame[2] = (byte) len;
        System.arraycopy(payload, 0, frame, 3, len);
        frame[frame.length - 1] = xorChecksum(frame, 0, frame.length - 1);
        return frame;
    }

    /**
     * 写出一条完整回复，兼容带缓冲的输出流。
     *
     * @param out  当前连接的输出流，写入后刷新，关闭由调用方负责
     * @param data 本次完整写出的字节，不额外添加分隔符
     */
    private static void writeAll(OutputStream out, byte[] data) throws IOException {
        out.write(data);
        out.flush();
    }

    /**
     * LengthFieldProtocol 使用的异或校验（和客户端 checksum 一致）。
     *
     * @param a   包含待校验帧的字节数组
     * @param off 参与异或的首字节下标，从零开始
     * @param len 从起点开始参与异或的字节数，不含帧尾校验位
     */
    private static byte xorChecksum(byte[] a, int off, int len) {
        byte x = 0;
        for (int i = off; i < off + len; i++) x ^= a[i];
        return x;
    }

    // ====================================================================
    //  独立 main 入口（可选：单独跑这个服务器）
    // ====================================================================

    /**
     * 启动本机模拟仪器并注册退出清理逻辑。
     *
     * @param args 命令行参数，当前服务使用预设端口，不读取参数
     */
    public static void main(String[] args) throws IOException {
        // 注册 JVM 关闭钩子，保证 Ctrl+C 时端口被释放
        Runtime.getRuntime().addShutdownHook(new Thread(TestServer::shutdownAll, "TestServer-Shutdown"));
        startAll();
    }

    // ====================================================================
    //  暴露给外部的"让主线程挂起直到 shutdown"的工具
    // ====================================================================

    /**
     * 阻塞调用线程直到 {@link #shutdownAll()} 被调用。
     * 测试代码里可以这样用：
     * <pre>
     *   TestServer.startLineProtocol(5025);
     *   TestServer.startLengthField(9000);
     *   // ... 跑测试 ...
     *   TestServer.shutdownAll();
     * </pre>
     */
    public static void awaitShutdown() throws InterruptedException {
        // 这里用 CountDownLatch 更优雅，但保持一致性用 sleep 轮询
        while (GLOBAL_RUNNING.get()) Thread.sleep(200);
    }
}
