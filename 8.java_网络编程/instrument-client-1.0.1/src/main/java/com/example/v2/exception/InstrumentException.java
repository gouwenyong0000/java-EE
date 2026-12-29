package com.example.v2.exception;

/**
 * 仪器客户端异常基类，所有客户端自定义异常的父类。
 *
 * 该类是 RuntimeException 的子类，因此不需要显式声明或捕获。
 * 主要用于：
 * <ul>
 *   <li>连接相关异常 {@link ConnectionException}</li>
 *   <li>协议相关异常 {@link com.example.v2.protocol.ProtocolException}</li>
 *   <li>请求超时异常 {@link RequestTimeoutException}</li>
 * </ul>
 *
 * @see ConnectionException
 * @see com.example.v2.protocol.ProtocolException
 * @see RequestTimeoutException
 */
public class InstrumentException extends RuntimeException {
    private final ErrorCode code;
    private final boolean uncertain;
    private final long requestId;

    /** 本地业务请求号。同一条命令重试时复用，0 表示未关联业务请求。 */
    public long requestId() { return requestId; }

    public ErrorCode errorCode() { return code; }
    public boolean isExecutionUncertain() { return uncertain; }

    protected InstrumentException(ErrorCode code, String message, Throwable cause, boolean uncertain) {
        this(code, message, cause, uncertain, 0);
    }

    protected InstrumentException(ErrorCode code, String message, Throwable cause, boolean uncertain, long requestId) {
        super(message, cause);
        this.requestId = requestId;
        this.code = code;
        this.uncertain = uncertain;
    }


    /**
     * 使用指定消息创建异常。
     *
     * @param message 异常消息
     */
    public InstrumentException(String message) {
        // ① 将业务可读的错误消息交给 RuntimeException，调用方可以统一捕获仪器客户端异常。
        this(ErrorCode.UNKNOWN, message, null, false);
    }

    /**
     * 使用指定消息和原因创建异常。
     *
     * @param message 异常消息
     * @param cause   异常原因
     */
    public InstrumentException(String message, Throwable cause) {
        // ① 保留描述当前操作的消息和原始异常链，避免层层转换时丢失最初的出错位置。
        this(ErrorCode.UNKNOWN, message, cause, false);
    }
}
