package com.example.v2.protocol;

import com.example.v2.core.model.Response;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * 按长度字段切帧，编码和解码共用同一份布局。
 * <pre>
 * [固定前缀，可空][无符号长度字段][正文][可选的一字节 XOR]
 * 整帧字节数 = 前缀长度 + 字段宽度 + 字段值 + lengthAdjustment
 * </pre>
 * <p>默认格式沿用 AA、两字节大端正文长度、正文和 XOR。长度字段偏移等于固定前缀长度。
 * Response.bytes() 保留完整帧，Response.body() 自动排除帧头和校验位。</p>
 */
public final class LengthFieldProtocol implements Protocol {
    private static final byte[] DEFAULT_PREFIX = {(byte) 0xAA};
    private final Charset charset;
    private final int maxPayloadLength;
    private final byte[] prefix;
    private final ByteOrder order;
    private final int lengthFieldLength;
    private final int lengthAdjustment;
    private final int headerLength;
    private final int checksumBytes;

    /**
     * 建造者模式。先确定正文字符集和长度上限，再按设备说明书指定帧头、字节序和校验方式。
     * 未修改布局时与双参数构造器一致。构建器只用于装配，跨线程共享的是构建完成的协议。
     *
     * @param charset          命令和响应正文的字符集
     * @param maxPayloadLength 允许的最大正文字节数，非负，须与最终长度字段和调整量兼容
     */
    public static Builder builder(Charset charset, int maxPayloadLength) {
        return new Builder(charset, maxPayloadLength);
    }

    public static final class Builder {
        private final Charset charset;
        private final int maxPayloadLength;
        private byte[] prefix = DEFAULT_PREFIX;
        private ByteOrder order = ByteOrder.BIG_ENDIAN;
        private int lengthFieldLength = 2;
        private Integer lengthAdjustment;
        private boolean xorChecksum = true;

        /**
         * 保存创建长度字段协议所需的基础配置。
         *
         * @param charset          正文的文本编码
         * @param maxPayloadLength 协议可接收和发送的最大正文字节数，在构建时校验
         */
        private Builder(Charset charset, int maxPayloadLength) {
            // ① 保存必填配置，字段之间的范围约束统一交给协议构造器校验。
            this.charset = charset;
            this.maxPayloadLength = maxPayloadLength;
        }

        /**
         * 设置长度字段前的固定字节。传入空数组表示直接从长度字段开始。
         *
         * @param prefix 长度字段前的固定字节，按传入顺序复制。空数组表示没有固定前缀
         */
        public Builder prefix(byte... prefix) {
            // ① 立即复制，防止调用方在 build() 之前修改原数组。
            this.prefix = Objects.requireNonNull(prefix, "prefix").clone();
            return this;
        }

        /**
         * 一起指定无符号字段宽度与字节序，例如四字节小端。
         *
         * @param bytes 无符号长度字段宽度，支持 1、2、3、4 或 8 字节
         * @param order 长度字段使用的大端或小端字节序，收发共用
         */
        public Builder lengthField(int bytes, ByteOrder order) {
            // ① 编解码共用相同的宽度和字节序，避免读写采用不同布局。
            this.lengthFieldLength = bytes;
            this.order = order;
            return this;
        }

        /**
         * 显式指定调整量。字段表示整帧长度时，传入负的帧头长度。
         *
         * @param adjustment 计算整帧长度时加到字段结束偏移与字段值之和上的字节数，可为负数。显式传零会覆盖默认调整量
         */
        public Builder lengthAdjustment(int adjustment) {
            // ① 显式设置的零也有效，后续切换校验方式时仍保留调用方的选择。
            this.lengthAdjustment = adjustment;
            return this;
        }

        /**
         * 是否在帧尾写入并验证一字节 XOR。
         *
         * @param enabled 为 {@code true} 时追加并检查一个 XOR 字节，未显式指定调整量时将自动计入帧长
         */
        public Builder xorChecksum(boolean enabled) {
            // ① 先记录选择，在 build() 时统一计算默认调整量，避免配置顺序影响结果。
            this.xorChecksum = enabled;
            return this;
        }

