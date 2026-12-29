package com.example.v2.config;

import java.time.Duration;
import java.util.Objects;
import java.util.function.Predicate;
import com.example.v2.model.Command;
import com.example.v2.model.Response;

/**
 * 与 V1 一样，常用参数集中在一个不可变配置中。地址和协议在创建客户端时传入。
 *
 * <p>例如，额外重连次数为 2 时，建连失败后最多再试 2 次，总共最多 3 次。
 * 命令默认不重发。响应超时与建连超时分别计时。</p>
 *
 * @param connectTimeout 单次 TCP 建连时限，至少 1 毫秒
 * @param responseTimeout 未单独指定超时时，写入后等待匹配响应的时限
 * @param reconnectInterval 建连失败后相邻两次尝试的间隔，允许为零
 * @param maxReconnectAttempts 额外尝试次数，0 表示首次失败即返回
 * @param asyncQueueCapacity 推送队列和回调队列各自的容量，至少为 1，满时淘汰最旧的等待项
 * @param writeTimeout 单次写入与刷新的正时长上限，独立于响应等待时间
 * @param sendQueueTimeout 发送锁等待上限，零表示不单独限制
 * @param requestTotalTimeout 含排队、握手、写入和应答的总预算，零表示不启用
 * @param frameTimeout 单个半帧从首段起算的硬时限
 * @param maxQueueBytes 每条推送队列的帧与正文数组字节预算
 * @param overflowPolicy 队列溢出处理方式
 * @param autoReconnect 网络断开后是否主动重连
 * @param maxReconnectInterval 指数退避最大间隔
 * @param heartbeatInterval 探测前最短空闲时间
 * @param heartbeatTimeout 心跳应答时限
 * @param heartbeatCommand 心跳命令，为空时不启动心跳
 * @param heartbeatMatcher 与心跳命令成对指定的匹配条件
 * @param minSendInterval 连续两次发送之间的最短间隔，零表示关闭限频
 * @param circuitThreshold 触发冷却的连续链路故障次数，零表示关闭熔断
 * @param clearPushOnReconnect 建立新物理连接时丢弃旧推送积压，保留监听订阅
 * @param stableConnectionTime 连接稳定运行多久后重置后台恢复退避次数
 * @param circuitCooldown 暂停自动恢复和按需重连的冷却时长
 */
