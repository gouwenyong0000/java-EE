package com.example.v2.client;

import com.example.v2.api.BlockingDataListener;
import com.example.v2.api.DataListener;
import com.example.v2.api.InstrumentClient;
import com.example.v2.api.ResponseMatcher;
import com.example.v2.core.config.ClientConfig;
import com.example.v2.core.model.Command;
import com.example.v2.core.model.Response;
import com.example.v2.protocol.Protocol;
import com.example.v2.transport.Connection;

import java.nio.charset.Charset;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 门面模式。对外实现 InstrumentClient，调用者只需建连、提交命令和处理结果。
 * 内部按职责委托给连接管理、请求执行和响应分发组件，connect() 会启动接收线程。
 *
 * <h2>一次查询的两条执行路径</h2>
 * <pre>
 * 发送线程    编码命令 → 注册等待对象 → 写入命令 → 等待匹配的响应
 * 接收线程    读取字节 → 解码完整帧 → 匹配成功时唤醒发送线程
 *                                  └─ 未匹配时交给推送队列和监听器
 * </pre>
 *
 * <p>一次查询的参数由调用方提供。连接管理器负责创建会话，请求执行器负责串行收发，
 * 分发器负责把请求响应与仪器主动上报的数据分开。</p>
 *
 * @see ConnectionLifecycle
 * @see RequestExecutor
 * @see ResponseDispatcher
 */
public final class InstrumentClientImpl implements InstrumentClient {
    // 命令编码和正则匹配使用相同字符集。defaultTimeout 是调用方未传时限时的配置值。
    private final Charset charset;
    private final Duration defaultTimeout;
    private final ResponseDispatcher dispatcher;
    private final ConnectionLifecycle lifecycle;
    private final RequestExecutor requests;

    /** 由工厂装配。每次重新建连都要提供新的传输对象和解码器。 */
    public InstrumentClientImpl(Protocol protocol, ClientConfig config, Supplier<? extends Connection> factory) {
        charset = Objects.requireNonNull(protocol.charset());
        defaultTimeout = config.responseTimeout();
        dispatcher = new ResponseDispatcher(config.asyncQueueCapacity());
        lifecycle = new ConnectionLifecycle(factory, protocol, config, dispatcher);
        requests = new RequestExecutor(lifecycle, protocol.newEncoder());
    }

    @Override
    public void connect() { lifecycle.connect(); }

    @Override
    public void disconnect() { lifecycle.disconnect(false); }

    @Override
    public boolean isConnected() { return lifecycle.isConnected(); }

    @Override
    public Response sendAndRegex(String command, String regex, Duration timeout) {
        return sendAndMatch(Command.text(command, charset), ResponseMatcher.regex(regex, charset), timeout);
    }

    @Override
    public Response sendAndMatch(Command command, ResponseMatcher matcher, Duration timeout) {
        return requests.execute(command, matcher, timeout == null ? defaultTimeout : timeout);
    }

    @Override
    public void send(Command command) { requests.send(command); }

    @Override
    public long getSendCount() { return requests.getSendCount(); }

    @Override
    public void resetSendCount() { requests.resetSendCount(); }

    @Override
    public void addDataListener(DataListener listener) { dispatcher.addListener(listener); }

    @Override
    public void removeDataListener(DataListener listener) { dispatcher.removeListener(listener); }

    @Override
    public BlockingDataListener blockingDataListener() { return dispatcher.reader(); }

    @Override
    public void close() {
        lifecycle.disconnect(true);
        dispatcher.close();
    }
}
