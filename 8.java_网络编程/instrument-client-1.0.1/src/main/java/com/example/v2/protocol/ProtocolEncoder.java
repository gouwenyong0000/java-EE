package com.example.v2.protocol;

import com.example.v2.core.model.Command;

/**
 * 协议编码器接口，将 Command 编码为字节数组。
 * <p>
 * 这是函数式接口，可以使用 lambda 表达式实现。
 * 编码后的字节数组可以直接通过网络发送。
 *
 * @see Protocol
 * @see FixedDelimiterProtocol
 * @see LengthFieldProtocol
 */
@FunctionalInterface
public interface ProtocolEncoder {

    /**
     * ① 读取命令正文，按协议要求校验载荷并补齐长度、校验位或分隔符。
     * <p>② 返回完整帧。请求执行器在编码成功后才登记等待请求并交给传输层写出。
     *
     * @param command 要编码的命令
     * @return 编码后的字节数组，可以直接发送
     */
    byte[] encode(Command command);
}