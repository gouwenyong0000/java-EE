package com.example.v2.api;

import com.example.v2.core.exception.ConnectionException;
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

    private final Response end;
    private volatile boolean ended;

    /**
     * 绑定现有阻塞队列。
     *
     * @param queue 推送帧的共享队列，取帧会移除该元素，构造时不复制内容
     */
    public BlockingDataListener(BlockingQueue<Response> queue) {
        this(queue, null);
    }

    /**
     * 生产者停止投递后放入唯一的结束标记。普通外部队列仍可使用单参数构造器。
     *
     * @param queue 生产者与所有读取端共享的推送队列
     * @param end   按对象身份识别的结束标记，传 {@code null} 表示不使用标记。生产者应在停止投递后放入该对象
     */
    public BlockingDataListener(BlockingQueue<Response> queue, Response end) {
        this.end = end;
        // ① 保存分发器提供的共享队列。创建读取句柄不会复制已经排队的推送。
        this.queue = Objects.requireNonNull(queue);
    }

    /** 等待下一条数据。客户端永久关闭时抛出 ConnectionException，普通断开后仍可等待重连。 */
    public Response take() throws InterruptedException {
        // ① 取走队头的一帧。队列为空时调用线程会等待数据或中断，需要限制等待时间时应使用 poll()。
        return checked(queue.take());
    }

    /**
     * 最多等待指定时长，超时返回 null。传 Duration.ZERO 可立即检查队列。
     *
     * @param timeout 非负的等待时长，须能转换为 long 纳秒。传 {@code Duration.ZERO} 立即检查，正常到期返回 {@code null}
     */
    public Response poll(Duration timeout) throws InterruptedException {
        // ① 先排除负时长，允许零时长作为立即尝试一次的查询。
        if (timeout.isNegative()) throw new IllegalArgumentException("timeout < 0");
        // ② 用纳秒保留亚毫秒精度。到期时仍无数据就返回 null，被中断则让调用方处理异常。
        return checked(queue.poll(timeout.toNanos(), TimeUnit.NANOSECONDS));
    }

    /**
     * 检查取出的元素是否表示通道已关闭。
     *
     * @param frame 队列返回的响应或结束标记，限时读取到期时可能为 {@code null}
     */
    private Response checked(Response frame) {
        // ① 按对象身份识别结束标记，真实的空正文帧也能正常交付。
        if (end != null && frame == end) {
            // ② 生产者已停止，腾出的一个位置留给下一个等待者。连续传递可唤醒任意数量的读取者。
            ended = true;
            queue.add(end);
            throw new ConnectionException("客户端已关闭");
        }
        if (frame == null && ended) throw new ConnectionException("客户端已关闭");
        return frame;
    }

    // ① 读取当前积压帧数。多个读取者共享队列，返回正数也不能保证下一次 take() 无需等待。
    public int size() { return end != null && queue.peek() == end ? 0 : queue.size(); }
}
