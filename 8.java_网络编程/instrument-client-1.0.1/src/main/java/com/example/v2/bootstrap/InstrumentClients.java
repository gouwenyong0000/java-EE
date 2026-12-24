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
    // ① 工厂只提供静态创建入口，私有构造器阻止外部创建无状态的工厂实例。
    private InstrumentClients() {}

    /**
     * 常用的文本仪器采用 UTF-8 编码，每条命令以 CRLF 结束。
     *
     * @param host 非空且非空白的主机名或 IP 地址
     * @param port 远端仪器的 TCP 端口，范围为 1 至 65535
     */
    public static InstrumentClient tcp(String host, int port) {
        // ① 选用 UTF-8、回车换行分隔和默认超时配置，再交给统一工厂创建客户端。
        return tcp(host, port, FixedDelimiterProtocol.crlf(StandardCharsets.UTF_8), ClientConfig.defaults());
    }

    /**
     * 指定协议和配置，例如二进制设备可传入 LengthFieldProtocol。
     *
     * @param host     非空且非空白的主机名或 IP 地址
     * @param port     远端仪器的 TCP 端口，范围为 1 至 65535
     * @param protocol 提供字符集和编解码器的协议，每次建连应创建独立解码器
     * @param config   该客户端的超时、重连和推送队列容量配置
     */
    public static InstrumentClient tcp(String host, int port, Protocol protocol, ClientConfig config) {
        // ① 在创建网络地址前拒绝空主机名，避免空值被解释为本机地址。
        if (host == null || host.isBlank()) throw new IllegalArgumentException("host is blank");
        // ② 组装主机与端口，随后与直接提供地址的入口共用校验和装配流程。
        return tcp(new InetSocketAddress(host, port), protocol, config);
    }

    /**
     * 多连接管理器和单客户端共用这个创建入口。
     *
     * @param address  目标仪器的网络地址，端口范围为 1 至 65535
     * @param protocol 提供字符集和编解码器的协议，每次建连应创建独立解码器
     * @param config   该客户端的超时、重连和推送队列容量配置
     */
    public static InstrumentClient tcp(InetSocketAddress address, Protocol protocol, ClientConfig config) {
        // ① 先校验地址引用，避免在延迟执行的连接工厂中才发现配置缺失。
        Objects.requireNonNull(address, "address");
        // ② 目标端口不能为零，防止把本地动态分配端口的写法用于远端地址。
        if (address.getPort() == 0) throw new IllegalArgumentException("port must be positive");
        // ③ 注入创建传输的工厂。每次握手都取得独立 Socket，已关闭的实例无法重新连接。
        return new InstrumentClientImpl(protocol, config, () -> new TcpConnection(address, config.connectTimeout()));
    }
}
