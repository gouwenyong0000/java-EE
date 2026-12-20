package com.example.v2.client;

import com.example.v2.api.*;
import com.example.v2.core.config.ClientConfig;
import com.example.v2.core.diagnostics.ClientDiagnostics;
import com.example.v2.core.metrics.ClientMetrics;
import com.example.v2.core.model.Command;
import com.example.v2.core.model.CommandIdempotency;
import com.example.v2.core.model.Response;
import com.example.v2.protocol.Protocol;
import com.example.v2.transport.Connection;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * 仪器客户端的默认实现，负责组装连接、请求和事件处理组件。
 *
 * <h2>一、从一次请求看各组件如何协作</h2>
 * <pre>
 * 调用线程或异步请求线程
 *     └─ RequestExecutor 取得会话 → 注册 PendingRequest → 写入命令 → 等待结果
 *                                       ↑                         │
 * 接收线程                              │                         │
 *     └─ Receiver 解码 → ResponseDispatcher → RequestManager 匹配并完成 Future
 *                                └─ 未匹配时交给异步数据队列和监听器
 * </pre>
 *
 * <h2>二、组件的生命周期</h2>
 * <ul>
 *   <li><b>客户端级</b>：请求执行器、监听器、异步队列和指标在重连后继续使用。</li>
 *   <li><b>会话级</b>：每次建连重新创建传输实例、解码器、接收线程和请求管理器。
 *       上一次连接留下的半帧和等待中的请求不会转移到新连接。</li>
 *   <li><b>请求级</b>：一次调用创建一个 {@link RequestContext}。
 *       发生重发时复用请求参数，每次发送单独注册等待结果的对象。</li>
 * </ul>
 *
 * <h2>三、线程模型</h2>
 * <p>同步请求在调用线程执行，异步请求在单独的请求线程执行，两者共用串行锁。
 * 接收线程负责读取、解码和匹配。连接事件与数据回调分别排队，彼此独立。
 * 重连定时器由 {@link ConnectionLifecycle} 管理。</p>
 *
 * @see InstrumentClient
 * @see RequestExecutor
 * @see ResponseDispatcher
 */
public final class InstrumentClientImpl implements InstrumentClient {
    private final ClientMetrics metrics = new ClientMetrics();
    private final ClientDiagnostics diagnostics;
    private final ClientEventPublisher events;
    private final ResponseDispatcher dispatcher;
    private final ConnectionLifecycle lifecycle;
    private final RequestExecutor requests;

    /**
     * 组装客户端。构造时创建编码器和各个组件，实际建连时才调用连接工厂。
     *
     * @param address 诊断报告中显示的目标地址，应与工厂创建的连接一致
     * @param protocol 协议定义，为每个新会话提供独立的解码器
     * @param config 客户端配置，包含缓冲区、队列容量及重试参数
     * @param factory 连接工厂，每次调用须返回新的、尚未建立连接的传输实例
     */
    public InstrumentClientImpl(InetSocketAddress address, Protocol protocol, ClientConfig config,
                                Supplier<? extends Connection> factory) {
        diagnostics = new ClientDiagnostics(address, metrics);
        events = new ClientEventPublisher(metrics, config.asyncQueueCapacity());
        dispatcher = new ResponseDispatcher(config, metrics);
        lifecycle = new ConnectionLifecycle(factory, protocol, config, dispatcher, events, diagnostics, metrics);
        requests = new RequestExecutor(lifecycle, protocol.newEncoder(), config, metrics, diagnostics, events);
    }

    /** 建立连接，已有重连任务时等待其结果。连接通知异步执行。 */
    @Override
    public void connect() { lifecycle.connect(); }

    /** 主动断开并取消重连，保留客户端组件，后续可显式调用 {@link #connect()}。 */
    @Override
    public void disconnect() { lifecycle.disconnect(false); }

    @Override
    public boolean isConnected() { return lifecycle.isConnected(); }

    /** 在调用线程执行请求。构造上下文时统一校验命令、匹配器、超时时间和幂等性。 */
    @Override
    public Response request(Command command, ResponseMatcher matcher, Duration timeout, CommandIdempotency idempotency) {
        return requests.execute(new RequestContext(command, matcher, timeout, idempotency));
    }

    /** 提交到有界请求队列。参数错误在提交前抛出，队列拒绝和执行失败通过返回的 Future 传递。 */
    @Override
    public CompletableFuture<Response> requestAsync(Command command, ResponseMatcher matcher,
                                                     Duration timeout, CommandIdempotency idempotency) {
        return requests.async(new RequestContext(command, matcher, timeout, idempotency));
    }

    @Override
    public void send(Command command) { requests.send(command); }

    @Override
    public void addDataListener(DataListener listener) { dispatcher.addListener(listener); }

    @Override
    public void removeDataListener(DataListener listener) { dispatcher.removeListener(listener); }

    @Override
    public void addConnectionListener(ConnectionListener listener) { events.addListener(listener); }

    @Override
    public void removeConnectionListener(ConnectionListener listener) { events.removeListener(listener); }

    @Override
    public void addInterceptor(ClientInterceptor interceptor) { events.addInterceptor(interceptor); }

    @Override
    public void removeInterceptor(ClientInterceptor interceptor) { events.removeInterceptor(interceptor); }

    /** 创建共享队列的读取端。多个读取端竞争消费同一批数据，每帧只会被其中一个读取端取走。 */
    @Override
    public BlockingDataListener blockingDataListener() { return new BlockingDataListener(dispatcher.queue()); }

    @Override
    public ClientMetrics.Snapshot metrics() { return metrics.snapshot(); }

    @Override
    public ClientDiagnostics.DiagnosticReport diagnostics() { return diagnostics.getReport(); }

    /**
     * 永久关闭客户端，可重复调用。
     *
     * <p>先禁止新建连接、取消重连并唤醒等待响应的请求，再关闭请求执行器和回调线程池。
     * 已排队的请求仍有机会结束自己的 Future。此方法不等待所有用户回调退出。</p>
     *
     * @see #disconnect()
     */
    @Override
    public void close() {
        lifecycle.disconnect(true);
        requests.close();
        dispatcher.close();
        events.close();
    }
}
