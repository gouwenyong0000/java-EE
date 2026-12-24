package com.example.v2.protocol;

import com.example.v2.core.model.Response;

import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 长度字段协议实现，使用固定头部格式来标识帧边界。
 *
 * <p>协议格式：</p>
 * <pre>
 * [STX][长度高字节][长度低字节][数据...][校验和]
 *   1        1          1        N         1
 * </pre>
 *
 * <ul>
 *   <li>STX: 起始标记，固定为 0xAA</li>
 *   <li>长度: 16 位无符号整数，表示数据部分的长度</li>
 *   <li>数据: 实际的命令或响应数据</li>
 *   <li>校验和: 从 STX 到数据最后一字节的 XOR 校验和</li>
 * </ul>
 *
 * @see Protocol
 * @see ProtocolEncoder
 * @see ProtocolDecoder
 */
public final class LengthFieldProtocol implements Protocol {

    /**
     * STX 起始标记魔数常量
     */
    private static final byte STX = (byte) 0xAA;

    /**
     * 帧头长度：STX(1) + 长度字段(2) + 校验和(1)
     */
    private static final int FRAME_OVERHEAD = 4;

    private final Charset charset;
    private final int maxPayloadLength;

    /**
     * 构造函数。
     *
     * @param charset          字符编码
     * @param maxPayloadLength 最大数据载荷长度（0-65535）
     * @throws IllegalArgumentException 如果参数无效
     */
    public LengthFieldProtocol(Charset charset, int maxPayloadLength) {
        // ① 保存文本载荷使用的字符集，二进制帧的长度和校验仍按字节计算。
        this.charset = Objects.requireNonNull(charset);
        // ② 长度字段只有两个字节，按无符号数解释可表示 0 到 65535。超出此范围无法写入帧头。
        if (maxPayloadLength < 0 || maxPayloadLength > 65535) {
            throw new IllegalArgumentException();
        }
        // ③ 保存收发双方共用的载荷上限，帧头和校验字节另计。
        this.maxPayloadLength = maxPayloadLength;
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
            // ③ 先检查载荷上限，避免写入 short 时丢失高位导致接收端误判帧长。
            if (payload.length > maxPayloadLength) {
                throw new ProtocolException("payload too large: " + payload.length);
            }

            // ④ 总长度包含起始标记 1 字节、长度 2 字节、载荷和校验 1 字节。
            int totalLen = payload.length + FRAME_OVERHEAD;
            // ⑤ 按整帧大小分配堆缓冲区，默认采用大端字节序，最后一字节留给校验值。
            ByteBuffer buf = ByteBuffer.allocate(totalLen);
            // ⑥ 先写入固定起始标记 0xAA，解码器从这里定位候选帧。
            buf.put(STX);
            // ⑦ 按高字节在前的顺序写入长度。强转保留低 16 位，读取时再按无符号数还原。
            buf.putShort((short) payload.length);
            // ⑧ 紧接长度字段写入载荷，空载荷不会推进写位置。
            buf.put(payload);
            // ⑨ 直接取得本次分配的底层数组，此时帧头和载荷都已就位。
            byte[] out = buf.array();
            // ⑩ 对除末尾校验位外的所有字节做异或，将结果写入预留位置。
            out[totalLen - 1] = checksum(out, 0, totalLen - 1);
            // ⑪ 返回完整帧，传输层可直接写出，无需再补长度或校验字节。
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
        return new Decoder(maxPayloadLength);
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
     * 3. 处理完一帧后 compact() 后：未处理数据前移, position=未处理数据长度（写模式）
     * </pre>
     *
     * @see ByteBuffer
     */
    private static final class Decoder implements ProtocolDecoder {

        private final int maxPayloadBytes;
        // 每条连接的解码器独占此缓冲区。decode 和 reset 都在解码器监视器内修改 position 与 limit。
        private ByteBuffer buffer = ByteBuffer.allocate(1024);

        Decoder(int maxPayloadBytes) {
            // ① 保存载荷上限。解析长度字段时先用它筛除异常帧头，避免一直等待明显超限的载荷。
            this.maxPayloadBytes = maxPayloadBytes;
        }

        /**
         * 解码数据，提取完整的响应帧。
         *
         * <p>处理网络粘包、拆包问题。协议格式：[STX][长度(2字节)][数据][校验和]</p>
         *
         * @param data   字节数组
         * @param offset 数据起始偏移
         * @param length 数据长度
         * @return 解析出的响应列表
         */
        @Override
        public synchronized List<Response> decode(byte[] data, int offset, int length) {
            // ① 在解码器锁内先校验输入范围，非法偏移或长度不能改变已缓存的半帧。reset() 也使用这把锁。
            Objects.checkFromIndexSize(offset, length, data.length);
            // ② 空输入没有新字节可拼接，直接返回空列表，保留上次未读的数据。
            if (length == 0) {
                return List.of();
            }

            // ③ 当前处于写模式，position 等于已保留的字节数。先确认剩余空间能容纳整批新数据。
            ensureCapacity(length);
            // ④ 从已有半帧末尾继续追加本次有效区间，接收线程之后可以安全复用读取数组。
            buffer.put(data, offset, length);

            // ⑤ 单独收集这一批得到的完整帧，同一次读取可能包含多个应答。
            List<Response> out = new ArrayList<>();

            while (true) {
                // ⑥ 每轮从写模式切回读模式。flip() 将 limit 设为有效字节数，让 position 回到零。
                buffer.flip();

                // ⑦ 即使载荷为空也至少需要四字节。不足时用 compact() 保留全部未读字节，等下次追加。
                if (buffer.remaining() < FRAME_OVERHEAD) {
                    buffer.compact();
                    break;
                }

                // ⑧ 在当前可读区间寻找 0xAA。搜索会恢复原 position，返回值是距当前位置的偏移量。
                int stxIndexOffSet = indexOfStx();
                // ⑨ 找不到起始标记时，本批没有可保留的帧头。clear() 恢复写模式，旧内容不再参与解析。
                if (stxIndexOffSet < 0) {
                    // 无有效帧，清空缓冲区
                    buffer.clear();
                    break;
                }

                // ⑩ 起始标记前有噪声时，只跳过这段前缀。将标记及后续字节前移，再用 flip() 重新进入读模式。
                if (stxIndexOffSet > 0) {
                    buffer.position(buffer.position() + stxIndexOffSet);
                    buffer.compact();
                    buffer.flip();

                    // ⑪ 去掉噪声后有效长度可能不足四字节，必须再次检查，保留残缺帧头供下次拼接。
                    if (buffer.remaining() < FRAME_OVERHEAD) {
                        buffer.compact();
                        break;
                    }
                }

                // ⑫ 在帧头做标记，后面只预读长度，暂时不消费这条候选帧。
                buffer.mark();
                buffer.get(); // 跳过 STX 字节
                // ⑬ getShort() 会把最高位解释为符号位，用掩码还原无符号长度，例如 0xFFFF 表示 65535。
                int payloadLen = buffer.getShort() & 0xFFFF;
                // ⑭ 恢复到帧头，使后续的整帧长度判断、校验和半帧保留都从起始标记算起。
                buffer.reset();

                // ⑮ 声明长度超过配置上限时，只跳过当前标记，再把剩余字节移到前面继续搜索。
                // 不能按不可信的长度跳过整段，否则可能越过后面真正的帧头。
                if (payloadLen > maxPayloadBytes) {
                    buffer.position(buffer.position() + 1);
                    buffer.compact();
                    continue;
                }

                // ⑯ 将固定开销加回载荷长度，得到含起始标记和校验位的总字节数。
                int total = FRAME_OVERHEAD + payloadLen;
                // ⑰ 合法帧尚未收齐时，从步骤⑭恢复的帧头开始保留全部数据，退出循环等待下一次读取。
                if (buffer.remaining() < total) {
                    // 数据不完整（拆包），等待更多数据
                    buffer.compact();
                    break;
                }

                // ⑱ 从当前帧头计算期望校验值，范围只覆盖本帧头部和载荷，不能把下一帧算进去。
                byte expected = checksum(buffer.array(), buffer.position(), total - 1);
                // ⑲ 按绝对下标读取帧尾实际校验值，不移动 position，便于按校验结果选择消费范围。
                byte actual = buffer.get(buffer.position() + total - 1);
                // ⑳ 校验不符时仅丢弃当前起始标记。compact() 后下一轮至少前进一个字节，避免反复校验同一坏帧。
                if (expected != actual) {
                    // 校验失败，丢弃 STX 后重同步
                    buffer.position(buffer.position() + 1);
                    buffer.compact();
                    continue;
                }

                // ㉑ 校验通过才复制并消费完整帧，get(frame) 将位置推进到下一帧或尾部半帧的开头。
                byte[] frame = new byte[total];
                buffer.get(frame);
                // ㉒ 单独分配正文数组，从下标 3 开始复制载荷，排除起始标记、长度字段和末尾校验字节。
                byte[] body = new byte[payloadLen];
                System.arraycopy(frame, 3, body, 0, payloadLen);
                // ㉓ 按到达顺序保存原帧和正文，调用方既能检查线上的字节，也能直接匹配载荷。
                out.add(new Response(frame, body));

                // ㉔ 只前移尚未消费的尾部。比如 A 完整、B 只有一半，取走 A 后保留 B，
                // 下一轮 flip() 再检查 B，若 B 也完整就继续解出，无需等待另一次 read()。
                buffer.compact();
            }

            // ㉕ 退出循环时已回到写模式，position 就是残留字节数。只对残留量做上限检查，不能限制整批粘包长度。
            if (buffer.position() > maxPayloadBytes + FRAME_OVERHEAD) {
                throw new ProtocolException("binary buffer exceeds configured maximum");
            }

            // ㉖ 返回本批所有通过校验的帧，剩余半帧留在当前解码器中。
            return out;
        }

        /**
         * 查找 STX 标记的位置（相对于当前 position）。
         */
        private int indexOfStx() {
            // ① 记下搜索起点，后面既要计算相对偏移，也要恢复调用方的读位置。
            int originalPos = buffer.position();
            // ② 只在 position 到 limit 之间逐字节查找，避免读到缓冲区未使用的部分。
            while (buffer.hasRemaining()) {
                // ③ 相对 get() 读完会推进一位，命中时先减一得到标记实际下标，再扣除搜索起点。
                if (buffer.get() == STX) {
                    int found = buffer.position() - 1 - originalPos;
                    // ④ 命中后恢复原位置，只报告偏移量，把跳过多少字节的决定留给 decode()。
                    buffer.position(originalPos);
                    return found;
                }
            }
            // ⑤ 未命中也恢复读位置，返回负值明确区分未找到与恰好在起点找到。
            buffer.position(originalPos);
            return -1;
        }

        /**
         * 确保缓冲区有足够的剩余空间写入新数据。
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
        }
    }
}