package com.example.v1.api;

import com.example.v1.model.Command;
import com.example.v1.model.Response;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * 门面模式。应用提交命令和匹配条件，客户端负责协调连接、协议与接收线程。
 * <p>匹配采用策略模式。正则、状态码或二进制字段判断都可以表达为 Predicate。
 * 观察者通过 addListener 订阅完整帧，独立的阻塞监听队列也会收到这些帧。
 *
 * <p>同一客户端的 connect 和同步发送共用发送许可。前一条命令等待应答时，
 * 后一条命令排队，接收线程继续读 Socket。不同客户端各有自己的许可。
 * 同步返回只表示本次请求处理结束，不能据此判断异步监听器是否已处理完该帧。
 */
public interface ClientITF extends AutoCloseable {
    /**
     * 初始化客户端。重复初始化先关闭旧会话并取消等待，后续 connect 或发送时建立连接。
     */
    void init();

    /**
     * 初始化后建立 TCP 连接。已连接时直接返回，断线后按配置重新建连。
     */
    void connect();

    /**
     * 主动断开当前连接，并停止接收线程和待处理请求。 常用于关闭客户端、重置状态或在错误场景中清理资源。
     */
    void disconnect();

    /**
     * 返回本地已知的连接状态。远端关闭要等接收线程读到 EOF 或异常才能感知。
     */
    boolean isConnected();

    /**
     * 发送命令并等待满足 matcher 条件的响应返回（同步阻塞）。
     * 默认配置下写入或刷新失败会重连重发一次。设备可能已执行命令，不可重复的操作请关闭写失败重发。
     * 超时有数据时返回部分结果，请检查 {@link Response#isPartial()}。
     * 应答超时且没有可用数据时抛出 SocketClientException，原因为 {@link java.util.concurrent.TimeoutException}。
     *
     * <p>匹配器在持有发送权的调用线程上运行。请勿等待另一个依赖同一客户端发送权的任务，
     * 也不要在匹配器中递归发送。关闭 Socket 能中止网络等待，但无法强制停止用户代码。
     *
     * @param command 要发送的命令
     * @param matcher 在调用线程中判断响应，返回 true 时结束等待。请及时返回，避免在此处向同一客户端再次发送命令。
     * @param timeout 写入和应答共用一个时限，最长 5 分钟，不含排队与建连。为 null 时使用客户端配置的默认值。
     */
    Response sendAndMatch(Command command, Predicate<Response> matcher, Duration timeout);

    /**
     * 等同于 {@code sendAndMatch(command, matcher, null)}，使用 config 默认响应超时。
     *
     * @param command 待编码的命令正文，不含协议附加的帧头、校验位或终止符
     * @param matcher 在调用线程逐帧执行的条件，返回 {@code true} 即接受当前帧
     */
    default Response sendAndMatch(Command command, Predicate<Response> matcher) {
        return sendAndMatch(command, matcher, null);
    }

    /** 文本命令的字符集。未指定协议的实现沿用 UTF-8，原始 Command 字节不做转码。 */
    default Charset charset() {
        return StandardCharsets.UTF_8;
    }

    /**
     * 发送字符串命令并做整串正则匹配。超时结果与 sendAndMatch 一致。
     *
     * @param command SCPI 风格字符串命令（如 "MEAS:VOLT?"）
     * @param regex   期望响应的正则表达式（如 "VOLT:[0-9.]+\\r\\n"）
     * @param timeout 写入和应答共用一个时限，最长 5 分钟，不含排队与建连。为 null 时使用 config 默认值
     */
    default Response sendAndRegex(String command, String regex, Duration timeout) {
        // 每次调用只编译一次，候选帧逐个整串匹配。DOTALL 允许点号匹配文本帧中的 CRLF。
        Pattern compiled = Pattern.compile(regex, Pattern.DOTALL);
        Command request = new Command(command.getBytes(charset()));
        return sendAndMatch(request, response -> compiled.matcher(response.text()).matches(), timeout);
    }

    /**
     * 等同于 {@code sendAndRegex(command, regex, null)}，使用 config 默认超时。
     *
     * @param command 按协议字符集编码的命令文本，不附加行尾
     * @param regex   匹配整个 {@code response.text()} 的正则，行协议需要考虑末尾的终止符
     */
    default Response sendAndRegex(String command, String regex) {
        return sendAndRegex(command, regex, null);
    }

    /**
     * 注册数据监听器，用于收到服务端响应或推送数据时触发回调。 监听器通常用于异步观察流量，而不是替代同步请求等待逻辑。
     *
     * @param listener 接收完整应答和推送的回调，不能为 {@code null}，由独立回调线程串行调用
     */
    void addListener(DataListener listener);

    /**
     * 移除已注册的监听器，避免后续再次收到事件回调。
     *
     * @param listener 要取消订阅的监听器，已取得订阅快照的回调仍可能执行
     */
    void removeListener(DataListener listener);

    /**
     * 获取当前会话共享的阻塞队列。主动断开将取消等待，重新初始化后请重新取得监听器。
     */
    BlockingDataListener blockingListener();

    /**
     * 获取已成功发送的命令次数（累计，自上次 resetSendCount 以来）。
     */
    long getSendCount();

    /**
     * 将发送命令次数计数器重置为 0。
     */
    void resetSendCount();

    @Override
    default void close() {
        // AutoCloseable 的默认关闭行为，直接调用 disconnect() 来释放资源。
        disconnect();
    }
}
