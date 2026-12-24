package com.example.v2.protocol;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * 协议策略与工厂方法。客户端选择一种帧格式，发送路径从 newEncoder 获取编码器，
 * 每次成功建连后用 newDecoder 创建独立解码器，旧连接的半帧不会留给新连接。
 * <p>
 * 该接口是整个协议层的基础，连接了应用层和网络层。
 * 实现类需要定义具体的编解码格式，如：
 * <ul>
 *   <li>分隔符协议（如 SCPI 的换行符分隔）</li>
 *   <li>长度字段协议（如本例的 0xAA + 长度 + 数据 + 校验和）</li>
 *   <li>自定义协议</li>
 * </ul>
 *
 * <p>设计原则：</p>
 * <ul>
 *   <li>协议对象保存字符集、分隔符和长度上限等配置，跨包状态由解码器持有</li>
 *   <li>线程安全：编解码器本身应该是线程安全的，或者每次创建新实例</li>
 *   <li>职责单一：只负责数据格式转换，不涉及业务逻辑</li>
 * </ul>
 *
 * @see ProtocolEncoder
 * @see ProtocolDecoder
 * @see FixedDelimiterProtocol
 * @see LengthFieldProtocol
 */
public interface Protocol {

    /**
     * 创建一个新的协议编码器。
     * <p>
     * 每次调用返回一个新的编码器实例，确保线程安全。
     *
     * @return 协议编码器实例
     */
    ProtocolEncoder newEncoder();

    /**
     * 创建一个新的协议解码器。
     * <p>
     * 每次调用返回一个新的解码器实例，因为解码器通常包含状态（如缓冲区）。
     *
     * @return 协议解码器实例
     */
    ProtocolDecoder newDecoder();

    /**
     * 获取协议使用的字符编码。
     * <p>
     * 默认使用 UTF-8。
     *
     * @return 字符编码
     */
    default Charset charset() {
        // ① 未覆盖字符集的协议默认采用 UTF-8，显式指定编码的协议可以覆盖该方法。
        return StandardCharsets.UTF_8;
    }

    /**
     * 获取协议名称，用于诊断和日志。
     *
     * @return 协议名称，默认为简单类名
     */
    default String name() {
        // ① 默认取实现类的简单名称作为标识，日志中无需输出完整包路径。
        return getClass().getSimpleName();
    }
}