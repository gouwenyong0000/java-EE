package com.example.v2.client;

import com.example.v2.api.ResponseMatcher;
import com.example.v2.core.config.ClientConfig;
import com.example.v2.core.exception.ConnectionException;
import com.example.v2.protocol.Protocol;
import com.example.v2.transport.Connection;

import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * 管理当前连接。仅在显式 connect 或下一条命令发送之前尝试建连，没有后台重连线程。
 *
 * <p>一次建连对应一个 Session。若旧接收线程稍后才返回，它只能访问原来的请求槽。
 * 用户主动断开时还会递增代次，使已经排队、尚未写出的命令失效。</p>
 *
 * <p>建连锁只用于避免多个调用方同时打开 Socket。会话切换、注册和断开使用本对象的
 * 监视器。阻塞的网络连接操作在监视器外执行，关闭客户端时可以立即中止建连。</p>
 */
final class ConnectionLifecycle {
    static final class Session {
        final Connection connection;
        final RequestManager pending = new RequestManager();
        private Receiver receiver;

        Session(Connection connection) { this.connection = connection; }
    }

    // 单次 read 的缓冲区大小，不限制协议帧长。较长的帧由解码器分次拼接。
    private static final int READ_BUFFER_SIZE = 8192;
    private final Supplier<? extends Connection> factory;
    private final Protocol protocol;
    private final ClientConfig config;
    private final ResponseDispatcher dispatcher;
    // 建连路径先取得 connectLock，再用 this 检查或发布状态。断开只取 this，
    // 即使握手阻塞，仍能通过 connectingTransport.close() 取消本次建连。
    private final Object connectLock = new Object();

    // 发送方只使用已发布的 current。connectingTransport 用于在建连过程中取消握手。
    private Session current;
    private Connection connectingTransport;
    // 首次连接成功后允许按需恢复，手动断开后禁止自动恢复。
    private boolean reconnectAllowed;
    // close 永久置位。disconnect 只收回自动重连权限，之后仍能显式 connect。
    private boolean closed;
    // 主动断开时递增。发送者排队前在锁外读取，拿到发送锁后再校验，防止旧命令跨会话。
    // 网络故障只替换 Session，允许排队中的下一条命令按需重连。
    private volatile long generation;

    ConnectionLifecycle(Supplier<? extends Connection> factory, Protocol protocol,
                        ClientConfig config, ResponseDispatcher dispatcher) {
        this.factory = Objects.requireNonNull(factory);
        this.protocol = protocol;
        this.config = config;
        this.dispatcher = dispatcher;
    }

    long generation() { return generation; }

    synchronized boolean isConnected() {
        return current != null && current.connection.isConnected();
    }

    void connect() { acquire(generation, true); }

    /** 首次使用和主动断开后必须显式连接。只有网络故障才允许下条命令按需恢复。 */
    Session acquire(long expectedGeneration, boolean explicitConnect) {
        synchronized (connectLock) {
            // 第 0 次是首次尝试，只有建连失败才进入等待和重试。
            for (int attempt = 0; ; attempt++) {
                Connection connection;
                synchronized (this) {
                    checkGeneration(expectedGeneration);
                    if (current != null) return current;
                    if (!explicitConnect && !reconnectAllowed) throw new ConnectionException("请先调用 connect()");
                    connection = Objects.requireNonNull(factory.get());
                    connectingTransport = connection;
                }
                try {
                    connection.connect();
                    return startSession(connection, expectedGeneration);
                } catch (ConnectionException failure) {
                    if (attempt >= config.maxReconnectAttempts()) throw failure;
                } finally {
                    synchronized (this) {
                        connectingTransport = null;
                        if (current == null || current.connection != connection) connection.close();
                    }
                }
                waitForRetry(expectedGeneration);
            }
        }
    }

    private void checkGeneration(long expectedGeneration) {
        if (closed) throw new ConnectionException("客户端已关闭");
        if (expectedGeneration != generation) throw new ConnectionException("客户端已主动断开");
    }

    /** 等待期间释放监视器，主动断开时 notifyAll 会提前结束等待。 */
    private synchronized void waitForRetry(long expectedGeneration) {
        checkGeneration(expectedGeneration);
        long remaining = config.reconnectInterval().toNanos();
        // 虚假唤醒后按同一个截止时间重新计算剩余等待，避免反复等待完整间隔。
        long deadline = System.nanoTime() + remaining;
        while (remaining > 0) {
            try {
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new ConnectionException("等待重连时被中断", interrupted);
            }
            checkGeneration(expectedGeneration);
            remaining = deadline - System.nanoTime();
        }
    }

    private synchronized Session startSession(Connection connection, long expectedGeneration) {
        // 建连期间可能已经收到 disconnect 或 close，不能把旧连接重新发布出去。
        checkGeneration(expectedGeneration);
        var session = new Session(connection);
        session.receiver = new Receiver(connection, protocol.newDecoder(),
                frame -> dispatcher.dispatch(session.pending, frame),
                READ_BUFFER_SIZE, failure -> failed(session, failure));
        // 每次连接都有自己的解码器和线程。线程号可在排查重连问题时区分新旧接收循环。
        Thread thread = new Thread(session.receiver);
        thread.setName("instrument-v2-receiver-" + thread.getId());
        thread.setDaemon(true);
        thread.start();
        current = session;
        reconnectAllowed = true;
        return session;
    }

    /** 检查与注册在同一临界区完成，避免断线后再向旧会话登记请求。 */
    synchronized PendingRequest register(Session session, ResponseMatcher matcher) {
        if (current != session) throw new ConnectionException("连接已断开");
        return session.pending.register(matcher);
    }

    /** 读、写线程可能先后报告同一故障。只清理仍在使用的会话，保留下次建连的权限。 */
    synchronized void failed(Session session, Throwable cause) {
        if (session == current) stop(new ConnectionException("连接已中断", cause));
    }

    synchronized void disconnect(boolean permanent) {
        if (closed) return;
        generation++;
        reconnectAllowed = false;
        closed = permanent;
        notifyAll();
        if (connectingTransport != null) connectingTransport.close();
        if (current != null) stop(new ConnectionException(permanent ? "客户端已关闭" : "客户端已断开"));
    }

    /** 先阻止继续分发，再关闭传输唤醒 read，同时使等待响应的线程立即返回。 */
    private void stop(ConnectionException reason) {
        Session session = current;
        current = null;
        session.receiver.stop();
        session.connection.close();
        session.pending.fail(reason);
    }
}
