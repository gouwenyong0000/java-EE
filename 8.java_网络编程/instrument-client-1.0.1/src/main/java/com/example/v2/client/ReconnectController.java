package com.example.v2.client;

import com.example.v2.core.metrics.ClientMetrics;
import com.example.v2.transport.reconnect.ReconnectPolicy;

import java.util.concurrent.*;
import java.util.function.Supplier;

/**
 * 重连控制器，负责安排下一次连接尝试，并向所有等待者提供同一份恢复结果。
 *
 * <h2>一、一次断线与多次尝试</h2>
 * <p>一次断线最多启动一轮恢复。每轮只有一个 {@link #active}，但可能依次创建多个
 * {@link #task}。某次尝试失败时只调度下一次，直到成功、达到次数上限或被主动取消。</p>
 *
 * <h2>二、锁的使用约定</h2>
 * <p>生命周期管理器在持有自身监视器时调用本控制器的状态操作。
 * 定时任务在另一个线程执行，因此进入时必须显式获取同一把锁并再次核对任务身份。
 * 调用方等待 Future 时应先释放该锁。</p>
 *
 * @param <T> 建连成功后交给等待者的对象，在客户端中为一个新会话
 * @see ReconnectPolicy
 */
final class ReconnectController<T> {
    private final Object lock;
    private final ReconnectPolicy policy;
    private final ClientEventPublisher events;
    private final ClientMetrics metrics;
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(
            1, task -> ClientThreads.daemon("instrument-reconnect", task));
    /** 整轮重连的共享结果。为空表示当前没有正在退避或建连的任务。 */
    private CompletableFuture<T> active;
    /** 本轮最近一次定时任务的句柄，用于主动断开时取消尚未执行的尝试。 */
    private ScheduledFuture<?> task;

    /** 使用单线程定时器。启用取消即移除，避免长时间退避的已取消任务继续占用队列。 */
    ReconnectController(Object lock, ReconnectPolicy policy, ClientEventPublisher events, ClientMetrics metrics) {
        this.lock = lock;
        this.policy = policy;
        this.events = events;
        this.metrics = metrics;
        timer.setRemoveOnCancelPolicy(true);
    }

    /** 在生命周期锁内取得当前恢复结果，供显式连接或新请求复用。 */
    CompletableFuture<T> current() { return active; }

    /**
     * 复用已有恢复任务，或从第 1 次尝试开始新的一轮。
     *
     * @param cause 引发本轮恢复的原始异常
     * @param open 在定时线程取得生命周期锁后执行的建连操作
     * @return 共享的恢复结果。策略禁用时返回已异常完成的 Future
     */
    CompletableFuture<T> recover(Throwable cause, Supplier<T> open) {
        if (active != null) return active;
        if (!policy.enabled()) return CompletableFuture.failedFuture(cause);
        active = new CompletableFuture<>();
        schedule(active, 1, cause, open);
        return active;
    }

    /**
     * 计算本次退避时间并安排一次建连。失败后只提交下一次定时任务，不在当前线程中休眠。
     *
     * <p>安排任务时发布重连通知，真正开始建连才增加计数。因此退避期间取消的任务
     * 可能已经发出通知，但不会增加实际尝试次数。</p>
     *
     * @param result 本轮所有尝试共用的结果，也用于判断任务是否过期
     * @param attempt 即将执行的尝试序号，从 1 开始
     * @param cause 初始断线或上一次尝试失败的原因
     * @param open 创建新会话的操作
     */
    private void schedule(CompletableFuture<T> result, int attempt, Throwable cause, Supplier<T> open) {
        var delay = policy.delay(attempt);
        events.publish(listener -> listener.onReconnecting(attempt, delay, cause));
        task = timer.schedule(() -> {
            synchronized (lock) {
                // 取消时定时任务可能已经出队，不能让旧任务覆盖新的恢复流程。
                if (active != result) return;
                metrics.reconnect();
                try {
                    T session = open.get();
                    active = null;
                    task = null;
                    result.complete(session);
                } catch (RuntimeException failure) {
                    if (attempt < policy.maxAttempts()) {
                        schedule(result, attempt + 1, failure, open);
                    } else {
                        active = null;
                        task = null;
                        result.completeExceptionally(failure);
                        events.publish(listener -> listener.onReconnectFailed(failure));
                    }
                }
            }
        }, delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    /**
     * 取消尚未执行的定时任务，并以给定原因唤醒本轮的所有等待者。
     *
     * <p>仅取消定时任务无法结束正在等待共享 Future 的请求，因此两者需要分别处理。</p>
     */
    void cancel(Throwable cause) {
        if (task != null) task.cancel(false);
        if (active != null) active.completeExceptionally(cause);
        task = null;
        active = null;
    }

    /** 永久关闭定时器。生命周期管理器在此之前调用 {@link #cancel(Throwable)} 结束等待。 */
    void close() { timer.shutdownNow(); }
}
