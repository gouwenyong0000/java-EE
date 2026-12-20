package com.example.v2.core.metrics;

import java.util.concurrent.atomic.LongAdder;

/**
 * 客户端指标收集器，用于统计客户端的运行状态。
 *
 * <p>收集的指标包括：</p>
 * <ul>
 *   <li>发送统计：sentFrames（发送帧数）、sentBytes（发送字节数）</li>
 *   <li>接收统计：receivedFrames（接收帧数）、matchedFrames（匹配成功帧数）、asyncFrames（异步帧数）</li>
 *   <li>错误统计：droppedAsync（丢弃的异步帧数）、listenerErrors（监听器错误数）</li>
 *   <li>连接统计：reconnects（重连次数）、timeouts（超时次数）</li>
 * </ul>
 *
 * <p>使用方式：</p>
 * <pre>{@code
 * ClientMetrics metrics = new ClientMetrics();
 *
 * // 发送数据时
 * metrics.sent(command.length());
 *
 * // 收到匹配响应时
 * metrics.receivedMatched();
 *
 * // 收到不匹配响应时
 * metrics.receivedAsync();
 *
 * // 获取统计快照
 * ClientMetrics.Snapshot snapshot = metrics.snapshot();
 * System.out.println("Sent: " + snapshot.sentFrames() + " frames, " + snapshot.sentBytes() + " bytes");
 * }</pre>
 *
 * @see Snapshot
 */
public final class ClientMetrics {

    private final LongAdder sentFrames = new LongAdder();
    private final LongAdder sentBytes = new LongAdder();
    private final LongAdder receivedFrames = new LongAdder();
    private final LongAdder matchedFrames = new LongAdder();
    private final LongAdder asyncFrames = new LongAdder();
    private final LongAdder droppedAsync = new LongAdder();
    private final LongAdder listenerErrors = new LongAdder();
    private final LongAdder reconnects = new LongAdder();
    private final LongAdder timeouts = new LongAdder();

    /**
     * 记录发送的数据。
     *
     * @param bytes 成功写入的完整协议帧字节数，包括分隔符或帧头等协议开销
     */
    public void sent(long bytes) {
        sentFrames.increment();
        sentBytes.add(bytes);
    }

    /**
     * 记录收到匹配的响应。
     */
    public void receivedMatched() {
        receivedFrames.increment();
        matchedFrames.increment();
    }

    /**
     * 记录收到异步（不匹配）的响应。
     */
    public void receivedAsync() {
        receivedFrames.increment();
        asyncFrames.increment();
    }

    /**
     * 记录丢弃的异步响应。
     */
    public void droppedAsync() {
        droppedAsync.increment();
    }

    /**
     * 记录监听器、拦截器抛出的运行时异常，或连接通知、数据回调任务被拒绝的次数。
     */
    public void listenerErrors() {
        listenerErrors.increment();
    }

    /**
     * 记录一次真正开始的重连尝试。退避期间取消的任务不计入，失败的尝试也计入。
     */
    public void reconnect() {
        reconnects.increment();
    }

    /**
     * 记录请求等待响应超时。Socket 单次读取超时只让接收线程继续循环。
     */
    public void timeout() {
        timeouts.increment();
    }

    /**
     * 依次读取各个 LongAdder 的累计值。并发更新时各字段的采样时刻可能略有差异。
     *
     * @return 包含所有指标的快照
     */
    public Snapshot snapshot() {
        return new Snapshot(
                sentFrames.sum(),
                sentBytes.sum(),
                receivedFrames.sum(),
                matchedFrames.sum(),
                asyncFrames.sum(),
                droppedAsync.sum(),
                listenerErrors.sum(),
                reconnects.sum(),
                timeouts.sum()
        );
    }

    /**
     * 客户端累计指标。网络重连不会清零这些计数。
     *
     * @param sentFrames 成功写入的帧数，包含重发和无需响应的命令
     * @param sentBytes 写出的协议帧总字节数
     * @param receivedFrames 分发器处理的响应帧数
     * @param matchedFrames 已交给待处理请求的帧数，包括匹配器异常导致请求失败的帧
     * @param asyncFrames 未被待处理请求消费的帧数
     * @param droppedAsync 异步消费队列丢弃的帧数
     * @param listenerErrors 回调异常和通知任务被拒绝的累计次数
     * @param reconnects 实际执行的重连尝试次数
     * @param timeouts 等待响应超时且成功移除请求的次数
     */
    public record Snapshot(
            long sentFrames,
            long sentBytes,
            long receivedFrames,
            long matchedFrames,
            long asyncFrames,
            long droppedAsync,
            long listenerErrors,
            long reconnects,
            long timeouts
    ) {
    }
}