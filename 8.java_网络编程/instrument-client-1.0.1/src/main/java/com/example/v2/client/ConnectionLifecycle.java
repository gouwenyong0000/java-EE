package com.example.v2.client;

import com.example.v2.api.ConnectionListener;
import com.example.v2.api.ResponseMatcher;
import com.example.v2.core.config.ClientConfig;
import com.example.v2.core.diagnostics.ClientDiagnostics;
import com.example.v2.core.exception.ConnectionException;
import com.example.v2.core.metrics.ClientMetrics;
import com.example.v2.core.model.ConnectionState;
import com.example.v2.protocol.Protocol;
import com.example.v2.transport.Connection;
import com.example.v2.transport.reconnect.ReconnectPolicy;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;

/**
 * 连接生命周期管理器，统一处理显式建连、异常断线、自动恢复和主动关闭。
 *
 * <h2>一、如何区分三种无连接状态</h2>
 * <ul>
 *   <li>尚未连接或网络故障：允许具备自动建连权限的操作取得新会话。</li>
 *   <li>手动断开：{@code disconnected} 为真，必须先显式调用 {@link #connect()}。</li>
 *   <li>永久关闭：{@code closed} 为真，拒绝所有后续建连操作。</li>
 * </ul>
 *
 * <h2>二、并发控制</h2>
 * <p>生命周期操作与重连定时任务共用当前对象的监视器。检查当前会话、切换会话、
 * 注册请求和取消恢复都在锁内进行。等待恢复结果时必须释放锁，否则定时线程无法进入建连流程。</p>
 *
 * <p>一次网络故障可以跨越多个会话，但不能跨越用户的断开操作。
 * 因此用会话对象的身份识别旧连接的回调，用 {@link #generation} 识别断开前提交的任务。</p>
 *
 * @see ReconnectController
 * @see RequestExecutor
 */
final class ConnectionLifecycle {
    /**
     * 一次物理连接独占的资源。
     *
     * <p>接收线程始终使用创建时绑定的请求管理器。即使旧线程晚于新线程退出，
     * 它也无法完成新会话的请求。断线时保存恢复结果，供原请求判断能否重发。</p>
     */
    static final class Session {
        final Connection connection;
        final RequestManager pending = new RequestManager();
        private Receiver receiver;
        private Thread thread;
        /** 这次断线对应的恢复结果。保留在旧会话中，避免重连刚完成时请求线程错过结果。 */
        private CompletableFuture<Session> recovery;

        Session(Connection connection) { this.connection = connection; }
    }

    private final Supplier<? extends Connection> factory;
    private final Protocol protocol;
    private final int bufferSize;
    private final ResponseDispatcher dispatcher;
    private final ClientEventPublisher events;
    private final ClientDiagnostics diagnostics;
    private final ReconnectController<Session> reconnect;
    /** 当前会话。等待首次连接、重连退避、手动断开和关闭时均可能为空。 */
    private Session current;
    private boolean closed;
    private boolean disconnected;
    /** 主动断开或关闭时递增。提交线程可在不获取生命周期锁的情况下记录当前代次。 */
    private volatile long generation;

    /**
     * 创建生命周期管理器，并将同一把锁交给重连控制器。
     *
     * @param factory 每次建连使用的传输工厂
     * @param protocol 为接收线程创建有状态的解码器
     * @param config 提供接收缓冲区大小和重连策略参数
     * @param dispatcher 客户端共享的响应分发器
     * @param events 按状态变更顺序提交连接通知
     * @param diagnostics 记录连接状态和故障原因
     * @param metrics 统计实际执行的重连次数
     */
    ConnectionLifecycle(Supplier<? extends Connection> factory, Protocol protocol, ClientConfig config,
                        ResponseDispatcher dispatcher, ClientEventPublisher events,
                        ClientDiagnostics diagnostics, ClientMetrics metrics) {
        this.factory = Objects.requireNonNull(factory);
        this.protocol = protocol;
        this.bufferSize = config.receiveBufferSize();
        this.dispatcher = dispatcher;
        this.events = events;
        this.diagnostics = diagnostics;
        reconnect = new ReconnectController<>(this, new ReconnectPolicy(config.reconnect()), events, metrics);
    }