        public LengthFieldProtocol build() {
            // ① 默认字段只统计正文长度，计算整帧时要加回字段没有统计的校验字节。
            int trailerBytes = xorChecksum ? 1 : 0;
            int adjustment = lengthAdjustment == null ? trailerBytes : lengthAdjustment;
            // ② 构造器统一校验并复制配置。复用构建器不会影响已生成的协议。
            return new LengthFieldProtocol(charset, maxPayloadLength, prefix, order,
                    lengthFieldLength, adjustment, xorChecksum);
        }
    }

    /**
     * 沿用原仪器格式。长度字段只统计正文，计算整帧时另加一个校验字节。
     *
     * @param charset          命令和响应正文的字符集，不影响长度字段的字节序
     * @param maxPayloadLength 正文长度上限，范围为 0 至 65535 字节，不含帧头和校验位
     */
    public LengthFieldProtocol(Charset charset, int maxPayloadLength) {
        this(charset, maxPayloadLength, DEFAULT_PREFIX, ByteOrder.BIG_ENDIAN, 2, 1, true);
    }

    /**
     * @param charset 正文的文本编码
     * @param maxPayloadLength 正文长度上限，单位为字节
     * @param prefix 长度字段前的固定字节。空数组表示帧从长度字段开始
     * @param order 长度字段的字节序
     * @param lengthFieldLength 无符号长度字段宽度，支持 1、2、3、4、8 字节
     * @param lengthAdjustment 字段结束位置加上字段值后，到整帧末尾还需补偿的字节数。
     *                         若字段表示整帧长度，则取负的帧头长度
     * @param xorChecksum 是否在帧尾附加并验证一字节异或校验
     */
    public LengthFieldProtocol(Charset charset, int maxPayloadLength, byte[] prefix, ByteOrder order,
                               int lengthFieldLength, int lengthAdjustment, boolean xorChecksum) {
        // ① 复制固定前缀。编码器和各会话的解码器共享配置，调用方修改原数组不会改变帧布局。
        this.charset = Objects.requireNonNull(charset, "charset");
        this.prefix = Objects.requireNonNull(prefix, "prefix").clone();
        this.order = Objects.requireNonNull(order, "order");
        if ((lengthFieldLength < 1 || lengthFieldLength > 4) && lengthFieldLength != 8) {
            throw new IllegalArgumentException("lengthFieldLength must be 1, 2, 3, 4 or 8");
        }
        // ② 使用 long 验证整帧容量和字段范围。8 字节字段的可用帧长仍受 Java 数组大小限制。
        this.lengthFieldLength = lengthFieldLength;
        this.lengthAdjustment = lengthAdjustment;
        checksumBytes = xorChecksum ? 1 : 0;
        long overhead = (long) prefix.length + lengthFieldLength + checksumBytes;
        long largest = lengthFieldLength == 8 ? Long.MAX_VALUE : (1L << (8 * lengthFieldLength)) - 1;
        long maxEncoded = (long) maxPayloadLength + checksumBytes - lengthAdjustment;
        if (maxPayloadLength < 0 || overhead + maxPayloadLength > Integer.MAX_VALUE
                || maxEncoded < 0 || maxEncoded > largest) {
            throw new IllegalArgumentException("payload limit incompatible with length field");
        }
        // ③ 字段紧跟固定前缀，正文紧跟字段。读写双方从同一偏移计算帧边界。
        this.maxPayloadLength = maxPayloadLength;
        headerLength = prefix.length + lengthFieldLength;
    }

    /**
     * 创建使用默认参数的长度字段协议。
     *
     * @param charset 字符编码
     * @return 新的 LengthFieldProtocol 实例
     */
    public static LengthFieldProtocol defaults(Charset charset) {
        // ① 采用两字节长度字段能表达的最大载荷，空载荷也允许编码成帧。
        return new LengthFieldProtocol(charset, 65535);
    }

    /**
     * 获取协议使用的字符编码。
     *
     * @return 字符编码
     */
    @Override
    public Charset charset() {
        // ① 将载荷的文本编码交给客户端，保证字符串命令和响应匹配使用同一字符集。
        return charset;
    }

