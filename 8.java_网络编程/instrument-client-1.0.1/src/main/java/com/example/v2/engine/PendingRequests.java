package com.example.v2.engine;

import com.example.v2.api.ResponseMatcher;
import com.example.v2.exception.ConnectionException;
import com.example.v2.exception.ErrorCode;
import java.util.concurrent.atomic.LongAdder;
import com.example.v2.model.Response;

import java.util.concurrent.atomic.AtomicReference;

/**
 * 请求管理器，负责管理当前等待中的请求。
 *
 * <p>核心职责：</p>
 * <ul>
 *   <li>维护一个"当前 pending 请求"的引用</li>
 *   <li>提供线程安全的注册、注销、分发、失败操作</li>
 *   <li>无编号协议只允许一个等待者，编号协议按设备回传的请求号完成对应请求</li>
 * </ul>
 *
 * <p>设计考虑：使用 AtomicReference 实现单个 pending 请求的线程安全管理。
 * 编号请求由会话独占的并发表管理，断线时统一唤醒仍在表内的等待者。</p>
 *
 * @see PendingRequest
 * @see ResponseMatcher
 * @see DefaultInstrumentClient
 */
final class PendingRequests {

    // null 表示没有等待方。接收、超时和断线可能同时发生，取走同一请求的线程负责完成它。
    private final AtomicReference<PendingRequest> pending = new AtomicReference<>();
    private volatile boolean stopped;
    // 每个物理会话独立登记。编号只增不复用，超时后的旧帧不能认领下一条命令。
    private final java.util.concurrent.ConcurrentMap<Long, PendingRequest> indexed =
            new java.util.concurrent.ConcurrentHashMap<>();
    java.util.function.Function<Response, Long> correlation;
    private final LongAdder dropped;

    PendingRequests() { this(new LongAdder()); }

    PendingRequests(LongAdder dropped) { this.dropped = dropped; }

    PendingRequest register(long id, int capacity) {
        if (correlation == null) throw new IllegalStateException("协议未配置应答编号提取器");
        if (indexed.size() >= capacity)
            throw new ConnectionException(ErrorCode.QUEUE_OVERFLOW, "编号请求在途数量已满", null, false);
        var request = new PendingRequest(ResponseMatcher.any());
        if (indexed.putIfAbsent(id, request) != null) throw new IllegalStateException("重复的请求号");
        return request;
    }

    boolean remove(long id, PendingRequest request) { return indexed.remove(id, request); }
    int inFlight() { return indexed.size() + (hasPending() ? 1 : 0); }
    boolean multiplexing() { return !indexed.isEmpty(); }


    // 一次 read 返回后只取一次快照，同批后续帧不参与下一条命令的匹配。
    PendingRequest snapshot() { return pending.get(); }
    boolean stopped() { return stopped; }

    /**
     * 注册一个新的待处理请求。
     * <p>
     * 使用 CAS 操作确保只有一个请求被注册。
     * 如果已有请求在等待，则抛出 IllegalStateException。
     *
     * @param matcher 响应匹配器
     * @return 新创建的 PendingRequest
     * @throws IllegalStateException 如果已有请求在等待
     */
    PendingRequest register(ResponseMatcher matcher) {
        // ① 封装本次匹配条件和全新的 Future，后续用这个对象的身份区分先后两次请求。
        PendingRequest request = new PendingRequest(matcher);
        // ② 仅当槽位为空时才原子登记，避免先检查再赋值导致两个发送者覆盖彼此。
        if (!pending.compareAndSet(null, request)) {
            // ③ 若已有请求，保留原登记并立即报告冲突，原等待者仍能收到结果。
            throw new IllegalStateException("another request is already pending");
        }
        // ④ 返回刚登记的同一对象，供发送方等待或按身份取消。
        return request;
    }

    /**
     * 分发响应给待处理请求。
     * <p>
     * 如果没有待处理请求，返回 false。
     * 匹配器执行期间，请求可能已经超时或因断线失败。匹配结束后必须再次按对象身份
     * 移除原请求，只有移除成功的线程才能发布结果。匹配器抛出运行时异常时，
     * 由当前请求接收异常，避免异常沿接收循环传播并触发重连。
     *
     * @param response 收到的响应
     * @return 本帧已用于正常或异常完成请求时为真；否则交给异步数据通道
     */
    boolean dispatch(Response response) {
        return dispatch(snapshot(), response);
    }