    /** 取得提交请求时的代次。网络自动恢复不会改变此值。 */
    long generation() { return generation; }

    /** 同时检查会话是否存在以及底层传输是否仍报告连接有效。 */
    synchronized boolean isConnected() { return current != null && current.connection.isConnected(); }

    /**
     * 显式建立连接，同时解除手动断开标记。
     *
     * <p>已有会话时直接返回。有重连任务时在锁外等待同一个结果。
     * 没有重连任务时立即尝试一次，失败直接通知调用方。</p>
     *
     * @throws ConnectionException 客户端已关闭、建连失败或等待被中断
     */
    void connect() {
        CompletableFuture<Session> active;
        synchronized (this) {
            if (closed) throw new ConnectionException("client is closed");
            disconnected = false;
            if (current != null) return;
            active = reconnect.current();
            if (active == null) {
                open();
                return;
            }
        }
        await(active);
    }

    /**
     * 为一次发送取得可用会话。
     *
     * <p>先验证任务代次，再检查现有连接。允许自动建连时优先复用正在执行的恢复任务；
     * 首次尝试建立连接失败后，才根据重连配置决定是否继续退避重试。</p>
     *
     * @param expected 任务提交时保存的代次
     * @param allowConnect 为真时允许在没有会话的情况下创建或等待连接
     * @return 本次发送使用的会话，注册请求时还需再次检查其有效性
     * @throws ConnectionException 任务已经失效、禁止自动建连或恢复失败
     */
    Session acquire(long expected, boolean allowConnect) {
        CompletableFuture<Session> active;
        synchronized (this) {
            checkGeneration(expected);
            if (current != null) return current;
            if (!allowConnect) throw new ConnectionException("not connected (non-idempotent command)");
            active = reconnect.current();
            if (active == null) {
                try {
                    return open();
                } catch (ConnectionException failure) {
                    active = reconnect.recover(failure, this::open);
                }
            }
        }
        return await(active);
    }

    /** 在锁内检查任务是否仍有效。即使用户断开后又迅速连接，旧任务的代次也不会恢复。 */
    private void checkGeneration(long expected) {
        if (closed) throw new ConnectionException("client is closed");
        if (disconnected || generation != expected) throw new ConnectionException("client disconnected");
    }

    /**
     * 在生命周期锁内建立一个新会话。显式建连和定时重连共用这段初始化逻辑。
     *
     * <p>先建立传输，再构造接收器并发布当前会话。接收线程启动后才记录已连接状态。
     * 连接或接收器初始化失败时关闭本次创建的传输，清除当前会话并向上抛出异常。</p>
     *
     * @return 包含独立接收线程和请求管理器的会话
     */
    private Session open() {
        Session session = new Session(Objects.requireNonNull(factory.get()));
        try {
            session.connection.connect();
            // 两个回调都捕获本次 session，不能在回调执行时再从 current 查找会话。
            session.receiver = new Receiver(session.connection, protocol.newDecoder(),
                    response -> dispatcher.dispatch(session.pending, response),
                    bufferSize, error -> failed(session, error));
            session.thread = ClientThreads.daemon("instrument-receiver", session.receiver);
            current = session;
            session.thread.start();
            diagnostics.recordConnectionStateChange(ConnectionState.CONNECTED);
            events.publish(ConnectionListener::onConnected);
            return session;
        } catch (RuntimeException failure) {
            current = null;
            session.connection.close();
            diagnostics.recordConnectionStateChange(ConnectionState.DIS_CONNECTED);
            throw failure;
        }
    }

