package com.example.v2.model;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;

/**
 * 响应类，表示从仪器接收到的响应数据。
 * <p>
 * Response 是不可变对象，包含完整的帧数据（包含协议头部和分隔符等）和业务数据体。
 * 主要用于：
 * <ul>
 *   <li>获取完整的原始帧数据（bytes()）</li>
 *   <li>获取业务数据体（body()），不包含协议相关字节</li>
 *   <li>获取文本表示（text()），用于日志和调试</li>
 * </ul>
 *
 * <p>设计要点：</p>
 * <ul>
 *   <li>不可变性：创建后内容不可修改</li>
 *   <li>双数据存储：同时保存原始帧和业务数据</li>
 *   <li>接收时间戳：记录接收到的时间，用于计算延迟等</li>
 * </ul>
 *
 * <p>使用示例：</p>
 * <pre>{@code
 * Response response = client.sendAndMatch(command, matcher, timeout);
 *
 * // 获取原始帧数据
 * byte[] frame = response.bytes();
 *
 * // 获取业务数据
 * byte[] body = response.body();
 *
 * // 获取文本表示（UTF-8）
 * String text = response.text();
 *
 * // 使用指定编码获取文本
 * String text2 = response.text(StandardCharsets.UTF_8);
 *
 * // 获取接收时间戳
 * long receivedAt = response.receivedAtNanos();
 * }</pre>
 *
 * @see Command
 * @see com.example.v2.protocol.Protocol
 */
public final class Response {

    private final byte[] frame;
    private final byte[] body;
    private final int offset;
    private final int size;

    /** 内置协议的正文是帧内连续区间。只复制整帧，返回正文时才按范围复制。 */
    public Response(byte[] frame, int offset, int size) {
        Objects.checkFromIndexSize(offset, size, frame.length);
        this.frame = frame.clone();
        this.body = this.frame;
        this.offset = offset;
        this.size = size;
        this.receivedAtNanos = System.nanoTime();
    }


    /** 队列按实际保存的两个数组计费，无需调用防御性复制接口。 */
    public long retainedBytes() { return (long) frame.length + (body == frame ? 0 : size); }
    private final long receivedAtNanos;
    // 只缓存 UTF-8 正文。volatile 让监听线程看见完整字符串，并发首次读取可能重复解码，
    // 由于 body 在构造时复制且不再修改，两个线程计算的结果相同，无需为此加互斥锁。
    private volatile String cachedText;

    /**
     * 构造函数，创建响应（使用当前时间戳）。
     *
     * @param frame 完整的原始帧数据，不能为空
     * @param body  业务数据体，不能为空
     */
    public Response(byte[] frame, byte[] body) {
        // ① 用单调时钟记录构造时刻，委托完整构造器保存两种字节视图，供同一 JVM 内计算时间差。
        this(frame, body, System.nanoTime());
    }

    /**
     * 构造函数，创建响应（指定时间戳）。
     *
     * @param frame           完整的原始帧数据，不能为空
     * @param body            业务数据体，不能为空
     * @param receivedAtNanos 接收到响应的时间戳（纳秒）
     */
    public Response(byte[] frame, byte[] body, long receivedAtNanos) {
        // ① 校验并复制完整帧，保留帧头、分隔符或校验位，后续读取复用原数组也不会改写本帧。
        this.frame = Objects.requireNonNull(frame).clone();
        // ② 独立复制协议解析出的正文，业务代码无需自行计算载荷起点和长度。
        this.body = Objects.requireNonNull(body).clone();
        this.size = this.body.length;
        this.offset = 0;
        // ③ 保存传入的接收时间，避免在每次查询时重新取时导致同一帧的时间变化。
        this.receivedAtNanos = receivedAtNanos;
    }

    /**
     * 获取原始帧数据（克隆副本）。
     * <p>
     * 帧数据包含完整的协议数据，如头部、分隔符、校验和等。
     *
     * @return 原始帧数据的克隆副本
     */
    public byte[] bytes() {
        // ① 返回完整帧副本，可用于检查协议边界，外部修改不会影响其他读取者。
        return frame.clone();
    }

