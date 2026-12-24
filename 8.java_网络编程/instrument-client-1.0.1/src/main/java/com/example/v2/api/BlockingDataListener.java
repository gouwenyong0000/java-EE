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
        // ① 保存分发器提供的共享队列。创建读取句柄不会复制已经排队的推送。
        this.queue = Objects.requireNonNull(queue);
    }

    /** 等待下一条数据，直到有数据或调用线程被中断。关闭客户端不会自动中断调用线程。 */
    public Response take() throws InterruptedException {
        // ① 取走队头的一帧。队列为空时调用线程会等待数据或中断，需要限制等待时间时应使用 poll()。
        return queue.take();
    }

    /** 最多等待指定时长，超时返回 null。传 Duration.ZERO 可立即检查队列。 */
    public Response poll(Duration timeout) throws InterruptedException {
        // ① 先排除负时长，允许零时长作为立即尝试一次的查询。
        if (timeout.isNegative()) throw new IllegalArgumentException("timeout < 0");
        // ② 用纳秒保留亚毫秒精度。到期时仍无数据就返回 null，被中断则让调用方处理异常。
        return queue.poll(timeout.toNanos(), TimeUnit.NANOSECONDS);
    }

    // ① 读取当前积压帧数。多个读取者共享队列，返回正数也不能保证下一次 take() 无需等待。
    public int size() { return queue.size(); }
}
