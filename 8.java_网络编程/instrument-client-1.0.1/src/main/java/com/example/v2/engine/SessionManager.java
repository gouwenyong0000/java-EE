package com.example.v2.engine;

import com.example.v2.api.ResponseMatcher;
import com.example.v2.config.ClientConfig;
import com.example.v2.exception.ConnectionException;
import com.example.v2.protocol.Protocol;
import com.example.v2.transport.Connection;

import java.util.Objects;
import java.util.concurrent.*;
import java.util.function.Consumer;
import com.example.v2.exception.ErrorCode;
import com.example.v2.exception.RequestTimeoutException;
import com.example.v2.model.ConnectionState;
import static com.example.v2.model.ConnectionState.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * 管理当前连接。默认按需建连，开启自动恢复后由维护线程串行执行延迟重连。
 *
 * <p>一次建连对应一个 Session。若旧接收线程稍后才返回，它只能访问原来的请求槽。
 * 用户主动断开时还会递增代次，使已经排队、尚未写出的命令失效。</p>
 *
 * <p>建连锁只用于避免多个调用方同时打开 Socket。会话切换、注册和断开使用本对象的
 * 监视器。阻塞的网络连接操作在监视器外执行，关闭客户端时可以立即中止建连。</p>
 */
final class SessionManager {
    static final class Session {
        final Connection connection;
        final PendingRequests pending;
        private FrameReceiver receiver;
        private Thread receiverThread;

        /**
         * ① 保存本次建连的传输对象。每个 Session 独占请求管理器，旧连接读到的帧不会交给新会话匹配。
         *
         * @param connection 已经完成握手、由本会话接管的传输对象
         * @param metrics 跨会话累计的统计数据，记录迟到、重复等无归属应答
         */
        Session(Connection connection, ClientMetricsRecorder metrics) {
            this.connection = connection;
            this.pending = new PendingRequests(metrics.dropped);
        }
    }

