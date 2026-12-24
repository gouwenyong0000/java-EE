package com.example.v1.api;

import com.example.v1.model.Response;

/**
 * 异步数据事件监听器。
 *
 * <p>接收线程把完整帧放入回调队列，独立的回调线程按顺序通知监听器。
 * 已匹配的应答也会进入此通道。回调与发送线程的匹配器可能同时访问业务状态，
 * 共享可变数据时应自行同步，不能依赖两者的执行先后。
 *
 * <p>回调内再发命令仍需排队。不要在等待同一客户端应答时持有匹配器需要的业务锁。
 * 主动断开会尝试中断旧回调线程，耗时操作应配合中断退出。
 */
@FunctionalInterface
public interface DataListener {
    /**
     * 处理一条已解码的数据响应。
     * 同一会话的回调按顺序执行。慢回调可能使回调队列淘汰旧帧，异常会被记录。
     *
     * @param response 已解码的完整帧，可能是主动推送，也可能是同步请求已匹配的应答
     */
    void onData(Response response);
}