    /**
     * 按帧开始时的请求归属尝试匹配应答。
     *
     * @param request  读取批次或旧半帧所属的请求，{@code null} 表示当时没有请求，不能交给后来登记的请求
     * @param response 本次待匹配的完整帧，匹配失败时可进入推送通道
     */
    boolean dispatch(PendingRequest request, Response response) {
        // ① 旧会话即使已读到数据，也不能在断开之后继续调用用户匹配器。
        // ② 请求已经完成或批次开始时尚无请求时，交给推送路径处理。
        // ① 即使等待表已空也要提取编号，否则最后一条请求超时后的应答会误入推送或心跳。
        if (!stopped && correlation != null) {
            Long key = correlation.apply(response);
            if (key != null) {
                // ② 有编号的帧只能归属同号请求。超时、取消和重复回复都可能令表项不存在。
                PendingRequest target = indexed.remove(key);
                if (target != null) target.future().complete(response);
                else dropped.increment();
                return true;
            }
        }
        if (stopped || request == null || pending.get() != request) {
            return false;
        }
        boolean matched;
        try {
            // ③ 在接收线程执行匹配策略。不要在匹配器中同步调用同一客户端发送命令，
            // 否则内层调用等待发送锁，持锁的外层调用却在等本次匹配完成。
            matched = request.matcher().matches(response);
        } catch (RuntimeException error) {
            // ④ 匹配器抛错时先争取完成权。若请求已被超时或断开路径取走，不能覆盖它的结果。
            if (!remove(request)) return false;
            // ⑤ 只让当前 Future 异常完成。用户匹配错误在此隔离，接收循环可以继续读下一帧。
            request.future().completeExceptionally(error);
            // ⑥ 返回 true 表示此帧已由请求路径处理，分发器无需再把它投递为推送。
            return true;
        }
        // ⑦ 未命中时保留请求继续等待。命中后仍须按身份移除，避免慢匹配误删后来登记的新请求。
        if (!matched || !remove(request)) return false;
        // ⑧ 成功移除后才完成 Future。此时等待方即使立即醒来，也不会遇到旧登记。
        request.future().complete(response);
        // ⑨ 通知分发器这帧已经用于应答，阻塞监听队列和回调不再重复接收。
        return true;
    }

    /**
     * 移除指定的待处理请求。
     * <p>
     * 通常在超时或中断时调用。
     *
     * @param request 要移除的请求
     * @return 仅当当前槽位仍保存同一个对象并被本次操作清空时返回真
     */
    boolean remove(PendingRequest request) {
        // ① 仅当槽位仍指向传入对象时才清空。失败表示槽位已改变，调用者不能再替它决定结果。
        return pending.compareAndSet(request, null);
    }

    /**
     * 原子取出当前会话唯一的待处理请求并发布失败原因。
     * <p>
     * 当连接断开或客户端关闭时调用，所有等待中的请求都会收到异常。
     *
     * @param cause 失败原因
     */
    void fail(Throwable cause) {
        // ① 断线时用一次原子操作取走并清空登记，与正常匹配和超时取消竞争同一个请求。
        stopped = true;
        indexed.forEach((id, item) -> {
            if (indexed.remove(id, item)) item.future().completeExceptionally(cause);
        });
        PendingRequest request = pending.getAndSet(null);
        // ② 若槽位已空，其他路径已经接管，或当前没有等待者，无需额外通知。
        if (request != null) {
            // ③ 将断线原因写入 Future，使等待应答的线程提前结束并获得原始失败信息。
            request.future().completeExceptionally(cause);
        }
    }

    /**
     * 检查是否有待处理的请求。
     *
     * @return 如果有待处理请求返回 true
     */
    boolean hasPending() {
        // ① 查询这一刻是否有待处理请求。返回后状态仍可改变，登记和移除仍需原子操作。
        return pending.get() != null;
    }
}
