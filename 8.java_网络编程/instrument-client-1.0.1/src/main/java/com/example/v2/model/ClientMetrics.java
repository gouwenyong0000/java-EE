package com.example.v2.model;

import com.example.v2.exception.ErrorCode;
import java.util.Map;

/** 客户端累计指标的不可变快照。丢弃数按两条队列分别计数，时间戳使用单调时钟。 */
public record ClientMetrics(long sent, long sentBytes, long received, long receivedBytes,
                            long timeouts, long reconnects, long retries, long writeFailures,
                            long decodeFailures, long dropped, long queuedBytes, long lastReadNanos,
                            long completed, long failed, long totalLatencyNanos, long maxLatencyNanos,
                            long clientId, long sessionId, long connectAttempts, long connectFailures,
                            long heartbeatSent, long heartbeatFailures, long cancelled, long rejected,
                            int asyncBacklog, int consecutiveFailures,
                            int inFlight, long p95LatencyNanos, long p99LatencyNanos,
                            Map<ErrorCode, Long> disconnectReasons) {
    public ClientMetrics {
        disconnectReasons = Map.copyOf(disconnectReasons);
    }

    /** 兼容无分位数的快照。inFlight 只统计当前会话已登记、尚未被取走的请求。 */
    public ClientMetrics(long sent, long sentBytes, long received, long receivedBytes,
                            long timeouts, long reconnects, long retries, long writeFailures,
                            long decodeFailures, long dropped, long queuedBytes, long lastReadNanos,
                            long completed, long failed, long totalLatencyNanos, long maxLatencyNanos,
                            long clientId, long sessionId, long connectAttempts, long connectFailures,
                            long heartbeatSent, long heartbeatFailures, long cancelled, long rejected,
                            int asyncBacklog, int consecutiveFailures) {
        this(sent, sentBytes, received, receivedBytes, timeouts, reconnects, retries, writeFailures,
                decodeFailures, dropped, queuedBytes, lastReadNanos, completed, failed, totalLatencyNanos,
                maxLatencyNanos, clientId, sessionId, connectAttempts, connectFailures, heartbeatSent,
                heartbeatFailures, cancelled, rejected, asyncBacklog, consecutiveFailures, 0, 0, 0, Map.of());
    }

    /** 兼容原始快照构造器。 */
    public ClientMetrics(long sent, long sentBytes, long received, long receivedBytes,
                            long timeouts, long reconnects, long retries, long writeFailures,
                            long decodeFailures, long dropped, long queuedBytes, long lastReadNanos,
                            long completed, long failed, long totalLatencyNanos, long maxLatencyNanos) {
        this(sent, sentBytes, received, receivedBytes, timeouts, reconnects, retries, writeFailures,
                decodeFailures, dropped, queuedBytes, lastReadNanos, completed, failed, totalLatencyNanos,
                maxLatencyNanos, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    /** 已结算业务调用的成功比率，范围为 0 到 1。 */
    public double successRate() {
        long count = completed + failed;
        return count == 0 ? 0 : (double) completed / count;
    }

    /** 已结算业务调用的平均端到端耗时，包含排队和重试。 */
    public long averageLatencyNanos() {
        long count = completed + failed;
        return count == 0 ? 0 : totalLatencyNanos / count;
    }
}
