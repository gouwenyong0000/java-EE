package com.example.v2.exception;

/**
 * 连接相关异常，当与服务器的连接出现问题时抛出。
 *
 * <p>可能触发此异常的场景：</p>
 * <ul>
 *   <li>连接建立失败（如服务器不可达）</li>
 *   <li>连接意外断开（如网络故障、服务器关闭）</li>
 *   <li>写入数据失败（如连接已关闭）</li>
 *   <li>读取数据失败（如连接重置）</li>
 *   <li>客户端已关闭但仍尝试使用</li>
 * </ul>
 *
 * @see InstrumentException
 */
public class ConnectionException extends InstrumentException {

    /**
     * 使用指定消息创建异常。
     *
     * @param message 异常消息
     */
    public ConnectionException(String message) {
        // ① 将连接状态错误传给统一异常基类，例如尚未显式连接或客户端已关闭。
        super(ErrorCode.CONNECTION_LOST, message, null, false);
    }

    /**
     * 使用指定消息和原因创建异常。
     *
     * @param message 异常消息
     * @param cause   异常原因
     */
    public ConnectionException(String message, Throwable cause) {
        // ① 同时保留连接操作的上下文和底层原因，便于从异常链追踪握手、读写或中断失败。
        super(ErrorCode.CONNECTION_LOST, message, cause, false);
    }
    public ConnectionException(ErrorCode code, String message, Throwable cause, boolean uncertain) {
        super(code, message, cause, uncertain);
    }

    /** 断线原因可能由多个等待者共享，单独复制请求上下文，避免并发覆盖其他调用的编号。 */
    public ConnectionException(ConnectionException failure, long requestId, boolean priorUncertain) {
        super(failure.errorCode(), failure.getMessage(), failure.getCause(),
                priorUncertain || failure.isExecutionUncertain(), requestId);
        setStackTrace(failure.getStackTrace());
        for (Throwable suppressed : failure.getSuppressed()) addSuppressed(suppressed);
    }
}
