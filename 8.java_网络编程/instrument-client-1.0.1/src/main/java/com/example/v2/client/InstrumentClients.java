package com.example.v2.client;

import com.example.v2.api.InstrumentClient;
import com.example.v2.engine.DefaultInstrumentClient;
import com.example.v2.config.ClientConfig;
import com.example.v2.protocol.DelimiterProtocol;
import com.example.v2.protocol.Protocol;
import com.example.v2.transport.tcp.TcpConnection;
import com.example.v2.transport.serial.SerialConnection;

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

    /** 创建多设备管理器，分别限制并行设备数和未完成操作总数。 */
    public static DeviceGroup group(int parallelism, int capacity) {
        return new DeviceGroup(parallelism, capacity);
    }

    /**
     * 常用的文本仪器采用 UTF-8 编码，每条命令以 CRLF 结束。
     *
     * @param host 非空且非空白的主机名或 IP 地址
     * @param port 远端仪器的 TCP 端口，范围为 1 至 65535
     */
    public static InstrumentClient tcp(String host, int port) {
        // ① 选用 UTF-8、回车换行分隔和默认超时配置，再交给统一工厂创建客户端。
        return tcp(host, port, DelimiterProtocol.crlf(StandardCharsets.UTF_8), ClientConfig.defaults());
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
        return tcp(InetSocketAddress.createUnresolved(host, port), protocol, config);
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
        return new DefaultInstrumentClient(protocol, config, () -> new TcpConnection(address, config.connectTimeout()));
    }

    /**
     * TLS 沿用 TCP 的建连和资源管理。可用 {@link TlsContexts} 加载 PKCS12，握手时校验目标主机身份。
     * @param host 证书对应的设备主机名
     * @param port 服务端口
     * @param protocol 帧协议
     * @param config 客户端配置
     * @param context 已初始化的 JSSE 上下文，可配置双向认证
     */
    public static InstrumentClient tls(String host, int port, Protocol protocol, ClientConfig config,
                                       javax.net.ssl.SSLContext context) {
        if (host == null || host.isBlank() || port <= 0) throw new IllegalArgumentException("invalid endpoint");
        Objects.requireNonNull(context);
        var address = InetSocketAddress.createUnresolved(host, port);
        return new DefaultInstrumentClient(protocol, config,
                () -> new TcpConnection(address, config.connectTimeout(), context));
    }

    /**
     * 打开 8N1、无流控的串口。仅在 connect 时访问设备，每次恢复重新获取驱动实例。
     * @param port 系统串口名称，例如 COM5 或 /dev/ttyUSB0
     * @param baudRate 设备使用的正整数波特率
     * @param protocol 帧边界与编解码规则
     * @param config 排队、请求、写入和重连配置
     */
    public static InstrumentClient serial(String port, int baudRate, Protocol protocol, ClientConfig config) {
        if (port == null || port.isBlank() || baudRate <= 0) throw new IllegalArgumentException("invalid serial port");
        return new DefaultInstrumentClient(protocol, config, () -> new SerialConnection(port, baudRate));
    }
}
