package com.example.v2.core.config;

import java.time.Duration;
import java.util.Objects;

/**
 * 重连配置类，定义了自动重连策略的各项参数。
 * <p>
 * 该配置采用指数退避算法，随着重试次数增加，重连延迟会逐渐增长。
 * 支持配置最大重试次数、初始延迟、最大延迟以及随机抖动。
 *
 * <p>延迟计算公式：</p>
 * <ul>
 *   <li>基础延迟按指数增长：initialDelay * 2^(attempt-1)，不超过 maxDelay</li>
 *   <li>可选添加随机抖动来避免多客户端同时重连造成的雷鸣群效应</li>
 * </ul>
 *
 * <p>使用示例：</p>
 * <pre>{@code
 * ReconnectConfig config = new ReconnectConfig(
 *     true,                           // enabled
 *     5,                              // maxAttempts
 *     Duration.ofSeconds(1),         // initialDelay
 *     Duration.ofSeconds(60),        // maxDelay
 *     0.3                             // jitterRatio (30%)
 * );
 * }</pre>
 *
 * @param enabled 是否允许自动恢复连接
 * @param maxAttempts 每轮恢复的最大建连次数，0 表示禁用
 * @param initialDelay 第一次重连前的等待时间，按毫秒计算
 * @param maxDelay 退避时间上限，必须能用 long 类型的毫秒数表示
 * @param jitterRatio 随机抖动比例，取值为 0 到 1 之间的有限数
 * @see ClientConfig.Builder#reconnect
 */
public record ReconnectConfig(
        boolean enabled,
        int maxAttempts,
        Duration initialDelay,
        Duration maxDelay,
        double jitterRatio
) {

    /**
     * 创建默认重连配置。
     * <p>
     * 默认配置：
     * - enabled: true
     * - maxAttempts: 3
     * - initialDelay: 1 秒
     * - maxDelay: 30 秒
     * - jitterRatio: 0.20 (20%)
     *
     * @return 默认重连配置
     */
    public static ReconnectConfig defaults() {
        return new ReconnectConfig(true, 3, Duration.ofSeconds(1), Duration.ofSeconds(30), 0.20);
    }

    /**
     * 构造函数，校验参数有效性。
     *
     * @param enabled      是否启用重连
     * @param maxAttempts  最大重试次数，不能为负数
     * @param initialDelay 初始延迟，不能为空，不能为负数
     * @param maxDelay     最大延迟，不能为空，不能为负数，且必须 >= initialDelay
     * @param jitterRatio  抖动比例，必须在 0..1 范围内
     * @throws IllegalArgumentException 如果参数无效
     */
    public ReconnectConfig {
        Objects.requireNonNull(initialDelay);
        Objects.requireNonNull(maxDelay);
        if (maxDelay.compareTo(Duration.ofMillis(Long.MAX_VALUE)) > 0)
            throw new IllegalArgumentException("maxDelay exceeds millisecond range");
        if (maxAttempts < 0) throw new IllegalArgumentException("maxAttempts < 0");
        if (initialDelay.isNegative() || maxDelay.isNegative() || maxDelay.compareTo(initialDelay) < 0)
            throw new IllegalArgumentException("invalid reconnect delay");
        if (!Double.isFinite(jitterRatio) || jitterRatio < 0 || jitterRatio > 1) throw new IllegalArgumentException("jitterRatio must be 0..1");
    }
}
