package com.example.v2.client;

import com.example.v2.api.BlockingDataListener;
import com.example.v2.api.DataListener;
import com.example.v2.core.model.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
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
final class ResponseDispatcher implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(ResponseDispatcher.class);
    // 阻塞读取端共享这条有界队列。多个消费者竞争同一帧，监听回调则各自收到通知。
    private final ArrayBlockingQueue<Response> pushQueue;
    // 观察者模式。订阅变更时复制集合，接收线程无需持有业务锁就能取得本次通知名单。
    private final CopyOnWriteArraySet<DataListener> listeners = new CopyOnWriteArraySet<>();
    // 每个客户端独占一个单线程执行器，跨重连复用。任务队列与 pushQueue 的容量分别计算。
    private final ThreadPoolExecutor listenerExecutor;

    ResponseDispatcher(int capacity) {
        pushQueue = new ArrayBlockingQueue<>(capacity);
        // 一个任务依次通知这一帧的所有监听器。队满时淘汰最早的待执行任务，
        // 避免接收线程代跑慢回调，也避免正在等待应答的请求被推送阻塞。
        listenerExecutor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(capacity), task -> {
                    Thread thread = new Thread(task);
                    thread.setName("instrument-v2-listener-" + thread.getId());
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.DiscardOldestPolicy());
    }

    void dispatch(RequestManager pending, Response frame) {
        if (pending.dispatch(frame)) return;

        // offer 立即返回。这里优先保证收包继续进行，消费者跟不上时可能丢失旧推送。
        if (!pushQueue.offer(frame)) {
            pushQueue.poll();
            pushQueue.offer(frame);
        }

        if (listeners.isEmpty()) return;
        // 在提交前记录名单，之后新增的监听器不会收到本次通知，已排队的通知仍可能执行。
        var listenerSnapshot = listeners.toArray(DataListener[]::new);
        listenerExecutor.execute(() -> {
            for (DataListener listener : listenerSnapshot) {
                try {
                    listener.onData(frame);
                } catch (RuntimeException failure) {
                    log.warn("监听器处理推送失败", failure);
                }
            }
        });
    }

    void addListener(DataListener listener) { listeners.add(Objects.requireNonNull(listener)); }
    void removeListener(DataListener listener) { listeners.remove(listener); }
    BlockingDataListener reader() { return new BlockingDataListener(pushQueue); }

    @Override
    public void close() {
        // 只在客户端永久关闭时执行。正在运行的回调需要自行响应中断。
        listenerExecutor.shutdownNow();
        listeners.clear();
    }
}
