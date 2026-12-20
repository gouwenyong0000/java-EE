package com.example.v2.transport.reconnect;

import com.example.v2.core.config.ReconnectConfig;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 重连策略类，封装了重连逻辑的判断条件。
 * <p>
 * 根据配置判断重连次数，并计算带抖动的指数退避延迟。
 *
 * @see ReconnectConfig
 */
public final class ReconnectPolicy {

    private final ReconnectConfig config;

    /**
     * 构造函数，创建重连策略。
     *
     * @param config 重连配置，不能为空
     * @throws NullPointerException 如果 config 为空
     */
    public ReconnectPolicy(ReconnectConfig config) {
        this.config = Objects.requireNonNull(config);
    }

    /**
     * 判断是否启用重连。
     *
     * @return 如果启用重连且最大重试次数大于 0 返回 true
     */
    public boolean enabled() {
        return config.enabled() && config.maxAttempts() > 0;
    }

    /**
     * 判断是否可以进行指定次数的重连尝试。
     *
     * @param attempt 重连尝试次数（从 1 开始）
     * @return 如果可以进行此次尝试返回 true
     */
    public boolean canAttempt(int attempt) {
        return enabled() && attempt > 0 && attempt <= config.maxAttempts();
    }

    /**
     * 计算第 n 次尝试之前的退避时间，按毫秒取整。
     *
     * <p>从初始延迟开始逐次翻倍，超过上限一半时直接取上限，避免乘法溢出。
     * 启用抖动后，在基础值附近随机调整，再次限制到最大延迟。
     * 例如初始值为 100 毫秒、上限为 350 毫秒且无抖动时，依次返回 100、200、350、350 毫秒。</p>
     *
     * @param attempt 尝试序号，从 1 开始；非正数返回零延迟
     * @return 本次尝试前需要等待的时间
     */
    public Duration delay(int attempt) {
        if (attempt <= 0) return Duration.ZERO;
        long max = config.maxDelay().toMillis();
        long value = config.initialDelay().toMillis();
        for (int i = 1; i < attempt && value > 0 && value < max; i++) {
            value = value > max / 2 ? max : value * 2;
        }
        if (config.jitterRatio() == 0 || value == 0) return Duration.ofMillis(value);
        double jitter = ThreadLocalRandom.current().nextDouble(-1, 1) * config.jitterRatio();
        return Duration.ofMillis(Math.min(max, Math.round(value * (1 + jitter))));
    }

    /**
     * 获取配置的最大重试次数。
     *
     * @return 最大重试次数
     */
    public int maxAttempts() {
        return config.maxAttempts();
    }
}