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
        this.lifecycle = lifecycle;
        this.encoder = encoder;
    }

    /** 先注册再写入，防止设备立即返回的数据被误当成推送。 */
    Response execute(Command command, ResponseMatcher matcher, Duration timeout) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(matcher, "matcher");
        if (timeout.isNegative() || timeout.isZero() || timeout.compareTo(Duration.ofNanos(Long.MAX_VALUE)) > 0) {
            throw new IllegalArgumentException("invalid response timeout");
        }
        // 排队前记录主动断开的代次，防止旧调用在重新 connect 后才取得发送权。
        long generation = lifecycle.generation();
        lockForSend();
        try {
            Session session = lifecycle.acquire(generation, false);
            byte[] frame = encoder.encode(command);
            PendingRequest pending = lifecycle.register(session, matcher);
            try {
                write(session, frame);
                // V2 的响应时限从写入返回后开始，排队、建连、编码和阻塞写入均另计。
                return await(session, pending, timeout);
            } finally {
                // 正常完成时槽位已经清空。异常退出时按对象身份清理，不能误删其他请求。
                session.pending.remove(pending);
            }
        } finally {
            sendLock.unlock();
        }
    }

    /** 不需要响应的命令不注册请求，写入成功即可返回。 */
    void send(Command command) {
        Objects.requireNonNull(command, "command");
        // 排队前记录主动断开的代次，防止旧调用在重新 connect 后才取得发送权。
        long generation = lifecycle.generation();
        lockForSend();
        try {
            Session session = lifecycle.acquire(generation, false);
            write(session, encoder.encode(command));
        } finally {
            sendLock.unlock();
        }
    }

    private void lockForSend() {
        try {
            sendLock.lockInterruptibly();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ConnectionException("等待发送时被中断", interrupted);
        }
    }

    private void write(Session session, byte[] frame) {
        try {
            session.connection.write(frame);
            sendCount.incrementAndGet();
        } catch (IOException | ConnectionException failure) {
            // 写入失败时对端可能已收到部分或全部数据，禁止自动重发。
            lifecycle.failed(session, failure);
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
                return pending.future().get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            } catch (TimeoutException expired) {
                if (!session.pending.remove(pending)) {
                    // 接收或断线线程已经取得完成权，只需等它发布结果。
                    return pending.future().get();
                }
                lifecycle.failed(session, expired);
                throw new RequestTimeoutException("等待响应超时 " + timeout);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            lifecycle.failed(session, interrupted);
            throw new ConnectionException("等待响应时被中断", interrupted);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException cause) throw cause;
            throw new ConnectionException("请求失败", failure.getCause());
        }
    }

    long getSendCount() { return sendCount.get(); }
    void resetSendCount() { sendCount.set(0); }
}
