package com.example.v2.client;

import com.example.v2.client.ConnectionLifecycle.Session;
import com.example.v2.core.config.ClientConfig;
import com.example.v2.core.diagnostics.ClientDiagnostics;
import com.example.v2.core.exception.ConnectionException;
import com.example.v2.core.exception.RequestTimeoutException;
import com.example.v2.core.metrics.ClientMetrics;
import com.example.v2.core.model.Command;
import com.example.v2.core.model.CommandIdempotency;
import com.example.v2.core.model.Response;
import com.example.v2.protocol.ProtocolEncoder;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 请求执行器，统一处理同步请求、异步请求和无需等待响应的命令。
 *
 * <h2>一、串行发送的原因</h2>
 * <p>当前协议没有请求 ID。如果同时发出两条命令，通用匹配器可能把同一帧当成各自的响应。
 * 因此同一客户端只允许一个请求等待响应。同步调用和异步工作线程竞争同一把公平锁，
 * 从取得会话到等待响应、恢复连接和必要的重发都在锁内完成。</p>
 *
 * <h2>二、一次调用与一次发送</h2>
 * <pre>
 * execute   拦截器和诊断记录，每次调用执行一轮
 *   └─ exchange   串行取得会话，判断是否重发
 *        └─ once   编码 → 注册 → 写入 → 等待一帧匹配响应 → 清理
 * </pre>
 * <p>一次请求可能多次发送。每次发送都重新注册待处理请求并独立计时。
 * 诊断耗时还包括等待串行锁和重连的时间，但不包括异步任务在工作队列中排队的时间。</p>
 *
 * @see RequestRetryPolicy
 * @see RequestManager
 * @see ConnectionLifecycle
 */
final class RequestExecutor {
    /** 保护发送顺序和编码器。接收线程无需获取此锁，否则等待响应的请求将阻止响应分发。 */
    private final ReentrantLock serial = new ReentrantLock(true);
    private final ConnectionLifecycle lifecycle;
    private final ProtocolEncoder encoder;
    private final ClientMetrics metrics;
    private final ClientDiagnostics diagnostics;
    private final ClientEventPublisher events;
    private final RequestRetryPolicy retry;
    private final ThreadPoolExecutor worker;

    /**
     * 初始化请求执行器。异步队列满时拒绝提交，避免回退到调用线程同步执行网络请求。
     *
     * @param lifecycle 提供会话并处理断线恢复
     * @param encoder 把命令编码为实际写出的协议帧
     * @param config 提供异步队列容量与每条命令的重发上限
     * @param metrics 统计实际写出的帧和响应超时
     * @param diagnostics 记录每次调用的结果与耗时
     * @param events 在发送前和最终成功或失败后调用拦截器
     */
    RequestExecutor(ConnectionLifecycle lifecycle, ProtocolEncoder encoder, ClientConfig config,
                    ClientMetrics metrics, ClientDiagnostics diagnostics, ClientEventPublisher events) {
        this.lifecycle = lifecycle;
        this.encoder = encoder;
        this.metrics = metrics;
        this.diagnostics = diagnostics;
        this.events = events;
        retry = new RequestRetryPolicy(config.requestMaxRetries());
        worker = ClientThreads.serial("instrument-request", config.asyncRequestQueueCapacity(),
                new ThreadPoolExecutor.AbortPolicy());
    }

    /**
     * 提交异步请求。任务入队前记录连接代次，防止旧任务在手动断开并重新连接后被执行。
     *
     * <p>任务开始前若返回值已经完成或被取消，直接跳过。任务开始后取消外层 Future
     * 不会撤回已写入设备的命令，也不会自动中断工作线程。</p>
     *
     * @param context 已校验的请求参数
     * @return 正常响应或异常结果，队列满和执行器关闭时以 {@link RejectedExecutionException} 异常完成
     */
    CompletableFuture<Response> async(RequestContext context) {
        var result = new CompletableFuture<Response>();
        long generation = lifecycle.generation();
        try {
            worker.execute(() -> {
                if (result.isDone()) return;
                try {
                    result.complete(execute(context, generation));
                } catch (Throwable failure) {
                    result.completeExceptionally(failure);
                }
            });
        } catch (RejectedExecutionException rejected) {
            result.completeExceptionally(rejected);
        }
        return result;
    }

    /** 同步请求入口，在进入拦截器和等待串行锁之前记录当前代次。 */
    Response execute(RequestContext context) {
        return execute(context, lifecycle.generation());
    }

