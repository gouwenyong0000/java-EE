package com.example.v2.client;

import com.example.v2.api.ResponseMatcher;
import com.example.v2.core.model.Response;

import java.util.concurrent.atomic.AtomicReference;

/**
 * 请求管理器，负责管理当前等待中的请求。
 *
 * <p>核心职责：</p>
 * <ul>
 *   <li>维护一个"当前 pending 请求"的引用</li>
 *   <li>提供线程安全的注册、注销、分发、失败操作</li>
 *   <li>保证同时只有一个请求在等待响应</li>
 * </ul>
 *
 * <p>设计考虑：使用 AtomicReference 实现单个 pending 请求的线程安全管理。
 * 同一时刻只能有一个请求在等待，这是因为响应没有请求 ID，只能按顺序匹配。</p>
 *
 * @see PendingRequest
 * @see ResponseMatcher
 * @see InstrumentClientImpl
 */
final class RequestManager {

    // null 表示没有等待方。接收、超时和断线可能同时发生，取走同一请求的线程负责完成它。
    private final AtomicReference<PendingRequest> pending = new AtomicReference<>();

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
        PendingRequest request = new PendingRequest(matcher);
        if (!pending.compareAndSet(null, request)) {
            throw new IllegalStateException("another request is already pending");
        }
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
        PendingRequest request = pending.get();
        if (request == null) {
            return false;
        }
        boolean matched;
        try {
            // 匹配策略在接收线程执行。若在这里对同一客户端发起同步请求，
            // 就会等待原发送者持有的发送锁，而原发送者又在等本次匹配结束。
            matched = request.matcher().matches(response);
        } catch (RuntimeException error) {
            // 用户匹配器异常只结束这一请求，不应触发网络重连。
            if (!remove(request)) return false;
            request.future().completeExceptionally(error);
            return true;
        }
        if (!matched || !remove(request)) return false;
        // 先释放槽位，再唤醒等待者。超时或断线抢先取得完成权时不能误删新请求。
        request.future().complete(response);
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
        PendingRequest request = pending.getAndSet(null);
        if (request != null) {
            request.future().completeExceptionally(cause);
        }
    }

    /**
     * 检查是否有待处理的请求。
     *
     * @return 如果有待处理请求返回 true
     */
    boolean hasPending() {
        return pending.get() != null;
    }
}