    /**
     * 创建编码器（使用 ByteBuffer 避免显式数组拷贝）。
     */
    @Override
    public ProtocolEncoder newEncoder() {
        // ① 返回编码策略，每次调用时才为当前命令组装独立的帧。
        return command -> {
            // ② 从命令取得载荷副本，后面写入的是实际字节数，多字节字符可能占多个字节。
            byte[] payload = command.bytes();
            // ③ 反推需要写入的长度值。若字段只表示正文，调整量正好抵消尾部校验长度。
            long value = (long) payload.length + checksumBytes - lengthAdjustment;
            if (payload.length > maxPayloadLength || value < 0) {
                throw new ProtocolException("payload length incompatible with frame: " + payload.length);
            }
            // ④ 一次分配整帧空间，先写固定前缀。空前缀时长度字段从下标零开始。
            byte[] out = new byte[headerLength + payload.length + checksumBytes];
            System.arraycopy(prefix, 0, out, 0, prefix.length);
            // ⑤ 逐字节写入，兼容三字节长度。大端从高位开始，小端从低位开始。
            for (int i = 0; i < lengthFieldLength; i++) {
                int shift = order == ByteOrder.BIG_ENDIAN ? lengthFieldLength - 1 - i : i;
                out[prefix.length + i] = (byte) (value >>> (8 * shift));
            }
            // ⑥ 正文后只在协议明确要求时补 XOR，校验覆盖前缀、长度和正文。
            System.arraycopy(payload, 0, out, headerLength, payload.length);
            if (checksumBytes != 0) out[out.length - 1] = checksum(out, 0, out.length - 1);
            return out;
        };
    }

    /**
     * 创建解码器。
     *
     * @return 新的解码器实例
     */
    @Override
    public ProtocolDecoder newDecoder() {
        // ① 每次创建独立的解码器和缓存，确保不同连接上的残留字节不会互相拼接。
        return new Decoder();
    }

    /**
     * 计算 XOR 校验和。
     *
     * @param b   字节数组
     * @param off 起始偏移
     * @param len 长度
     * @return 校验和
     */
    static byte checksum(byte[] b, int off, int len) {
        // ① 异或从零开始，空区间的结果也为零。
        byte x = 0;
        // ② 从 off 起只遍历指定长度，调用方传入的范围不包括帧尾校验字节。
        for (int i = off; i < off + len; i++) {
            // ③ 逐字节累积异或值，编码和解码使用相同算法与覆盖范围。
            x ^= b[i];
        }
        // ④ 返回一个字节的校验结果，供发送方填入帧尾或接收方与帧尾比较。
        return x;
    }

    /**
     * ByteBuffer 使用范式说明
     *
     * <p>本解码器用 ByteBuffer 顺序追加字节。compact() 把未读尾部前移，再从尾部末端继续写入。</p>
     *
     * <h2>核心概念</h2>
     * <ul>
     *   <li><b>position</b>：当前读写位置，指向下一个要读取/写入的字节</li>
     *   <li><b>limit</b>：结束位置，标记有效数据的边界</li>
     *   <li><b>capacity</b>：缓冲区总容量</li>
     * </ul>
     *
     * <h2>两种工作模式</h2>
     * <ol>
     *   <li><b>写模式</b>：写操作后 position 移动，limit = capacity
     *     <pre>[已写入数据][待写入区域]
     *           ^        ^
     *       position   capacity=limit</pre>
     *   </li>
     *   <li><b>读模式</b>：flip() 后 limit = 原 position，position = 0
     *     <pre>[已读][待读数据][未使用]
     *           ^     ^        ^
     *         pos   limit   capacity</pre>
     *   </li>
     * </ol>
     *
     * <h2>关键方法</h2>
     * <table>
     *   <caption>ByteBuffer 常用操作与读写位置变化</caption>
     *   <tr><th>方法</th><th>功能</th><th>状态变化</th></tr>
     *   <tr><td>flip()</td><td>切换写模式→读模式</td><td>limit=position, position=0</td></tr>
     *   <tr><td>compact()</td><td>压缩已读数据，保留未读数据</td><td>未读数据前移，position=remaining, limit=capacity</td></tr>
     *   <tr><td>clear()</td><td>重置缓冲区</td><td>position=0, limit=capacity（不清空数据）</td></tr>
     *   <tr><td>mark()/reset()</td><td>标记/恢复位置</td><td>保存当前 position，需要时可恢复</td></tr>
     *   <tr><td>remaining()</td><td>获取剩余可读字节数</td><td>返回 limit - position</td></tr>
     *   <tr><td>hasRemaining()</td><td>判断是否有数据可读</td><td>返回 position &lt; limit</td></tr>
     *   <tr><td>get()</td><td>读取下一字节</td><td>position += 1</td></tr>
     *   <tr><td>get(int i)</td><td>读取指定位置字节</td><td>position 不变</td></tr>
     * </table>
     *
     * <h2>本解码器工作流程</h2>
     * <pre>
     * 1. put(data) 后：position=旧尾部长度 + 新数据长度, limit=capacity（写模式）
     * 2. flip() 后：position=0, limit=本轮有效字节数（读模式）
     * 3. 处理完一批完整帧并执行 compact() 后：未处理数据前移, position=未处理数据长度（写模式）
     * </pre>
     *
     * @see ByteBuffer
     */
    private final class Decoder implements ProtocolDecoder {
        // 每个会话独占写缓冲区，decode 和 reset 通过同一个解码器监视器保护游标。
        private ByteBuffer buffer = ByteBuffer.allocate(1024);
        private boolean discardedPrefix;
        // compact 后仍落在已判坏范围内的字节数，供下一次 read 识别重叠帧头。
        private int overlapBytes;

