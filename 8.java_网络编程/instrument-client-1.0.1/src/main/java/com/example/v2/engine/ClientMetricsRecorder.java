package com.example.v2.engine;

import com.example.v2.model.ClientMetrics;
import com.example.v2.exception.ErrorCode;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/** 每个客户端独享的计数器。快照允许指标之间存在采样时间差，不参与收发决策。 */
final class ClientMetricsRecorder {
    private static final AtomicLong IDS = new AtomicLong();
    final long clientId = IDS.incrementAndGet();
    volatile long sessionId;
    volatile int consecutiveFailures;
    final LongAdder connectAttempts = new LongAdder(), connectFailures = new LongAdder();
    final LongAdder heartbeatSent = new LongAdder(), heartbeatFailures = new LongAdder();
    final LongAdder cancelled = new LongAdder(), rejected = new LongAdder();
    final LongAdder received = new LongAdder(), receivedBytes = new LongAdder(), dropped = new LongAdder();
    final LongAdder timeouts = new LongAdder(), reconnects = new LongAdder(), retries = new LongAdder();
    final LongAdder decodeFailures = new LongAdder(), writeFailures = new LongAdder(), sentBytes = new LongAdder();
    final LongAdder completed = new LongAdder(), failed = new LongAdder(), elapsed = new LongAdder();
    final AtomicLong maxLatency = new AtomicLong();
    volatile long lastRead;

    // 固定窗口只存耗时，不保留请求或报文。写入 O(1)，仅采样线程在锁外排序。
    private final long[] recent = new long[1024];
    private int next, samples;
    private final EnumMap<ErrorCode, Long> disconnects = new EnumMap<>(ErrorCode.class);

    synchronized void disconnected(ErrorCode reason) {
        disconnects.merge(reason, 1L, Long::sum);
    }

    ClientMetrics snapshot(long sent, long queuedBytes, int backlog, int inFlight) {
        long[] values;
        EnumMap<ErrorCode, Long> reasons;
        synchronized (this) {
            values = Arrays.copyOf(recent, samples);
            reasons = new EnumMap<>(disconnects);
        }
        Arrays.sort(values);
        int count = values.length;
        return new ClientMetrics(sent, sentBytes.sum(), received.sum(), receivedBytes.sum(),
                timeouts.sum(), reconnects.sum(), retries.sum(), writeFailures.sum(), decodeFailures.sum(),
                dropped.sum(), queuedBytes, lastRead,
                completed.sum(), failed.sum(), elapsed.sum(), maxLatency.get(),
                clientId, sessionId, connectAttempts.sum(), connectFailures.sum(), heartbeatSent.sum(),
                heartbeatFailures.sum(), cancelled.sum(), rejected.sum(), backlog, consecutiveFailures, inFlight,
                count == 0 ? 0 : values[(count * 95 - 1) / 100],
                count == 0 ? 0 : values[(count * 99 - 1) / 100], reasons);
    }

    void finish(long started, boolean success) {
        long nanos = System.nanoTime() - started;
        synchronized (this) {
            recent[next] = nanos;
            next = (next + 1) % recent.length;
            if (samples < recent.length) samples++;
        }
        elapsed.add(nanos);
        maxLatency.accumulateAndGet(nanos, Math::max);
        (success ? completed : failed).increment();
    }
}
