package com.example.v2.engine;

import com.example.v2.api.ResponseMatcher;
import com.example.v2.engine.SessionManager.Session;
import com.example.v2.exception.ConnectionException;
import com.example.v2.exception.RequestTimeoutException;
import com.example.v2.model.Command;
import com.example.v2.model.Response;
import com.example.v2.protocol.CommandEncoder;

import java.io.IOException;
import java.time.Duration;
import java.util.Objects;
import java.util.function.LongFunction;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import com.example.v2.config.ClientConfig;
import com.example.v2.model.RequestOptions;
import com.example.v2.exception.ErrorCode;
import com.example.v2.exception.InstrumentException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicReference;
import static com.example.v2.engine.SessionManager.remaining;

/**
 * 请求执行器。普通命令串行等待，支持编号的协议可在写出后释放发送锁。
 * 两种发送方式共用一把公平锁。接收线程不获取该锁，可以在发送线程等待时完成请求。
 */
final class RequestExecutor {
    // 所有连接共享超时调度器。取消即移除，防止长期保留已发送的帧、会话和客户端。
    private static final ScheduledThreadPoolExecutor WRITE_TIMEOUTS = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = new Thread(task, "instrument-v2-write-timeout");
        thread.setDaemon(true);
        return thread;
    });
    static {
        WRITE_TIMEOUTS.setRemoveOnCancelPolicy(true);
        WRITE_TIMEOUTS.setKeepAliveTime(30, TimeUnit.SECONDS);
        WRITE_TIMEOUTS.allowCoreThreadTimeOut(true);
    }
    private final Duration writeTimeout;
    private final ClientConfig config;
    private final ClientMetricsRecorder metrics;
    private final AtomicLong sequence = new AtomicLong();
    private final ThreadPoolExecutor workers;
    // 每台仪器独立发布排队超时。同步依赖回调可能阻塞，不能让它占用共享时钟线程。
    private final ThreadPoolExecutor timeoutNotifications;
    private final Object admission = new Object();
    // 异步排队过期与网络时限分离，避免外部 Future 回调推迟 Socket 的定时关闭。
    private static final ScheduledThreadPoolExecutor QUEUE_TIMEOUTS = new ScheduledThreadPoolExecutor(
            1, r -> SessionManager.daemon(r, "queue-timeout"));
    static {
        QUEUE_TIMEOUTS.setRemoveOnCancelPolicy(true);
        QUEUE_TIMEOUTS.setKeepAliveTime(30, TimeUnit.SECONDS);
        QUEUE_TIMEOUTS.allowCoreThreadTimeOut(true);
    }
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(RequestExecutor.class);

    // 默认路径从选择连接到应答结束始终持锁。若写完就释放，下一条命令会占用同一个请求槽。
    // 接收线程通过 PendingRequests 完成 Future，无需请求这把锁。
    private final ReentrantLock sendLock = new ReentrantLock(true);
    // 成功写出即计数。独立的统计读取和重置不必排队等待慢请求。
    private final AtomicLong sendCount = new AtomicLong();
    private final SessionManager lifecycle;
    private final CommandEncoder encoder;

    /**
     * 装配同一客户端的两种发送路径。
     *
     * @param lifecycle    负责获取会话、登记请求和处理故障的会话管理器
     * @param encoder      由发送锁保护的编码器，将命令正文组装成可写出的完整帧
     * @param config 单次写入和刷新的正时长上限，独立于应答等待时间
     */
    RequestExecutor(SessionManager lifecycle, CommandEncoder encoder, ClientConfig config) {
        // ① 保存会话管理器，由它处理建连、断开和请求登记时的身份检查。
        this.lifecycle = lifecycle;
        // ② 保存协议编码器。两种发送方式共用 sendLock，同一客户端不会并发调用编码器。
        this.encoder = encoder;
        // ③ 写入和等待应答分别计时，单次请求覆盖的响应时限不影响写入。
        this.config = config;
        this.writeTimeout = config.writeTimeout();
        this.metrics = lifecycle.dispatcher.metrics;
        this.workers = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(config.asyncQueueCapacity()), r -> SessionManager.daemon(r, "async"));
        workers.allowCoreThreadTimeOut(true);
        timeoutNotifications = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(config.asyncQueueCapacity()), r -> SessionManager.daemon(r, "timeout-notify"));
        timeoutNotifications.allowCoreThreadTimeOut(true);
        if (config.heartbeatCommand() != null) lifecycle.heartbeat(this::heartbeat);
    }

    /** 在提交时记录代次和单调时钟，排队消耗同一份预算。 */
    Response execute(Command command, ResponseMatcher matcher, RequestOptions options) {
        return run(command, Objects.requireNonNull(matcher), options, lifecycle.generation(), System.nanoTime(), null, sequence.incrementAndGet());
    }

    void send(Command command) {
        run(command, null, new RequestOptions(config.responseTimeout(), false, 0),
                lifecycle.generation(), System.nanoTime(), null, sequence.incrementAndGet());
    }

    /** FutureTask 负责中断真正持锁的工作线程；仅取消 CompletableFuture 不会中断底层任务。 */
    CompletableFuture<Response> async(Command command, ResponseMatcher matcher, RequestOptions options) {
        Objects.requireNonNull(command);
        Objects.requireNonNull(matcher);
        Objects.requireNonNull(options);
        return submit((generation, started, id, activeWrite, result) ->
                result.complete(run(command, matcher, options, generation, started, activeWrite, id)));
    }

    CompletableFuture<Response> correlatedAsync(LongFunction<Command> factory, Duration timeout) {
        Objects.requireNonNull(factory);
        return submit((generation, started, id, activeWrite, result) -> {
            try {
                var call = writeIndexed(factory, timeout, id, started, generation);
                waitAsync(call, result, started);

            } catch (RuntimeException | Error failure) {
                metrics.finish(started, false);
                if (failure instanceof InstrumentException error) throw indexedError(error, id);
                throw failure;
            }
        });
    }

    @FunctionalInterface
    private interface AsyncOperation {
        void start(long generation, long started, long id, AtomicReference<Session> activeWrite,
                   CompletableFuture<Response> result);
    }

    /** 两种异步请求共享队列容量、提交时刻、代次及取消机制。编号请求写完就交回工作线程。 */
    private CompletableFuture<Response> submit(AsyncOperation operation) {
        long generation = lifecycle.generation();
        long started = System.nanoTime();
        // 提交时分配编号，排队超时和拒绝也能定位到本次调用。
        long id = sequence.incrementAndGet();
        var result = new CompletableFuture<Response>();
        // 仅在当前任务实际写入时保存会话。取消排队任务绝不能关闭其他请求的连接。
        var activeWrite = new AtomicReference<Session>();
        // 出队与进入 run 之间也可能收到取消。用同一个标志交接统计权，关闭时被批量移出的任务同样结算。
        var claimed = new AtomicBoolean();
        var task = new FutureTask<Void>(() -> {
            if (!claimed.compareAndSet(false, true)) throw new java.util.concurrent.CancellationException();
            operation.start(generation, started, id, activeWrite, result);
            return null;
        }) {
            @Override protected void done() {
                if (isCancelled()) { result.cancel(false); return; }
                try { get(); }
                catch (ExecutionException failure) { result.completeExceptionally(failure.getCause()); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    result.completeExceptionally(e);
                }
            }
        };
        result.whenComplete((value, error) -> {
            if (result.isCancelled()) {
                task.cancel(true);
                metrics.cancelled.increment();
                workers.remove(task);
                if (claimed.compareAndSet(false, true)) metrics.finish(started, false);
                synchronized (activeWrite) {
                    Session session = activeWrite.get();
                    if (session != null) lifecycle.failed(session, new InterruptedException("取消异步写入"));
                }
            }
        });
        try {
            synchronized (admission) {
                // 两条队列共用预算。移交时先从发送队列移除，通知队列必有空位。
                if (workers.getQueue().size() + timeoutNotifications.getQueue().size() >= config.asyncQueueCapacity())
                    throw new RejectedExecutionException("异步队列或超时通知积压");
                workers.execute(task);
            }
        }
        catch (RejectedExecutionException full) {
            metrics.rejected.increment();
            metrics.finish(started, false);
            result.completeExceptionally(contextual(new ConnectionException(workers.isShutdown() ? ErrorCode.CLIENT_CLOSED :
                    ErrorCode.QUEUE_OVERFLOW, "异步请求未入队", full, false), id, null));
        }
        long queue = config.sendQueueTimeout().isZero() ? Long.MAX_VALUE : config.sendQueueTimeout().toNanos();
        long total = config.requestTotalTimeout().isZero() ? Long.MAX_VALUE : config.requestTotalTimeout().toNanos();
        long limit = Math.min(queue, total);
        if (limit != Long.MAX_VALUE && !result.isDone()) {
            var expiry = QUEUE_TIMEOUTS.schedule(() -> {
                synchronized (admission) {
                    // 已出队任务自己检查截止时间。只有移除成功的一方能发布超时，且与关闭互斥。
                    if (!workers.remove(task) || !claimed.compareAndSet(false, true)) return;
                    metrics.timeouts.increment();
                    metrics.finish(started, false);
                    timeoutNotifications.execute(() -> result.completeExceptionally(contextual(
                            new RequestTimeoutException(total <= queue ? ErrorCode.TOTAL_TIMEOUT : ErrorCode.SEND_QUEUE_TIMEOUT,
                                    "异步任务排队超时", false), id, null)));
                }
            }, limit - (System.nanoTime() - started), TimeUnit.NANOSECONDS);
            result.whenComplete((value, failure) -> expiry.cancel(false));
        }
        return result;
    }

    int backlog() { return workers.getQueue().size(); }

    void close() {
        java.util.List<Runnable> queued;
        synchronized (admission) {
            queued = workers.shutdownNow();
            // 已经认领的超时必须发布，不能直接丢弃。关闭时不等回调，以免回调自己调用 close 造成死锁。
            timeoutNotifications.shutdown();
        }
        for (Runnable task : queued) ((Future<?>) task).cancel(false);
    }

    private Response run(Command command, ResponseMatcher matcher, RequestOptions options, long generation, long started,
                         AtomicReference<Session> activeWrite, long id) {
        Objects.requireNonNull(command);
        Objects.requireNonNull(options);
        if (lifecycle.onReceiverThread() || sendLock.isHeldByCurrentThread())
            throw new IllegalStateException("不能在同一客户端的匹配器或编码器内递归发送");

        long deadline = config.requestTotalTimeout().isZero() ? 0 : started + config.requestTotalTimeout().toNanos();
        boolean success = false;
        InstrumentException prior = null;
        try {
            // ① 排队超时不影响持锁的请求。主动断开后旧任务不能重新获取新一代会话。
            lock(started, deadline);
            try {
                for (int attempt = 0; ; attempt++) {
                    remaining(deadline);
                    Session session = lifecycle.acquire(generation, false, deadline, 0);
                    byte[] frame = encoder.encode(command);
                    remaining(deadline);
                    LOG.trace("client={} session={} request={} attempt={} bytes={}",
                            metrics.clientId, metrics.sessionId, id, attempt, frame.length);
                    try {
                        Response response = exchange(session, frame, matcher, options.timeout(), deadline, activeWrite,
                                attempt == 0 ? ExchangeKind.BUSINESS : ExchangeKind.RETRY);
                        success = true;
                        return response;
                    } catch (InstrumentException failure) {
                        // ② 只允许显式幂等命令在链路失效后重发。业务匹配器错误和取消不能触发重试。
                        if (attempt >= options.maxRetries() || !options.idempotent()
                                || Thread.currentThread().isInterrupted() || lifecycle.generation() != generation
                                || !session.pending.stopped() || !retryable(failure)) throw failure;
                        if (deadline != 0 && deadline - System.nanoTime() <= 0) throw failure;
                        if (failure instanceof RequestTimeoutException) metrics.timeouts.increment();
                        // 后续建连失败不能抹去此前可能已执行的事实。
                        if (prior == null || !prior.isExecutionUncertain()) prior = failure;
                    }
                }
            } finally { sendLock.unlock(); }
        } catch (InstrumentException failure) {
            if (failure instanceof RequestTimeoutException) metrics.timeouts.increment();
            throw contextual(failure, id, prior);
        } finally {
            metrics.finish(started, success);
            LOG.trace("client={} request={} success={} elapsedMicros={}", metrics.clientId, id, success,
                    (System.nanoTime() - started) / 1000);
        }
    }

    /** 不修改会话广播的异常对象，避免并发等待者之间串号。 */
    private InstrumentException contextual(InstrumentException failure, long id, InstrumentException prior) {
        boolean uncertain = prior != null && prior.isExecutionUncertain();
        InstrumentException result = failure instanceof ConnectionException c ? new ConnectionException(c, id, uncertain)
                : failure instanceof RequestTimeoutException t ? new RequestTimeoutException(t, id, uncertain) : failure;
        if (prior != null && result != failure) result.addSuppressed(prior);
        LOG.debug("client={} request={} code={} uncertain={}", metrics.clientId, id,
                result.errorCode(), result.isExecutionUncertain());
        return result;
    }

    private void lock(long started, long deadline) {
        long budget = remaining(deadline);
        if (!config.sendQueueTimeout().isZero())
            budget = Math.min(budget, config.sendQueueTimeout().toNanos() - (System.nanoTime() - started));
        try {
            if (budget == Long.MAX_VALUE) sendLock.lockInterruptibly();
            else if (budget <= 0 || !sendLock.tryLock(budget, TimeUnit.NANOSECONDS)) {
                remaining(deadline);
                throw new RequestTimeoutException(ErrorCode.SEND_QUEUE_TIMEOUT, "发送排队超时", false);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ConnectionException(ErrorCode.REQUEST_CANCELLED, "等待发送时被中断", interrupted, false);
        }
    }

    /** 编号模式仅在编码、登记和写入期间串行。应答等待在锁外，不阻塞下一条带编号的写入。 */
    Response correlated(LongFunction<Command> factory, Duration timeout) {
        long started = System.nanoTime();
        long id = sequence.incrementAndGet();
        boolean success = false;
        try {
            var call = writeIndexed(factory, timeout, id, started, lifecycle.generation());
            try {
                Response result;
                try {
                    result = call.request.future().get(call.remainingWait(), TimeUnit.NANOSECONDS);
                } catch (TimeoutException expired) {
                    // 若接收线程已取得表项，等待它完成发布，不覆盖已经到达的结果。
                    if (call.remove()) throw call.expired();
                    result = call.request.future().get();
                }
                lifecycle.healthy(call.session);
                success = true;
                return result;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new ConnectionException(ErrorCode.REQUEST_CANCELLED, "等待编号应答时被中断", interrupted, true);
            } catch (ExecutionException failure) {
                if (failure.getCause() instanceof RuntimeException cause) throw cause;
                throw new ConnectionException("编号请求失败", failure.getCause());
            } finally { call.remove(); }
        } catch (InstrumentException failure) {
            throw indexedError(failure, id);
        } finally {
            metrics.finish(started, success);
        }
    }

    private InstrumentException indexedError(InstrumentException failure, long id) {
        if (failure instanceof RequestTimeoutException) metrics.timeouts.increment();
        if (failure.errorCode() == ErrorCode.QUEUE_OVERFLOW) metrics.rejected.increment();
        return contextual(failure, id, null);
    }

    /** 会话、编号和对象身份共同限定注销范围。截止时间从写完开始算，不能因调度延迟延长。 */
    private record IndexedCall(Session session, long id, PendingRequest request, long end, boolean total) {
        long remainingWait() { return Math.max(0, end - System.nanoTime()); }
        boolean remove() { return session.pending.remove(id, request); }
        RequestTimeoutException expired() {
            return total ? new RequestTimeoutException(ErrorCode.TOTAL_TIMEOUT, "编号请求总时限已到", true)
                    : new RequestTimeoutException("编号请求超时 " + id);
        }
    }

    private IndexedCall writeIndexed(LongFunction<Command> factory, Duration timeout,
                                     long id, long started, long generation) {
        Objects.requireNonNull(factory);
        if (timeout.isNegative() || timeout.isZero()) throw new IllegalArgumentException("timeout");
        long wait = timeout.toNanos();
        if (lifecycle.onReceiverThread() || sendLock.isHeldByCurrentThread())
            throw new IllegalStateException("不能递归发送");
        long deadline = config.requestTotalTimeout().isZero() ? 0 : started + config.requestTotalTimeout().toNanos();
        Session session;
        PendingRequest request;
        lock(started, deadline);
        try {
            session = lifecycle.acquire(generation, false, deadline, 0);

            byte[] frame = encoder.encode(factory.apply(id));
            lifecycle.throttle(session, deadline);
            request = lifecycle.register(session, id);
            try { write(session, frame, deadline); }
            catch (RuntimeException | Error failure) {
                session.pending.remove(id, request);
                throw failure;
            }
            long now = System.nanoTime();
            boolean total = deadline != 0 && deadline - now <= wait;
            return new IndexedCall(session, id, request, total ? deadline : now + wait, total);
        } finally { sendLock.unlock(); }
    }

    private void waitAsync(IndexedCall call, CompletableFuture<Response> result, long started) {
        // ① 定时器、取消和接收三者竞争同一表项。只有取走表项的一方才有权完成内部 Future。
        var pending = call.request.future();
        var timer = QUEUE_TIMEOUTS.schedule(() -> {
            if (call.remove()) pending.completeExceptionally(call.expired());
        }, call.remainingWait(), TimeUnit.NANOSECONDS);
        result.whenComplete((value, failure) -> {
            if (result.isCancelled() && call.remove()) pending.cancel(false);
        });
        // ② 同步撤销超时任务。不得在接收线程、生命周期锁或定时线程中运行用户的完成回调。
        pending.whenComplete((value, failure) -> timer.cancel(false));
        pending.whenCompleteAsync((value, failure) -> {
            metrics.finish(started, failure == null);
            if (failure == null) {
                lifecycle.healthy(call.session);
                result.complete(value);
            } else if (failure instanceof InstrumentException error) {
                result.completeExceptionally(indexedError(error, call.id));
            } else {
                result.completeExceptionally(failure);
            }
        });
    }

    private boolean retryable(InstrumentException failure) {
        return switch (failure.errorCode()) {
            case WRITE_FAILED, WRITE_TIMEOUT, RESPONSE_TIMEOUT, CONNECTION_LOST -> true;
            default -> false;
        };
    }

    private void heartbeat() {
        // ③ 心跳只尝试获取空闲发送权，不参与业务排队，也不发起新的连接。
        if (sendLock.hasQueuedThreads() || !sendLock.tryLock()) return;
        try {
            Session session = lifecycle.idleSession();
            if (session == null) return;
            try {
                exchange(session, encoder.encode(config.heartbeatCommand()), config.heartbeatMatcher()::test,
                        config.heartbeatTimeout(), System.nanoTime() + config.heartbeatTimeout().toNanos(), null, ExchangeKind.HEARTBEAT);
            } catch (RuntimeException error) {
                if (error instanceof RequestTimeoutException) metrics.timeouts.increment();
                metrics.heartbeatFailures.increment();
                LOG.debug("client={} session={} code={}", metrics.clientId, metrics.sessionId, ErrorCode.HEARTBEAT_FAILED);
                lifecycle.failed(session, new ConnectionException(ErrorCode.HEARTBEAT_FAILED, "心跳失败", error, false));
            }
        } finally { sendLock.unlock(); }
    }

    private enum ExchangeKind { BUSINESS, RETRY, HEARTBEAT }

    private Response exchange(Session session, byte[] frame, ResponseMatcher matcher, Duration timeout, long deadline,
                              AtomicReference<Session> activeWrite, ExchangeKind kind) {
        // ④ 登记在写之前，设备即使早于 flush 返回应答，Future 也能接住。单向发送没有等待槽。
        lifecycle.throttle(session, deadline);
        PendingRequest pending = matcher == null ? null : lifecycle.register(session, matcher);
        try {
            if (kind == ExchangeKind.RETRY) metrics.retries.increment();
            if (activeWrite != null) activeWrite.set(session);
            try { write(session, frame, deadline); }
            finally {
                if (activeWrite != null) synchronized (activeWrite) { activeWrite.set(null); }
            }
            if (kind == ExchangeKind.HEARTBEAT) metrics.heartbeatSent.increment();
            if (pending == null) return null;
            Response response = await(session, pending, timeout, deadline, kind);
            lifecycle.healthy(session);
            return response;
        } finally {
            if (pending != null) session.pending.remove(pending);
        }
    }

    /** 写入超时由独立线程关闭当前物理连接，解除阻塞的 Socket.write。 */
    private void write(Session session, byte[] frame, long deadline) {
        // 握手或编码期间可能收到取消。尚未写入时保留健康连接，外层 finally 注销请求。
        if (Thread.currentThread().isInterrupted()) {
            throw new ConnectionException(ErrorCode.REQUEST_CANCELLED, "写入前已取消", new InterruptedException(), false);
        }
        // ① Socket 的 SO_TIMEOUT 只约束读。写入时对端若停止读取，必须从另一线程关闭连接。
        // 每次写入单独竞争一次完成权，不能仅依赖 cancel(false)，已经开始执行的任务仍可能继续。
        long budget = Math.min(writeTimeout.toNanos(), remaining(deadline));
        long started = System.nanoTime();
        AtomicBoolean writing = new AtomicBoolean(true);
        var alarm = WRITE_TIMEOUTS.schedule(() -> {
            // 先取得会话锁再争取完成权。即使写线程同时返回，下一次 acquire 也只能在旧会话撤销后继续。
            synchronized (lifecycle) {
                if (writing.compareAndSet(true, false)) {
                    lifecycle.failed(session, new ConnectionException(ErrorCode.WRITE_TIMEOUT, "写入超时 " + writeTimeout, null, true));
                }
            }
        }, budget, TimeUnit.NANOSECONDS);
        try {
            try {
                session.connection.write(frame);
            } catch (IOException | RuntimeException failure) {
                // ② 超时关闭也会触发写异常。超时任务已取得完成权时优先报告原始超时。
                if (!writing.compareAndSet(true, false)) {
                    throw new ConnectionException(ErrorCode.WRITE_TIMEOUT, "写入超时 " + writeTimeout, failure, true);
                }
                var writeError = new ConnectionException(ErrorCode.WRITE_FAILED, "写入命令失败", failure, true);
                lifecycle.failed(session, writeError);
                throw writeError;
            }
            // ③ 传输可能在被关闭后正常返回。仅在写入方取得完成权时计数，不重发结果不确定的命令。
            if (!writing.compareAndSet(true, false)) {
                throw new ConnectionException(ErrorCode.WRITE_TIMEOUT, "写入超时 " + writeTimeout, null, true);
            }
            // 调度线程繁忙时任务可能晚到。写入返回后再用单调时钟核对，避免迟到写入被记为成功。
            if (System.nanoTime() - started >= budget) {
                var expired = new ConnectionException(ErrorCode.WRITE_TIMEOUT, "写入超时 " + writeTimeout, null, true);
                lifecycle.failed(session, expired);
                throw expired;
            }
            lifecycle.lastWrite = System.nanoTime();
            metrics.sentBytes.add(frame.length);
            sendCount.incrementAndGet();
        } catch (ConnectionException failure) {
            metrics.writeFailures.increment();
            if (failure.errorCode() == ErrorCode.WRITE_TIMEOUT) metrics.timeouts.increment();
            throw failure;
        } finally {
            // ④ 释放定时队列对本次会话的引用，不让旧任务干扰同一连接的下一次写入。
            writing.set(false);
            alarm.cancel(false);
        }
    }

    /**
     * 超时与接收可能同时发生，以谁先移除请求为准。超时后关闭旧连接，
     * 避免迟到的响应被下一个使用相同匹配条件的请求取走。
     *
     * @param session 登记本次请求的会话，超时或中断时用于隔离迟到应答
     * @param pending 本次调用独占的请求对象，包含匹配条件和等待结果的 Future
     * @param timeout 写入完成后允许等待应答的正时长，不含排队、建连或写入耗时
     */
    private Response await(Session session, PendingRequest pending, Duration timeout, long deadline, ExchangeKind kind) {
        try {
            try {
                // ① 限时等待本次请求独有的 Future。若接收线程已完成匹配，get() 可直接取得结果。
                long wait = deadline == 0 ? timeout.toNanos() : Math.min(timeout.toNanos(), deadline - System.nanoTime());
                if (wait <= 0) throw new TimeoutException();
                return pending.future().get(wait, TimeUnit.NANOSECONDS);
            } catch (TimeoutException expired) {
                // ② 到期时按身份尝试移除请求。超时、接收和断线都可能同时发生，只有取走请求的一方负责决定结果。
                if (!session.pending.remove(pending)) {
                    // ③ 移除失败说明其他线程已经取走请求，但可能还没完成 Future。
                    // 此处不再设置第二个时限，等待对方发布已决定的应答或异常。
                    return pending.future().get();
                }
                // ④ 超时方成功取走请求后关闭旧会话，防止迟到应答被下一条命令误认。
                // 心跳由外层先记失败再关闭，保证断开事件可观察到对应指标。
                if (kind != ExchangeKind.HEARTBEAT) {
                    ErrorCode reason = deadline != 0 && deadline - System.nanoTime() <= 0
                            ? ErrorCode.TOTAL_TIMEOUT : ErrorCode.RESPONSE_TIMEOUT;
                    lifecycle.failed(session, new ConnectionException(reason, "等待应答超时", expired, true));
                }
                // ⑤ 抛出专门的应答超时异常，并把本次使用的等待时长写入消息。
                if (deadline != 0 && deadline - System.nanoTime() <= 0)
                    throw new RequestTimeoutException(ErrorCode.TOTAL_TIMEOUT, "请求总时限已到", true);
                throw new RequestTimeoutException("等待响应超时 " + timeout);
            }
        } catch (InterruptedException interrupted) {
            // ⑥ 任一次 get() 被中断都先恢复中断标志，便于上层识别取消。
            Thread.currentThread().interrupt();
            // ⑦ 结束被取消请求所在的会话，隔离仍可能在途的应答。
            lifecycle.failed(session, interrupted);
            // ⑧ 将等待中断及其原因传给调用方，由外层 finally 归还发送锁。
            throw new ConnectionException(ErrorCode.REQUEST_CANCELLED, "等待响应时被中断", interrupted, true);
        } catch (ExecutionException failure) {
            // ⑨ Future 用 ExecutionException 包装失败。若原因为运行时异常，按原类型交还调用者。
            if (failure.getCause() instanceof RuntimeException cause) throw cause;
            // ⑩ 其他原因统一包装为连接异常，并保留原异常链以便排查。
            throw new ConnectionException("请求失败", failure.getCause());
        }
    }

    // ① 原子读取写出成功次数，无需等待正在匹配应答的发送线程。
    long getSendCount() { return sendCount.get(); }
    // ① 原子归零。并发写出若在归零之后递增，就计入新一轮统计。
    void resetSendCount() { sendCount.set(0); }
}
