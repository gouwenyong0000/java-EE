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
 * @param asyncQueueCapacity 推送队列和回调队列各自的容量，至少为 1，满时淘汰最旧的等待项
 * @param writeTimeout 单次写入与刷新的正时长上限，独立于响应等待时间
 */
public record ClientConfig(Duration connectTimeout, Duration responseTimeout,
                           Duration reconnectInterval, int maxReconnectAttempts, int asyncQueueCapacity,
                           Duration writeTimeout) {

    /**
     * 兼容原五参数入口。未单独指定时，写入与应答各自享有完整的默认响应时长。
     *
     * @param connectTimeout       单次握手时限，至少 1 毫秒，最多为 {@code Integer.MAX_VALUE} 毫秒
     * @param responseTimeout      正时长，写入与应答各自使用该时长独立计时
     * @param reconnectInterval    相邻两次建连尝试的等待间隔，零表示立即重试
     * @param maxReconnectAttempts 首次失败后最多额外尝试的次数，零表示不重试
     * @param asyncQueueCapacity   阻塞推送队列及回调任务队列各自的容量，至少为 1
     */
    public ClientConfig(Duration connectTimeout, Duration responseTimeout, Duration reconnectInterval,
                        int maxReconnectAttempts, int asyncQueueCapacity) {
        this(connectTimeout, responseTimeout, reconnectInterval, maxReconnectAttempts, asyncQueueCapacity, responseTimeout);
    }

    public static ClientConfig defaults() {
        // ① 默认握手最多等待 5 秒，写入返回后另给 10 秒等待应答。
        // 建连失败间隔 1 秒，最多额外重试 3 次，推送队列和回调任务队列各容纳 256 项。
        return new ClientConfig(Duration.ofSeconds(5), Duration.ofSeconds(10),
                Duration.ofSeconds(1), 3, 256);
    }

    public ClientConfig {
        // ① 先要求提供握手时限，后面会转换为 Socket 接口所需的整数毫秒。
        Objects.requireNonNull(connectTimeout, "connectTimeout");
        // ② 要求提供默认响应时限，调用方未单独指定时使用该值。
        Objects.requireNonNull(responseTimeout, "responseTimeout");
        // ③ 重连间隔允许为零，但必须显式给出时长。
        Objects.requireNonNull(reconnectInterval, "reconnectInterval");
        // ④ 握手时限至少为 1 毫秒且不能超过 int 可表示的毫秒数，避免截断为无限等待或溢出。
        if (connectTimeout.compareTo(Duration.ofMillis(1)) < 0
                || connectTimeout.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) > 0) {
            throw new IllegalArgumentException("connectTimeout outside Socket millisecond range");
        }
        // ⑤ 响应等待使用纳秒计时，先排除非正值和无法安全转换成 long 纳秒的时长。
        if (responseTimeout.isNegative() || responseTimeout.isZero()
                || responseTimeout.compareTo(Duration.ofNanos(Long.MAX_VALUE)) > 0) {
            throw new IllegalArgumentException("invalid responseTimeout");
        }
        // 写入看门狗同样按纳秒调度，不能让零或溢出值绕过保护。
        Objects.requireNonNull(writeTimeout, "writeTimeout");
        if (writeTimeout.isNegative() || writeTimeout.isZero()
                || writeTimeout.compareTo(Duration.ofNanos(Long.MAX_VALUE)) > 0) {
            throw new IllegalArgumentException("invalid writeTimeout");
        }
        // ⑥ 重连间隔同样需要能转换为纳秒。零表示失败后无需额外等待即可尝试下一次握手。
        if (reconnectInterval.isNegative() || reconnectInterval.compareTo(Duration.ofNanos(Long.MAX_VALUE)) > 0) {
            throw new IllegalArgumentException("invalid reconnectInterval");
        }
        // ⑦ 只限制额外尝试次数，配置为零时仍允许最初的一次建连。
        if (maxReconnectAttempts < 0) throw new IllegalArgumentException("maxReconnectAttempts < 0");
        // ⑧ 两条异步队列都使用有界数组实现，容量至少为一才能创建队列。
        if (asyncQueueCapacity < 1) throw new IllegalArgumentException("asyncQueueCapacity < 1");
    }
}
