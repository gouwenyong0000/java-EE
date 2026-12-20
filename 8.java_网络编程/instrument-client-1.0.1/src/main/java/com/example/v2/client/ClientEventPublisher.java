package com.example.v2.client;

import com.example.v2.api.ClientInterceptor;
import com.example.v2.api.ConnectionListener;
import com.example.v2.core.metrics.ClientMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.function.Consumer;

/**
 * 管理连接监听器和请求拦截器，两类回调的执行时机不同。
 *
 * <ul>
 *   <li><b>连接监听器</b>：状态切换时按顺序提交，由独立线程执行。
 *       收到通知时连接状态可能已经再次变化。</li>
 *   <li><b>请求拦截器</b>：在请求线程中同步执行，位于请求串行锁之外。
 *       多个调用线程可能同时访问同一个拦截器，拦截器应自行保护共享状态。</li>
 * </ul>
 *
 * <p>监听器列表采用写时复制，适合频繁通知、偶尔增删的场景。
 * 单个回调抛出的运行时异常只记录日志和指标，不影响后续回调。</p>
 *
 * @see ConnectionListener
 * @see ClientInterceptor
 */
final class ClientEventPublisher {
    private static final Logger log = LoggerFactory.getLogger(ClientEventPublisher.class);
    private final CopyOnWriteArrayList<ConnectionListener> listeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<ClientInterceptor> interceptors = new CopyOnWriteArrayList<>();
    private final ThreadPoolExecutor notifications;
    private final ClientMetrics metrics;

    /** 创建独立的连接通知队列。队列满时记录一次监听器错误，避免在持有生命周期锁的线程上执行回调。 */
    ClientEventPublisher(ClientMetrics metrics, int capacity) {
        this.metrics = metrics;
        notifications = ClientThreads.serial("instrument-events", capacity,
                (task, executor) -> metrics.listenerErrors());
    }

    void addListener(ConnectionListener listener) { listeners.add(Objects.requireNonNull(listener)); }
    void removeListener(ConnectionListener listener) { listeners.remove(listener); }
    void addInterceptor(ClientInterceptor value) { interceptors.add(Objects.requireNonNull(value)); }
    void removeInterceptor(ClientInterceptor value) { interceptors.remove(value); }

    /** 保存事件发生时的监听器快照并异步通知。后续注册的监听器不会收到过去的事件。 */
    void publish(Consumer<ConnectionListener> event) {
        if (listeners.isEmpty()) return;
        var snapshot = listeners.toArray(ConnectionListener[]::new);
        notifications.execute(() -> {
            for (var listener : snapshot) invoke(listener, event);
        });
    }

    /** 按注册顺序同步调用拦截器。每次调用分别读取列表，前置与后置回调之间允许增删拦截器。 */
    void intercept(Consumer<ClientInterceptor> event) {
        for (var interceptor : interceptors) invoke(interceptor, event);
    }

    /** 统一隔离监听器和拦截器抛出的运行时异常，避免业务异常被上层当作网络故障处理。 */
    private <T> void invoke(T target, Consumer<T> event) {
        try {
            event.accept(target);
        } catch (RuntimeException error) {
            metrics.listenerErrors();
            log.warn("client callback failed", error);
        }
    }

    /** 停止接收新的连接通知，丢弃排队任务并尝试中断执行中的回调。 */
    void close() { notifications.shutdownNow(); }
}
