package com.example.v2.core.config;

import java.time.Duration;
import java.util.Objects;

/**
 * 与 V1 一样，常用参数集中在一个不可变配置中。地址和协议在创建客户端时传入。
 *
 * <p>例如，额外重连次数为 2 时，建连失败后最多再试 2 次，总共最多 3 次。
 * 重试只发生在写出命令之前。响应超时与建连超时分别计时。</p>
 *
 * @param connectTimeout 单次 TCP 建连时限，至少 1 毫秒
 * @param responseTimeout 未单独指定超时时，写入后等待匹配响应的时限
 * @param reconnectInterval 建连失败后相邻两次尝试的间隔，允许为零
 * @param maxReconnectAttempts 额外尝试次数，0 表示首次失败即返回
 * @param asyncQueueCapacity 未匹配响应的缓冲容量，按帧计，队列满时淘汰最旧的数据
 */
public record ClientConfig(Duration connectTimeout, Duration responseTimeout,
                           Duration reconnectInterval, int maxReconnectAttempts, int asyncQueueCapacity) {

    public static ClientConfig defaults() {
        return new ClientConfig(Duration.ofSeconds(5), Duration.ofSeconds(10),
                Duration.ofSeconds(1), 3, 256);
    }

    public ClientConfig {
        Objects.requireNonNull(connectTimeout, "connectTimeout");
        Objects.requireNonNull(responseTimeout, "responseTimeout");
        Objects.requireNonNull(reconnectInterval, "reconnectInterval");
        if (connectTimeout.compareTo(Duration.ofMillis(1)) < 0
                || connectTimeout.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) > 0) {
            throw new IllegalArgumentException("connectTimeout outside Socket millisecond range");
        }
        if (responseTimeout.isNegative() || responseTimeout.isZero()
                || responseTimeout.compareTo(Duration.ofNanos(Long.MAX_VALUE)) > 0) {
            throw new IllegalArgumentException("invalid responseTimeout");
        }
        if (reconnectInterval.isNegative() || reconnectInterval.compareTo(Duration.ofNanos(Long.MAX_VALUE)) > 0) {
            throw new IllegalArgumentException("invalid reconnectInterval");
        }
        if (maxReconnectAttempts < 0) throw new IllegalArgumentException("maxReconnectAttempts < 0");
        if (asyncQueueCapacity < 1) throw new IllegalArgumentException("asyncQueueCapacity < 1");
    }
}
