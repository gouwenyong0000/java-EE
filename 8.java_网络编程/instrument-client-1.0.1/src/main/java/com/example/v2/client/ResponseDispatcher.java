package com.example.v2.client;

import com.example.v2.api.DataListener;
import com.example.v2.core.config.ClientConfig;
import com.example.v2.core.metrics.ClientMetrics;
import com.example.v2.core.model.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.concurrent.*;

/**
 * 响应分发器，决定解码后的每一帧交给谁处理。
 *
 * <h2>一、分发顺序</h2>
 * <ol>
 *   <li>首先交给产生该帧的会话尝试匹配。请求已处理该帧时立即返回。</li>
 *   <li>其余帧按配置写入异步数据队列，供阻塞式读取端消费。</li>
 *   <li>向数据监听器提交独立的通知任务。回调无需从阻塞队列取数据。</li>
 * </ol>
 *
 * <h2>二、为什么要隔离线程</h2>
 * <p>监听器可能发起同步查询。如果直接在接收线程执行监听器，该线程就无法继续读取
 * 查询的响应。因此监听器使用独立的单线程执行器，保持通知顺序。
 * 选择 {@code BLOCK} 时还有一个独立的写队列线程，避免消费速度影响请求匹配。</p>
 *
 * @see RequestManager
 * @see ClientConfig.OverflowPolicy
 */
final class ResponseDispatcher implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(ResponseDispatcher.class);
    private final ClientConfig.OverflowPolicy overflowPolicy;
    /** 多个阻塞读取端共享的消费队列，容量按响应帧数计算。 */
    private final BlockingQueue<Response> asyncQueue;
    private final CopyOnWriteArrayList<DataListener> listeners = new CopyOnWriteArrayList<>();
    private final ClientMetrics metrics;
    private final ThreadPoolExecutor callbacks;
    /** 仅 BLOCK 策略使用。工作线程可阻塞在 put 上，等待执行的写入任务数量仍有上限。 */
    private final ThreadPoolExecutor queueWriter;

    /**
     * 创建有界队列和执行器。消费队列、回调任务队列和可选的写入任务队列各有独立容量。
     *
     * @param config 提供队列容量和消费队列的溢出策略
     * @param metrics 统计响应归属、丢弃帧数及回调错误
     */
    ResponseDispatcher(ClientConfig config, ClientMetrics metrics) {
        this.metrics = metrics;
        overflowPolicy = config.overflowPolicy();
        int capacity = config.asyncQueueCapacity();
        asyncQueue = new ArrayBlockingQueue<>(capacity);
        callbacks = ClientThreads.serial("instrument-data", capacity,
                (task, executor) -> metrics.listenerErrors());
        queueWriter = overflowPolicy == ClientConfig.OverflowPolicy.BLOCK
                ? ClientThreads.serial("instrument-queue", capacity, (task, executor) -> metrics.droppedAsync())
                : null;
    }

    /**
     * 接收线程每解码出一帧就调用一次。
     *
     * <p>监听器列表在提交任务前生成快照。任务入队后移除监听器，已经提交的通知仍可能执行。
     * 消费队列按丢弃策略舍弃一帧时，监听器仍有机会收到该帧。</p>
     *
     * @param requests 产生该帧的会话所持有的请求管理器
     * @param response 已完成解码的响应
     * @throws IllegalStateException 配置为 FAIL 且消费队列已满，此时不再提交通知
     */
    void dispatch(RequestManager requests, Response response) {
        if (requests.dispatch(response)) {
            metrics.receivedMatched();
            return;
        }
        metrics.receivedAsync();
        offer(response);
        if (listeners.isEmpty()) return;
        var snapshot = listeners.toArray(DataListener[]::new);
        callbacks.execute(() -> {
            for (var listener : snapshot) {
                try {
                    listener.onData(response);
                } catch (RuntimeException error) {
                    metrics.listenerErrors();
                    log.warn("data listener failed", error);
                }
            }
        });
    }

    /**
     * 把未匹配的响应交给阻塞式读取端。
     *
     * <ul>
     *   <li>{@code DROP_NEWEST}：保留已排队的数据，丢弃本次响应。</li>
     *   <li>{@code DROP_OLDEST}：尝试取出队首旧数据，然后再次入队。</li>
     *   <li>{@code BLOCK}：由写入线程等待空间。其任务队列也满时拒绝新任务并计数。</li>
     *   <li>{@code FAIL}：抛出异常，接收循环按接收失败处理，可能触发自动重连。</li>
     * </ul>
     *
     * @param response 待入队的异步响应
     */
    private void offer(Response response) {
        switch (overflowPolicy) {
            case DROP_NEWEST -> {
                if (!asyncQueue.offer(response)) metrics.droppedAsync();
            }
            case DROP_OLDEST -> {
                if (!asyncQueue.offer(response)) {
                    if (asyncQueue.poll() != null) metrics.droppedAsync();
                    if (!asyncQueue.offer(response)) metrics.droppedAsync();
                }
            }
            case BLOCK -> queueWriter.execute(() -> {
                try {
                    asyncQueue.put(response);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    metrics.droppedAsync();
                }
            });
            case FAIL -> {
                if (!asyncQueue.offer(response)) {
                    metrics.droppedAsync();
                    throw new IllegalStateException("async response queue is full");
                }
            }
        }
    }

    void addListener(DataListener listener) { listeners.add(Objects.requireNonNull(listener)); }
    void removeListener(DataListener listener) { listeners.remove(listener); }
    /** 向阻塞读取端提供同一个队列。读取操作不会取消已经提交的监听器通知。 */
    BlockingQueue<Response> queue() { return asyncQueue; }

    /** 中断可能阻塞在 put 上的写入线程，并停止回调执行器。未开始的通知不再执行。 */
    @Override
    public void close() {
        if (queueWriter != null) queueWriter.shutdownNow();
        callbacks.shutdownNow();
    }
}
