package com.example.v2.core.config;

import java.time.Duration;
import java.util.Objects;

/**
 * 客户端配置类，定义 InstrumentClient 的所有可配置参数。
 *
 * <h2>设计模式</h2>
 * <p>该类使用 <b>Builder 模式</b>创建，支持链式调用设置配置项。
 * 通过 {@link #builder()} 获取 Builder 实例，配置完成后调用 {@link Builder#build()} 构建实例。</p>
 *
 * <h2>配置项总览</h2>
 * <table>
 *   <caption>客户端配置项及作用范围</caption>
 *   <tr><th>分类</th><th>配置项</th><th>说明</th></tr>
 *   <tr><td rowspan="2">超时</td><td>{@link #connectTimeout}</td><td>TCP 连接建立超时</td></tr>
 *   <tr><td>{@link #responseTimeout}</td><td>供调用方选用的响应等待时间</td></tr>
 *   <tr><td rowspan="3">Socket</td><td>{@link #socketReadTimeoutMillis}</td><td>Socket SO_TIMEOUT</td></tr>
 *   <tr><td>{@link #receiveBufferSize}</td><td>接收缓冲区大小 (SO_RCVBUF)</td></tr>
 *   <tr><td>{@link #sendBufferSize}</td><td>发送缓冲区大小 (SO_SNDBUF)</td></tr>
 *   <tr><td rowspan="3">异步队列</td><td>{@link #asyncQueueCapacity}</td><td>无法匹配的响应队列容量</td></tr>
 *   <tr><td>{@link #asyncRequestQueueCapacity}</td><td>待执行的异步请求数量上限</td></tr>
 *   <tr><td>{@link #overflowPolicy}</td><td>队列溢出时的处理策略</td></tr>
 *   <tr><td rowspan="2">TCP 选项</td><td>{@link #tcpNoDelay}</td><td>禁用 Nagle 算法，降低延迟</td></tr>
 *   <tr><td>{@link #keepAlive}</td><td>启用 TCP keepalive 检测存活</td></tr>
 *   <tr><td>关闭</td><td>{@link #soLingerSeconds}</td><td>Socket 关闭时的滞留时间</td></tr>
 *   <tr><td>重发</td><td>{@link #requestMaxRetries}</td><td>每条幂等命令的重发次数上限</td></tr>
 *   <tr><td>重连</td><td>{@link #reconnect}</td><td>自动重连策略配置</td></tr>
 * </table>
 *
 * <h2>使用示例</h2>
 * <pre>{@code
 * ClientConfig config = ClientConfig.builder()
 *     .connectTimeout(Duration.ofSeconds(10))
 *     .responseTimeout(Duration.ofSeconds(30))
 *     .receiveBufferSize(16384)
 *     .overflowPolicy(ClientConfig.OverflowPolicy.BLOCK)
 *     .reconnect(ReconnectConfig.defaults())
 *     .build();
 * }</pre>
 *
 * @see Builder
 * @see ReconnectConfig
 * @see OverflowPolicy
 */
public final class ClientConfig {

    private final Duration connectTimeout;
    private final Duration responseTimeout;
    private final int socketReadTimeoutMillis;
    private final int receiveBufferSize;
    private final int sendBufferSize;
    private final int soLingerSeconds;
    private final int asyncQueueCapacity;
    private final int asyncRequestQueueCapacity;
    private final OverflowPolicy overflowPolicy;
    private final boolean tcpNoDelay;
    private final boolean keepAlive;
    private final ReconnectConfig reconnect;
    private final int requestMaxRetries;

    /** 从构建器复制配置，并在所有参数设置完毕后解析未单独指定的命令重发上限。 */
    private ClientConfig(Builder b) {
        connectTimeout = b.connectTimeout;
        responseTimeout = b.responseTimeout;
        socketReadTimeoutMillis = b.socketReadTimeoutMillis;
        receiveBufferSize = b.receiveBufferSize;
        sendBufferSize = b.sendBufferSize;
        soLingerSeconds = b.soLingerSeconds;
        asyncQueueCapacity = b.asyncQueueCapacity;
        asyncRequestQueueCapacity = b.asyncRequestQueueCapacity;
        overflowPolicy = b.overflowPolicy;
        tcpNoDelay = b.tcpNoDelay;
        keepAlive = b.keepAlive;
        reconnect = b.reconnect;
        requestMaxRetries = b.requestMaxRetries == null ? reconnect.maxAttempts() : b.requestMaxRetries;
    }

    /** 创建带默认值的构建器，每次调用都返回独立实例。 */
    public static Builder builder() {
        return new Builder();
    }

