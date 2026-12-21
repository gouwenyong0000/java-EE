package com.example.v2.api;

import com.example.v2.core.model.Response;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 未匹配数据的阻塞读取端。直接使用 {@link InstrumentClient#blockingDataListener()} 获取，
 * 无需再注册成回调。多个读取端共享同一个队列，每条推送只会被取走一次。
 */
public final class BlockingDataListener {
    private final BlockingQueue<Response> queue;

    public BlockingDataListener(BlockingQueue<Response> queue) {
        this.queue = Objects.requireNonNull(queue);
    }

    /** 等待下一条数据，直到有数据或调用线程被中断。关闭客户端不会自动中断调用线程。 */
    public Response take() throws InterruptedException {
        return queue.take();
    }

    /** 最多等待指定时长，超时返回 null。传 Duration.ZERO 可立即检查队列。 */
    public Response poll(Duration timeout) throws InterruptedException {
        if (timeout.isNegative()) throw new IllegalArgumentException("timeout < 0");
        return queue.poll(timeout.toNanos(), TimeUnit.NANOSECONDS);
    }

    public int size() { return queue.size(); }
}
