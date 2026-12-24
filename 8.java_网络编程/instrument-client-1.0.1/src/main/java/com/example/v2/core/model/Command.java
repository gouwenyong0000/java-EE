package com.example.v2.core.model;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;

/**
 * 命令类，表示要发送给仪器的命令数据。
 * <p>
 * Command 是不可变对象，内部存储命令的字节数据。
 * 提供了多种创建方式：从字节数组、字符串等。
 *
 * <p>设计要点：</p>
 * <ul>
 *   <li>不可变性：创建后内容不可修改，保证线程安全</li>
 *   <li>字节存储：内部使用 byte[] 存储，适应各种协议</li>
 *   <li>克隆保护：返回的字节数组都是克隆副本，防止外部修改影响内部状态</li>
 * </ul>
 *
 * <p>使用示例：</p>
 * <pre>{@code
 * // 从字符串创建（使用 UTF-8 编码）
 * Command cmd1 = Command.text("GET_DATA");
 *
 * // 从字符串创建（使用指定编码）
 * Command cmd2 = Command.text("GET_DATA", StandardCharsets.UTF_8);
 *
 * // 从字节数组创建
 * Command cmd3 = Command.of(new byte[]{0x01, 0x02, 0x03});
 *
 * // 获取命令内容
 * byte[] bytes = cmd.bytes();
 * String text = new String(cmd1.bytes(), StandardCharsets.UTF_8);
 * }</pre>
 *
 * @see Response
 * @see com.example.v2.protocol.Protocol
 */
public final class Command {

    private final byte[] payload;

    /**
     * 私有构造函数，从字节数组创建命令。
     *
     * @param payload 命令数据，会被克隆存储
     */
    private Command(byte[] payload) {
        // ① 构造时复制正文，避免调用方在命令排队期间修改原数组，导致实际写出内容发生变化。
        this.payload = payload.clone();
    }

    /**
     * 从字节数组创建命令。
     *
     * @param payload 命令数据，不能为空
     * @return 创建的 Command 实例
     * @throws NullPointerException 如果 payload 为空
     */
    public static Command of(byte[] payload) {
        // ① 显式拒绝空引用，长度为零的字节数组仍可表示空正文。
        Objects.requireNonNull(payload, "payload");
        // ② 统一交给私有构造器复制，二进制载荷无需经过字符串转换。
        return new Command(payload);
    }

    /**
     * 从字符串创建命令（使用 UTF-8 编码）。
     *
     * @param text 命令文本，不能为空
     * @return 创建的 Command 实例
     * @throws NullPointerException 如果 text 为空
     */
    public static Command text(String text) {
        // ① 省略编码参数时统一使用 UTF-8，避免受本机默认字符集影响。
        return text(text, StandardCharsets.UTF_8);
    }

    /**
     * 从字符串创建命令（使用指定编码）。
     *
     * @param text    命令文本，不能为空
     * @param charset 字符编码，不能为空
     * @return 创建的 Command 实例
     * @throws NullPointerException 如果 text 或 charset 为空
     */
    public static Command text(String text, Charset charset) {
        // ① 在编码前检查文本引用，允许空字符串按协议表达空命令。
        Objects.requireNonNull(text, "text");
        // ② 确认调用方指定了可用的字符集，应与目标仪器约定一致。
        Objects.requireNonNull(charset, "charset");
        // ③ 将文本转换成命令正文。帧头、分隔符和校验字节由协议编码器随后添加。
        return new Command(text.getBytes(charset));
    }

    /**
     * 获取命令的字节数据（克隆副本）。
     *
     * @return 命令数据的克隆副本
     */
    public byte[] bytes() {
        // ① 每次返回正文副本，调用者即使改写数组也不会污染后续发送或改变对象哈希值。
        return payload.clone();
    }

    /**
     * 获取命令的字节长度。
     *
     * @return 命令数据长度
     */
    public int length() {
        // ① 返回编码后的正文字节数，中文等多字节字符的个数可能与该值不同。
        return payload.length;
    }

    /**
     * 返回命令的字符串表示（用于日志和调试）。
     *
     * @return 包含命令长度信息的字符串
     */
    @Override
    public String toString() {
        // ① 只输出正文长度，便于日志排查命令大小，同时避免暴露具体载荷。
        return "Command[length=" + payload.length + "]";
    }

    /**
     * 判断两个命令是否相等。
     * <p>
     * 比较基于命令的字节内容。
     *
     * @param o 要比较的对象
     * @return 如果内容相同返回 true
     */
    @Override
    public boolean equals(Object o) {
        // ① 先判断对象类型，再逐字节比较内容，让独立创建但载荷相同的命令可以判等。
        return o instanceof Command c && Arrays.equals(payload, c.payload);
    }

    /**
     * 返回命令的哈希码。
     *
     * @return 基于内容的哈希码
     */
    @Override
    public int hashCode() {
        // ① 按与 equals() 相同的字节内容计算哈希值，保证等值命令在哈希集合中的行为一致。
        return Arrays.hashCode(payload);
    }
}