        /**
         * 根据长度字段提取完整帧并保留不完整的尾部。
         *
         * @param data   本次读取的原始字节数组，允许只传其中一段
         * @param offset 有效数据的起始下标，从零开始，包含该位置
         * @param length 从起点开始的有效字节数，非负且不能超出数组剩余范围
         */
        @Override
        public synchronized List<Response> decode(byte[] data, int offset, int length) {
            // ① 在解码器锁内先校验输入范围，非法偏移或长度不能改变已缓存的半帧。reset() 也使用这把锁。
            Objects.checkFromIndexSize(offset, length, data.length);
            // ② 保留旧尾部长度，供重新同步时判断第一条有效帧是否真的接续了上个批次。
            discardedPrefix = false;
            if (length == 0) return List.of();
            int previous = buffer.position();

            // ③ 在写模式下追加本次有效区间，随后只 flip 一次，避免每处理一帧就移动剩余全部字节。
            ensureCapacity(length);
            buffer.put(data, offset, length);
            buffer.flip();
            List<Response> out = new ArrayList<>();
            int rejectedEnd = overlapBytes;
            int candidate = -1;
            while (buffer.hasRemaining()) {
                // 若坏帧的声明边界紧跟下一帧头，优先保留它，避免把帧头当成内部伪帧的校验位。
                if (buffer.position() < rejectedEnd && rejectedEnd < buffer.limit()) {
                    int size = Math.min(prefix.length, buffer.limit() - rejectedEnd);
                    if (Arrays.equals(prefix, 0, size, buffer.array(), rejectedEnd, rejectedEnd + size)) {
                        // 多字节前缀只到一部分时，等下次读取确认，避免误丢仍可能有效的重叠帧。
                        if (size < prefix.length) break;
                        buffer.position(rejectedEnd);
                    }
                }
                // ④ 固定前缀可以跨多次读取。只要已到达的部分全部相同，就保留候选帧头。
                int start = buffer.position();
                int available = Math.min(prefix.length, buffer.remaining());
                if (!Arrays.equals(prefix, 0, available, buffer.array(), start, start + available)) {
                    buffer.get();
                    continue;
                }
                if (buffer.remaining() < headerLength) break;

                // ⑤ 从高位向低位拼接无符号字段。用绝对下标预读，半帧返回时 position 仍在帧头。
                long value = 0;
                for (int i = 0; i < lengthFieldLength; i++) {
                    int index = order == ByteOrder.BIG_ENDIAN ? i : lengthFieldLength - 1 - i;
                    value = (value << 8) | Byte.toUnsignedLong(buffer.get(start + prefix.length + index));
                }

                // ⑥ 加减调整量前先排除异常大值，避免八字节输入导致 long 回绕。
                long maxEncoded = (long) maxPayloadLength + checksumBytes - lengthAdjustment;
                if (value < 0 || value > maxEncoded || value + lengthAdjustment < checksumBytes) {
                    // 没有固定前缀就无法可靠地重新定位，直接报告错误，由客户端结束该会话。
                    if (prefix.length == 0) {
                        reset();
                        throw new ProtocolException("invalid length field: " + Long.toUnsignedString(value));
                    }
                    buffer.get();
                    continue;
                }
                int payloadLen = (int) (value + lengthAdjustment - checksumBytes);
                int total = headerLength + payloadLen + checksumBytes;
                if (buffer.remaining() < total) {
                    if (start >= rejectedEnd) break;
                    // 错误长度可能覆盖了真帧头。保留最早的重叠候选，但不能让伪长度阻塞后面的完整帧。
                    if (candidate < 0) candidate = start;
                    buffer.get();
                    continue;
                }
                if (start + total <= rejectedEnd) {
                    buffer.get();
                    continue;
                }

                // ⑦ 整帧到齐后才验证可选校验位。带前缀时仅跳过一个字节，避免错过重叠帧头。
                if (checksumBytes != 0 && checksum(buffer.array(), start, total - 1) != buffer.get(start + total - 1)) {
                    if (prefix.length == 0) {
                        reset();
                        throw new ProtocolException("checksum mismatch");
                    }
                    if (start >= rejectedEnd) {
                        rejectedEnd = start + total;
                        candidate = -1;
                    }
                    buffer.get();
                    continue;
                }
                // ⑧ 原始帧和正文同时交付，保留帧头便于排查，匹配器无需自行扣减长度字段。
                byte[] frame = new byte[total];
                buffer.get(frame);
                byte[] body = new byte[payloadLen];
                System.arraycopy(frame, headerLength, body, 0, payloadLen);
                if (out.isEmpty()) discardedPrefix = previous > 0 && start >= previous;
                out.add(new Response(frame, body));
                candidate = -1;
            }
            // ⑨ 本批只前移一次未完成的尾部，恢复写模式。合法半帧最多比最大完整帧少一字节。
            if (candidate >= 0) buffer.position(candidate);
            if (out.isEmpty()) discardedPrefix = previous > 0 && buffer.position() >= previous;
            overlapBytes = Math.max(0, rejectedEnd - buffer.position());
            buffer.compact();
            return out;
        }

