package com.example.v1.engine;

import java.time.Duration;

/**
 * 客户端连接配置。创建时校验地址和超时，连接期间配置保持不变。
 *
 * <p>{@link #defaults} 默认在写入或刷新失败时重发一次。设备可能已经收到原命令，
 * 触发采样、累加计数等不能重复执行的操作应将 retrySendOnWriteFailure 设为 false。
 *
 * @param host                    服务端主机地址（必须非空，如 "192.168.1.10" 或 "127.0.0.1"）
 * @param port                    服务端端口（必须在 1~65535 之间，常用 5025 是 SCPI 默认端口）
 * @param connectTimeout          TCP 三次握手超时（默认 5s；太长会卡启动，太短在 NAT 后可能不够）
 * @param responseTimeout         单次写入及等待响应的总时限（默认 10 秒，最长 5 分钟）
 * @param socketReadTimeout       socket.setSoTimeout 的值（默认 500ms，0 表示空闲时持续阻塞）
 * @param reconnectInterval       重连间隔（默认 1s；两次 connect 失败之间的休眠时间）
 * @param maxReconnectAttempts    最大额外重连次数（默认 3，总共最多尝试 {@code max+1} 次）
 * @param retrySendOnWriteFailure 写入或刷新异常时重连并重发一次（默认 true，不能重复执行的指令应设为 false）
 */
public record SocketClientConfig(
        String host,
        int port,
        Duration connectTimeout,
        Duration responseTimeout,
        Duration socketReadTimeout,
        Duration reconnectInterval,
        int maxReconnectAttempts,
        boolean retrySendOnWriteFailure) {

    public SocketClientConfig {
        // 主机和端口是连接的最基础参数，缺失或越界都必须直接拒绝。
        if (host == null || host.isBlank()) throw new IllegalArgumentException("host is blank");
        if (port < 1 || port > 65535) throw new IllegalArgumentException("invalid port");
        if (connectTimeout == null || connectTimeout.isNegative() || connectTimeout.isZero())
            throw new IllegalArgumentException("connectTimeout must be positive");
        if (responseTimeout == null || responseTimeout.isNegative() || responseTimeout.isZero())
            throw new IllegalArgumentException("responseTimeout must be positive");
        if (socketReadTimeout == null || socketReadTimeout.isNegative())
            throw new IllegalArgumentException("socketReadTimeout must not be negative");
        if (reconnectInterval == null || reconnectInterval.isNegative())
            throw new IllegalArgumentException("reconnectInterval must not be negative");
        if (maxReconnectAttempts < 0) throw new IllegalArgumentException("maxReconnectAttempts < 0");
    }

    /**
     * 生成一组常用默认值，适合大多数本地或内网仪器连接场景。
     *
     * @param host 仪器主机名或 IP 地址，不能为 {@code null} 或空白字符串
     * @param port 仪器监听的 TCP 端口，范围为 1 至 65535
     */
    public static SocketClientConfig defaults(String host, int port) {
        return new SocketClientConfig(
                host,
                port,
                Duration.ofSeconds(5),
                Duration.ofSeconds(10),
                Duration.ofMillis(500),
                Duration.ofSeconds(1),
                3,
                true);
    }
}
