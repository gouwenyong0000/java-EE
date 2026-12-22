package com.example.v2.transport.tcp;

import com.example.v2.core.exception.ConnectionException;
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
    private final Socket socket = new Socket();
    private final InetSocketAddress address;
    private final int connectTimeoutMillis;

    public TcpConnection(InetSocketAddress address, Duration connectTimeout) {
        this.address = Objects.requireNonNull(address);
        connectTimeoutMillis = Math.toIntExact(connectTimeout.toMillis());
        if (connectTimeoutMillis <= 0) throw new IllegalArgumentException("connect timeout below 1 ms");
    }

    @Override
    public void connect() {
        try {
            // 仪器通常发送短命令，减少等待合并小报文的延迟。
            socket.setTcpNoDelay(true);
            // TCP 保活的探测间隔由操作系统决定。业务应答是否超时仍由请求执行器判断。
            socket.setKeepAlive(true);
            socket.connect(address, connectTimeoutMillis);
        } catch (IOException failure) {
            close();
            throw new ConnectionException("connect failed: " + address, failure);
        }
    }

    @Override
    public int read(byte[] buffer) throws IOException {
        return socket.getInputStream().read(buffer);
    }

    @Override
    public void write(byte[] data) throws IOException {
        var output = socket.getOutputStream();
        output.write(data);
        // flush 返回只能说明本地写操作已完成。对端是否解析并执行命令，仍需检查协议应答。
        output.flush();
    }

    @Override
    public boolean isConnected() {
        // isConnected() 只说明曾经建连成功，关闭后仍可能返回 true。
        return socket.isConnected() && !socket.isClosed();
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException failure) {
            log.warn("关闭连接失败 {}", address, failure);
        }
    }
}
