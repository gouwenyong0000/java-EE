package com.example.v2.transport.serial;

import com.example.v2.exception.ConnectionException;
import com.example.v2.exception.ErrorCode;
import com.example.v2.transport.Connection;
import com.fazecast.jSerialComm.SerialPort;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** 单次打开的串行字节流。串口只管字节，组帧、等待应答、超时和重连复用客户端。 */
public final class SerialConnection implements Connection {
    /** 隔离本地驱动，使无串口的构建环境也能复验读写与关闭的时序。 */
    interface Port {
        boolean open();
        boolean isOpen();
        int read(byte[] data);
        int write(byte[] data, int offset, int length);
        boolean close();
    }

    private final Port port;
    private final AtomicBoolean started = new AtomicBoolean();
    private volatile boolean closed;
    private volatile boolean connected;

    public SerialConnection(String name, int baudRate) {
        if (name == null || name.isBlank() || baudRate <= 0) throw new IllegalArgumentException("invalid serial port");
        port = new Port() {
            private SerialPort device;

            public boolean open() {
                device = SerialPort.getCommPort(name);
                // 半阻塞读收到首批字节就返回，空闲时定期检查关闭。帧的完成由协议判断。
                return device.setComPortParameters(baudRate, 8, SerialPort.ONE_STOP_BIT, SerialPort.NO_PARITY)
                        && device.setFlowControl(SerialPort.FLOW_CONTROL_DISABLED)
                        && device.setComPortTimeouts(SerialPort.TIMEOUT_READ_SEMI_BLOCKING, 200, 0)
                        && device.openPort();
            }

            public boolean isOpen() { return device != null && device.isOpen(); }
            public int read(byte[] data) { return device.readBytes(data, data.length); }
            public int write(byte[] data, int offset, int length) { return device.writeBytes(data, length, offset); }
            public boolean close() { return device.closePort(); }
        };
    }

    SerialConnection(Port port) { this.port = Objects.requireNonNull(port); }

    @Override public void connect() {
        if (!started.compareAndSet(false, true) || closed)
            throw new ConnectionException(ErrorCode.CLIENT_CLOSED, "串口会话已使用或已关闭", null, false);
        try {
            // 在锁外打开。若打开期间主动关闭，返回后必须释放刚取得的句柄，不能复活旧会话。
            if (!port.open()) throw new IOException("驱动拒绝打开串口");
            synchronized (this) {
                if (closed) throw new IOException("打开串口期间已取消");
                connected = true;
            }
        } catch (IOException | RuntimeException failure) {
            closed = true;
            try { release(); }
            catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw new ConnectionException(ErrorCode.CONNECT_FAILED, "串口打开失败", failure, false);
        }
    }

    @Override public boolean isConnected() { return connected && !closed && port.isOpen(); }

    @Override public int read(byte[] buffer) throws IOException {
        if (!isConnected()) throw new IOException("串口未连接");
        int count = port.read(buffer);
        if (count < 0 || closed) throw new IOException("串口读取失败或已关闭");
        if (count == 0) throw new SocketTimeoutException("串口空闲，保留当前半帧");
        return count;
    }

    @Override public void write(byte[] data) throws IOException {
        // 驱动允许短写，只推进已经被接收的前缀。零进度立即失败，避免忙等或重复发送。
        for (int offset = 0; offset < data.length;) {
            if (!isConnected()) throw new IOException("串口未连接");
            int written = port.write(data, offset, data.length - offset);
            if (written <= 0 || written > data.length - offset) throw new IOException("串口写入失败");
            offset += written;
        }
    }

    @Override public synchronized void close() {
        closed = true;
        // 尚在 open 时由打开方负责回收，避免同时操作驱动的半初始化句柄。
        if (connected) release();
    }

    private void release() {
        if (port.isOpen() && !port.close()) throw new ConnectionException("串口关闭失败");
        connected = false;
    }
}
