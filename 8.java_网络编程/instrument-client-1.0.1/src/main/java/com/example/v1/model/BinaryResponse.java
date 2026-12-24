package com.example.v1.model;

import java.nio.charset.Charset;
import java.util.Objects;

/**
 * 二进制协议的响应，同时用于保存尚未匹配成功的原始字节。
 *
 * <p>完整应答的 {@link #bytes()} 返回完整帧（含 STX + LEN + PAYLOAD + XOR），
 * {@link #body()} 返回去掉 STX + LEN + XOR 后的 payload 字节。
 * 部分结果的两个方法都返回已保留的原始字节。
 */
public final class BinaryResponse implements Response {
    private final byte[] bytes;
    private final String text;
    private final byte[] body;
    private final long receivedAtNanos = System.nanoTime();
    private final boolean partial;
    private final boolean truncated;

    /**
     * 构造二进制响应。
     *
     * @param frame   完整帧字节（含 STX + LEN + PAYLOAD + XOR）
     * @param charset 用于把帧字节解码为文本表示
     * @param body    业务载荷字节（已去掉 STX + LEN + XOR）
     */
    public BinaryResponse(byte[] frame, Charset charset, byte[] body) {
        this.bytes = Objects.requireNonNull(frame, "frame").clone();
        this.body = Objects.requireNonNull(body, "body").clone();
        this.text = new String(this.body, Objects.requireNonNull(charset, "charset"));
        this.partial = false;
        this.truncated = false;
    }

    /**
     * 超时快照只保留原始数据，不尝试剥离帧头、终止符或校验字段。
     *
     * @param received  按接收顺序保留的原始字节，可同时包含完整帧和末尾半帧，构造时复制
     * @param charset   将快照解释为文本时使用的字符集
     * @param truncated 为 {@code true} 表示因容量限制只保留了部分原始字节
     */
    public BinaryResponse(byte[] received, Charset charset, boolean truncated) {
        this.bytes = received.clone();
        this.body = this.bytes;
        this.text = new String(this.bytes, charset);
        this.partial = true;
        this.truncated = truncated;
    }

    @Override
    public boolean isPartial() {
        return partial;
    }

    @Override
    public boolean isTruncated() {
        return truncated;
    }

    @Override
    public byte[] bytes() {
        return bytes.clone();
    }

    @Override
    public int frameLength() {
        return bytes.length;
    }

    @Override
    public String text() {
        return text;
    }

    @Override
    public byte[] body() {
        return body.clone();
    }

    @Override
    public long receivedAtNanos() {
        return receivedAtNanos;
    }

    @Override
    public String toString() {
        return "BinaryResponse{bytes=%d, partial=%b, truncated=%b}".formatted(bytes.length, partial, truncated);
    }
}
