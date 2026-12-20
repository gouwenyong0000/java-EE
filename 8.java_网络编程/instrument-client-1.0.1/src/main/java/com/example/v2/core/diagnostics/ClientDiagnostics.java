package com.example.v2.core.diagnostics;

import com.example.v2.core.metrics.ClientMetrics;
import com.example.v2.core.model.ConnectionState;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.ArrayDeque;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 客户端诊断信息收集器，提供运行时状态查询能力。
 *
 * <p>诊断信息包括：</p>
 * <ul>
 *   <li>最近一次连接状态变化</li>
 *   <li>最近请求记录</li>
 *   <li>错误统计</li>
 * </ul>
 *
 * <p>使用示例：</p>
 * <pre>{@code
 * ClientDiagnostics diagnostics = new ClientDiagnostics(address);
 *
 * // 记录事件
 * diagnostics.recordConnectionStateChange(ConnectionState.CONNECTED);
 * diagnostics.recordRequestSent("IDN", System.nanoTime());
 * diagnostics.recordRequestCompleted("IDN", true, Duration.ofMillis(50));
 *
 * // 获取诊断报告
 * DiagnosticReport report = diagnostics.getReport();
 * System.out.println(report);
 * }</pre>
 */
public final class ClientDiagnostics {

    private final InetSocketAddress address;
    private volatile StateChangeEvent lastStateChange;
    /** 按请求开始顺序保留最近 128 条，淘汰旧记录不影响累计次数。 */
    private static final int HISTORY_LIMIT = 128;
    private final ArrayDeque<RequestRecord> recentRequests = new ArrayDeque<>();
    private final AtomicLong totalRequests = new AtomicLong();
    private final AtomicLong totalErrors = new AtomicLong();
    private final AtomicLong lastActivityTimestamp = new AtomicLong(System.nanoTime());

    private volatile ConnectionState currentState = ConnectionState.NEW;
    private volatile Instant connectedSince;
    private final ClientMetrics metrics;
    /** 上次清除诊断历史时的累计重连次数，用于计算清除后的增量。 */
    private volatile long reconnectBaseline;
    private volatile String lastError;

    /**
     * 创建诊断收集器。
     *
     * @param address 服务器地址
     */
    public ClientDiagnostics(InetSocketAddress address) {
        this(address, new ClientMetrics());
    }

    /**
     * 创建诊断收集器，复用客户端指标中的实际重连计数。
     *
     * @param address 目标仪器地址
     * @param metrics 与重连控制器共享的指标对象
     */
    public ClientDiagnostics(InetSocketAddress address, ClientMetrics metrics) {
        this.metrics = Objects.requireNonNull(metrics);
        this.address = Objects.requireNonNull(address);
    }

    /**
     * 记录连接状态变化。
     *
     * @param newState 新的连接状态
     */
    public synchronized void recordConnectionStateChange(ConnectionState newState) {
        ConnectionState oldState = this.currentState;
        this.currentState = newState;
        if (newState == ConnectionState.CONNECTED) {
            this.connectedSince = Instant.now();
        } else {
            this.connectedSince = null;
        }
        lastStateChange = new StateChangeEvent(oldState, newState, System.nanoTime());
        touch();
    }

    /**
     * 登记一次请求。按命令文本配对的简便接口适合顺序请求。
     * 同一命令可能并发提交时，使用 {@link #beginRequest(String, long)} 保存独立记录。
     *
     * @param commandText 命令摘要
     * @param timestampNanos 请求开始时的单调时钟读数
     */
    public void recordRequestSent(String commandText, long timestampNanos) {
        beginRequest(commandText, timestampNanos);
    }

    /**
     * 登记本次调用并返回其记录对象。
     *
     * <p>记录按开始顺序入队。即使某条长时间等待的记录被移出历史队列，
     * 调用者仍可用返回的对象完成它，且不会误改后来提交的同名命令。</p>
     *
     * @param commandText 命令摘要，不要求唯一
     * @param timestampNanos 通过 {@link System#nanoTime()} 获取的开始时刻
     * @return 本次调用专用的记录，完成时交给 {@link #finishRequest(RequestRecord, Duration, String)}
     */
    public synchronized RequestRecord beginRequest(String commandText, long timestampNanos) {
        RequestRecord record = new RequestRecord(commandText, timestampNanos);
        if (recentRequests.size() == HISTORY_LIMIT) recentRequests.removeFirst();
        recentRequests.addLast(record);
        totalRequests.incrementAndGet();
        touch();
        return record;
    }

    /**
     * 按命令文本完成历史队列中最早的未完成同名请求，找不到时直接返回。
     *
     * @param commandText 建立记录时使用的命令摘要
     * @param success 请求是否成功
     * @param latency 本次请求耗时
     */
    public synchronized void recordRequestCompleted(String commandText, boolean success, Duration latency) {
        for (var record : recentRequests) {
            if (!record.isCompleted() && record.commandText().equals(commandText)) {
                finishRequest(record, latency, success ? null : "request failed");
                return;
            }
        }
    }

