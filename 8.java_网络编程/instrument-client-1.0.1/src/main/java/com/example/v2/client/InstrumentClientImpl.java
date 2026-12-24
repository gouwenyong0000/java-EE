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
        // ① 保存协议字符集，使文本命令编码与应答匹配使用同一种编码。
        charset = Objects.requireNonNull(protocol.charset());
        // ② 记录该客户端的默认应答时限，供调用者未单独指定时使用。
        defaultTimeout = config.responseTimeout();
        // ③ 按配置创建推送队列和监听执行器，生命周期跨越多次物理连接。
        dispatcher = new ResponseDispatcher(config.asyncQueueCapacity());
        // ④ 将传输工厂、协议和分发器交给会话管理器，实际连接推迟到 connect()。
        lifecycle = new ConnectionLifecycle(factory, protocol, config, dispatcher);
        // ⑤ 给请求执行器注入会话管理器和编码器，让两种发送方式共用同一把发送锁。
        requests = new RequestExecutor(lifecycle, protocol.newEncoder());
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

    @Override
    public Response sendAndRegex(String command, String regex, Duration timeout) {
        // ① 按协议字符集创建命令和正则匹配器，随后委托统一请求流程，匹配时只检查响应正文。
        return sendAndMatch(Command.text(command, charset), ResponseMatcher.regex(regex, charset), timeout);
    }

    @Override
    public Response sendAndMatch(Command command, ResponseMatcher matcher, Duration timeout) {
        // ① 调用方未传时限才使用默认值。由请求执行器负责排队、写入和等待本次结果。
        return requests.execute(command, matcher, timeout == null ? defaultTimeout : timeout);
    }

    // ① 复用串行发送路径直接写出，不登记请求，也不等待仪器回显。
    @Override
    public void send(Command command) { requests.send(command); }

    // ① 读取当前客户端累计写出成功次数，统计值跨物理连接保留。
    @Override
    public long getSendCount() { return requests.getSendCount(); }

    // ① 仅重置写入统计，不取消正在进行的请求或清空推送。
    @Override
    public void resetSendCount() { requests.resetSendCount(); }

    // ① 将订阅交给分发器，未被请求消费的帧才会进入回调路径。
    @Override
    public void addDataListener(DataListener listener) { dispatcher.addListener(listener); }

    // ① 从分发器移除订阅，不追溯取消提交时已经保存的回调快照。
    @Override
    public void removeDataListener(DataListener listener) { dispatcher.removeListener(listener); }

    // ① 获取推送队列的读取句柄，阻塞等待发生在调用方随后执行 take() 或 poll() 时。
    @Override
    public BlockingDataListener blockingDataListener() { return dispatcher.reader(); }

    @Override
    public void close() {
        // ① 传 true 永久停止建连并结束当前会话，先让发送方和接收线程退出原来的工作路径。
        lifecycle.disconnect(true);
        // ② 再关闭跨会话复用的监听执行器并清除订阅，普通 disconnect() 不执行这一步。
        dispatcher.close();
    }
}