    /** 使用 {@link Builder} 的全部默认值创建不可变配置。 */
    public static ClientConfig defaults() {
        return builder().build();
    }

    /** 单次 TCP 建连的超时时间，默认 5 秒。 */
    public Duration connectTimeout() {
        return connectTimeout;
    }

    /** 供调用方选用的响应等待时间，默认 10 秒。调用 request 时仍须显式传入超时参数。 */
    public Duration responseTimeout() {
        return responseTimeout;
    }

    /** 单次 Socket 读取的超时毫秒数，默认 0。读超时后接收循环继续等待，不会直接判定请求超时。 */
    public int socketReadTimeoutMillis() {
        return socketReadTimeoutMillis;
    }

    /** 接收缓冲区大小，默认 8192 字节。同时用于 Socket 接收缓冲区建议值和接收线程的读取数组。 */
    public int receiveBufferSize() {
        return receiveBufferSize;
    }

    /** Socket 发送缓冲区的建议大小，默认 8192 字节。 */
    public int sendBufferSize() {
        return sendBufferSize;
    }

    /** 异步请求工作队列容量，默认 128。队列已满时新请求以异常结束。 */
    public int asyncRequestQueueCapacity() {
        return asyncRequestQueueCapacity;
    }

    /** Socket 关闭时的滞留秒数，默认 -1，沿用系统默认行为。 */
    public int soLingerSeconds() {
        return soLingerSeconds;
    }

    /** 异步响应队列容量，默认 256。数据回调、连接通知和 BLOCK 写入任务队列分别使用这一容量。 */
    public int asyncQueueCapacity() {
        return asyncQueueCapacity;
    }

    /** 异步响应消费队列的溢出策略，默认 {@link OverflowPolicy#DROP_OLDEST}。 */
    public OverflowPolicy overflowPolicy() {
        return overflowPolicy;
    }

    /** 是否禁用 Nagle 算法，默认启用 TCP_NODELAY。 */
    public boolean tcpNoDelay() {
        return tcpNoDelay;
    }

    /** 是否启用 TCP 保活探测，默认开启。探测周期由系统控制。 */
    public boolean keepAlive() {
        return keepAlive;
    }

    /** 每条幂等命令允许重发的次数，首次发送不计入。 */
    public int requestMaxRetries() { return requestMaxRetries; }

    /** 网络重连策略参数，默认值见 {@link ReconnectConfig#defaults()}。 */
    public ReconnectConfig reconnect() {
        return reconnect;
    }

    /** 未匹配响应的消费队列已满时采取的策略。异步请求队列和监听器任务队列各有独立的拒绝处理。 */
    public enum OverflowPolicy {
        /** 移除队首较早的响应，优先保留新数据。适合关注最近读数的场景。 */
        DROP_OLDEST,
        /** 保留已经排队的响应，放弃新到达的数据。 */
        DROP_NEWEST,
        /** 独立写入线程阻塞等待空间。其有界缓冲区满时丢弃新数据并计数。 */
        BLOCK,
        /** 抛出异常，由接收线程报告故障。启用重连策略时可能引发重连。 */
        FAIL
    }

    /** 配置构建器。各设置方法返回当前实例，修改构建器不会改变已经构建的配置。 */
    public static final class Builder {

        private Duration connectTimeout = Duration.ofSeconds(5);
        private Duration responseTimeout = Duration.ofSeconds(10);
        private int socketReadTimeoutMillis = 0;
        private int receiveBufferSize = 8192;
        private int sendBufferSize = 8192;
        private int soLingerSeconds = -1;
        private int asyncQueueCapacity = 256;
        private int asyncRequestQueueCapacity = 128;
        private OverflowPolicy overflowPolicy = OverflowPolicy.DROP_OLDEST;
        private boolean tcpNoDelay = true;
        private boolean keepAlive = true;
        private Integer requestMaxRetries;
        private ReconnectConfig reconnect = ReconnectConfig.defaults();

        /**
         * 设置单次 TCP 建连的超时时间。
         *
         * @param v 正时长，独立于响应等待时间
         * @return 当前构建器
         */
        public Builder connectTimeout(Duration v) {
            Objects.requireNonNull(v, "connectTimeout");
            if (v.isZero() || v.isNegative()) {
                throw new IllegalArgumentException("connectTimeout must be > 0, got: " + v);
            }
            connectTimeout = v;
            return this;
        }