        @Override
        public synchronized boolean discardedPartialFrame() {
            // 旧帧校验失败且已跳到新批次时，不能把新找出的有效应答仍归给旧请求。
            return discardedPrefix;
        }

        /**
         * 确保缓冲区有足够的剩余空间写入新数据。
         *
         * @param additionalLength 本次准备追加的字节数，不含已经缓存在写缓冲区中的半帧
         */
        private void ensureCapacity(int additionalLength) {
            // ① 在写模式下检查剩余可写空间。能放下整批数据就直接复用原缓冲区。
            if (buffer.remaining() < additionalLength) {
                // ② 计算最低容量时要加上已有半帧占用的字节，不能只看新到达的数据量。
                int requiredSize = buffer.position() + additionalLength;
                // ③ 通常按两倍扩容以减少重复复制，若单次输入更大则直接满足本次需求。
                int newCapacity = Math.max(buffer.capacity() * 2, requiredSize);
                // ④ 创建新的堆缓冲区，后续校验仍能通过 array() 访问底层数组。
                ByteBuffer newBuf = ByteBuffer.allocate(newCapacity);
                // ⑤ 将旧缓冲区切到读模式，使复制范围只覆盖已保留的有效数据。
                buffer.flip();
                // ⑥ 从旧缓冲区读出全部有效字节，新缓冲区仍在写模式，位置正好指向追加处。
                newBuf.put(buffer);
                // ⑦ 复制完成后再替换引用，调用方可紧接已有数据执行 put()。
                buffer = newBuf;
            }
        }

        @Override
        public synchronized void reset() {
            // ① 与 decode() 互斥地重置读写边界，丢弃半帧并复用已分配空间，不逐字节擦除底层数组。
            buffer.clear();
            overlapBytes = 0;
            discardedPrefix = false;
        }

        @Override
        public synchronized boolean hasPartialFrame() {
            // decode 返回时缓冲区只包含尚未消费的尾部，与 reset 使用同一把锁。
            return buffer.position() > 0;
        }
    }
}
