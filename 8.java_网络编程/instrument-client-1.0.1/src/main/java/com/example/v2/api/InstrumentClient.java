package com.example.v2.api;

import com.example.v2.model.Command;
import com.example.v2.model.Response;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import com.example.v2.model.ClientMetrics;
import com.example.v2.model.ConnectionState;
import com.example.v2.model.RequestOptions;

/**
 * 一台仪器对应一个客户端。先建立连接，再发送命令，最后用 try-with-resources 关闭。
 *
 * <pre>{@code
 * try (var client = InstrumentClients.tcp("127.0.0.1", 5025)) {
 *     client.connect();
 *     Response pong = client.sendAndRegex("PING", "PONG");
 *     System.out.println(pong.text());
 * }
 * }</pre>
 *
 * <p>默认同一条连接上一次只等待一个响应。没有匹配到当前请求的帧交给推送监听器。
 * 命令写出后默认不重发，只有明确设置幂等性和重试次数时才允许重发。</p>
 */
public interface InstrumentClient extends AutoCloseable {
    /** 建立连接并启动接收线程，重复调用不会重复建连。 */
    void connect();

    /** 结束当前会话，唤醒等待中的请求。再次使用前需要显式调用 connect()。 */
    void disconnect();

    /** 返回本地已知的连接状态，不能代替设备心跳。 */
    boolean isConnected();

    /**
     * 按协议字符集发送文本，正则匹配整段响应正文，不包含分隔符。
     *
     * @param command 按协议字符集编码的命令文本，无需附加分隔符
     * @param regex   匹配整段响应正文的正则表达式，不包含帧头、分隔符或校验位
     */
    default Response sendAndRegex(String command, String regex) {
        // ① 传 null 让目标客户端选择自己的默认等待时限，文本编码和正则匹配复用带时限的入口。
        return sendAndRegex(command, regex, null);
    }

    /**
     * 指定本次等待时间，传 null 使用配置中的默认值。
     *
     * @param command 按协议字符集编码的命令文本，无需附加分隔符
     * @param regex   匹配整段响应正文的正则表达式，不包含帧头、分隔符或校验位
     * @param timeout 写入成功后等待匹配应答的正时长，传 {@code null} 使用客户端默认值
     */
    Response sendAndRegex(String command, String regex, Duration timeout);

    /**
     * 用自定义条件匹配正文或原始字节，采用默认响应超时。
     *
     * @param command 待编码的命令正文，不包含协议附加的帧头、分隔符或校验位
     * @param matcher 在接收线程逐帧执行的非空匹配条件，应快速返回，不能向同一客户端递归发送
     */
    default Response sendAndMatch(Command command, ResponseMatcher matcher) {
        // ① 原样传递命令与匹配器，仅省略本次时限，实际等待仍受配置限制。
        return sendAndMatch(command, matcher, null);
    }

    /**
     * 写入命令并等待第一帧满足条件的响应。
     *
     * @param command 不包含帧头、分隔符或校验和的命令正文
     * @param matcher 在接收线程执行的快速判断，不能阻塞等待另一条命令
     * @param timeout 写入完成后等待响应的时限，传 null 使用配置值
     * @return 匹配的响应，{@link Response#body()} 只包含正文
     * @throws com.example.v2.exception.RequestTimeoutException 等待超时，旧连接随即关闭
     * @throws com.example.v2.exception.ConnectionException 连接中断或客户端未启用
     */
    Response sendAndMatch(Command command, ResponseMatcher matcher, Duration timeout);

    /**
     * 保留原 V2 的三参数同步入口，行为与 sendAndMatch 完全相同。
     *
     * @param command 待编码的命令正文，不包含协议附加的帧头、分隔符或校验位
     * @param matcher 在接收线程逐帧执行的非空匹配条件，应快速返回，不能向同一客户端递归发送
     * @param timeout 写入成功后等待匹配应答的正时长，传 {@code null} 使用客户端默认值
     */
    default Response request(Command command, ResponseMatcher matcher, Duration timeout) {
        // ① 兼容原有调用名称，直接复用同一发送流程，避免重复登记请求或写出两次命令。
        return sendAndMatch(command, matcher, timeout);
    }

    /**
     * 仅写入，适用于无需应答的指令。如果设备返回数据，接收线程仍会处理。
     *
     * @param command 待编码的命令正文，不包含协议附加的帧头、分隔符或校验位
     */
    void send(Command command);

    /**
     * 以回调方式订阅未匹配的数据。
     *
     * @param listener 接收未匹配完整帧的非空回调，由客户端的监听线程串行执行
     */
    void addDataListener(DataListener listener);

    /**
     * 取消后续通知，已提交的回调仍可能执行。
     *
     * @param listener 要取消订阅的监听器，已排队的回调仍可能执行
     */
    void removeDataListener(DataListener listener);

    /** 按到达顺序读取未匹配的数据。多个读取端共享同一个有界队列。 */
    BlockingDataListener blockingDataListener();

    /** 成功写入的命令数，包括无需应答的命令和写入后等待超时的命令。 */
    long getSendCount();

    /** 将发送计数清零，不影响连接。 */
    void resetSendCount();

    /** 永久关闭并清理推送队列，阻塞读取者会收到 ConnectionException。重复调用安全。 */
    @Override
    void close();

    /** 独立名称避免与原 Duration 重载在传 null 时产生歧义。 */
    Response sendWithOptions(Command command, ResponseMatcher matcher, RequestOptions options);

    /** 提交至客户端有界执行器。取消将尝试中断任务，已写出的命令仍可能执行。 */
    CompletableFuture<Response> sendAsync(Command command, ResponseMatcher matcher, RequestOptions options);

    ConnectionState state();
    ClientMetrics metrics();
    void addConnectionListener(Consumer<ConnectionState> listener);
    void removeConnectionListener(Consumer<ConnectionState> listener);

    /**
     * 设备原样回传请求号时可并行等待。请求号由客户端在提交时分配。
     * @param command 将本次编号写入设备命令的工厂
     * @param timeout 写出后的单请求等待时间
     */
    Response sendCorrelated(java.util.function.LongFunction<Command> command, Duration timeout);

    /**
     * 异步编号请求。写入串行，等待应答不占用发送线程，取消等待只注销本次编号。
     * @param command 将客户端分配的编号写入命令，须与协议的编号提取器配套
     * @param timeout 写出后的应答时限，null 表示使用客户端默认值
     * @return 与本次编号绑定的结果，设备不支持编号时以异常完成
     */
    CompletableFuture<Response> sendCorrelatedAsync(java.util.function.LongFunction<Command> command, Duration timeout);
}
