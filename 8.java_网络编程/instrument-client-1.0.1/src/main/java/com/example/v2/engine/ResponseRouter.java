package com.example.v2.engine;

import com.example.v2.api.BlockingDataListener;
import com.example.v2.api.DataListener;
import com.example.v2.model.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.ToLongFunction;
import com.example.v2.config.ClientConfig;
import com.example.v2.config.ClientConfig.OverflowPolicy;
import com.example.v2.exception.ConnectionException;
import com.example.v2.exception.ErrorCode;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 每帧先交给当前请求匹配。剩余的帧才是推送，同时提供给阻塞读取端和数据监听器。
 *
 * <p>两个队列都限制容量，满时保留较新的数据。监听器在专用线程中串行执行，
 * 因此一个较慢的回调不会占住接收线程，也可以在回调内发起同步查询。</p>
 */
final class ResponseRouter implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(ResponseRouter.class);
    // 阻塞读取端共享这条有界队列。多个消费者竞争同一帧，监听回调则各自收到通知。
    private final BudgetQueue<Response> pushQueue;
    private final BudgetQueue<Runnable> callbacks;
    final ClientMetricsRecorder metrics = new ClientMetricsRecorder();
    private final boolean isolate;
    private volatile long pushEpoch;

    long queuedBytes() { return closed ? 0 : callbacks.bytes.get() + pushQueue.bytes.get(); }

    /** 在新接收线程启动前清理旧积压，使用 poll 保证字节预算同步归还。 */
    synchronized void newSession() {
        if (!isolate || closed) return;
        pushEpoch++; // 已出队的通知也需要在回调前检查所属会话。
        while (pushQueue.poll() != null) metrics.dropped.increment();
        while (callbacks.poll() != null) metrics.dropped.increment();
    }

    private record Notification(long size, Runnable action) implements Runnable {
        public void run() { action.run(); }
    }

    /** 只由 publish 串行生产。先预留字节再投递，消费者取走即归还预算，永不等业务消费。 */
    private final class BudgetQueue<T> extends ArrayBlockingQueue<T> {
        private final AtomicLong bytes = new AtomicLong();
        private final ToLongFunction<T> weight;
        private final ClientConfig config;

        BudgetQueue(ClientConfig config, ToLongFunction<T> weight) {
            super(config.asyncQueueCapacity());
            this.config = config;
            this.weight = weight;
        }

        @Override public boolean offer(T item) {
            long size = weight.applyAsLong(item);
            while (size > config.maxQueueBytes() - bytes.get() || remainingCapacity() == 0) {
                if (config.overflowPolicy() == OverflowPolicy.FAIL)
                    throw new ConnectionException(ErrorCode.QUEUE_OVERFLOW, "推送队列超限", null, true);
                if (size > config.maxQueueBytes() || config.overflowPolicy() == OverflowPolicy.DROP_NEWEST) {
                    metrics.dropped.increment();
                    return true;
                }
                if (poll() == null) {
                    // 消费线程已经取走最后一项，尚未完成预算归还，避免在接收线程自旋。
                    if (size > config.maxQueueBytes() - bytes.get()) {
                        metrics.dropped.increment();
                        return true;
                    }
                } else metrics.dropped.increment();
            }
            bytes.addAndGet(size);
            if (super.offer(item)) return true;
            bytes.addAndGet(-size);
            return false;
        }

        private T release(T item) {
            if (item != null) bytes.addAndGet(-weight.applyAsLong(item));
            return item;
        }

        @Override public T take() throws InterruptedException { return release(super.take()); }
        @Override public T poll() { return release(super.poll()); }
        @Override public T poll(long n, TimeUnit unit) throws InterruptedException {
            return release(super.poll(n, unit));
        }
    }
    private final Response end = new Response(new byte[0], new byte[0]);
    private final BlockingDataListener reader;
    private volatile boolean closed;
    // 观察者模式。订阅变更时复制集合，接收线程无需持有业务锁就能取得本次通知名单。
    private final CopyOnWriteArraySet<DataListener> listeners = new CopyOnWriteArraySet<>();
    // 每个客户端独占一个单线程执行器，跨重连复用。任务队列与 pushQueue 的容量分别计算。
    private final ThreadPoolExecutor listenerExecutor;

    /**
     * 创建阻塞读取队列和独立的回调执行器。
     *
     * @param capacity 正整数，分别限制等待消费的推送帧数和待执行的回调任务数
     */
    ResponseRouter(int capacity) {
        // ① 为阻塞读取端创建有界队列，防止消费者长期落后时推送无限堆积。
        this(ClientConfig.builder().asyncQueueCapacity(capacity).build());
    }

    ResponseRouter(ClientConfig config) {
        isolate = config.clearPushOnReconnect();
        pushQueue = new BudgetQueue<>(config, Response::retainedBytes);
        callbacks = new BudgetQueue<>(config, task -> ((Notification) task).size());
        reader = new BlockingDataListener(pushQueue, end);

        // ② 使用单线程执行器按提交顺序执行保留下来的通知任务。
        // 任务队列独立计容，慢回调不会占住接收线程或耗尽阻塞读取端的队列空间。
        listenerExecutor = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
                callbacks, task -> {
                    // ③ 工厂按需创建回调工作线程，名称带线程号，方便在栈中定位慢监听器。
                    Thread thread = new Thread(task);
                    thread.setName("instrument-v2-listener-" + thread.getId());
                    // ④ 启动前设为守护线程，再交还执行器管理，空闲工作线程不会独自阻止 JVM 退出。
                    thread.setDaemon(true);
                    return thread;
                // ⑤ 队满时淘汰最早尚未执行的任务再尝试提交，不中断正在执行的回调。
                }, new ThreadPoolExecutor.DiscardOldestPolicy());
        // ⑥ 空闲时回收回调线程，下一次通知再按需创建。
        listenerExecutor.allowCoreThreadTimeOut(true);
    }

    /**
     * 使用分发开始时的请求快照处理一帧。
     *
     * @param pending 当前接收会话的请求管理器
     * @param frame   已解码的完整帧，优先用于匹配请求
     */
    void dispatch(PendingRequests pending, Response frame) {
        // ① 先让本会话的请求管理器尝试匹配。已处理的帧到此结束，只有剩余帧进入推送路径。
        dispatch(pending, pending.snapshot(), frame);
    }

    /**
     * 按接收线程记录的归属分发完整帧。
     *
     * @param pending 本次读取所属会话的请求管理器
     * @param owner   帧开始时的候选请求，{@code null} 表示只能按推送处理
     * @param frame   待匹配的完整帧，未被请求消费时再进入推送路径
     */
    void dispatch(PendingRequests pending, PendingRequest owner, Response frame) {
        // 匹配器是用户代码，不能持有分发器锁执行，否则 close() 无法及时解除阻塞。
        if (closed || pending.dispatch(owner, frame)) return;
        publish(pending, frame);
    }

    /**
     * 将未匹配帧交给阻塞读取者和异步监听器。
     *
     * @param pending 帧所属会话的请求管理器，用来排除已停止会话的迟到数据
     * @param frame   本轮推送的完整帧，阻塞队列和回调任务共享这一响应对象
     */
    private synchronized void publish(PendingRequests pending, Response frame) {
        // 与永久关闭互斥。慢匹配返回时，原会话可能已退出，禁止它继续投递推送。
        if (closed || pending.stopped()) return;

        // ② 用非阻塞 offer 投递。若队列已满，接收线程无需等待消费者腾出空间。
        pushQueue.offer(frame);

        // ⑤ 没有回调订阅者就结束。前面的阻塞读取队列仍可供业务方独立消费。
        if (listeners.isEmpty()) return;
        // ⑥ 提交前复制本轮名单。后续新增的监听器看不到这次推送，已移除的监听器仍可能收到已排队通知。
        var listenerSnapshot = listeners.toArray(DataListener[]::new);
        // ⑦ 每帧提交一个任务，把用户代码从接收线程移到专用的回调线程。
        long epoch = pushEpoch;
        listenerExecutor.execute(new Notification(frame.retainedBytes(), () -> {
            // ⑧ 在同一任务内逐个通知快照中的监听器，一个慢回调会推迟后面的通知。
            for (DataListener listener : listenerSnapshot) {
                // 已被工作线程取出但尚未执行的旧任务也要验证所属会话。
                if (closed || epoch != pushEpoch) return;
                try {
                    // ⑨ 调用监听器时无需占用会话锁，业务方可读取这帧的正文或原始字节。
                    listener.onData(frame);
                } catch (RuntimeException failure) {
                    // ⑩ 单独记录当前监听器的运行时异常，继续通知本轮其余订阅者。
                    log.warn("监听器处理推送失败", failure);
                }
            }
        }));
    }

    /**
     * ① 校验监听器后加入写时复制集合。重复注册相等对象不会增加同一帧的通知次数。
     *
     * @param listener 接收未匹配完整帧的非空回调，由客户端的监听线程串行执行
     */
    synchronized void addListener(DataListener listener) {
        if (closed) throw new IllegalStateException("客户端已关闭");
        listeners.add(Objects.requireNonNull(listener));
    }
    /**
     * ① 从后续订阅快照中移除监听器，已提交的任务仍持有各自的旧名单。
     *
     * @param listener 要取消订阅的监听器，已排队的回调仍可能执行
     */
    void removeListener(DataListener listener) { listeners.remove(listener); }
    // ① 返回复用的读取句柄。所有句柄共享同一条推送队列，取走的帧不会再交给其他读取者。
    BlockingDataListener reader() { return reader; }

    @Override
    public synchronized void close() {
        // ① 永久关闭与推送入队共用一把锁。先禁止新任务，再清掉积压的帧和监听器引用。
        if (closed) return;
        closed = true;
        while (pushQueue.poll() != null) { /* 归还阻塞队列预算 */ }
        pushQueue.add(end);
        listeners.clear();
        // ② 取消尚未执行的回调并请求中断工作线程。允许监听器自己关闭客户端，不等待自身退出。
        listenerExecutor.shutdownNow();
    }
}
