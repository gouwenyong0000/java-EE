package com.example.v1.engine;

import com.example.v1.api.BlockingDataListener;
import com.example.v1.api.ClientITF;
import com.example.v1.api.DataListener;
import com.example.v1.model.BinaryResponse;
import com.example.v1.model.Command;
import com.example.v1.model.Response;
import com.example.v1.protocol.Protocol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/**
 * 单台仪器的同步 TCP 客户端。发送线程串行写入并匹配应答，接收线程持续解帧。
 * 连接、发送、接收和关闭的流程都在这里，协议负责处理字节与帧之间的转换。
 *
 * <h2>并发读写时序</h2>
 * <pre>
 * 调用线程   W1 取得发送权 → W2 登记请求 → W3 写出 → W4 等信号、取帧匹配 → W5 清理并归还发送权
 * 接收线程   R1 阻塞读 → R2 按协议解帧 → R3 候选帧入队并通知 W4 → 返回 R1
 * 回调线程   从独立队列取完整帧 → 逐个调用监听器
 * </pre>
 * <p>W、R 只表示各自线程的执行顺序。接收线程从建连成功开始运行，
 * R3 可能早于 W4。没有命令时也能收到主动推送、识别远端关闭。
 *
 * <h2>锁的使用约定</h2>
 * <ul>
 *   <li>客户端监视器保护会话切换、请求登记和分发。握手、阻塞读写、等待许可、
 *       执行匹配器和回调都在该锁外进行，关闭路径无需取得发送许可。</li>
 *   <li>协议锁保护解码状态。释放协议锁后才进入客户端临界区分发帧。</li>
 *   <li>投递和关闭可以先取客户端锁再取队列锁。消费者取帧后先退出队列锁，
 *       再匹配或调用监听器，避免反向嵌套。</li>
 * </ul>
 */
