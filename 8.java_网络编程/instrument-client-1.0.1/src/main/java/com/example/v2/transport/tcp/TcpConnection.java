package com.example.v2.transport.tcp;

import com.example.v2.exception.ConnectionException;
import com.example.v2.transport.Connection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.Objects;

/**
 * 基于阻塞式 Socket 的 TCP 传输。一个实例只持有一个 Socket。
 *
 * <h2>读写分工</h2>
 * <p>TCP 提供有序字节流。一次 read 可能只返回半帧，也可能同时读到多帧。
 * 本类只收发字节，由协议解码器识别边界。接收线程可以持续阻塞在 read 上，
 * 发送线程独立等待响应，关闭 Socket 会唤醒阻塞的读操作。</p>
 *
 * <h2>超时与断线</h2>
 * <p>connect 的超时只限制建连。空闲仪器可能长时间不发数据，因此不把读取空闲
 * 当成请求超时。响应等待时间由请求执行器控制，网络断开后本实例不再复用。</p>
 */
public final class TcpConnection implements Connection {
    private static final Logger log = LoggerFactory.getLogger(TcpConnection.class);
    private final Socket transport = new Socket();
    private volatile Socket socket = transport;
    private final javax.net.ssl.SSLContext tls;
    private final InetSocketAddress address;
    private final int connectTimeoutMillis;

    /**
     * 创建一次握手使用的 TCP 传输对象。
     *
     * @param address        远端仪器的主机和监听端口
     * @param connectTimeout 单次连接时限，转换为毫秒后须在 1 至 {@code Integer.MAX_VALUE} 之间，不限制应答等待
     */
    public TcpConnection(InetSocketAddress address, Duration connectTimeout) {
        this(address, connectTimeout, null);
    }

    public TcpConnection(InetSocketAddress address, Duration connectTimeout, javax.net.ssl.SSLContext tls) {
        this.tls = tls;
        // ① 保存本次连接的目标地址，避免进入握手后才发现地址缺失。
        this.address = Objects.requireNonNull(address);
        // ② 将时限转换为 Socket 接受的整数毫秒数，超出 int 范围时直接报错，避免强转溢出。
        connectTimeoutMillis = Math.toIntExact(connectTimeout.toMillis());
        // ③ 拒绝换算后不足一毫秒的值，防止零被 Socket 解释为无限等待。
        if (connectTimeoutMillis <= 0) throw new IllegalArgumentException("connect timeout below 1 ms");
    }

    @Override
    public void connect() {
        try {
            // ① 禁用 Nagle 算法，减少短命令等待前一批数据确认后才发出的延迟。
            socket.setTcpNoDelay(true);
            // ② 启用 TCP 保活，探测周期由操作系统决定。单次应答的等待时限由请求执行器控制。
            socket.setKeepAlive(true);
            // ③ 使用指定毫秒数限制本次握手，连接成功后该时限不会自动应用到读取操作。
            // 主机名在会话锁外解析。每轮重建传输都重新查询，仍受 JVM DNS 缓存约束。
            InetSocketAddress target = address.isUnresolved()
                    ? new InetSocketAddress(address.getHostString(), address.getPort()) : address;
            transport.connect(target, connectTimeoutMillis);
            if (tls != null) {
                var secure = (javax.net.ssl.SSLSocket) tls.getSocketFactory().createSocket(
                        transport, address.getHostString(), address.getPort(), true);
                socket = secure;
                var parameters = secure.getSSLParameters();
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
                secure.setSSLParameters(parameters);
                secure.setSoTimeout(connectTimeoutMillis);
                secure.startHandshake();
                secure.setSoTimeout(0);
            }
        } catch (IOException failure) {
            // ④ 配置套接字或握手发生 I/O 异常时先关闭本次 Socket，再交由上层决定是否重试。
            close();
            // ⑤ 附带目标地址和底层原因，方便区分不同仪器的连接故障。
            throw new ConnectionException(failure instanceof java.net.SocketTimeoutException
                    ? com.example.v2.exception.ErrorCode.CONNECT_TIMEOUT
                    : com.example.v2.exception.ErrorCode.CONNECT_FAILED,
                    "connect failed: " + address, failure, false);
        }
    }

    /**
     * 从当前连接读取一批原始字节。
     *
     * @param buffer 用于接收数据的非空字节数组，只有本次实际读取的区间有效
     */
    @Override
    public int read(byte[] buffer) throws IOException {
        // ① 从输入流读取一批可用字节。返回值只表示本次字节数，负值代表 EOF，帧边界由协议识别。
        return socket.getInputStream().read(buffer);
    }

    /**
     * 写出完整报文并刷新当前连接的输出流。
     *
     * @param data 已由协议编码器组装的完整帧，传输层不会再补帧头或行尾
     */
    @Override
    public void write(byte[] data) throws IOException {
        // ① 取得本连接的输出流，发送顺序已由请求执行器的发送锁保证。
        var output = socket.getOutputStream();
        // ② 写出完整帧的字节。一次 write() 在对端可能对应多次 read()。
        output.write(data);
        // ③ 刷新输出流。成功返回只说明本地写操作完成，仍需从协议应答判断仪器是否执行命令。
        output.flush();
    }

    @Override
    public boolean isConnected() {
        // ① 同时检查曾经连通和本地尚未关闭。远端静默断线通常要等后续读写才能发现。
        return socket.isConnected() && !socket.isClosed();
    }

    @Override
    public void close() {
        try {
            // ① 关闭 Socket 及关联输入输出流，使阻塞中的接收线程有机会退出。
            // 先终止底层阻塞读写，再回收 JSSE 包装，避免 close 等待对端的 TLS 消息。
            try { transport.close(); }
            finally { if (socket != transport) socket.close(); }
        } catch (IOException failure) {
            // ② 记录清理失败及目标地址，避免关闭异常覆盖最初触发清理的网络错误。
            log.warn("关闭连接失败 {}", address, failure);
        }
    }
}