    /**
     * 根据请求对象保存最终结果。重复完成同一条记录不会重复累计错误次数。
     *
     * @param record 开始请求时取得的记录
     * @param latency 本次请求耗时，使用相同单调时钟的两次读数之差
     * @param error 失败原因，传入 {@code null} 表示请求成功
     */
    public synchronized void finishRequest(RequestRecord record, Duration latency, String error) {
        if (record.isCompleted()) return;
        record.complete(error == null, latency);
        if (error != null) {
            lastError = error;
            totalErrors.incrementAndGet();
        }
        touch();
    }

    /**
     * 记录错误。
     *
     * @param error 错误信息
     */
    public synchronized void recordError(String error) {
        this.lastError = error;
        totalErrors.incrementAndGet();
        touch();
    }

    /**
     * 读取诊断报告。重连次数取自共享指标，并扣除上次清除时的基准值。
     *
     * <p>请求列表是只读副本，记录对象仍与执行线程共享。取得报告时尚未完成的请求，
     * 稍后可能在同一个记录对象上显示最终结果。</p>
     *
     * @return 包含当前连接状态、累计次数和最近请求的报告
     */
    public synchronized DiagnosticReport getReport() {
        return new DiagnosticReport(
                address,
                currentState,
                connectedSince,
                (int) (metrics.snapshot().reconnects() - reconnectBaseline),
                totalRequests.get(),
                totalErrors.get(),
                lastError,
                lastStateChange,
                List.copyOf(recentRequests)
        );
    }

    /** 清除诊断历史并重新计算重连计数基准。保留连接状态、连接时间和客户端累计指标。 */
    public synchronized void clear() {
        lastStateChange = null;
        recentRequests.clear();
        totalRequests.set(0);
        totalErrors.set(0);
        lastError = null;
        reconnectBaseline = metrics.snapshot().reconnects();
    }

    private void touch() {
        lastActivityTimestamp.set(System.nanoTime());
    }

    /**
     * 状态变化事件。
     */
    public record StateChangeEvent(
            ConnectionState from,
            ConnectionState to,
            long timestampNanos
    ) {
    }

    /**
     * 请求记录。
     */
    public static final class RequestRecord {
        private final String commandText;
        private final long sentAtNanos;
        private volatile boolean completed;
        private volatile boolean success;
        private volatile Duration latency;

        RequestRecord(String commandText, long sentAtNanos) {
            this.commandText = commandText;
            this.sentAtNanos = sentAtNanos;
        }

        /** 先写入结果与耗时，最后写入 volatile 完成标志，使观察到完成状态的线程可见此前的写入。 */
        void complete(boolean success, Duration latency) {
            this.success = success;
            this.latency = latency;
            this.completed = true;
        }

        /** 返回登记时保存的命令摘要，同名请求可能具有相同的摘要。 */
        public String commandText() {
            return commandText;
        }

        /** 返回请求开始时的单调时钟读数，只适合在同一 JVM 内计算时间差。 */
        public long sentAtNanos() {
            return sentAtNanos;
        }

        /** 结果和耗时均已写入时返回真。 */
        public boolean isCompleted() {
            return completed;
        }

        /** 请求完成后判断是否成功。读取前应先检查 {@link #isCompleted()}，以区分等待与失败。 */
        public boolean isSuccess() {
            return success;
        }

        /** 返回请求耗时，尚未完成时可能为 {@code null}。 */
        public Duration latency() {
            return latency;
        }

        @Override
        public String toString() {
            return "RequestRecord{cmd='%s', completed=%s, success=%s, latency=%s}"
                    .formatted(commandText, completed, success, latency);
        }
    }

    /**
     * 客户端诊断报告。
     *
     * @param address 仪器地址
     * @param currentState 最近一次记录的连接状态
     * @param connectedSince 本次建立连接的时间，未连接时为空
     * @param reconnectCount 上次清除诊断历史以来实际执行的重连尝试次数
     * @param totalRequests 登记的请求次数，单次请求中的多次重发只登记一次
     * @param totalErrors 错误事件总数，连接故障和请求失败可以分别计数
     * @param lastError 最近一次错误的描述
     * @param lastStateChange 最近一次连接状态变化，尚无记录时为空
     * @param recentRequests 按开始时间顺序保留的最近请求列表
     */
    public record DiagnosticReport(
            InetSocketAddress address,
            ConnectionState currentState,
            Instant connectedSince,
            int reconnectCount,
            long totalRequests,
            long totalErrors,
            String lastError,
            StateChangeEvent lastStateChange,
            List<RequestRecord> recentRequests
    ) {
        @Override
        public String toString() {
            return "DiagnosticReport{" +
                    "address=" + address +
                    ", state=" + currentState +
                    ", connectedSince=" + connectedSince +
                    ", reconnects=" + reconnectCount +
                    ", requests=" + totalRequests +
                    ", errors=" + totalErrors +
                    ", lastError='" + lastError + '\'' +
                    '}';
        }
    }
}