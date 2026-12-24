package com.example.v2.client;

import com.example.v2.api.ResponseMatcher;
import com.example.v2.core.model.Response;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * 单次发送对应的待处理请求，连接请求线程与接收线程。
 *
 * <p>请求线程在写入之前注册此对象，接收线程在解码后使用匹配器判断响应归属。
 * {@link RequestManager} 先从当前会话中移除该对象，再发布正常结果或失败原因。
 * 每一次发送都创建独立对象，避免过期的匹配结果完成新请求。</p>
 *
 * @param matcher 在接收线程中运行的响应匹配条件
 * @param future 本次发送专用的结果，由请求线程等待
 */
record PendingRequest(ResponseMatcher matcher, CompletableFuture<Response> future) {
    /**
     * 为新的一次发送创建独立的 Future，避免复用上次发送已经完成的结果。
     *
     * @param matcher 在接收线程逐帧执行的非空匹配条件，应快速返回，不能向同一客户端递归发送
     */
    PendingRequest(ResponseMatcher matcher) {
        // ① 校验匹配器并为这次请求单独创建 Future。即使复用同一匹配器，两次发送也不会共用结果。
        this(Objects.requireNonNull(matcher), new CompletableFuture<>());
    }
}
