package com.example.v2.bootstrap;

import com.example.v2.api.InstrumentClient;

import com.example.v2.client.InstrumentClientImpl;
import com.example.v2.core.config.ClientConfig;
import com.example.v2.core.config.ReconnectConfig;
import com.example.v2.protocol.Protocol;
import com.example.v2.transport.tcp.TcpConnection;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Objects;

/**
 * InstrumentClient 工厂类，提供便捷的 TCP 客户端创建方法。
 * <p>
 * 该类采用静态工厂模式，负责根据传入的协议和配置创建相应的 InstrumentClient 实例。
 * <p>工厂保存创建传输实例所需的地址和配置。构建客户端时不会打开 Socket，
 * 显式连接、首次允许自动建连的发送以及后续恢复均通过工厂提供的函数创建独立连接。</p>
 *
 * @see InstrumentClient
 * @see ClientConfig
 * @see Protocol
 */
public final class InstrumentClients {

    private InstrumentClients() {
    }

    /**
     * 根据完整的 Socket 地址、协议和配置创建 TCP 客户端实例。
     *
     * @param address  服务器的 IP 地址和端口号，不能为空
     * @param protocol 通信协议，用于编码请求和解码响应，不能为空
     * @param config   客户端配置，包含超时、重连等参数，不能为空
     * @return 配置好的 InstrumentClient 实例
     * @throws NullPointerException 如果任何一个参数为 null
     */
    public static InstrumentClient tcp(InetSocketAddress address, Protocol protocol, ClientConfig config) {
        return new InstrumentClientImpl(
                Objects.requireNonNull(address),
                Objects.requireNonNull(protocol),
                Objects.requireNonNull(config),
                () -> new TcpConnection(address, config)
        );
    }

    /**
     * 根据主机名、端口号、协议和配置创建 TCP 客户端实例。
     * <p>
     * 这是创建客户端的便捷方法，适用于只知道主机名和端口号的场景。
     *
     * @param host     服务器主机名或 IP 地址，不能为空
     * @param port     服务器端口号，有效范围 1-65535
     * @param protocol 通信协议，用于编码请求和解码响应，不能为空
     * @param config   客户端配置，包含超时、重连等参数，不能为空
     * @return 配置好的 InstrumentClient 实例
     * @throws NullPointerException 如果 host 或 protocol 或 config 为 null
     */
    public static InstrumentClient tcp(String host, int port, Protocol protocol, ClientConfig config) {
        return tcp(new InetSocketAddress(host, port), protocol, config);
    }

    /**
     * 创建一个构建器，用于以流式 API 构建 InstrumentClient。
     *
     * @param host     服务器主机名或 IP 地址
     * @param port     服务器端口号
     * @param protocol 通信协议
     * @return 构建器实例
     */
    public static Builder builder(String host, int port, Protocol protocol) {
        return new Builder(new InetSocketAddress(host, port), protocol);
    }

    /**
     * 流式构建器，支持链式调用配置客户端。
     *
     * <p>使用示例：</p>
     * <pre>{@code
     * InstrumentClient client = InstrumentClients.builder("localhost", 5025, FixedDelimiterProtocol.crlf(StandardCharsets.UTF_8))
     *     .connectTimeout(Duration.ofSeconds(10))
     *     .responseTimeout(Duration.ofSeconds(5))
     *     .build();
     * }</pre>
     */
    public static final class Builder {
        private final InetSocketAddress address;
        private final Protocol protocol;
        private final ClientConfig.Builder configBuilder = ClientConfig.builder();

        private Builder(InetSocketAddress address, Protocol protocol) {
            this.address = Objects.requireNonNull(address);
            this.protocol = Objects.requireNonNull(protocol);
        }

        /**
         * 复制完整配置到当前构建器。调用后仍可通过单项设置覆盖复制的值。
         *
         * <p>命令重发上限会复制为已解析的具体值。之后单独修改重连次数不会改变这个值。</p>
         *
         * @param config 要复制的配置
         * @return 当前构建器
         */
        public Builder config(ClientConfig config) {
            Objects.requireNonNull(config);
            configBuilder.connectTimeout(config.connectTimeout())
                    .responseTimeout(config.responseTimeout())
                    .socketReadTimeoutMillis(config.socketReadTimeoutMillis())
                    .receiveBufferSize(config.receiveBufferSize())
                    .sendBufferSize(config.sendBufferSize())
                    .soLingerSeconds(config.soLingerSeconds())
                    .asyncQueueCapacity(config.asyncQueueCapacity())
                    .asyncRequestQueueCapacity(config.asyncRequestQueueCapacity())
                    .overflowPolicy(config.overflowPolicy())
                    .tcpNoDelay(config.tcpNoDelay())
                    .keepAlive(config.keepAlive())
                    .requestMaxRetries(config.requestMaxRetries())
                    .reconnect(config.reconnect());
            return this;
        }

        /**
         * 设置连接超时。
         */
        public Builder connectTimeout(Duration timeout) {
            configBuilder.connectTimeout(timeout);
            return this;
        }

        /**
         * 设置响应超时。
         */
        public Builder responseTimeout(Duration timeout) {
            configBuilder.responseTimeout(timeout);
            return this;
        }

        /**
         * 设置 Socket 读超时。
         */
        public Builder socketReadTimeoutMillis(int millis) {
            configBuilder.socketReadTimeoutMillis(millis);
            return this;
        }

        /**
         * 设置接收缓冲区大小。
         */
        public Builder receiveBufferSize(int size) {
            configBuilder.receiveBufferSize(size);
            return this;
        }

        /**
         * 设置发送缓冲区大小。
         */
        public Builder sendBufferSize(int size) {
            configBuilder.sendBufferSize(size);
            return this;
        }

        /**
         * 设置 SO_LINGER 时间。
         */
        public Builder soLingerSeconds(int seconds) {
            configBuilder.soLingerSeconds(seconds);
            return this;
        }

        /**
         * 设置每条幂等命令的重发上限。
         */
        public Builder requestMaxRetries(int value) {
            configBuilder.requestMaxRetries(value);
            return this;
        }

        /** 设置网络重连次数、退避时间和随机抖动。命令重发上限可通过 {@link #requestMaxRetries(int)} 单独设置。 */
        public Builder reconnect(ReconnectConfig reconnect) {
            configBuilder.reconnect(reconnect);
            return this;
        }

        /**
         * 设置队列溢出策略。
         */
        public Builder overflowPolicy(ClientConfig.OverflowPolicy policy) {
            configBuilder.overflowPolicy(policy);
            return this;
        }

        /**
         * 设置 TCP NODELAY。
         */
        public Builder tcpNoDelay(boolean enabled) {
            configBuilder.tcpNoDelay(enabled);
            return this;
        }

        /**
         * 设置 TCP KEEPALIVE。
         */
        public Builder keepAlive(boolean enabled) {
            configBuilder.keepAlive(enabled);
            return this;
        }

        /**
         * 构建客户端。
         *
         * @return 配置好的 InstrumentClient 实例
         */
        public InstrumentClient build() {
            return tcp(address, protocol, configBuilder.build());
        }
    }
}