    /**
     * 获取业务数据体（克隆副本）。
     * <p>
     * 数据体不包含协议相关字节，仅包含实际业务数据。
     *
     * @return 业务数据体的克隆副本
     */
    public byte[] body() {
        // ① 返回正文副本，业务方可自行解析二进制字段而不改变响应内部数据。
        return Arrays.copyOfRange(body, offset, offset + size);
    }

    /**
     * 获取帧数据长度。
     *
     * @return 原始帧长度（字节数）
     */
    public int length() {
        // ① 取完整帧的字节数，计算网络报文大小时会包含协议附加字段。
        return frame.length;
    }

    /**
     * 获取接收到响应的时间戳（纳秒）。
     * <p>
     * 时间戳使用 System.nanoTime() 生成，可以用于计算延迟。
     *
     * @return 接收到响应的时间戳
     */
    public long receivedAtNanos() {
        // ① 读取构造时保存的单调时钟值，适用于计算同一 JVM 内的时间间隔，不能直接当作日历时间。
        return receivedAtNanos;
    }

    /**
     * 获取响应文本（使用 UTF-8 编码）。
     *
     * <p>性能优化：使用 volatile 缓存避免重复解码。
     * 首次调用解码后缓存结果，后续调用直接返回缓存。</p>
     *
     * @return 响应文本
     */
    public String text() {
        // ① 将 volatile 缓存读到局部变量，命中时直接复用已解码字符串。
        String t = cachedText;
        // ② 缓存为空才执行解码。多个线程可能同时首次访问，正文不可变，因此重复计算的结果相同。
        if (t == null) {
            // ③ 按 UTF-8 解码正文，排除帧头、分隔符等协议附加内容。
            t = new String(body, offset, size, StandardCharsets.UTF_8);
            // ④ 通过 volatile 写入发布完整字符串，后续读取者无需再解码。
            cachedText = t;
        }
        // ⑤ 返回本次取得的字符串，避免为返回结果再读一次共享字段。
        return t;
    }

    /**
     * 获取响应文本（使用指定编码）。
     *
     * @param charset 字符编码，不能为空
     * @return 响应文本
     * @throws NullPointerException 如果 charset 为空
     */
    public String text(Charset charset) {
        // ① 校验指定字符集后从正文重新解码，避免其他编码的结果污染默认 UTF-8 缓存。
        return new String(body, offset, size, Objects.requireNonNull(charset));
    }

    /**
     * 返回响应的字符串表示（用于日志和调试）。
     *
     * @return 包含帧长度和数据体长度的字符串
     */
    @Override
    public String toString() {
        // ① 分别显示完整帧和正文长度，便于定位协议开销，同时避免直接输出响应内容。
        return "Response[length=" + frame.length + ", bodyLength=" + size + "]";
    }

    /**
     * 判断两个响应是否相等。
     * <p>
     * 比较基于帧数据和数据体内容。
     *
     * @param o 要比较的对象
     * @return 如果内容相同返回 true
     */
    @Override
    public boolean equals(Object o) {
        // ① 同时比较原始帧和正文内容。接收时间和文本缓存不参与判等，相同报文在不同时间仍可相等。
        return o instanceof Response r && Arrays.equals(frame, r.frame) && Arrays.equals(body, offset, offset + size, r.body, r.offset, r.offset + r.size);
    }

    /**
     * 返回响应的哈希码。
     *
     * @return 基于内容的哈希码
     */
    @Override
    public int hashCode() {
        // ① 组合两组字节的内容哈希，字段选择与 equals() 保持一致，延迟填充缓存不会改变哈希值。
        int hash = 1;
        for (int i = offset; i < offset + size; i++) hash = 31 * hash + body[i];
        return 31 * Arrays.hashCode(frame) + hash;
    }
}