public record ClientConfig(Duration connectTimeout, Duration responseTimeout,
                           Duration reconnectInterval, int maxReconnectAttempts, int asyncQueueCapacity,
                           Duration writeTimeout,
                           Duration sendQueueTimeout,
                           Duration requestTotalTimeout,
                           Duration frameTimeout,
                           long maxQueueBytes,
                           OverflowPolicy overflowPolicy,
                           boolean autoReconnect,
                           Duration maxReconnectInterval,
                           Duration heartbeatInterval,
                           Duration heartbeatTimeout,
                           Command heartbeatCommand,
                           Predicate<Response> heartbeatMatcher,
                           Duration minSendInterval, int circuitThreshold, Duration circuitCooldown,
                           boolean clearPushOnReconnect, Duration stableConnectionTime) {

    /** 兼容原完整构造器。旧客户端重连后仍然可以读取历史推送。 */
    public ClientConfig(Duration connectTimeout, Duration responseTimeout,
                           Duration reconnectInterval, int maxReconnectAttempts, int asyncQueueCapacity,
                           Duration writeTimeout,
                           Duration sendQueueTimeout,
                           Duration requestTotalTimeout,
                           Duration frameTimeout,
                           long maxQueueBytes,
                           OverflowPolicy overflowPolicy,
                           boolean autoReconnect,
                           Duration maxReconnectInterval,
                           Duration heartbeatInterval,
                           Duration heartbeatTimeout,
                           Command heartbeatCommand,
                           Predicate<Response> heartbeatMatcher,
                           Duration minSendInterval, int circuitThreshold, Duration circuitCooldown) {
        this(connectTimeout, responseTimeout, reconnectInterval, maxReconnectAttempts,
                asyncQueueCapacity, writeTimeout, sendQueueTimeout, requestTotalTimeout,
                frameTimeout, maxQueueBytes, overflowPolicy, autoReconnect,
                maxReconnectInterval, heartbeatInterval, heartbeatTimeout, heartbeatCommand,
                heartbeatMatcher, minSendInterval, circuitThreshold, circuitCooldown,
                false, Duration.ofSeconds(30));
    }

    public enum OverflowPolicy { DROP_OLDEST, DROP_NEWEST, FAIL }

    /** 旧入口保留原有排队和总时限语义，主动重连和心跳由调用方明确开启。 */
    public ClientConfig(Duration connectTimeout, Duration responseTimeout, Duration reconnectInterval,
                        int maxReconnectAttempts, int asyncQueueCapacity, Duration writeTimeout) {
        this(connectTimeout, responseTimeout, reconnectInterval, maxReconnectAttempts, asyncQueueCapacity,
                writeTimeout, Duration.ZERO, Duration.ZERO, Duration.ofMinutes(5), 4194304L,
                OverflowPolicy.DROP_OLDEST, false, Duration.ofSeconds(30), Duration.ofSeconds(30),
                Duration.ofSeconds(3), null, null, Duration.ZERO, 0, Duration.ofSeconds(30));
    }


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
        if (maxQueueBytes <= 0) throw new IllegalArgumentException("maxQueueBytes");
        Objects.requireNonNull(overflowPolicy);
        for (Duration d : new Duration[]{sendQueueTimeout, requestTotalTimeout, frameTimeout,
                maxReconnectInterval, heartbeatInterval, heartbeatTimeout, minSendInterval, circuitCooldown, stableConnectionTime}) {
            if (d.isNegative() || d.compareTo(Duration.ofNanos(Long.MAX_VALUE)) > 0)
                throw new IllegalArgumentException("invalid duration: " + d);
        }
        if (frameTimeout.isZero() || heartbeatTimeout.isZero() || heartbeatInterval.isZero()
                || maxReconnectInterval.isZero() || (heartbeatCommand == null) != (heartbeatMatcher == null))
            throw new IllegalArgumentException("invalid heartbeat, frame timeout or backoff");
        if (stableConnectionTime.isZero()) throw new IllegalArgumentException("stableConnectionTime");
        if (circuitThreshold < 0 || circuitCooldown.isZero()) throw new IllegalArgumentException("invalid circuit breaker");
        if (autoReconnect && (reconnectInterval.isZero() || maxReconnectInterval.compareTo(reconnectInterval) < 0))
            throw new IllegalArgumentException("auto reconnect requires positive bounded backoff");
    }

    public static Builder builder() { return new Builder(); }

    /** 每次 build 均快照当前字段，已创建的客户端不会随构建器变化。 */
    public static final class Builder {
        private Duration connectTimeout = Duration.ofSeconds(5);
        private Duration responseTimeout = Duration.ofSeconds(10);
        private Duration reconnectInterval = Duration.ofSeconds(1);
        private int maxReconnectAttempts = 3;
        private int asyncQueueCapacity = 256;
        private Duration writeTimeout = Duration.ofSeconds(10);
        private Duration sendQueueTimeout = Duration.ZERO;
        private Duration requestTotalTimeout = Duration.ZERO;
        private Duration frameTimeout = Duration.ofMinutes(5);
        private long maxQueueBytes = 4194304L;
        private OverflowPolicy overflowPolicy = OverflowPolicy.DROP_OLDEST;
        private boolean autoReconnect = false;
        private Duration maxReconnectInterval = Duration.ofSeconds(30);
        private Duration heartbeatInterval = Duration.ofSeconds(30);
        private Duration heartbeatTimeout = Duration.ofSeconds(3);
        private Command heartbeatCommand = null;
        private Predicate<Response> heartbeatMatcher = null;

        /** @param value 单次握手时限 */
        public Builder connectTimeout(Duration value) { connectTimeout = value; return this; }

        /** @param value 默认应答时限 */
        public Builder responseTimeout(Duration value) { responseTimeout = value; return this; }

        /** @param value 初始退避间隔 */
        public Builder reconnectInterval(Duration value) { reconnectInterval = value; return this; }

        /** @param value 额外建连次数 */
        public Builder maxReconnectAttempts(int value) { maxReconnectAttempts = value; return this; }

        /** @param value 每个推送队列和异步提交队列的条数上限 */
        public Builder asyncQueueCapacity(int value) { asyncQueueCapacity = value; return this; }

        /** @param value 单次写入时限 */
        public Builder writeTimeout(Duration value) { writeTimeout = value; return this; }

        /** @param value 发送锁等待上限，零表示不单独限制 */
        public Builder sendQueueTimeout(Duration value) { sendQueueTimeout = value; return this; }

        /** @param value 含排队、握手、写入和应答的总预算，零表示不启用 */
        public Builder requestTotalTimeout(Duration value) { requestTotalTimeout = value; return this; }

        /** @param value 单个半帧从首段起算的硬时限 */
        public Builder frameTimeout(Duration value) { frameTimeout = value; return this; }

        /** @param value 每条推送队列的帧与正文数组字节预算 */
        public Builder maxQueueBytes(long value) { maxQueueBytes = value; return this; }

        /** @param value 队列溢出处理方式 */
        public Builder overflowPolicy(OverflowPolicy value) { overflowPolicy = value; return this; }

        /** @param value 网络断开后是否主动重连 */
        public Builder autoReconnect(boolean value) { autoReconnect = value; return this; }

        /** @param value 指数退避最大间隔 */
        public Builder maxReconnectInterval(Duration value) { maxReconnectInterval = value; return this; }

        /** @param value 探测前最短空闲时间 */
        public Builder heartbeatInterval(Duration value) { heartbeatInterval = value; return this; }

        /** @param value 心跳应答时限 */
        public Builder heartbeatTimeout(Duration value) { heartbeatTimeout = value; return this; }

        /** 心跳只在空闲时使用发送权，匹配器与业务匹配器同样在接收线程运行。 */
        public Builder heartbeat(Command command, Predicate<Response> matcher) {
            heartbeatCommand = Objects.requireNonNull(command);
            heartbeatMatcher = Objects.requireNonNull(matcher);
            return this;
        }

        private Duration minSendInterval = Duration.ZERO;
        private int circuitThreshold;
        private Duration circuitCooldown = Duration.ofSeconds(30);

        /** @param value 上一次写出成功后到下一次发送的最短间隔 */
        public Builder minSendInterval(Duration value) { minSendInterval = value; return this; }

        /**
         * @param threshold 连续故障阈值，0 关闭
         * @param cooldown 熔断后等待多久才允许再次自动建连
         */
        public Builder circuitBreaker(int threshold, Duration cooldown) {
            circuitThreshold = threshold;
            circuitCooldown = cooldown;
            return this;
        }

        private boolean clearPushOnReconnect;
        private Duration stableConnectionTime = Duration.ofSeconds(30);

        /** @param enabled 新连接是否只接受本会话的推送，默认保留已经排队的历史数据 */
        public Builder clearPushOnReconnect(boolean enabled) { clearPushOnReconnect = enabled; return this; }

        /** @param value 恢复退避计数清零所需的连续连接时长，默认 30 秒 */
        public Builder stableConnectionTime(Duration value) { stableConnectionTime = value; return this; }

        public ClientConfig build() {
            return new ClientConfig(connectTimeout, responseTimeout, reconnectInterval,
                    maxReconnectAttempts, asyncQueueCapacity, writeTimeout,
                    sendQueueTimeout, requestTotalTimeout, frameTimeout,
                    maxQueueBytes, overflowPolicy, autoReconnect,
                    maxReconnectInterval, heartbeatInterval, heartbeatTimeout,
                    heartbeatCommand, heartbeatMatcher, minSendInterval, circuitThreshold, circuitCooldown,
                    clearPushOnReconnect, stableConnectionTime);
        }
    }
}
