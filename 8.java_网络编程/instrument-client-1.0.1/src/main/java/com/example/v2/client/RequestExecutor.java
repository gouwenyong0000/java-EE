package com.example.v2.client;

import com.example.v2.api.ResponseMatcher;
import com.example.v2.client.ConnectionLifecycle.Session;
import com.example.v2.core.exception.ConnectionException;
import com.example.v2.core.exception.RequestTimeoutException;
import com.example.v2.core.model.Command;
import com.example.v2.core.model.Response;
import com.example.v2.protocol.ProtocolEncoder;

import java.io.IOException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;

/**
 * 同步请求执行器。协议没有请求 ID，因此一次只能有一条命令等待响应。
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

    // 从选择连接到应答结束始终持锁。若写完就释放，下一条命令会占用同一个请求槽。
    // 接收线程通过 RequestManager 完成 Future，无需请求这把锁。
    private final ReentrantLock sendLock = new ReentrantLock(true);
    // 成功写出即计数。独立的统计读取和重置不必排队等待慢请求。
    private final AtomicLong sendCount = new AtomicLong();
    private final ConnectionLifecycle lifecycle;
    private final ProtocolEncoder encoder;

    /**
     * 装配同一客户端的两种发送路径。
     *
     * @param lifecycle    负责获取会话、登记请求和处理故障的会话管理器
     * @param encoder      由发送锁保护的编码器，将命令正文组装成可写出的完整帧
     * @param writeTimeout 单次写入和刷新的正时长上限，独立于应答等待时间
     */
    RequestExecutor(ConnectionLifecycle lifecycle, ProtocolEncoder encoder, Duration writeTimeout) {
        // ① 保存会话管理器，由它处理建连、断开和请求登记时的身份检查。
        this.lifecycle = lifecycle;
        // ② 保存协议编码器。两种发送方式共用 sendLock，同一客户端不会并发调用编码器。
        this.encoder = encoder;
        // ③ 写入和等待应答分别计时，单次请求覆盖的响应时限不影响写入。
        this.writeTimeout = writeTimeout;
    }

    /**
     * 先注册再写入，防止设备立即返回的数据被误当成推送。
     *
     * @param command 待编码的命令正文，不包含协议附加的帧头、分隔符或校验位
     * @param matcher 在接收线程逐帧执行的非空匹配条件，应快速返回，不能向同一客户端递归发送
     * @param timeout 已解析默认值的正时长，须能转换为 long 纳秒，从写入成功后开始计时
     */
    Response execute(Command command, ResponseMatcher matcher, Duration timeout) {
        // ① 排队前校验命令，避免无效输入占用发送锁或触发建连。
        Objects.requireNonNull(command, "command");
        // ② 同步请求必须提供匹配器，否则接收线程无法判定哪一帧属于它。
        Objects.requireNonNull(matcher, "matcher");
        // ③ 限制等待时长为可用 long 纳秒表示的正数，防止写出后才发现时限无效。
        if (timeout.isNegative() || timeout.isZero() || timeout.compareTo(Duration.ofNanos(Long.MAX_VALUE)) > 0) {
            throw new IllegalArgumentException("invalid response timeout");
        }
        // ④ 将应答请求特有的步骤放在发送锁内，建连、编码和解锁由共同流程负责。
        return withSendLock(command, (session, frame) -> {
            // ⑤ 先登记再写入。仪器可能在 write() 返回前就应答，接收线程此时已能找到匹配器。
            PendingRequest pending = lifecycle.register(session, matcher);
            try {
                // ⑥ 写入失败时由故障路径清理，不自动重发结果未知的命令。
                write(session, frame);
                // ⑦ 应答时限从写入返回后开始。发送者持锁等待，接收线程完成 Future 无需这把锁。
                return await(session, pending, timeout);
            } finally {
                // ⑧ 在归还发送权前按身份撤销登记，不能误删其他请求。
                session.pending.remove(pending);
            }
        });
    }

    /**
     * 不需要响应的命令不注册请求，写入成功即可返回。
     *
     * @param command 待编码的命令正文，不包含协议附加的帧头、分隔符或校验位
     */
    void send(Command command) {
        // ① 先拒绝空命令，校验失败时不参与发送排队。
        Objects.requireNonNull(command, "command");
        // ② 只执行写入，不占用应答位置。后续到达的帧按读取时的请求归属分发。
        withSendLock(command, (session, frame) -> {
            write(session, frame);
            return null;
        });
    }

    /**
     * 发送模板。用内部回调指定编码后的操作，避免两条发送路径分别维护加锁与异常清理顺序。
     * 回调在调用线程同步执行，必须在返回前完成本次命令的全部处理。
     *
     * @param command   取得发送权后交给协议编码器的命令正文
     * @param operation 在持有发送锁时同步执行的操作，接收当前会话和完整命令帧。仅写入时返回 {@code null}
     */
    private Response withSendLock(Command command, BiFunction<Session, byte[], Response> operation) {
        // ① 排队前记录主动断开的代次。等待期间即使重新连接，旧命令也不能借新会话发送。
        long generation = lifecycle.generation();
        // ② 只有成功获得发送权才进入 try，排队被中断的线程不能替其他线程解锁。
        lockForSend();
        try {
            // ③ 复查代次并取得会话。false 仅允许复用已有连接或从网络故障中恢复。
            Session session = lifecycle.acquire(generation, false);
            // ④ 两种发送方式共用同一编码器，必须在锁内编码。编码失败时尚未登记任何请求。
            byte[] frame = encoder.encode(command);
            // ⑤ 写入及可选的应答等待都受发送锁保护，下一条命令不能提前插入。
            return operation.apply(session, frame);
        } finally {
            // ⑥ 建连、编码、写入或匹配任一环节失败都要释放发送权。
            sendLock.unlock();
        }
    }

    private void lockForSend() {
        // 匹配器在接收线程执行。若再次发送，外层持锁等应答，内层等锁，将形成循环等待。
        if (lifecycle.onReceiverThread() || sendLock.isHeldByCurrentThread()) {
            throw new IllegalStateException("不能在同一客户端的匹配器或编码器内递归发送");
        }
        try {
            // ① 使用可中断的加锁方式。等待期间收到取消请求就退出，无需等前一条命令完成。
            sendLock.lockInterruptibly();
        } catch (InterruptedException interrupted) {
            // ② 恢复中断标志并保留原始原因。此路径没有拿到发送锁，不能调用 unlock()。
            Thread.currentThread().interrupt();
            throw new ConnectionException("等待发送时被中断", interrupted);
        }
    }

    /**
     * 在独立的写入时限内发送一帧。
     *
     * @param session 本次写入所用的会话，超时任务只能关闭该会话
     * @param frame   已包含协议边界的完整字节数组，直接交给传输层写出
     */
    private void write(Session session, byte[] frame) {
        // 握手或编码期间可能收到取消。尚未写入时保留健康连接，外层 finally 注销请求。
        if (Thread.currentThread().isInterrupted()) {
            throw new ConnectionException("写入前已取消", new InterruptedException());
        }
        // ① Socket 的 SO_TIMEOUT 只约束读。写入时对端若停止读取，必须从另一线程关闭连接。
        // 每次写入单独竞争一次完成权，不能仅依赖 cancel(false)，已经开始执行的任务仍可能继续。
        long budget = writeTimeout.toNanos();
        long started = System.nanoTime();
        AtomicBoolean writing = new AtomicBoolean(true);
        var alarm = WRITE_TIMEOUTS.schedule(() -> {
            // 先取得会话锁再争取完成权。即使写线程同时返回，下一次 acquire 也只能在旧会话撤销后继续。
            synchronized (lifecycle) {
                if (writing.compareAndSet(true, false)) {
                    lifecycle.failed(session, new TimeoutException("写入超时 " + writeTimeout));
                }
            }
        }, budget, TimeUnit.NANOSECONDS);
        try {
            try {
                session.connection.write(frame);
            } catch (IOException | RuntimeException failure) {
                // ② 超时关闭也会触发写异常。超时任务已取得完成权时优先报告原始超时。
                if (!writing.compareAndSet(true, false)) {
                    throw new ConnectionException("写入超时 " + writeTimeout, failure);
                }
                lifecycle.failed(session, failure);
                throw new ConnectionException("写入命令失败", failure);
            }
            // ③ 传输可能在被关闭后正常返回。仅在写入方取得完成权时计数，不重发结果不确定的命令。
            if (!writing.compareAndSet(true, false)) {
                throw new ConnectionException("写入超时 " + writeTimeout);
            }
            // 调度线程繁忙时任务可能晚到。写入返回后再用单调时钟核对，避免迟到写入被记为成功。
            if (System.nanoTime() - started >= budget) {
                var expired = new TimeoutException("写入超时 " + writeTimeout);
                lifecycle.failed(session, expired);
                throw new ConnectionException(expired.getMessage(), expired);
            }
            sendCount.incrementAndGet();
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
    private Response await(Session session, PendingRequest pending, Duration timeout) {
        try {
            try {
                // ① 限时等待本次请求独有的 Future。若接收线程已完成匹配，get() 可直接取得结果。
                return pending.future().get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            } catch (TimeoutException expired) {
                // ② 到期时按身份尝试移除请求。超时、接收和断线都可能同时发生，只有取走请求的一方负责决定结果。
                if (!session.pending.remove(pending)) {
                    // ③ 移除失败说明其他线程已经取走请求，但可能还没完成 Future。
                    // 此处不再设置第二个时限，等待对方发布已决定的应答或异常。
                    return pending.future().get();
                }
                // ④ 超时方成功取走请求后关闭旧会话，防止迟到应答被下一条命令误认。
                lifecycle.failed(session, expired);
                // ⑤ 抛出专门的应答超时异常，并把本次使用的等待时长写入消息。
                throw new RequestTimeoutException("等待响应超时 " + timeout);
            }
        } catch (InterruptedException interrupted) {
            // ⑥ 任一次 get() 被中断都先恢复中断标志，便于上层识别取消。
            Thread.currentThread().interrupt();
            // ⑦ 结束被取消请求所在的会话，隔离仍可能在途的应答。
            lifecycle.failed(session, interrupted);
            // ⑧ 将等待中断及其原因传给调用方，由外层 finally 归还发送锁。
            throw new ConnectionException("等待响应时被中断", interrupted);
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
