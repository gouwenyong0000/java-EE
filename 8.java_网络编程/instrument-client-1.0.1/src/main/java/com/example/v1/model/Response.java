package com.example.v1.model;

/**
 * 表示仪器的一帧响应，或应答超时时保留下来的部分数据。
 *
 * <p>这是一个接口，不同协议对应不同的实现类：
 * <ul>
 *   <li>{@link StringResponse} —— 文本协议（LineProtocol），body 为去掉终止符的文本内容</li>
 *   <li>{@link BinaryResponse} —— 二进制响应，或保存超时原始字节的快照。</li>
 * </ul>
 *
 * <p>请先检查 {@link #isPartial()}。下列帧结构只适用于正常匹配的响应。
 * <ul>
 *   <li>{@link #bytes()} —— 完整帧的原始字节（含协议层帧头/分隔符/校验等）</li>
 *   <li>{@link #text()} —— 按协议字符集解码后的文本表示，便于上层匹配、日志输出</li>
 *   <li>{@link #body()} —— 业务载荷（payload），已剥离协议层的帧头/分隔符/校验字段</li>
 * </ul>
 */
public interface Response {

    /** true 表示等待超时，数据可能由多条未匹配帧和一个未收全的帧组成。 */
    default boolean isPartial() {
        return false;
    }

    /** 超时数据超过保留上限时返回 true。 */
    default boolean isTruncated() {
        return false;
    }

    /**
     * 返回响应原始字节的副本。部分结果可能跨帧，也可能在一帧中间结束。
     *
     * <p>正常匹配时返回完整帧，包含协议层附加字段，如终止符、帧头、校验值等。
     * 如果只需要业务载荷，请使用 {@link #body()}。
     */
    byte[] bytes();

    /** 完整帧的原始字节数。内置响应直接读取长度，避免队列统计时复制整帧。 */
    default int frameLength() {
        return bytes().length;
    }

    /**
     * 返回按协议字符集解码后的文本内容，适合字符串比较或正则匹配。
     */
    String text();

    /**
     * 完整帧返回剥离协议开销的正文。超时快照没有统一帧边界，返回与 bytes() 相同的原始字节。
     *
     * <p>不同协议的 body 含义不同：
     * <ul>
     *   <li>LineProtocol：去掉终止符后的文本字节</li>
     *   <li>LengthFieldProtocol：去掉 STX + LEN + XOR 后的 payload 字节</li>
     * </ul>
     */
    byte[] body();

    /**
     * 创建响应对象时的 System.nanoTime() 读数。只能在同一 JVM 内做差计算耗时，
     * 部分结果记录的是创建超时快照的时间，不能据此推断第一个字节的到达时间。
     */
    long receivedAtNanos();
}