    /**
     * 在同一临界区内校验会话并注册请求。
     *
     * <p>取得会话到完成编码之间可能发生断线。如果先检查再在锁外注册，
     * 断线线程可能已经清空请求槽，导致后来注册的请求一直等到超时。</p>
     *
     * @param session 编码前取得的会话
     * @param matcher 本次请求的响应匹配条件
     * @return 写入前已注册的待处理请求
     * @throws ConnectionException 会话已被断开或替换
     */
    synchronized PendingRequest register(Session session, ResponseMatcher matcher) {
        if (current != session) throw new ConnectionException("session ended");
        return session.pending.register(matcher);
    }

    /**
     * 处理接收失败或写入失败。两个线程可能同时报告同一次断线。
     *
     * <p>只有当前会话第一次报告的故障会触发清理。先保存恢复结果，再令等待中的请求失败，
     * 这样被唤醒的请求线程可以直接等待同一轮重连。</p>
     *
     * @param session 报告故障的会话
     * @param cause 读取、解码、分发或写入过程中捕获的异常
     */
    synchronized void failed(Session session, Throwable cause) {
        if (current != session) return;
        var failure = new ConnectionException("connection lost", cause);
        diagnostics.recordError(failure + ": " + cause);
        stop(session, false);
        events.publish(listener -> listener.onDisconnected(cause));
        session.recovery = reconnect.recover(failure, this::open);
        session.pending.fail(failure);
    }

    /**
     * 取得发生故障的会话所对应的恢复结果，不额外发起一次建连。
     *
     * @param session 发送失败的旧会话
     * @param expected 请求提交时的代次
     * @param failure 没有可复用的重连任务时应向上抛出的原始异常
     * @return 恢复后可供重发使用的新会话
     */
    Session recover(Session session, long expected, ConnectionException failure) {
        CompletableFuture<Session> result;
        synchronized (this) {
            checkGeneration(expected);
            result = session.recovery;
            if (result == null) throw failure;
        }
        return await(result);
    }

    /** 在生命周期锁外等待共享结果。单个等待者被中断时恢复中断标志，不取消其他线程等待的重连。 */
    private static Session await(CompletableFuture<Session> result) {
        try {
            return result.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ConnectionException("interrupted waiting for connection", interrupted);
        } catch (ExecutionException error) {
            if (error.getCause() instanceof ConnectionException failure) throw failure;
            throw new ConnectionException("reconnect failed", error.getCause());
        }
    }

    /** 在锁内撤销当前会话，通知接收循环退出，再通过断开或关闭传输解除阻塞中的读取。 */
    private void stop(Session session, boolean closing) {
        current = null;
        session.receiver.stop();
        if (session.thread != Thread.currentThread()) session.thread.interrupt();
        if (closing) session.connection.close();
        else session.connection.disconnect();
        diagnostics.recordConnectionStateChange(closing ? ConnectionState.CLOSED : ConnectionState.DIS_CONNECTED);
    }

    /**
     * 执行主动断开或永久关闭，重复调用同一操作不会反复递增代次。
     *
     * <p>先使排队请求失效，再取消恢复任务，最后停止接收并让在途请求异常完成。
     * 即使当前没有会话，也需要取消退避中的任务并更新诊断状态。</p>
     *
     * @param closing 为真时永久关闭定时器；为假时保留再次显式连接的能力
     */
    synchronized void disconnect(boolean closing) {
        if (closed || (disconnected && !closing)) return;
        generation++;
        disconnected = true;
        closed = closing;
        var reason = new ConnectionException(closing ? "client closed" : "client disconnected");
        reconnect.cancel(reason);
        if (current != null) {
            Session session = current;
            stop(session, closing);
            session.pending.fail(reason);
        } else {
            diagnostics.recordConnectionStateChange(closing ? ConnectionState.CLOSED : ConnectionState.DIS_CONNECTED);
        }
        if (closing) reconnect.close();
        else events.publish(listener -> listener.onDisconnected(null));
    }
}
