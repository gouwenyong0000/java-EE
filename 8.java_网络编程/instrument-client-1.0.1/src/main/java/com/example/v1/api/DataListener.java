package com.example.v1.api;

import com.example.v1.model.Response;

/**
 * 异步数据事件监听器。
 *
 * <p>当底层 socket 收到一条有效响应时，会触发该回调，允许外部在不阻塞接收线程的前提下观察数据流。
 */
@FunctionalInterface
public interface DataListener {
    /**
     * 处理一条已解码的数据响应。
     * 同一会话的回调按顺序执行。慢回调可能使回调队列淘汰旧帧，异常会被记录。
     */
    void onData(Response response);
}