    /**
     * 跟踪一次完整请求。前置和后置拦截器都在串行锁外调用。
     *
     * <p>使用本次请求的诊断记录对象完成统计。并发提交相同命令时，命令文本相同，
     * 但各自的开始时间、执行结果和耗时仍能分别保存。</p>
     *
     * @param context 请求参数
     * @param generation 提交请求时的连接代次
     * @return 最终匹配的响应
     */
    private Response execute(RequestContext context, long generation) {
        Command command = context.command();
        events.intercept(i -> i.beforeRequest(command, context.idempotency()));
        long start = System.nanoTime();
        var record = diagnostics.beginRequest(command.toString(), start);
        try {
            Response response = exchange(context, generation);
            Duration latency = Duration.ofNanos(System.nanoTime() - start);
            diagnostics.finishRequest(record, latency, null);
            events.intercept(i -> i.afterResponse(command, response, latency));
            return response;
        } catch (RuntimeException failure) {
            diagnostics.finishRequest(record, Duration.ofNanos(System.nanoTime() - start), failure.toString());
            events.intercept(i -> i.afterFailure(command, failure));
            throw failure;
        }
    }

    /**
     * 串行执行请求，必要时等待故障会话的重连结果并重发。
     *
     * <p>首次发送时 {@code retries} 为 0。仅连接异常进入重发判断。
     * 不允许重发、重发次数耗尽或线程被中断时，直接向调用方传播异常。
     * 响应超时不会进入重发流程，因为设备可能已经执行了该命令。</p>
     *
     * @see RequestRetryPolicy#canRetry(CommandIdempotency, int)
     */
    private Response exchange(RequestContext context, long generation) {
        serial.lock();
        try {
            Session session = lifecycle.acquire(generation, context.idempotency() == CommandIdempotency.IDEMPOTENT);
            for (int retries = 0; ; retries++) {
                try {
                    return once(session, context);
                } catch (ConnectionException failure) {
                    if (!retry.canRetry(context.idempotency(), retries) || Thread.currentThread().isInterrupted()) {
                        throw failure;
                    }
                    session = lifecycle.recover(session, generation, failure);
                }
            }
        } finally {
            serial.unlock();
        }
    }

    /**
     * 执行一次发送并等待响应。
     *
     * <ol>
     *   <li>先计算超时参数并完成编码，避免参数或编码异常留下待处理请求。</li>
     *   <li>先注册再写入，防止设备在写操作返回前就发回响应。</li>
     *   <li>写入完成后开始等待。超时线程必须成功移除自己的请求，才能判定本次超时。</li>
     *   <li>退出时只清理本次注册的对象，不能移除其他线程后来注册的请求。</li>
     * </ol>
     *
     * @param session 本次发送使用的会话
     * @param context 包含命令、匹配条件和单次响应等待时限
     * @return 匹配器接受的响应
     * @throws RequestTimeoutException 在等待期限内未收到匹配响应且超时线程成功移除请求
     * @throws ConnectionException 会话失效、写入失败、连接中断或等待被中断
     */
    private Response once(Session session, RequestContext context) {
        long timeout = context.timeout().toNanos();
        byte[] frame = encoder.encode(context.command());
        PendingRequest pending = lifecycle.register(session, context.matcher());
        try {
            write(session, frame);
            try {
                return pending.future().get(timeout, TimeUnit.NANOSECONDS);
            } catch (TimeoutException timeoutError) {
                // get 超时和接收线程完成匹配可能同时发生，以请求槽的 CAS 结果确定由谁完成请求。
                if (session.pending.remove(pending)) {
                    metrics.timeout();
                    throw new RequestTimeoutException("request timeout after " + context.timeout());
                }
                // 其他线程已取得完成权，接收其最终结果。
                return pending.future().get();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ConnectionException("request interrupted", interrupted);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException cause) throw cause;
            throw new ConnectionException("request failed", failure.getCause());
        } finally {
            session.pending.remove(pending);
        }
    }

    /** 发送无需等待响应的命令。与普通请求共用串行锁，不注册匹配器，写入失败不会重发此命令。 */
    void send(Command command) {
        long generation = lifecycle.generation();
        serial.lock();
        try {
            Session session = lifecycle.acquire(generation, true);
            write(session, encoder.encode(command));
        } finally {
            serial.unlock();
        }
    }

    /** 写入编码后的完整帧，成功后按帧长度累计字节数。写入失败交给会话管理器统一处理。 */
    private void write(Session session, byte[] frame) {
        try {
            session.connection.write(frame);
            metrics.sent(frame.length);
        } catch (IOException | ConnectionException failure) {
            lifecycle.failed(session, failure);
            throw new ConnectionException("write failed", failure);
        }
    }

    /** 停止接收新任务，保留已入队任务，使其通过代次检查结束各自的 Future。 */
    void close() { worker.shutdown(); }
}
