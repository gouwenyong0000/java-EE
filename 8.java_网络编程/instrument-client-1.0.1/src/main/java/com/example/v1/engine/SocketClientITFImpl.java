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
 * <p>每个会话只用两个信号量协调命令。sendPermit 串行化调用，responseReady 通知
 * 等待者检查应答缓冲区。接收线程在连接期间始终收包，不需要等待发送许可。
 * 网络读写、用户匹配器和监听器均在客户端监视器外执行。
 */
public final class SocketClientITFImpl implements ClientITF {
    private static final Logger log = LoggerFactory.getLogger(SocketClientITFImpl.class);
    private static final Duration HARD_TIMEOUT = Duration.ofMinutes(5);
    private static final ScheduledThreadPoolExecutor TIMEOUT_TIMER = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = new Thread(task, "instrument-request-timeout");
        thread.setDaemon(true);
        return thread;
    });

    static {
        // 请求结束后立即移除定时任务，避免长期持有已完成的请求。
        TIMEOUT_TIMER.setRemoveOnCancelPolicy(true);
    }

    private final SocketClientConfig config;
    private final Protocol protocol;
    private final Duration hardTimeout;
    private final Set<DataListener> listeners = new CopyOnWriteArraySet<>();
    private final AtomicLong sendCount = new AtomicLong();
    private volatile Session session = new Session();
    private boolean initialized;

    /** 自动重连只更换 Socket。主动断开才更换整个会话，使旧请求和监听句柄同时失效。 */
    private static final class Session {
        Socket socket;
        OutputStream output;
        // 初始允许一个调用者发送，尚未收到任何应答。
        final Semaphore sendPermit = new Semaphore(1, true);
        final Semaphore responseReady = new Semaphore(0);
        volatile Thread sender;
        Thread callbackThread;
        volatile FrameQueue pending;
        final FrameQueue blocking = new FrameQueue();
        final FrameQueue callbacks = new FrameQueue();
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

    @Override
    public synchronized void disconnect() {
        Session old = session;
        initialized = false;
        var failure = new SocketClientException("client disconnected");
        // 正在等应答时由 closeSocket 唤醒；握手退避期间则没有 pending。
        if (old.pending == null) old.responseReady.release();
        closeSocket(old.socket, failure, true);
        session = new Session();
        old.blocking.finish(failure, true);
        old.callbacks.finish(failure, true);
        if (old.callbackThread != null && old.callbackThread != Thread.currentThread()) {
            old.callbackThread.interrupt();
        }
        // 只唤醒已经退出使用的旧会话。排队者检查身份后依次传递许可。
        old.sendPermit.release();
    }

    private Session acquire() {
        Session current;
        synchronized (this) {
            if (!initialized) throw new IllegalStateException("call init() first");
            current = session;
            if (current.sender == Thread.currentThread()) {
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
        current.sender = Thread.currentThread();
        return current;
    }

    private synchronized void release(Session current) {
        current.sender = null;
        if (session == current) current.sendPermit.release();
    }

    private void checkSession(Session current) {
        if (current != session) throw new SocketClientException("client disconnected");
        if (Thread.currentThread().isInterrupted()) throw new SocketClientException("request interrupted");
    }

    // ==================== 命令发送与应答匹配 ====================

    @Override
    public Response sendAndMatch(Command command, Predicate<Response> matcher, Duration timeout) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(matcher, "matcher");
        Duration requested = timeout == null ? config.responseTimeout() : timeout;
        if (requested.isNegative() || requested.isZero()) throw new IllegalArgumentException("timeout must be positive");
        Duration limit = requested.compareTo(hardTimeout) < 0 ? requested : hardTimeout;

        Session current = acquire();
        try {
            byte[] frame = protocol.encode(command);
            boolean canReplace = true;
            boolean canRetry = config.retrySendOnWriteFailure();
            while (true) {
                Socket socket = ensureConnected(current);
                FrameQueue replies = new FrameQueue();
                OutputStream output;
                synchronized (this) {
                    checkSession(current);
                    // 建连和登记请求之间也可能断线。尚未写入任何字节，可以安全换一次连接。
                    if (current.socket != socket || !isConnected()) {
                        closeSocket(socket, new SocketClientException("disconnected before write"), true);
                        if (!canReplace) throw new SocketClientException("disconnected before write");
                        canReplace = false;
                        continue;
                    }
                    // 登记和清理旧信号必须先于写入，避免漏掉立即返回的应答。
                    current.responseReady.drainPermits();
                    current.pending = replies;
                    output = current.output;
                }

                // 阻塞写入和等待应答共用截止时间。持续收到无关帧也不会重置计时。
                long deadline = System.nanoTime() + limit.toNanos();
                var alarm = TIMEOUT_TIMER.schedule(() -> {
                    synchronized (this) {
                        if (current.pending == replies) {
                            closeSocket(socket, new SocketClientException("request timed out"), false);
                        }
                    }
                }, deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                boolean matched = false;
                try {
                    output.write(frame);
                    output.flush();
                    sendCount.incrementAndGet();
                    Response response = awaitResponse(current, replies, matcher, deadline, limit);
                    matched = !response.isPartial();
                    return response;
                } catch (IOException e) {
                    if (deadline - System.nanoTime() <= 0) throw new SocketClientException("write timed out", e);
                    // 写入或刷新异常时默认重连重发一次。主动关闭、超时和应答失败不重发。
                    checkSession(current);
                    if (!canRetry) throw new SocketClientException("send failed", e);
                    canRetry = false;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new SocketClientException("interrupted while waiting response", e);
                } finally {
                    alarm.cancel(false);
                    synchronized (this) {
                        if (matched) current.pending = null;
                        else closeSocket(socket, new SocketClientException("request cancelled"), true);
                    }
                }
            }
        } finally {
            release(current);
        }
    }

    /** 调用线程只等待信号量、取帧和匹配。读 Socket 和解码都由后台线程完成。 */
    private Response awaitResponse(Session current, FrameQueue replies, Predicate<Response> matcher,
                                   long deadline, Duration limit) throws InterruptedException {
        long remaining;
        while ((remaining = deadline - System.nanoTime()) > 0
                && current.responseReady.tryAcquire(remaining, TimeUnit.NANOSECONDS)) {
            if (deadline - System.nanoTime() <= 0) break;
            checkSession(current);
            Response frame = replies.removeFirst();
            if (matcher.test(frame) && deadline - System.nanoTime() > 0) {
                checkSession(current);
                return frame;
            }
            if (!replies.truncated) replies.remember(frame.bytes());
        }

        // 先停止该请求的投递，再收集截止时尚未匹配的完整帧和本次请求自己的半帧。
        synchronized (this) {
            checkSession(current);
            if (current.pending == replies) {
                closeSocket(current.socket, new SocketClientException("request timed out"), false);
            }
        }
        for (Response frame : replies.frames) {
            if (replies.truncated) break;
            replies.remember(frame.bytes());
        }
        if (replies.tail != null) replies.remember(replies.tail);
        if (replies.received == null || replies.received.size() == 0) {
            String message = "response not matched within " + limit.toMillis() + " ms";
            throw new SocketClientException(message, new TimeoutException(message));
        }
        return new BinaryResponse(replies.received.toByteArray(), protocol.charset(), replies.truncated);
    }

    // ==================== 建连、重连与关闭 ====================

    /** 先登记正在连接的 Socket，握手成功后再发布输出流。断开时两种状态都能取消。 */
    private Socket ensureConnected(Session current) {
        long delay = Math.min(config.reconnectInterval().toMillis(), 30_000L);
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
                synchronized (protocol) {
                    checkSession(current);
                    protocol.clearCache(); // 只在换连接时清除旧字节，同一连接上的推送半帧需要保留。
                }
                synchronized (this) {
                    checkSession(current);
                    current.output = output;
                    Thread receiver = new Thread(() -> receiveLoop(current, socket, input),
                            "instrument-receiver-" + config.host() + ":" + config.port());
                    receiver.setDaemon(true);
                    receiver.start();
                }
                return socket;
            } catch (IOException e) {
                var failure = new SocketClientException("cannot connect to " + config.host() + ":" + config.port(), e);
                closeSocket(socket, failure, true);
                if (attempt >= config.maxReconnectAttempts()) throw failure;
                // 握手失败时没有在途请求，退避期间只有主动关闭才会唤醒当前线程。
                synchronized (this) {
                    checkSession(current);
                    current.responseReady.drainPermits();
                }
                try {
                    current.responseReady.tryAcquire(delay, TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new SocketClientException("interrupted during reconnect", interrupted);
                }
                delay = Math.min(delay * 2, 30_000L);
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
        if (session.pending != null) {
            session.pending.finish(failure, discard);
            session.pending = null;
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
        int readTimeout = millis(config.socketReadTimeout());
        int activeTimeout = 0;
        boolean partial = false;
        long frameDeadline = 0;
        FrameQueue partialOwner = null;
        try {
            while (!socket.isClosed()) {
                // 空闲可以无限等待，有半帧时按剩余组装时间缩短读超时。
                int next = readTimeout;
                if (partial) {
                    long left = frameDeadline - System.nanoTime();
                    if (left <= 0) throw new IOException("incomplete frame timed out");
                    int limit = millis(Duration.ofNanos(left));
                    next = readTimeout == 0 ? limit : Math.min(readTimeout, limit);
                }
                if (next != activeTimeout) {
                    socket.setSoTimeout(next);
                    activeTimeout = next;
                }

                // available() 只表示当前可以立即读到的字节数。由协议判断帧边界，避免空转和截断分片。
                int n;
                try {
                    n = input.read(buffer);
                } catch (SocketTimeoutException idle) {
                    continue;
                }
                if (n < 0) throw new EOFException("remote closed input stream");
                if (partial && frameDeadline - System.nanoTime() <= 0) {
                    throw new IOException("incomplete frame timed out");
                }

                FrameQueue owner = current.pending;
                FrameQueue firstOwner = partial ? partialOwner : owner;
                List<Response> frames;
                byte[] tail = null;
                synchronized (protocol) {
                    if (socket.isClosed()) return;
                    frames = protocol.decode(buffer, 0, n);
                    boolean hasRemainder = protocol.hasPartialFrame();
                    if (hasRemainder && (!partial || !frames.isEmpty())) {
                        frameDeadline = System.nanoTime() + hardTimeout.toNanos();
                        partialOwner = owner;
                    }
                    partial = hasRemainder;
                    if (!partial) partialOwner = null;
                    // 只保存本次请求留下的半帧。后续分片更新快照，不重复累加旧字节。
                    if (owner != null && partialOwner == owner) tail = protocol.getBufferData();
                }
                dispatchFrames(socket, frames, firstOwner, owner, tail);
            }
        } catch (IOException e) {
            // 应答和 EOF 可能先后到达，允许发送方先匹配已经入队的最后一帧。
            closeSocket(socket, new SocketClientException("socket disconnected while waiting response", e), false);
        } catch (RuntimeException e) {
            closeSocket(socket, new SocketClientException("receive failed: " + e.getMessage(), e), true);
        }
    }

    /** 第一个完整帧可能接续前一次读取的半帧。历史推送只交给监听器，不参与新请求匹配。 */
    private synchronized void dispatchFrames(Socket socket, List<Response> frames,
                                              FrameQueue firstOwner, FrameQueue owner, byte[] tail) {
        if (session.socket != socket) return;
        Session current = session;
        if (owner != null && current.pending == owner) owner.tail = tail;
        for (int i = 0; i < frames.size(); i++) {
            Response frame = frames.get(i);
            current.blocking.add(frame, true);
            if (!listeners.isEmpty()) {
                current.callbacks.add(frame, true);
                if (current.callbackThread == null) {
                    current.callbackThread = new Thread(() -> notifyListeners(current), "instrument-listener");
                    current.callbackThread.setDaemon(true);
                    current.callbackThread.start();
                }
            }
            FrameQueue target = i == 0 ? firstOwner : owner;
            if (target != null && current.pending == target) {
                target.add(frame, false);
                current.responseReady.release(); // 先发布数据，再唤醒发送线程。
            }
        }
    }

    /** 单独的回调线程保持顺序。某个监听器变慢或抛异常时，接收线程仍可继续处理应答。 */
    private void notifyListeners(Session current) {
        while (session == current) {
            Response frame;
            try {
                frame = current.callbacks.take();
            } catch (InterruptedException | SocketClientException e) {
                if (session != current) return;
                continue;
            }
            for (DataListener listener : listeners) {
                if (session != current) return;
                try {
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
        return session.blocking;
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

    /** 三个消费通道各自持有队列，复用同一套容量限制、等待和取消逻辑。 */
    private static final class FrameQueue implements BlockingDataListener {
        private static final int MAX_FRAMES = 256;
        private static final int MAX_BYTES = 2 * 1024 * 1024;
        private final ArrayDeque<Response> frames = new ArrayDeque<>();
        private int bytes;
        private SocketClientException failure;

        // 仅请求队列使用。发送者记录未匹配帧，接收者更新当前半帧，超时后按顺序合并。
        private ByteArrayOutputStream received;
        private byte[] tail;
        private boolean truncated;

        void remember(byte[] data) {
            if (received == null) received = new ByteArrayOutputStream();
            int length = Math.min(data.length, MAX_BYTES - received.size());
            received.write(data, 0, length);
            if (length < data.length) truncated = true;
        }

        synchronized void add(Response frame, boolean dropOldest) {
            int size = frame.frameLength();
            if (dropOldest && size > MAX_BYTES) return;
            while (frames.size() >= MAX_FRAMES || bytes > MAX_BYTES - size) {
                if (!dropOldest) throw new SocketClientException("response queue overflow");
                removeFirst();
            }
            frames.addLast(frame);
            bytes += size;
            if (dropOldest) notifyAll(); // 监听消费者等待队列，应答消费者等待 responseReady。
        }

        private synchronized Response removeFirst() {
            if (frames.isEmpty() && failure != null) throw failure;
            Response frame = frames.removeFirst();
            bytes -= frame.frameLength();
            return frame;
        }

        synchronized void finish(SocketClientException cause, boolean discard) {
            if (discard) {
                frames.clear();
                bytes = 0;
            }
            failure = cause;
            notifyAll();
        }

        @Override
        public synchronized Response take() throws InterruptedException {
            while (frames.isEmpty()) {
                if (failure != null) throw failure;
                wait();
            }
            return removeFirst();
        }

        @Override
        public synchronized Response poll(Duration timeout) throws InterruptedException, TimeoutException {
            long deadline = System.nanoTime() + timeout.toNanos();
            while (frames.isEmpty()) {
                if (failure != null) throw failure;
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new TimeoutException("no data within " + timeout);
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
            return removeFirst();
        }
    }
}