public final class SocketClientITFImpl implements ClientITF {
    private static final Logger log = LoggerFactory.getLogger(SocketClientITFImpl.class);
    private static final Duration HARD_TIMEOUT = Duration.ofMinutes(5);
    // 所有 V1 客户端共用一个守护调度线程。任务只负责关闭到期的 Socket，
    // 不在这里运行用户匹配器、监听器或重连等待，否则会推迟其他连接的超时处理。
    private static final ScheduledThreadPoolExecutor REQUEST_TIMEOUT_SCHEDULER = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = new Thread(task, "instrument-v1-request-timeout");
        thread.setDaemon(true);
        return thread;
    });

    static {
        // 请求结束后立即移除定时任务，避免长期持有已完成的请求。
        REQUEST_TIMEOUT_SCHEDULER.setRemoveOnCancelPolicy(true);
    }

    private final SocketClientConfig config;
    private final Protocol protocol;
    // 写入和应答共用一次时限。半帧组装单独计时，两者都受此上限约束。
    private final Duration hardTimeout;
    // 观察者模式。回调遍历注册表的快照，注册和移除时复制集合，适合通知频繁、订阅变更少的场景。
    private final Set<DataListener> listeners = new CopyOnWriteArraySet<>();
    // 只统计 write 与 flush 都成功的次数。并发读取或归零无需取得发送许可。
    private final AtomicLong sendCount = new AtomicLong();
    // 每次主动断开都替换会话。volatile 让锁外排队和回调线程也能识别过期会话。
    // initialized、socket、output 和 callbackThread 的读写由客户端对象监视器保护。
    private volatile Session session = new Session();
    private boolean initialized;

    /** 自动重连只更换 Socket。主动断开才更换整个会话，使旧请求和监听句柄同时失效。 */
    private static final class Session {
        Socket socket;
        OutputStream output;
        // 发送权从 W1 持有到 W5。协议没有请求编号，若 flush 后立即归还，
        // 下一条命令就可能覆盖 pendingReplies，使第一条应答被错误匹配。
        final Semaphore sendPermit = new Semaphore(1, true);
        // 通知可累积，初值为 0。每个候选帧产生一个许可，连接结束也会发出通知。
        // 接收线程只发布通知，绝不在这里等待读许可。建连退避阶段还借此响应主动关闭。
        final Semaphore responseReady = new Semaphore(0);
        // 记录发送许可持有者，拒绝匹配器在同一线程中递归发送，避免自己等自己。
        volatile Thread sendingThread;
        Thread callbackThread;
        // 每条命令独占一个候选帧队列。接收线程在 read 返回后读取此引用，null 表示当前没有请求。
        volatile FrameQueue pendingReplies;
        // 阻塞读取者和回调线程各消费自己的队列，两者都能看到已匹配的完整帧。
        final FrameQueue blockingQueue = new FrameQueue();
        final FrameQueue callbackQueue = new FrameQueue();
    }

    public SocketClientITFImpl(SocketClientConfig config, Protocol protocol) {
        this(config, protocol, HARD_TIMEOUT);
    }

    SocketClientITFImpl(SocketClientConfig config, Protocol protocol, Duration hardTimeout) {
        this.config = Objects.requireNonNull(config, "config");
        this.protocol = Objects.requireNonNull(protocol, "protocol");
        // 包内测试可缩短时限，任何调用都不能突破五分钟上限。
        if (hardTimeout.isNegative() || hardTimeout.isZero()) throw new IllegalArgumentException("invalid timeout");
        this.hardTimeout = hardTimeout.compareTo(HARD_TIMEOUT) < 0 ? hardTimeout : HARD_TIMEOUT;
    }

    // ==================== 生命周期 ====================

    @Override
    public synchronized void init() {
        if (initialized) close(); // 先释放旧连接并唤醒旧会话的等待者，再允许新请求进入。
        initialized = true;
    }

    @Override
    public void connect() {
        Session current = acquire();
        try {
            ensureConnected(current);
        } finally {
            release(current);
        }
    }

    @Override
    public synchronized boolean isConnected() {
        Socket socket = session.socket;
        // 握手期间也会登记 Socket，输出流发布后才可以发送。输入或输出半关闭后都无法完成下一次请求。
        return session.output != null && socket != null && socket.isConnected()
                && !socket.isClosed() && !socket.isInputShutdown() && !socket.isOutputShutdown();
    }

    /**
     * 主动关闭不排队等待 sendPermit，否则正在等应答的调用可能一直占着许可。
     * 先关闭旧 Socket 解除阻塞读写，再替换 Session。旧队列上的等待者通过 finish 退出，
     * 等发送权的线程醒来后会在 acquire 中发现会话已失效。
     */
    @Override
    public synchronized void disconnect() {
        Session old = session;
        initialized = false;
        var failure = new SocketClientException("client disconnected");
        // 正在等应答时由 closeSocket 唤醒；握手退避期间则没有 pendingReplies。
        if (old.pendingReplies == null) old.responseReady.release();
        closeSocket(old.socket, failure, true);
        session = new Session();
        old.blockingQueue.finish(failure, true);
        old.callbackQueue.finish(failure, true);
        if (old.callbackThread != null && old.callbackThread != Thread.currentThread()) {
            old.callbackThread.interrupt();
        }
        // 只唤醒已经退出使用的旧会话。排队者检查身份后依次传递许可。
        old.sendPermit.release();
    }

    /**
     * 先在短临界区内取得会话，再退出监视器等待许可。若持锁等待，接收线程无法投递应答，
     * 当前发送者就无法正常结束。拿到许可后再次检查会话，防止排队期间发生重新初始化。
     */
    private Session acquire() {
        Session current;
        synchronized (this) {
            if (!initialized) throw new IllegalStateException("call init() first");
            current = session;
            if (current.sendingThread == Thread.currentThread()) {
                throw new IllegalStateException("cannot send recursively on the same client");
            }
        }
        try {
            if (!current.sendPermit.tryAcquire(30, TimeUnit.SECONDS)) {
                throw new SocketClientException("another request is still pending");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SocketClientException("interrupted before sending", e);
        }
        if (current != session) {
            current.sendPermit.release();
            throw new SocketClientException("client disconnected");
        }
        current.sendingThread = Thread.currentThread();
        return current;
    }

    private synchronized void release(Session current) {
        current.sendingThread = null;
        if (session == current) current.sendPermit.release();
    }

    private void checkSession(Session current) {
        if (current != session) throw new SocketClientException("client disconnected");
        if (Thread.currentThread().isInterrupted()) throw new SocketClientException("request interrupted");
    }

    // ==================== 命令发送与应答匹配 ====================

    @Override
    public Charset charset() {
        return protocol.charset();
    }

    @Override
    public Response sendAndMatch(Command command, Predicate<Response> matcher, Duration timeout) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(matcher, "matcher");
        Duration requested = timeout == null ? config.responseTimeout() : timeout;
        if (requested.isNegative() || requested.isZero()) throw new IllegalArgumentException("timeout must be positive");
        Duration limit = requested.compareTo(hardTimeout) < 0 ? requested : hardTimeout;

        // W1 取得本会话唯一的发送权。重连、重发和等待匹配期间始终由这个调用持有。
        Session current = acquire();
        try {
            byte[] frame = protocol.encode(command);
            // 写入前换连接与写入失败后重发各有一次机会。后者可能使仪器重复执行命令。
            boolean canReconnectBeforeWrite = true;
            boolean canRetryWrite = config.retrySendOnWriteFailure();
            while (true) {
                Socket socket = ensureConnected(current);
                FrameQueue replies = new FrameQueue();
                OutputStream output;
                synchronized (this) {
                    checkSession(current);
                    // 建连和登记请求之间也可能断线。尚未写入任何字节，可以安全换一次连接。
                    if (current.socket != socket || !isConnected()) {
                        closeSocket(socket, new SocketClientException("disconnected before write"), true);
                        if (!canReconnectBeforeWrite) throw new SocketClientException("disconnected before write");
                        canReconnectBeforeWrite = false;
                        continue;
                    }
                    // W2 在与 R3 相同的客户端锁内，先清除上次多帧响应留下的许可，再发布新队列。
                    // 清理只针对通知，不能清空协议半帧或监听队列。写出后再清理可能丢掉快速应答。
                    current.responseReady.drainPermits();
                    current.pendingReplies = replies;
                    output = current.output;
                }

                // 阻塞写入和等待应答共用截止时间。持续收到无关帧也不会重置计时。
                long deadlineNanos = System.nanoTime() + limit.toNanos();
                // 同一条连接可连续处理多个命令。取消定时任务时它可能已开始执行，
                // 因此还要比较请求队列的身份，防止旧任务误关下一条命令使用的连接。
                var timeoutTask = REQUEST_TIMEOUT_SCHEDULER.schedule(() -> {
                    synchronized (this) {
                        if (current.pendingReplies == replies) {
                            closeSocket(socket, new SocketClientException("request timed out"), false);
                        }
                    }
                }, deadlineNanos - System.nanoTime(), TimeUnit.NANOSECONDS);
                boolean matched = false;
                try {
                    // W3 写入时仍持有 sendPermit，已释放客户端锁。若写入阻塞，
                    // 定时任务或 disconnect 仍能取得客户端锁并关闭这个 Socket。
                    output.write(frame);
                    output.flush();
                    sendCount.incrementAndGet();
                    Response response = awaitResponse(current, replies, matcher, deadlineNanos, limit);
                    matched = !response.isPartial();
                    return response;
                } catch (IOException e) {
                    if (deadlineNanos - System.nanoTime() <= 0) throw new SocketClientException("write timed out", e);
                    // 写入或刷新异常时默认重连重发一次。主动关闭、超时和应答失败不重发。
                    checkSession(current);
                    if (!canRetryWrite) throw new SocketClientException("send failed", e);
                    canRetryWrite = false;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new SocketClientException("interrupted while waiting response", e);
                } finally {
                    // W5 内层 finally 收尾本次写入尝试。重发也必须先解除旧队列与旧连接的绑定。
                    timeoutTask.cancel(false);
                    synchronized (this) {
                        if (matched) current.pendingReplies = null;
                        else closeSocket(socket, new SocketClientException("request cancelled"), true);
                    }
                }
            }
        } finally {
            // 所有尝试都结束后才允许下一位发送者进入。中断、编码失败、匹配器抛错也走这里。
            release(current);
        }
    }

    /**
     * W4 在调用线程按剩余时间等通知，每取得一次许可就检查一次队列。
     * 如果 R3 先于本方法执行，许可已保存在信号量中，tryAcquire 可以立即取得它。
     * 若连接结束且队列已空，removeFirst 会抛出关闭原因。
     */
    private Response awaitResponse(Session current, FrameQueue replies, Predicate<Response> matcher,
                                   long deadlineNanos, Duration limit) throws InterruptedException {
        // nanoTime 只用于求时间差。每次唤醒都扣掉已用时间，未匹配帧不会重新开始计时。
        long remaining;
        while ((remaining = deadlineNanos - System.nanoTime()) > 0
                && current.responseReady.tryAcquire(remaining, TimeUnit.NANOSECONDS)) {
            if (deadlineNanos - System.nanoTime() <= 0) break;
            checkSession(current);
            // removeFirst 返回即释放队列锁。匹配器运行期间接收线程仍能继续投递，
            // 但发送权尚未归还。匹配结束后再次检查截止时间，避免晚到的 true 被当作成功。
            Response frame = replies.removeFirst();
            if (matcher.test(frame) && deadlineNanos - System.nanoTime() > 0) {
                checkSession(current);
                return frame;
            }
            if (!replies.truncated) replies.remember(frame.bytes());
        }

        // 先停止该请求的投递，再收集截止时尚未匹配的完整帧和本次请求自己的半帧。
        synchronized (this) {
            checkSession(current);
            if (current.pendingReplies == replies) {
                closeSocket(current.socket, new SocketClientException("request timed out"), false);
            }
        }
        // 上面的临界区与 R3 互斥。退出时本队列已从 pendingReplies 摘下，
        // 接收线程无法再追加，唯一消费者才能直接遍历并按顺序拼入末尾半帧。
        for (Response frame : replies.frames) {
            if (replies.truncated) break;
            replies.remember(frame.bytes());
        }
        if (replies.partialFrameBytes != null) replies.remember(replies.partialFrameBytes);
        if (replies.timeoutBytes == null || replies.timeoutBytes.size() == 0) {
            String message = "response not matched within " + limit.toMillis() + " ms";
            throw new SocketClientException(message, new TimeoutException(message));
        }
        return new BinaryResponse(replies.timeoutBytes.toByteArray(), protocol.charset(), replies.truncated);
    }

    // ==================== 建连、重连与关闭 ====================

    /** 先登记正在连接的 Socket，握手成功后再发布输出流。断开时两种状态都能取消。 */
    private Socket ensureConnected(Session current) {
        long retryDelayMillis = Math.min(config.reconnectInterval().toMillis(), 30_000L);
        for (int attempt = 0; ; attempt++) {
            Socket socket;
            synchronized (this) {
                checkSession(current);
                if (isConnected()) return current.socket;
                if (current.socket != null) {
                    closeSocket(current.socket, new SocketClientException("socket no longer usable"), true);
                }
                socket = new Socket();
                current.socket = socket;
            }
            try {
                socket.setTcpNoDelay(true);
                socket.setKeepAlive(true);
                socket.connect(new InetSocketAddress(config.host(), config.port()), millis(config.connectTimeout()));
                InputStream input = socket.getInputStream();
                OutputStream output = socket.getOutputStream();
                // 协议实例跨连接复用。与旧接收线程的 decode 互斥，清空后才启动新接收线程。
                synchronized (protocol) {
                    checkSession(current);
                    protocol.clearCache(); // 只在换连接时清除旧字节，同一连接上的推送半帧需要保留。
                }
                synchronized (this) {
                    checkSession(current);
                    current.output = output;
                    Thread receiver = new Thread(() -> receiveLoop(current, socket, input),
                            "instrument-v1-receiver-" + config.host() + ":" + config.port());
                    receiver.setDaemon(true);
                    receiver.start();
                }
                return socket;
            } catch (IOException e) {
                var failure = new SocketClientException("cannot connect to " + config.host() + ":" + config.port(), e);
                closeSocket(socket, failure, true);
                if (attempt >= config.maxReconnectAttempts()) throw failure;
                // 退避期间没有请求，responseReady 只用于取消等待。检查会话与清旧信号同锁，
                // 避免把 disconnect 刚发出的取消通知清掉。醒来后下一轮重新检查会话。
                synchronized (this) {
                    checkSession(current);
                    current.responseReady.drainPermits();
                }
                try {
                    current.responseReady.tryAcquire(retryDelayMillis, TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new SocketClientException("interrupted during reconnect", interrupted);
                }
                retryDelayMillis = Math.min(retryDelayMillis * 2, 30_000L);
            } catch (RuntimeException e) {
                closeSocket(socket, new SocketClientException("connection cancelled", e), true);
                throw e;
            }
        }
    }

    /** 旧接收线程可能晚于重连才退出，因此只能关闭它自己持有的 Socket。 */
    private synchronized void closeSocket(Socket socket, SocketClientException failure, boolean discard) {
        if (socket == null || session.socket != socket) return;
        session.socket = null;
        session.output = null;
        if (session.pendingReplies != null) {
            // 先记录失败原因，再解除登记并唤醒 W4。discard 为 false 时保留已入队的帧，
            // 因此收到最后一帧后紧接着读到 EOF，发送者仍有机会匹配它。
            session.pendingReplies.finish(failure, discard);
            session.pendingReplies = null;
            session.responseReady.release(); // 断线或解码失败时也要唤醒等待者。
        }
        try {
            socket.close();
        } catch (IOException e) {
            log.debug("关闭仪器连接时发生异常", e);
        }
    }

    private static int millis(Duration duration) {
        if (duration.isZero()) return 0;
        return (int) Math.max(1, Math.min(Integer.MAX_VALUE, duration.toMillis()));
    }

    // ==================== 后台接收与监听 ====================

    /** 从建连开始持续读取。半帧的开始时间和归属只在本连接的接收线程中使用。 */
    private void receiveLoop(Session current, Socket socket, InputStream input) {
        byte[] buffer = new byte[8192];
        // configuredReadMillis 是配置值，appliedReadMillis 记录上一次实际写入 Socket 的值。
        // 有半帧时按组装剩余时间临时缩短下一次读取，组帧结束后恢复配置，0 表示无限等待。
        int configuredReadMillis = millis(config.socketReadTimeout());
        int appliedReadMillis = 0;
        boolean partial = false;
        long frameDeadlineNanos = 0;
        FrameQueue partialOwner = null;
        try {
            while (!socket.isClosed()) {
                // 空闲可以无限等待，有半帧时按剩余组装时间缩短读超时。
                int nextReadMillis = configuredReadMillis;
                if (partial) {
                    long remainingNanos = frameDeadlineNanos - System.nanoTime();
                    if (remainingNanos <= 0) throw new IOException("incomplete frame timed out");
                    int limit = millis(Duration.ofNanos(remainingNanos));
                    nextReadMillis = configuredReadMillis == 0 ? limit : Math.min(configuredReadMillis, limit);
                }
                if (nextReadMillis != appliedReadMillis) {
                    socket.setSoTimeout(nextReadMillis);
                    appliedReadMillis = nextReadMillis;
                }

                // R1 本连接只有这个线程读取输入流。read 可以早于命令发送就开始等待。
                // 只处理实际读到的字节，available() 无法预告一帧何时结束。
                int bytesRead;
                try {
                    bytesRead = input.read(buffer);
                } catch (SocketTimeoutException idle) {
                    continue;
                }
                if (bytesRead < 0) throw new EOFException("remote closed input stream");
                if (partial && frameDeadlineNanos - System.nanoTime() <= 0) {
                    throw new IOException("incomplete frame timed out");
                }

                // R2 在 read 返回后读取一次 volatile 引用。若在阻塞前取值，等待期间
                // 新登记的请求就可能漏掉应答。解码过程中即使换了请求，也不能改投下一条命令。
                FrameQueue batchOwner = current.pendingReplies;
                FrameQueue firstFrameOwner;
                List<Response> frames;
                byte[] partialFrameBytes = null;
                synchronized (protocol) {
                    if (socket.isClosed()) return;
                    frames = protocol.decode(buffer, 0, bytesRead);
                    // decode 和归属判断共用协议锁，避免换连接时 clearCache 清掉本次解码状态。
                    boolean continued = partial && !protocol.discardedPartialFrame();
                    firstFrameOwner = continued ? partialOwner : batchOwner;
                    boolean hasRemainder = protocol.hasPartialFrame();
                    // 坏帧后可能只收到新帧的开头，此时 frames 为空，仍要更新归属和组装时限。
                    if (hasRemainder && (!continued || !frames.isEmpty())) {
                        frameDeadlineNanos = System.nanoTime() + hardTimeout.toNanos();
                        partialOwner = batchOwner;
                    }
                    partial = hasRemainder;
                    if (!partial) partialOwner = null;
                    // 只保存本次请求留下的半帧。后续分片更新快照，不重复累加旧字节。
                    if (batchOwner != null && partialOwner == batchOwner) partialFrameBytes = protocol.getBufferData();
                }
                // 先释放协议锁，再进入分发临界区。只有半帧时也要更新快照，但不发应答通知。
                dispatchFrames(socket, frames, firstFrameOwner, batchOwner, partialFrameBytes);
            }
        } catch (IOException e) {
            // 应答和 EOF 可能先后到达，允许发送方先匹配已经入队的最后一帧。
            closeSocket(socket, new SocketClientException("socket disconnected while waiting response", e), false);
        } catch (RuntimeException e) {
            closeSocket(socket, new SocketClientException("receive failed: " + e.getMessage(), e), true);
        }
    }

    /**
     * R3 在客户端锁内核对两种身份。Socket 身份排除旧连接的迟到读取，
     * 队列身份排除同一连接上已结束的请求。监听通道仍能看到当前连接的完整帧。
     * firstFrameOwner 只影响第一帧，因为只有它可能接续上一批留下的半帧。
     */
    private synchronized void dispatchFrames(Socket socket, List<Response> frames,
                                              FrameQueue firstFrameOwner, FrameQueue batchOwner,
                                              byte[] partialFrameBytes) {
        if (session.socket != socket) return;
        Session current = session;
        if (batchOwner != null && current.pendingReplies == batchOwner) batchOwner.partialFrameBytes = partialFrameBytes;
        for (int i = 0; i < frames.size(); i++) {
            Response frame = frames.get(i);
            current.blockingQueue.add(frame, true);
            if (!listeners.isEmpty()) {
                current.callbackQueue.add(frame, true);
                if (current.callbackThread == null) {
                    current.callbackThread = new Thread(() -> notifyListeners(current),
                            "instrument-v1-listener-" + config.host() + ":" + config.port());
                    current.callbackThread.setDaemon(true);
                    current.callbackThread.start();
                }
            }
            FrameQueue target = i == 0 ? firstFrameOwner : batchOwner;
            if (target != null && current.pendingReplies == target) {
                // 必须先入队再通知。Semaphore 保证 release 之前的写入对成功取得许可的线程可见。
                // 同一批解出多帧就逐帧通知，W4 每次只取一帧。匹配成功后多余的许可由下一次 W2 清理。
                target.add(frame, false);
                current.responseReady.release();
            }
        }
    }

    /** 单独的回调线程保持顺序。某个监听器变慢或抛异常时，接收线程仍可继续处理应答。 */
    private void notifyListeners(Session current) {
        while (session == current) {
            Response frame;
            try {
                frame = current.callbackQueue.take();
            } catch (InterruptedException | SocketClientException e) {
                if (session != current) return;
                continue;
            }
            for (DataListener listener : listeners) {
                if (session != current) return;
                try {
                    // 此时已释放队列锁。回调与请求匹配独立推进，不能假定回调先于同步返回。
                    listener.onData(frame);
                } catch (RuntimeException e) {
                    log.warn("V1 数据监听器执行失败", e);
                }
            }
        }
    }

    @Override
    public void addListener(DataListener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    @Override
    public void removeListener(DataListener listener) {
        listeners.remove(listener);
    }

    @Override
    public BlockingDataListener blockingListener() {
        return session.blockingQueue;
    }

    @Override
    public long getSendCount() {
        return sendCount.get();
    }

    @Override
    public void resetSendCount() {
        sendCount.set(0);
    }

    @Override
    public String toString() {
        return "SocketClient[%s:%d]".formatted(config.host(), config.port());
    }

    /**
     * 三个通道各自使用一个实例，各有自己的监视器。这里的 synchronized 锁住当前队列。
     * 应答消费者在队列外等待 responseReady，两个监听通道的消费者在各自队列上 wait。
     * wait 会临时释放队列锁，notifyAll 后等待者还要重新取得锁并检查条件。
     */
    private static final class FrameQueue implements BlockingDataListener {
        private static final int MAX_FRAMES = 256;
        private static final int MAX_BYTES = 2 * 1024 * 1024;
        private final ArrayDeque<Response> frames = new ArrayDeque<>();
        // 队列锁保护 frames、queuedBytes 和 failure。长度按原始帧统计，出队立即扣减。
        private int queuedBytes;
        private SocketClientException failure;

        // 仅请求队列使用。发送者记录未匹配帧，接收者更新当前半帧，超时后按顺序合并。
        private ByteArrayOutputStream timeoutBytes;
        private byte[] partialFrameBytes;
        private boolean truncated;

        // 仅发送线程追加。partialFrameBytes 由接收线程在客户端锁内替换，取消投递后才合并到末尾。
        void remember(byte[] data) {
            if (timeoutBytes == null) timeoutBytes = new ByteArrayOutputStream();
            int length = Math.min(data.length, MAX_BYTES - timeoutBytes.size());
            timeoutBytes.write(data, 0, length);
            if (length < data.length) truncated = true;
        }

        // dropOldest 为 true 时允许监听者丢弃旧帧。请求丢帧会改变匹配结果，超限时必须显式失败。
        synchronized void add(Response frame, boolean dropOldest) {
            int size = frame.frameLength();
            if (dropOldest && size > MAX_BYTES) return;
            while (frames.size() >= MAX_FRAMES || queuedBytes > MAX_BYTES - size) {
                if (!dropOldest) throw new SocketClientException("response queue overflow");
                removeFirst();
            }
            frames.addLast(frame);
            queuedBytes += size;
            if (dropOldest) notifyAll(); // 监听消费者等待队列，应答消费者等待 responseReady。
        }

        private synchronized Response removeFirst() {
            if (frames.isEmpty() && failure != null) throw failure;
            Response frame = frames.removeFirst();
            queuedBytes -= frame.frameLength();
            return frame;
        }

        synchronized void finish(SocketClientException cause, boolean discard) {
            if (discard) {
                frames.clear();
                queuedBytes = 0;
            }
            failure = cause;
            notifyAll();
        }

        @Override
        public synchronized Response take() throws InterruptedException {
            // 唤醒只表示状态可能变化。其他消费者可能已经取走帧，必须重新判断队列和失败状态。
            while (frames.isEmpty()) {
                if (failure != null) throw failure;
                wait();
            }
            return removeFirst();
        }

        @Override
        public synchronized Response poll(Duration timeout) throws InterruptedException, TimeoutException {
            long deadlineNanos = System.nanoTime() + timeout.toNanos();
            // 被唤醒时可能仍为空，重试沿用同一截止时间，避免重复等待完整的 timeout。
            while (frames.isEmpty()) {
                if (failure != null) throw failure;
                long remaining = deadlineNanos - System.nanoTime();
                if (remaining <= 0) throw new TimeoutException("no data within " + timeout);
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
            return removeFirst();
        }
    }
}
