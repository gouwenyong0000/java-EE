package com.example.v2.protocol;

import com.example.v2.core.model.Response;

import java.util.List;

/**
 * 协议解码器接口，将字节数据解码为 Response 对象列表。
 * <p>
 * 解码器需要处理以下网络通信中的常见问题：
 * <ul>
 *   <li>分片（Fragmentation）：数据被分割成多个数据包</li>
 *   <li>粘包（Sticky Packet）：多个响应合并在一个数据包中</li>
 *   <li>不完整数据：数据到达时不完整，需要缓存等待更多数据</li>
 * </ul>
 *
 * <p>线程安全：</p>
 * 实现类应该是线程安全的，或者每次解码调用是原子的。
 * 如果解码器包含内部状态（如缓冲区），需要做好同步。
 *
 * @see Protocol
 * @see Response
 * @see FixedDelimiterProtocol
 * @see LengthFieldProtocol
 */
public interface ProtocolDecoder {

    /**
     * ① 只读取指定区间。接收线程会复用输入数组，跨调用保存的字节必须单独复制。
     * <p>② 把本批字节接在旧尾部后面，按到达顺序提取所有完整帧。
     * <p>③ 即使尾部不完整，也要返回前面已解析的帧，只保留尚未消费的尾部。
     * <p>
     * 这是一个增量解码方法：
     * <ul>
     *   <li>输入可能是完整的一个响应</li>
     *   <li>输入可能是多个响应</li>
     *   <li>输入可能是不完整的响应（需要缓存等待更多数据）</li>
     *   <li>输入可能是上次解码剩余数据 + 新数据的组合</li>
     * </ul>
     *
     * @param data   原始字节数据
     * @param offset 数据起始偏移量
     * @param length 数据长度
     * @return 解码出的响应列表，没有完整帧时返回空列表
     * @throws IndexOutOfBoundsException 如果 offset 或 length 无效
     * @throws ProtocolException         如果数据格式错误
     */
    List<Response> decode(byte[] data, int offset, int length);

    /**
     * ① 与正在进行的解码互斥，避免在切帧过程中清除缓存。
     * <p>② 丢弃残留字节，使下一次输入从新的帧边界开始。
     * <p>
     * 手动复用解码器时可清除残留的半帧。客户端每次建立新连接都会创建新的解码器。
     */
    void reset();

    /** 本轮是否留下未完成的帧。增量解码器应覆盖此方法，让接收线程保留首段数据的请求归属。 */
    default boolean hasPartialFrame() { return false; }

    /** 解码时若丢弃了旧半帧并从本批新字节重新找到帧头，第一帧也应按本批归属处理。 */
    default boolean discardedPartialFrame() { return false; }
}