    // 单次 read 的缓冲区大小，不限制协议帧长。较长的帧由解码器分次拼接。
    private static final int READ_BUFFER_SIZE = 8192;
    private final Supplier<? extends Connection> factory;
    private final Protocol protocol;
    private final ClientConfig config;
    final ResponseRouter dispatcher;
    private volatile ConnectionState state = NEW;
    private final CopyOnWriteArraySet<Consumer<ConnectionState>> listeners = new CopyOnWriteArraySet<>();
    private final ThreadPoolExecutor events = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), r -> daemon(r, "events"), new ThreadPoolExecutor.DiscardOldestPolicy());
    // 定时检查不等待心跳或握手。后台恢复独占工作线程，避免设备 A 断线拖慢设备 B。
    static final ScheduledThreadPoolExecutor TIMER = scheduler("timer");
    private final ScheduledThreadPoolExecutor maintenance = scheduler("maintenance");
    private ScheduledFuture<?> recovery;
    private ScheduledFuture<?> frameCheck;
    private ScheduledFuture<?> heartbeat;
    private Runnable probe;
    private int recoveryAttempts;
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(SessionManager.class);
    // 同一主动代次内也可能多次断线。后台任务必须同时持有本轮恢复令牌。
    private long recoveryToken;
    private long resumeAt;

    /** 单个会话连续失败时限制自动握手。手动 disconnect 再 connect 可以明确重置。 */
    private void fault() {
        dispatcher.metrics.consecutiveFailures++;
        if (config.circuitThreshold() > 0 && dispatcher.metrics.consecutiveFailures >= config.circuitThreshold())
            resumeAt = System.nanoTime() + config.circuitCooldown().toNanos();
    }

    private long cooldown() {
        return resumeAt == 0 ? 0 : Math.max(0, resumeAt - System.nanoTime());
    }

    synchronized void healthy(Session session) {
        if (current == session) {
            dispatcher.metrics.consecutiveFailures = 0;
            resumeAt = 0;
        }
    }

    /** 发送锁保证同一时间只有一个调用者限频等待。释放会话锁，主动断开可立即唤醒。 */
    synchronized void throttle(Session session, long deadline) {
        while (session == current && lastWrite != 0) {
            long delay = config.minSendInterval().toNanos() - (System.nanoTime() - lastWrite);
            if (delay <= 0) return;
            try {
                TimeUnit.NANOSECONDS.timedWait(this, Math.min(delay, remaining(deadline)));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new ConnectionException(ErrorCode.REQUEST_CANCELLED, "限频等待已取消", interrupted, false);
            }
        }
        if (session != current) throw new ConnectionException("等待写入时连接已断开");
    }
    private long connectedAt;
    volatile long lastWrite;

    static Thread daemon(Runnable task, String role) {
        Thread thread = new Thread(task);
        thread.setName("instrument-v2-" + role + "-" + thread.getId());
        thread.setDaemon(true);
        return thread;
    }

    private static ScheduledThreadPoolExecutor scheduler(String role) {
        var pool = new ScheduledThreadPoolExecutor(1, r -> daemon(r, role));
        pool.setRemoveOnCancelPolicy(true);
        pool.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        pool.setKeepAliveTime(30, TimeUnit.SECONDS);
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    synchronized int inFlight() { return current == null ? 0 : current.pending.inFlight(); }

    ConnectionState state() { return state; }
    synchronized void listen(Consumer<ConnectionState> listener) {
        checkGeneration(generation);
        listeners.add(Objects.requireNonNull(listener));
    }
    void unlisten(Consumer<ConnectionState> listener) { listeners.remove(listener); }
    void heartbeat(Runnable task) { probe = task; }

    // 状态在会话锁内发布，回调由独立有界队列按序执行，禁止持锁调用业务方法。
    private void transition(ConnectionState next) {
        if (state == next) return;
        LOG.debug("client={} session={} state={} next={}", dispatcher.metrics.clientId,
                dispatcher.metrics.sessionId, state, next);
        state = next;
        if (!listeners.isEmpty()) {
            var snapshot = java.util.List.copyOf(listeners);
            events.execute(() -> {
                for (var listener : snapshot) {
                    try { listener.accept(next); }
                    catch (RuntimeException error) {
                        org.slf4j.LoggerFactory.getLogger(SessionManager.class).warn("状态监听失败", error);
                    }
                }
            });
        }
    }

    private long backoff(int attempt) {
        long base = config.reconnectInterval().toNanos();
        if (!config.autoReconnect()) return base;
        long cap = config.maxReconnectInterval().toNanos();
        long delay = (long) Math.min(cap, Math.scalb((double) base, Math.min(62, attempt)));
        return delay - ThreadLocalRandom.current().nextLong(delay / 4 + 1);
    }

    private void scheduleRecovery() {
        if (closed || !reconnectAllowed || !config.autoReconnect() || recoveryAttempts >= config.maxReconnectAttempts()) return;
        long token = ++recoveryToken;
        long expected = generation;
        transition(RECONNECTING);
        recovery = maintenance.schedule(() -> {
            try { acquire(expected, false, 0, token); }
            catch (RuntimeException failure) {
                synchronized (this) {
                    if (token == recoveryToken && generation == expected && current == null && connectingTransport == null && !closed) {
                        transition(DISCONNECTED);
                        scheduleRecovery();
                    }
                }
            }
        }, Math.max(cooldown(), backoff(recoveryAttempts)), TimeUnit.NANOSECONDS);
    }

    /** 心跳只复用空闲连接，不负责建连，也不抢占正在等待的业务调用。 */
    synchronized Session idleSession() {
        long idle = Math.max(config.heartbeatInterval().toNanos(), config.minSendInterval().toNanos());
        long now = System.nanoTime();
        return current != null && !current.pending.multiplexing() && now - connectedAt >= idle && now - dispatcher.metrics.lastRead >= idle
                && now - lastWrite >= idle ? current : null;
    }
    // 建连路径先取得 connectLock，再用 this 检查或发布状态。断开只取 this，
    // 即使握手阻塞，仍能通过 connectingTransport.close() 取消本次建连。
    private final ReentrantLock connectLock = new ReentrantLock();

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

    /**
     * 装配本客户端的会话管理器。
     *
     * @param factory    传输工厂，每次调用均应返回新的、尚未建连的传输实例
     * @param protocol   每次建连成功后用于创建独立解码器的协议
     * @param config     控制建连重试次数和间隔的配置
     * @param dispatcher 跨连接复用的分发器，负责应答匹配和推送投递
     */
    SessionManager(Supplier<? extends Connection> factory, Protocol protocol,
                        ClientConfig config, ResponseRouter dispatcher) {
        // ① 校验并保存连接工厂。这里只记录创建方式，每次尝试建连时再获取新的传输对象。
        this.factory = Objects.requireNonNull(factory);
        // ② 保存协议定义。换连接时重新生成解码器，避免把旧连接的半帧拼到新数据前面。
        this.protocol = protocol;
        // ③ 保留本客户端的重试次数和等待间隔，供建连循环和退避等待使用。
        this.config = config;
        // ④ 复用客户端级分发器，自动重连后原来的监听器和推送读取端仍可使用。
        this.dispatcher = dispatcher;
    }

    // ① 读取 volatile 代次作为调用凭据。发送方排队前记录它，排队后据此识别主动断开。
    long generation() { return generation; }

    synchronized boolean onReceiverThread() {
        return current != null && current.receiverThread == Thread.currentThread();
    }

    synchronized boolean isConnected() {
        // ① 在会话锁内检查当前引用和本地连接状态。建连中的传输尚未发布，查询不会触发握手。
        return current != null && current.connection.isConnected();
    }

    // ① 显式建连取当前代次，传 true 允许首次连接或手动断开后再次连接，永久关闭仍会被拒绝。
    void connect() { acquire(generation, true); }

    /**
     * 首次使用和主动断开后必须显式连接。只有网络故障才允许下条命令按需恢复。
     *
     * @param expectedGeneration 调用开始时记录的会话代次，主动断开后原代次失效
     * @param explicitConnect    显式调用 {@code connect()} 时传 {@code true}，发送路径传 {@code false}，仅允许复用或按需恢复
     */
    Session acquire(long expectedGeneration, boolean explicitConnect) {
        return acquire(expectedGeneration, explicitConnect, 0, 0);
    }

    /**
     * @param expectedGeneration 主动断开前已进入队列的任务不能跨代建连
     * @param explicitConnect 显式连接允许主动探测冷却中的设备
     * @param deadline 请求的单调时钟截止时间，零表示不设总时限
     * @param token 后台恢复任务编号，零表示前台调用。已进入锁等待的任务也必须复核编号
     */
    Session acquire(long expectedGeneration, boolean explicitConnect, long deadline, long token) {
        boolean background = token != 0;
        boolean tookRecovery = false;
        // ① 用 connectLock 串行化整轮建连和重试。其他调用方排在这里，断开操作只需要 this 锁。
        // 等待别人的握手也属于可取消的排队阶段，不能等到握手成功后才发现取消。
        try {
            if (deadline == 0) connectLock.lockInterruptibly();
            else if (!connectLock.tryLock(remaining(deadline), TimeUnit.NANOSECONDS))
                throw expired();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ConnectionException(ErrorCode.REQUEST_CANCELLED, "等待建连时被中断", interrupted, false);
        }
        try {
            // ② attempt 为 0 时先尝试一次，配置中的重连次数仅统计之后的额外尝试。
            for (int attempt = 0; ; attempt++) {
                Connection connection;
                // ③ 短暂取得 this 锁，把会话检查和登记待连接对象放在同一临界区，防止断开操作遗漏它。
                synchronized (this) {
                    // ④ 每轮都重新核对代次。即使调用方等待建连锁期间已断开又重连，旧调用也不能继续。
                    checkGeneration(expectedGeneration);
                    // ⑤ 已有会话时直接复用。这里不发探测包，尚未被发现的远端断线仍可能在读写时暴露。
                    // 业务请求可提前接管退避中的恢复任务。过期任务即使已经在等锁，也不能再建连。
                    if (background && token != recoveryToken) throw new ConnectionException("恢复任务已取消");
                    if (current != null && current.connection.isConnected()) return current;
                    if (current != null) stop(new ConnectionException("本地传输已关闭"));
                    // ⑥ 区分显式连接和发送时的按需重连。首次连接成功前或主动断开后，普通发送无权自行建连。
                    if (!explicitConnect && cooldown() > 0)
                        throw new ConnectionException(ErrorCode.CIRCUIT_OPEN, "连续故障，连接冷却中", null, false);
                    if (!explicitConnect && !reconnectAllowed) throw new ConnectionException("请先调用 connect()");
                    // ⑦ 每次尝试都从工厂取得新传输，已关闭的 Socket 无法重新用于握手。
                    remaining(deadline);
                    // 在建连锁内交接恢复权。只对真正开始的后台尝试计数，前台接管不消耗后台预算。
                    if (background) {
                        recovery = null;
                        recoveryAttempts++;
                    } else if (recovery != null) {
                        tookRecovery = true;
                        recoveryToken++;
                        recovery.cancel(false);
                        recovery = null;
                    }
                    transition(reconnectAllowed ? RECONNECTING : CONNECTING);
                    connection = Objects.requireNonNull(factory.get());
                    // ⑧ 握手前先留下可取消的引用。此时 current 尚未发布，disconnect() 仍能找到并关闭它。
                    connectingTransport = connection;
                }
                ScheduledFuture<?> alarm = null;
                try {
                    // 总预算到期只取消这一轮握手。定时任务与会话发布竞争同一把锁。
                    if (deadline != 0) alarm = TIMER.schedule(() -> {
                        synchronized (this) {
                            if (connectingTransport == connection && current == null) connection.close();
                        }
                    }, remaining(deadline), TimeUnit.NANOSECONDS);
                    // ⑨ 退出 this 锁后才阻塞握手。connectLock 仍由本线程持有，其他建连者不会同时创建第二条连接。
                    dispatcher.metrics.connectAttempts.increment();
                    connection.connect();
                    // ⑩ 握手成功后由 startSession() 再核对代次并启动接收线程。返回前仍会经过下面的 finally。
                    remaining(deadline);
                    return startSession(connection, expectedGeneration);
                } catch (ConnectionException failure) {
                    // ⑪ 仅对 ConnectionException 判断是否还有重试机会。配置为零时首轮失败就抛出原异常。
                    dispatcher.metrics.connectFailures.increment();
                    if (failure.errorCode() == ErrorCode.CONNECT_TIMEOUT) dispatcher.metrics.timeouts.increment();
                    remaining(deadline);
                    if (background || attempt >= config.maxReconnectAttempts()) {
                        synchronized (this) {
                            if (generation == expectedGeneration && !closed) fault();
                        }
                        throw failure;
                    }
                } finally {
                    if (alarm != null) alarm.cancel(false);
                    // ⑫ 成功、失败或取消都要在会话锁内清理临时登记，避免断开线程拿到过期引用。
                    synchronized (this) {
                        // ⑬ 清空握手引用。已发布的传输以后通过 current 管理。
                        connectingTransport = null;
                        // ⑭ 按对象身份保留已接管的连接。握手失败或发布前已取消时，关闭本轮传输再退出或重试。
                        if (current == null || current.connection != connection) connection.close();
                    }
                }
                // ⑮ 只有失败且还有重试次数时才等待。等待期间保留建连顺序，主动断开可提前唤醒本线程。
                waitForRetry(expectedGeneration, attempt, deadline);
            }
        } finally {
            synchronized (this) {
                if (generation == expectedGeneration && !closed && current == null
                        && recovery == null && (state == CONNECTING || state == RECONNECTING)) {
                    transition(DISCONNECTED);
                    // 接管方在握手途中因自身预算耗尽而退出时，纯推送恢复仍应继续。
                    if (tookRecovery) scheduleRecovery();
                }
            }
            connectLock.unlock();
        }
    }

    /**
     * 检查调用是否跨越了主动断开或永久关闭。
     *
     * @param expectedGeneration 调用开始时记录的会话代次，主动断开后原代次失效
     */
    private void checkGeneration(long expectedGeneration) {
        // ① 先检查永久关闭标志。close() 后即使调用方重新取得最新代次，也不能再连接。
        if (closed) throw new ConnectionException(ErrorCode.CLIENT_CLOSED, "客户端已关闭", null, false);
        // ② 再比较调用开始时的代次。网络故障不改变它，主动断开则让先前排队的调用失效。
        if (expectedGeneration != generation) throw new ConnectionException(ErrorCode.REQUEST_CANCELLED, "客户端已主动断开", null, false);
    }

    /**
     * 等待期间释放监视器，主动断开时 notifyAll 会提前结束等待。
     *
     * @param expectedGeneration 等待重试前记录的会话代次，唤醒后再次核对以识别取消
     */
    private synchronized void waitForRetry(long expectedGeneration, int attempt, long totalDeadline) {
        // ① 先排除已经取消的建连，避免在断开通知已经发出后又进入等待。
        checkGeneration(expectedGeneration);
        // ② 将配置间隔换成纳秒。间隔为零时跳过循环，立即进入下一轮尝试。
        long remaining = Math.min(backoff(attempt), remaining(totalDeadline));
        // ③ 用单调时钟固定本轮截止时间，系统时间调整不会改变等待间隔。
        long deadline = System.nanoTime() + remaining;
        // ④ 只在还有剩余时间时等待，虚假唤醒后也要重新检查条件。
        while (remaining > 0) {
            try {
                // ⑤ timedWait 暂时释放 this 锁，断开线程可以进入并调用 notifyAll()。
                // 外层 connectLock 仍由建连者持有，其他调用方不会趁等待期间另开连接。
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            } catch (InterruptedException interrupted) {
                // ⑥ 等待中断会清除中断标志。先恢复标志，再携带原始原因退出建连流程。
                Thread.currentThread().interrupt();
                throw new ConnectionException(ErrorCode.REQUEST_CANCELLED, "等待重连时被中断", interrupted, false);
            }
            // ⑦ 重新拿到 this 锁后先核对代次，区分主动取消和正常到期。
            checkGeneration(expectedGeneration);
            // ⑧ 从原截止时间扣除已用时间，避免每次被唤醒后又等待一个完整间隔。
            remaining = deadline - System.nanoTime();
        }
    }

    /**
     * 启动接收线程并发布已连接的会话。
     *
     * @param connection         本次握手成功的传输对象，供接收线程和发送方共同使用
     * @param expectedGeneration 握手前记录的代次，若期间发生主动断开则禁止发布
     */
    private synchronized Session startSession(Connection connection, long expectedGeneration) {
        // ① 握手在会话锁外完成，期间可能已被主动断开。持锁复查，禁止发布过期连接。
        checkGeneration(expectedGeneration);
        // ② 为这条物理连接创建独立会话，后续请求和故障处理都以此对象作为身份凭据。
        var session = new Session(connection, dispatcher.metrics);
        var correlation = protocol.correlation();
        if (correlation != null) session.pending.correlation = frame -> {
            try {
                return correlation.apply(frame);
            } catch (RuntimeException malformed) {
                dispatcher.metrics.decodeFailures.increment();
                throw new ConnectionException(ErrorCode.DECODE_FAILED, "应答编号解析失败", malformed, true);
            }
        };

        // ③ 为接收循环分配独立解码器。帧回调捕获本次会话的请求管理器，
        // 异常回调也带上同一个会话引用，迟到的故障不会关闭新连接。
        session.receiver = new FrameReceiver(connection, protocol.newDecoder(), session.pending, dispatcher,
                READ_BUFFER_SIZE, failure -> failed(session, failure));
        // ④ 每个会话只启动一个读取线程，按 TCP 字节到达的顺序推进解码器。
        session.receiver.frameLimit = config.frameTimeout().toNanos();
        Thread thread = new Thread(session.receiver);
        session.receiverThread = thread;
        // ⑤ 在线程名中加入线程号，方便从线程栈区分重连前后的接收循环。
        thread.setName("instrument-v2-receiver-" + thread.getId());
        // ⑥ 启动前设置守护标志，避免空闲读操作独自阻止 JVM 退出。
        thread.setDaemon(true);
        // ⑦ 先启动线程再登记会话。即使它立刻读到 EOF，failed() 也要等本方法释放 this 锁。
        dispatcher.newSession();
        dispatcher.metrics.sessionId++;
        thread.start();
        // ⑧ 线程启动成功后才发布 current，其他持同一把锁的调用方随后可取得完整会话。
        current = session;
        // ⑨ 记住已有成功建连记录，网络故障后允许下一次发送按需恢复连接。
        if (reconnectAllowed) dispatcher.metrics.reconnects.increment();
        reconnectAllowed = true;
        connectedAt = System.nanoTime();
        transition(CONNECTED);
        // 读线程可能阻塞在 read，定时检查不依赖下一批字节到达。旧任务只处理自身会话。
        long limit = config.frameTimeout().toNanos();
        long interval = Math.min(TimeUnit.SECONDS.toNanos(1), Math.max(1_000_000L, limit / 8));
        frameCheck = TIMER.scheduleWithFixedDelay(() -> {
            synchronized (this) {
                if (current == session && session.receiver.frameExpired(limit)) {
                    dispatcher.metrics.timeouts.increment();
                    failed(session, new ConnectionException(ErrorCode.FRAME_TIMEOUT, "组帧超时", null, true));
                }
            }
        }, interval, interval, TimeUnit.NANOSECONDS);
        if (probe != null) {
            long period = config.heartbeatInterval().toNanos();
            heartbeat = maintenance.scheduleWithFixedDelay(probe, period, period, TimeUnit.NANOSECONDS);
        }
        // ⑩ 将刚发布的会话交给本次调用者，登记请求时仍需再次确认它没有被替换。
        return session;
    }

    /**
     * 检查与注册在同一临界区完成，避免断线后再向旧会话登记请求。
     *
     * @param session 编码前取得的会话，登记时必须仍是当前会话
     * @param matcher 在接收线程逐帧执行的非空匹配条件，应快速返回，不能向同一客户端递归发送
     */
    synchronized PendingRequest register(Session session, ResponseMatcher matcher) {
        // ① 在同一把会话锁内检查身份和登记请求。编码期间若连接已经断开，不能把请求挂到旧会话上。
        if (current != session) throw new ConnectionException("连接已断开");
        // ② 由本会话的请求管理器原子占用等待位置，返回用于等待应答的请求对象。
        if (session.pending.multiplexing()) throw new IllegalStateException("在途编号请求尚未结束");
        return session.pending.register(matcher);
    }

    /**
     * 读、写线程可能先后报告同一故障。只清理仍在使用的会话，保留下次建连的权限。
     *
     * @param session 报告故障的原会话，过期会话不得关闭新连接
     * @param cause   读写、解码或等待失败的原始原因
     */
    synchronized void failed(Session session, Throwable cause) {
        // ① 只处理当前会话的故障。例如 A 断线后 B 已接管，A 的迟到读异常不能关闭 B。
        // 保留自动重连资格，让下一条命令按需恢复连接。
        if (session != current) return;
        if (System.nanoTime() - connectedAt >= config.stableConnectionTime().toNanos()) {
            recoveryAttempts = 0;
            dispatcher.metrics.consecutiveFailures = 0;
        }
        if (!(cause instanceof InterruptedException)) fault();
        // 在当前会话检查之后计数。读、写、超时同时报告同一次断线也只记一次。
        ErrorCode reason = cause instanceof ConnectionException error ? error.errorCode()
                : cause instanceof InterruptedException ? ErrorCode.REQUEST_CANCELLED
                : cause instanceof com.example.v2.protocol.ProtocolException ? ErrorCode.DECODE_FAILED
                : ErrorCode.CONNECTION_LOST;
        dispatcher.metrics.disconnected(reason);
        LOG.debug("client={} session={} disconnect={}", dispatcher.metrics.clientId, dispatcher.metrics.sessionId, reason);
        try {
            stop(cause instanceof ConnectionException error ? error :
                    new ConnectionException(cause instanceof com.example.v2.protocol.ProtocolException
                            ? ErrorCode.DECODE_FAILED : ErrorCode.CONNECTION_LOST, "连接已中断", cause, true));
        } finally {
            transition(DISCONNECTED);
            scheduleRecovery();
        }
    }

    /**
     * 撤销当前会话并取消仍在等待的调用。
     *
     * @param permanent 传 {@code true} 永久关闭客户端，传 {@code false} 允许以后显式重连
     */
    synchronized void disconnect(boolean permanent) {
        // ① 永久关闭后直接返回，避免再次调用 disconnect(false) 把关闭标志改回可用。
        if (closed) return;
        // ② 递增代次，使正在排队、握手或等待重试的旧调用在下次检查时退出。
        generation++;
        if (permanent) transition(CLOSING);
        recoveryToken++;
        if (recovery != null) recovery.cancel(false);
        recovery = null;
        recoveryAttempts = 0;
        dispatcher.metrics.consecutiveFailures = 0;
        resumeAt = 0;
        // ③ 撤销自动重连资格，避免主动断开后下一条普通发送悄悄重建连接。
        reconnectAllowed = false;
        // ④ 记录关闭范围。普通断开允许以后显式 connect()，永久关闭则拒绝所有新连接。
        closed = permanent;
        // ⑤ 唤醒等待重试的线程。它们必须重新取得 this 锁后才能检查刚更新的状态。
        notifyAll();
        // ⑥ 若握手尚未结束，关闭登记的传输以打断阻塞中的 connect()。
        // 正式会话发布后、握手 finally 清理前，两个字段可能指向同一传输，此时由 stop 关闭。
        try {
            if (connectingTransport != null && current == null) connectingTransport.close();
            if (current != null) stop(new ConnectionException(permanent ? ErrorCode.CLIENT_CLOSED : ErrorCode.REQUEST_CANCELLED,
                    permanent ? "客户端已关闭" : "客户端已断开", null, true));
        } finally {
            transition(permanent ? CLOSED : DISCONNECTED);
            if (permanent) {
                maintenance.shutdownNow();
                listeners.clear();
                events.shutdown();
            }
        }
    }

    /**
     * 先阻止继续分发，再关闭传输唤醒 read，同时使等待响应的线程立即返回。
     *
     * @param reason 用于结束当前待处理请求并唤醒等待方的连接异常
     */
    private void stop(ConnectionException reason) {
        // ① 调用方已持有 this 锁。先保存旧会话，后面的清理都针对这同一个对象。
        Session session = current;
        // ② 先撤销 current，使后续注册检查失败，旧接收线程也不能重复处理这次故障。
        current = null;
        notifyAll();
        // ③ 先通知接收循环停止，避免把接下来关闭传输引起的读异常再次上报。
        if (frameCheck != null) frameCheck.cancel(false);
        if (heartbeat != null) heartbeat.cancel(false);
        session.receiver.stop();
        // ④ 先通知等待者。即使自定义传输的 close 抛出异常，请求也不会一直占着发送锁。
        session.pending.fail(reason);
        // ⑤ 中断可取消的匹配等待。接收线程自己上报故障时无需中断自己。
        if (Thread.currentThread() != session.receiverThread) session.receiverThread.interrupt();
        // ⑥ 关闭底层流来解除阻塞读写。停止标志本身无法唤醒 Socket.read()。
        session.connection.close();
    }

    synchronized PendingRequest register(Session session, long id) {
        if (current != session) throw new ConnectionException("连接已断开");
        return session.pending.register(id, config.asyncQueueCapacity());
    }

    static long remaining(long deadline) {
        if (deadline == 0) return Long.MAX_VALUE;
        long left = deadline - System.nanoTime();
        if (left <= 0) throw expired();
        return left;
    }

    private static RequestTimeoutException expired() {
        return new RequestTimeoutException(ErrorCode.TOTAL_TIMEOUT, "请求总时限已到", false);
    }
}
