package com.example.v2.protocol;

import com.example.v2.core.exception.InstrumentException;

/**
 * 协议相关异常，当协议编解码出现问题时抛出。
 *
 * <p>可能触发此异常的场景：</p>
 * <ul>
 *   <li>数据格式错误（如分隔符不匹配、长度字段超限）</li>
 *   <li>二进制命令正文超过编码上限。接收时校验失败的帧会被跳过并尝试重新同步。</li>
 *   <li>数据长度超出协议允许范围</li>
 *   <li>解码过程中发现数据损坏</li>
 * </ul>
 *
 * @see InstrumentException
 * @see Protocol
 */
public class ProtocolException extends InstrumentException {

    /**
     * 使用指定消息创建异常。
     *
     * @param message 异常消息
     */
    public ProtocolException(String message) {
        // ① 将帧长、编码或缓冲区异常的具体原因传给统一异常基类，便于上层区分协议失败。
        super(message);
    }
}