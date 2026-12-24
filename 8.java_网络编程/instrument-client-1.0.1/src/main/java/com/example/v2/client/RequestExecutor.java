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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 同步请求执行器。协议没有请求 ID，因此一次只能有一条命令等待响应。
 * 两种发送方式共用一把公平锁。接收线程不获取该锁，可以在发送线程等待时完成请求。
 */
final class RequestExecutor {
    // 从选择连接到应答结束始终持锁。若写完就释放，下一条命令会占用同一个请求槽。
    // 接收线程通过 RequestManager 完成 Future，无需请求这把锁。
    private final ReentrantLock sendLock = new ReentrantLock(true);
    // 成功写出即计数。独立的统计读取和重置不必排队等待慢请求。
    private final AtomicLong sendCount = new AtomicLong();
    private final ConnectionLifecycle lifecycle;
    private final ProtocolEncoder encoder;

    RequestExecutor(ConnectionLifecycle lifecycle, ProtocolEncoder encoder) {
        // ① 保存会话管理器，由它处理建连、断开和请求登记时的身份检查。
        this.lifecycle = lifecycle;
        // ② 保存协议编码器。两种发送方式共用 sendLock，同一客户端不会并发调用编码器。
        this.encoder = encoder;
    }

    /** 先注册再写入，防止设备立即返回的数据被误当成推送。 */
    Response execute(Command command, ResponseMatcher matcher, Duration timeout) {
        // ① 排队前校验命令，避免无效输入占用发送锁或触发建连。
        Objects.requireNonNull(command, "command");
        // ② 同步请求必须提供匹配器，否则接收线程无法判定哪一帧属于它。
        Objects.requireNonNull(matcher, "matcher");
        // ③ 限制等待时长为可用 long 纳秒表示的正数，防止写出后才发现时限无效。
        if (timeout.isNegative() || timeout.isZero() || timeout.compareTo(Duration.ofNanos(Long.MAX_VALUE)) > 0) {
            throw new IllegalArgumentException("invalid response timeout");
        }
        // ④ 排队前记录主动断开的代次。若等待期间发生断开再连接，旧命令不能借新连接发送。
        long generation = lifecycle.generation();
        // ⑤ 可中断地取得公平发送锁，直到本次应答处理结束才允许下一条命令进入。
        lockForSend();
        try {
            // ⑥ 按入队前的代次取得会话。false 表示只允许已有连接或故障后的按需恢复。
            Session session = lifecycle.acquire(generation, false);
            // ⑦ 在登记前完成编码。若协议拒绝这条命令，接收端不会留下无效的等待请求。
            byte[] frame = encoder.encode(command);
            // ⑧ 先登记再写入。仪器可能在 write() 返回前就应答，提前登记才能让接收线程找到匹配器。
            PendingRequest pending = lifecycle.register(session, matcher);
            try {
                // ⑨ 向刚才登记请求的会话写出完整帧。写失败时交由故障路径清理，避免重复执行命令。
                write(session, frame);

                // ⑩ 写入返回后才开始等待应答，排队、握手、编码和阻塞写入均不计入此时限。
                // 发送者持有 sendLock 等待 Future，接收线程完成匹配无需获取这把锁。
                return await(session, pending, timeout);
            } finally {
                // ⑪ 无论如何退出都按对象身份撤销登记。正常完成时请求已被取走，此处不会影响其他请求。
                session.pending.remove(pending);
            }
        } finally {
            // ⑫ 最外层 finally 覆盖建连、编码、登记和等待，任一环节失败都要交还发送锁。
            sendLock.unlock();
        }
    }

    /** 不需要响应的命令不注册请求，写入成功即可返回。 */
    void send(Command command) {
        // ① 先拒绝空命令，校验失败时不参与发送排队。
        Objects.requireNonNull(command, "command");
        // ② 记录排队前的代次，防止主动断开前提交的命令在重新连接后才写出。
        long generation = lifecycle.generation();
        // ③ 与同步请求共用发送锁，避免只发命令插入另一条命令的应答等待过程。
        lockForSend();
        try {
            // ④ 复查代次并取得可用会话，首次调用前仍须显式 connect()。
            Session session = lifecycle.acquire(generation, false);
            // ⑤ 编码后直接写出，不登记匹配器也不等待应答。后续到达的帧按届时的请求状态分发。
            write(session, encoder.encode(command));
        } finally {
            // ⑥ 即使编码或写入失败也释放发送锁，让后续调用有机会恢复连接。
            sendLock.unlock();
        }
    }

    private void lockForSend() {
        try {
            // ① 使用可中断的加锁方式。等待期间收到取消请求就退出，无需等前一条命令完成。
            sendLock.lockInterruptibly();
        } catch (InterruptedException interrupted) {
            // ② 恢复中断标志并保留原始原因。此路径没有拿到发送锁，不能调用 unlock()。
            Thread.currentThread().interrupt();
            throw new ConnectionException("等待发送时被中断", interrupted);
        }
    }

    private void write(Session session, byte[] frame) {
        try {
            // ① 将整帧交给当前传输，TCP 实现负责写入并刷新输出流。
            session.connection.write(frame);
            // ② 传输成功返回才递增统计值。应答超时或匹配失败不会撤销已经完成的写入。
            sendCount.incrementAndGet();
        } catch (IOException | ConnectionException failure) {
            // ③ 写入异常时对端可能已经执行命令。关闭故障会话，本次调用不自动重发。
            lifecycle.failed(session, failure);
            // ④ 保留底层异常，让上层结合业务是否允许重复执行决定后续操作。
            throw new ConnectionException("写入命令失败", failure);
        }
    }

    /**
     * 超时与接收可能同时发生，以谁先移除请求为准。超时后关闭旧连接，
     * 避免迟到的响应被下一个使用相同匹配条件的请求取走。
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
