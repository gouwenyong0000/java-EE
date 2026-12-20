package com.example.v2.api;

import com.example.v2.core.model.Command;
import com.example.v2.core.model.CommandIdempotency;
import com.example.v2.core.model.Response;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/**
 * 客户端拦截器接口，允许在请求发送前后和响应接收前后执行自定义逻辑。
 *
 * <p>拦截器链可用于：</p>
 * <ul>
 *   <li>请求/响应日志记录</li>
 *   <li>性能监控和指标收集</li>
 *   <li>请求审计</li>
 *   <li>记录失败原因与总耗时</li>
 * </ul>
 *
 * <p>默认实现对每次请求执行一轮拦截，重发不会重复调用前置拦截器。同步请求在调用线程执行，
 * 异步请求在请求工作线程执行。多个线程可能同时调用同一拦截器。</p>
 * <p>执行顺序：</p>
 * <pre>
 * beforeRequest() → [发送命令] → [等待响应] → afterResponse() / afterFailure()
 * </pre>
 *
 * <p>使用示例：</p>
 * <pre>{@code
 * ClientInterceptor loggingInterceptor = new ClientInterceptor() {
 *     @Override
 *     public void beforeRequest(Command command, CommandIdempotency idempotency) {
 *         System.out.println("Sending: " + command);
 *     }
 *
 *     @Override
 *     public void afterResponse(Command command, Response response, Duration latency) {
 *         System.out.println("Received: " + response.text() + " in " + latency.toMillis() + "ms");
 *     }
 * };
 * }</pre>
 *
 * @see InstrumentClient
 * @see Command
 * @see Response
 */
public interface ClientInterceptor {

    /**
     * 在请求发送前调用。
     *
     * @param command     要发送的命令
     * @param idempotency 命令的幂等性
     */
    default void beforeRequest(Command command, CommandIdempotency idempotency) {
    }

    /**
     * 在成功收到响应后调用。
     *
     * @param command  发送的命令
     * @param response 收到的响应
     * @param latency  从前置回调结束到请求成功的耗时，包含等待串行锁及恢复连接的时间
     */
    default void afterResponse(Command command, Response response, Duration latency) {
    }

    /**
     * 在请求失败后调用。
     *
     * @param command   发送的命令
     * @param throwable 失败原因
     */
    default void afterFailure(Command command, Throwable throwable) {
    }

    /**
     * 为异步请求预留的扩展方法。当前默认客户端未调用该方法，异步请求与同步请求共用 beforeRequest。
     *
     * @param command     要发送的命令
     * @param idempotency 命令的幂等性
     * @return 可以修改后的 CompletableFuture，默认返回 null 表示不干预
     */
    default CompletableFuture<Response> beforeAsyncRequest(Command command, CommandIdempotency idempotency) {
        return null;
    }
}