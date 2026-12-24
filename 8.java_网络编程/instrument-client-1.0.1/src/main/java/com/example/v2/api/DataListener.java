package com.example.v2.api;

import com.example.v2.core.model.Response;

/**
 * 数据监听器接口，用于接收无法匹配任何 pending 请求的响应数据。
 * <p>
 * 当客户端收到响应但没有对应的请求在等待时（即响应无法匹配任何已注册的 ResponseMatcher），
 * 这些响应会被传递给数据监听器。这种情况通常发生在：
 *
 * <ul>
 *   <li>服务器主动推送的数据</li>
 *   <li>仅写入命令后，仪器在没有待匹配请求时返回的回显</li>
 *   <li>多服务器场景下的广播响应</li>
 * </ul>
 *
 * <p>监听器在独立的串行线程上执行。回调队列满时淘汰最旧的等待任务，保留最新读数。</p>
 * <p>使用示例：</p>
 * <pre>{@code
 * client.addDataListener(response -> {
 *     System.out.println("Received async data: " + response.text());
 * });
 * }</pre>
 *
 * @see Response
 * @see InstrumentClient#addDataListener
 * @see BlockingDataListener
 */
@FunctionalInterface
public interface DataListener {

    /**
     * ① 分发器先让当前请求匹配完整帧，未被请求消费的帧才进入推送路径。
     * <p>② 订阅名单在提交任务时确定。移除监听器后，已经排队的通知仍可能执行。
     * <p>③ 同一客户端串行调用监听器。耗时处理会推迟后续通知，应尽快返回。
     *
     * @param response 收到的响应数据，不能为空
     */
    void onData(Response response);
}