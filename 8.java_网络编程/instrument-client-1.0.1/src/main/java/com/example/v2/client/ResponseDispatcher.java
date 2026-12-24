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
        // ① 为阻塞读取端创建有界队列，防止消费者长期落后时推送无限堆积。
        pushQueue = new ArrayBlockingQueue<>(capacity);

        // ② 使用单线程执行器按提交顺序执行保留下来的通知任务。
        // 任务队列独立计容，慢回调不会占住接收线程或耗尽阻塞读取端的队列空间。
        listenerExecutor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(capacity), task -> {
                    // ③ 工厂按需创建回调工作线程，名称带线程号，方便在栈中定位慢监听器。
                    Thread thread = new Thread(task);
                    thread.setName("instrument-v2-listener-" + thread.getId());
                    // ④ 启动前设为守护线程，再交还执行器管理，空闲工作线程不会独自阻止 JVM 退出。
                    thread.setDaemon(true);
                    return thread;
                // ⑤ 队满时淘汰最早尚未执行的任务再尝试提交，不中断正在执行的回调。
                }, new ThreadPoolExecutor.DiscardOldestPolicy());
    }

    void dispatch(RequestManager pending, Response frame) {
        // ① 先让本会话的请求管理器尝试匹配。已处理的帧到此结束，只有剩余帧进入推送路径。
        if (pending.dispatch(frame)) return;

        // ② 用非阻塞 offer 投递。若队列已满，接收线程无需等待消费者腾出空间。
        if (!pushQueue.offer(frame)) {
            // ③ 尝试取走队头的旧推送。三次队列操作各自独立，期间其他读取者也可能取走数据。
            pushQueue.poll();
            // ④ 再尝试放入新帧，优先让读取者看到近期数据，不在接收线程上循环等待。
            pushQueue.offer(frame);
        }

        // ⑤ 没有回调订阅者就结束。前面的阻塞读取队列仍可供业务方独立消费。
        if (listeners.isEmpty()) return;
        // ⑥ 提交前复制本轮名单。后续新增的监听器看不到这次推送，已移除的监听器仍可能收到已排队通知。
        var listenerSnapshot = listeners.toArray(DataListener[]::new);
        // ⑦ 每帧提交一个任务，把用户代码从接收线程移到专用的回调线程。
        listenerExecutor.execute(() -> {
            // ⑧ 在同一任务内逐个通知快照中的监听器，一个慢回调会推迟后面的通知。
            for (DataListener listener : listenerSnapshot) {
                try {
                    // ⑨ 调用监听器时无需占用会话锁，业务方可读取这帧的正文或原始字节。
                    listener.onData(frame);
                } catch (RuntimeException failure) {
                    // ⑩ 单独记录当前监听器的运行时异常，继续通知本轮其余订阅者。
                    log.warn("监听器处理推送失败", failure);
                }
            }
        });
    }

    // ① 校验监听器后加入写时复制集合。重复注册相等对象不会增加同一帧的通知次数。
    void addListener(DataListener listener) { listeners.add(Objects.requireNonNull(listener)); }
    // ① 从后续订阅快照中移除监听器，已提交的任务仍持有各自的旧名单。
    void removeListener(DataListener listener) { listeners.remove(listener); }
    // ① 为调用方创建读取句柄。所有句柄共享同一条推送队列，取走的帧不会再交给其他读取者。
    BlockingDataListener reader() { return new BlockingDataListener(pushQueue); }

    @Override
    public void close() {
        // ① 永久关闭时丢弃待执行任务并尝试中断工作线程，正在执行的回调需要自行响应中断。
        listenerExecutor.shutdownNow();
        // ② 释放订阅引用。阻塞队列独立于执行器，已在 take() 中等待的线程不会因此被唤醒。
        listeners.clear();
    }
}
