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
    private final ArrayBlockingQueue<Response> messages;
    private final CopyOnWriteArraySet<DataListener> listeners = new CopyOnWriteArraySet<>();
    private final ThreadPoolExecutor callbacks;

    ResponseDispatcher(int capacity) {
        messages = new ArrayBlockingQueue<>(capacity);
        callbacks = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(capacity), task -> {
                    Thread thread = new Thread(task, "instrument-data");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.DiscardOldestPolicy());
    }

    void dispatch(RequestManager pending, Response frame) {
        if (pending.dispatch(frame)) return;

        if (!messages.offer(frame)) {
            messages.poll();
            messages.offer(frame);
        }

        if (listeners.isEmpty()) return;
        var snapshot = listeners.toArray(DataListener[]::new);
        callbacks.execute(() -> {
            for (DataListener listener : snapshot) {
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
    BlockingDataListener reader() { return new BlockingDataListener(messages); }

    @Override
    public void close() {
        callbacks.shutdownNow();
        listeners.clear();
    }
}
