package com.example.v2.bootstrap;

import com.example.v2.api.InstrumentClient;
import com.example.v2.client.InstrumentClientImpl;
import com.example.v2.core.config.ClientConfig;
import com.example.v2.protocol.FixedDelimiterProtocol;
import com.example.v2.protocol.Protocol;
import com.example.v2.transport.tcp.TcpConnection;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * 客户端工厂。这里决定使用哪种传输，客户端内部只依赖 Connection 接口。
 * 创建客户端时不打开 Socket，每次建连都由工厂提供一个新的传输对象。
 */
public final class InstrumentClients {
    private InstrumentClients() {}

    /** 常用的文本仪器采用 UTF-8 编码，每条命令以 CRLF 结束。 */
    public static InstrumentClient tcp(String host, int port) {
        return tcp(host, port, FixedDelimiterProtocol.crlf(StandardCharsets.UTF_8), ClientConfig.defaults());
    }

    /** 指定协议和配置，例如二进制设备可传入 LengthFieldProtocol。 */
    public static InstrumentClient tcp(String host, int port, Protocol protocol, ClientConfig config) {
        if (host == null || host.isBlank()) throw new IllegalArgumentException("host is blank");
        return tcp(new InetSocketAddress(host, port), protocol, config);
    }

    /** 多连接管理器和单客户端共用这个创建入口。 */
    public static InstrumentClient tcp(InetSocketAddress address, Protocol protocol, ClientConfig config) {
        Objects.requireNonNull(address, "address");
        if (address.getPort() == 0) throw new IllegalArgumentException("port must be positive");
        // 注入创建连接的工厂。每次调用 Supplier 都得到独立 Socket，已关闭的 Socket 无法再次握手。
        return new InstrumentClientImpl(protocol, config, () -> new TcpConnection(address, config.connectTimeout()));
    }
}