        /**
         * 设置供调用方选用的响应等待时间。
         *
         * @param v 正时长，可在请求时传入 {@code config.responseTimeout()}
         * @return 当前构建器
         */
        public Builder responseTimeout(Duration v) {
            Objects.requireNonNull(v, "responseTimeout");
            if (v.isZero() || v.isNegative()) {
                throw new IllegalArgumentException("responseTimeout must be > 0, got: " + v);
            }
            responseTimeout = v;
            return this;
        }

        /**
         * 设置单次 Socket 读取的超时毫秒数。
         *
         * @param v 非负毫秒数，0 表示不设置读取期限
         * @return 当前构建器
         */
        public Builder socketReadTimeoutMillis(int v) {
            if (v < 0) {
                throw new IllegalArgumentException("socketReadTimeoutMillis must be >= 0, got: " + v);
            }
            socketReadTimeoutMillis = v;
            return this;
        }

        /**
         * 设置接收缓冲区大小。
         *
         * @param v 正字节数；一次读取可能包含多个协议帧或一个帧的片段
         * @return 当前构建器
         */
        public Builder receiveBufferSize(int v) {
            if (v <= 0) {
                throw new IllegalArgumentException("receiveBufferSize must be > 0, got: " + v);
            }
            receiveBufferSize = v;
            return this;
        }

        /**
         * 设置Socket 发送缓冲区的建议大小。
         *
         * @param v 正字节数，实际容量由操作系统决定
         * @return 当前构建器
         */
        public Builder sendBufferSize(int v) {
            if (v <= 0) {
                throw new IllegalArgumentException("sendBufferSize must be > 0, got: " + v);
            }
            sendBufferSize = v;
            return this;
        }

        /**
         * 设置Socket 关闭时的滞留秒数。
         *
         * @param v -1 表示不设置，0 到 65535 表示启用指定秒数的 SO_LINGER
         * @return 当前构建器
         */
        public Builder soLingerSeconds(int v) {
            if (v < -1 || v > 65535) {
                throw new IllegalArgumentException("soLingerSeconds must be -1 (disabled) or between 0 and 65535");
            }
            soLingerSeconds = v;
            return this;
        }

        /**
         * 设置异步响应队列容量。
         *
         * @param v 正整数，每个队列单独计数，不包含正在执行的任务
         * @return 当前构建器
         */
        public Builder asyncQueueCapacity(int v) {
            if (v <= 0) {
                throw new IllegalArgumentException("asyncQueueCapacity must be > 0, got: " + v);
            }
            asyncQueueCapacity = v;
            return this;
        }

        /**
         * 设置异步请求工作队列容量。
         *
         * @param v 正整数，不包含正在执行的请求
         * @return 当前构建器
         */
        public Builder asyncRequestQueueCapacity(int v) {
            if (v <= 0) {
                throw new IllegalArgumentException("asyncRequestQueueCapacity must be > 0, got: " + v);
            }
            asyncRequestQueueCapacity = v;
            return this;
        }

        /**
         * 设置异步响应消费队列的溢出策略。
         *
         * @param v 非空策略，仅用于未匹配的响应
         * @return 当前构建器
         */
        public Builder overflowPolicy(OverflowPolicy v) {
            overflowPolicy = Objects.requireNonNull(v);
            return this;
        }

        /**
         * 设置是否禁用 Nagle 算法。
         *
         * @param v 为真时禁用 Nagle 算法，减少小报文等待
         * @return 当前构建器
         */
        public Builder tcpNoDelay(boolean v) {
            tcpNoDelay = v;
            return this;
        }

        /**
         * 设置是否启用 TCP 保活探测。
         *
         * @param v 为真时设置 SO_KEEPALIVE，业务响应超时仍由请求单独控制
         * @return 当前构建器
         */
        public Builder keepAlive(boolean v) {
            keepAlive = v;
            return this;
        }

        /**
         * 设置每条幂等命令允许重发的次数。
         *
         * @param value 非负次数，0 表示禁用命令重发，仍允许网络自动恢复
         * @return 当前构建器
         */
        public Builder requestMaxRetries(int value) {
            if (value < 0) throw new IllegalArgumentException("requestMaxRetries < 0");
            requestMaxRetries = value;
            return this;
        }

        /**
         * 设置网络重连策略参数。
         *
         * @param v 非空配置，决定一次网络恢复的尝试上限与退避时间
         * @return 当前构建器
         */
        public Builder reconnect(ReconnectConfig v) {
            reconnect = Objects.requireNonNull(v);
            return this;
        }

        /** 创建配置快照。若未单独设置命令重发次数，则采用当前重连配置的最大尝试次数。 */
        public ClientConfig build() {
            return new ClientConfig(this);
        }
    }
}