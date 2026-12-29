package com.example.v2.engine;

import com.example.v2.api.BlockingDataListener;
import com.example.v2.api.DataListener;
import com.example.v2.api.InstrumentClient;
import com.example.v2.api.ResponseMatcher;
import com.example.v2.config.ClientConfig;
import com.example.v2.model.Command;
import com.example.v2.model.Response;
import com.example.v2.protocol.Protocol;
import com.example.v2.transport.Connection;

import java.nio.charset.Charset;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import com.example.v2.model.ClientMetrics;
import com.example.v2.model.ConnectionState;
import com.example.v2.model.RequestOptions;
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
 * @see SessionManager
 * @see RequestExecutor
 * @see ResponseRouter
 */
public final class DefaultInstrumentClient implements InstrumentClient {
    // 命令编码和正则匹配使用相同字符集。defaultTimeout 是调用方未传时限时的配置值。
    private final Charset charset;
    private final Duration defaultTimeout;
    private final ResponseRouter dispatcher;
    private final SessionManager lifecycle;
    private final RequestExecutor requests;

    /**
     * 由工厂装配。每次重新建连都要提供新的传输对象和解码器。
     *
     * @param protocol 提供字符集和编解码器的协议，每次建连应创建独立解码器
     * @param config   该客户端的超时、重连和推送队列容量配置
     * @param factory  传输工厂，每次调用均应返回新的、尚未建连的传输实例
     */
    public DefaultInstrumentClient(Protocol protocol, ClientConfig config, Supplier<? extends Connection> factory) {
        // ① 保存协议字符集，使文本命令编码与应答匹配使用同一种编码。
        charset = Objects.requireNonNull(protocol.charset());
        // ② 记录该客户端的默认应答时限，供调用者未单独指定时使用。
        defaultTimeout = config.responseTimeout();
        // ③ 按配置创建推送队列和监听执行器，生命周期跨越多次物理连接。
        dispatcher = new ResponseRouter(config);
        // ④ 将传输工厂、协议和分发器交给会话管理器，实际连接推迟到 connect()。
        lifecycle = new SessionManager(factory, protocol, config, dispatcher);
        // ⑤ 给请求执行器注入会话管理器和编码器，让两种发送方式共用同一把发送锁。
        requests = new RequestExecutor(lifecycle, protocol.newEncoder(), config);
    }

    // ① 显式申请连接，允许首次握手或主动断开后的重新连接，已有会话时直接复用。
    @Override
    public void connect() { lifecycle.connect(); }

    // ① 传 false 结束当前会话并禁止自动恢复，保留显式重连能力和原有订阅。
    @Override
    public void disconnect() { lifecycle.disconnect(false); }

    // ① 查询当前会话的本地状态。查询不主动探测远端，也不会为了返回 true 而重连。
    @Override
    public boolean isConnected() { return lifecycle.isConnected(); }

    /**
     * {@inheritDoc}
     *
     * @param command 按协议字符集编码的命令文本，无需附加分隔符
     * @param regex   匹配整段响应正文的正则表达式，不包含帧头、分隔符或校验位
     * @param timeout 写入成功后等待匹配应答的正时长，传 {@code null} 使用客户端默认值
     */
    @Override
    public Response sendAndRegex(String command, String regex, Duration timeout) {
        // ① 按协议字符集创建命令和正则匹配器，随后委托统一请求流程，匹配时只检查响应正文。
        return sendAndMatch(Command.text(command, charset), ResponseMatcher.regex(regex, charset), timeout);
    }

    /**
     * {@inheritDoc}
     *
     * @param command 待编码的命令正文，不包含协议附加的帧头、分隔符或校验位
     * @param matcher 在接收线程逐帧执行的非空匹配条件，应快速返回，不能向同一客户端递归发送
     * @param timeout 写入成功后等待匹配应答的正时长，传 {@code null} 使用客户端默认值
     */
    @Override
    public Response sendAndMatch(Command command, ResponseMatcher matcher, Duration timeout) {
        // ① 调用方未传时限才使用默认值。由请求执行器负责排队、写入和等待本次结果。
        return requests.execute(command, matcher, new RequestOptions(timeout == null ? defaultTimeout : timeout, false, 0));
    }

    /**
     * ① 复用串行发送路径直接写出，不登记请求，也不等待仪器回显。
     *
     * @param command 待编码的命令正文，不包含协议附加的帧头、分隔符或校验位
     */
    @Override
    public void send(Command command) { requests.send(command); }

    // ① 读取当前客户端累计写出成功次数，统计值跨物理连接保留。
    @Override
    public long getSendCount() { return requests.getSendCount(); }

    // ① 仅重置写入统计，不取消正在进行的请求或清空推送。
    @Override
    public void resetSendCount() { requests.resetSendCount(); }

    /**
     * ① 将订阅交给分发器，未被请求消费的帧才会进入回调路径。
     *
     * @param listener 接收未匹配完整帧的非空回调，由客户端的监听线程串行执行
     */
    @Override
    public void addDataListener(DataListener listener) { dispatcher.addListener(listener); }

    /**
     * ① 从分发器移除订阅，不追溯取消提交时已经保存的回调快照。
     *
     * @param listener 要取消订阅的监听器，已排队的回调仍可能执行
     */
    @Override
    public void removeDataListener(DataListener listener) { dispatcher.removeListener(listener); }

    // ① 获取推送队列的读取句柄，阻塞等待发生在调用方随后执行 take() 或 poll() 时。
    @Override
    public BlockingDataListener blockingDataListener() { return dispatcher.reader(); }

    @Override
    public void close() {
        // ① 传 true 永久停止建连并结束当前会话，先让发送方和接收线程退出原来的工作路径。
        try {
            lifecycle.disconnect(true);
        } finally {
            // ② 即使自定义传输关闭时抛错，也要释放监听线程并唤醒阻塞读取者。
            requests.close();
            dispatcher.close();
        }
    }

    @Override public Response sendWithOptions(Command command, ResponseMatcher matcher, RequestOptions options) {
        return requests.execute(command, matcher, options);
    }

    @Override public CompletableFuture<Response> sendAsync(Command command, ResponseMatcher matcher, RequestOptions options) {
        return requests.async(command, matcher, options);
    }

    @Override public ConnectionState state() { return lifecycle.state(); }
    @Override public ClientMetrics metrics() { return dispatcher.metrics.snapshot(getSendCount(), dispatcher.queuedBytes(), requests.backlog(), lifecycle.inFlight()); }
    @Override public void addConnectionListener(Consumer<ConnectionState> listener) { lifecycle.listen(listener); }
    @Override public void removeConnectionListener(Consumer<ConnectionState> listener) { lifecycle.unlisten(listener); }

    @Override public Response sendCorrelated(java.util.function.LongFunction<Command> command, Duration timeout) {
        return requests.correlated(command, timeout == null ? defaultTimeout : timeout);
    }

    @Override public CompletableFuture<Response> sendCorrelatedAsync(java.util.function.LongFunction<Command> command,
                                                                     Duration timeout) {
        return requests.correlatedAsync(command, timeout == null ? defaultTimeout : timeout);
    }
}
