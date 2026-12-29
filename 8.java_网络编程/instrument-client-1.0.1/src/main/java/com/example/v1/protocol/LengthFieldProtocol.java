package com.example.v1.protocol;

import com.example.v1.model.BinaryResponse;
import com.example.v1.model.Command;
import com.example.v1.model.Response;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * 固定头 + 长度字段 + XOR 校验的二进制帧协议。
 *
 * <h2>帧格式（大端字节序 / Big-Endian）</h2>
 *
 * <pre>
 *   ┌──────┬──────────────┬─────────────────┬───────┐
 *   │ STX  │ LEN_H + LEN_L │ PAYLOAD         │ XOR  │
 *   │ 1byte│   2 bytes     │   LEN bytes     │ 1byte │
 *   │ 0xAA │ 高字节 + 低字节│                 │       │
 *   └──────┴──────────────┴─────────────────┴───────┘
 *     │         │                │                 │
 *     │         │                │                 └─ 对帧头、长度和正文逐字节异或
 *     │         │                └─ 有效载荷（仪器命令或响应）
 *     │         └─ 无符号 16 位，标识 PAYLOAD 字节数（0 ~ 65535）
 *     └─ 帧起始标记（Magic Byte），帮助解码端快速定位帧头
 * </pre>
 *
 * <h2>粘包 / 拆包处理</h2>
 *
 * <p>TCP 是流式协议，不保证一次 read 拿到恰好完整一帧。解码时先把所有新字节累计到内部 buffer，再从中逐帧提取。最后把未消费的残余字节（半截帧）留在 buffer 里等下一次。
 *
 * <h2>校验失败重同步（Resync）</h2>
 *
 * <p>异或校验失败后，优先从声明的帧尾继续。若帧尾与下一帧头不对齐，逐字节寻找 STX。
 * 暂存可能跨越坏帧末尾的重叠帧头。正常半帧仍从原帧头保留，等待下一次读取。
 *
 * <h2>线程安全</h2>
 *
 * <p>解码和缓存访问使用相同的锁。编码仅使用局部变量，可以与解码并行。
 */
public final class LengthFieldProtocol implements Protocol {
    /**
     * 帧起始标记（Magic Byte），帮助解码端快速定位一帧的开始位置。
     */
    private static final byte STX = (byte) 0xAA;

    /**
     * payload 最大允许字节数（64KB）。防止恶意客户端声称超大 payload 导致 buffer 无限等待。
     */
    private static final int MAX_PAYLOAD_LEN = 65535;

    /**
     * PAYLOAD 的字符集，用于把字节解码成 {@link Response#text()} 可读文本。
     */
    private final Charset charset;

    /**
     * 跨包缓存：TCP 是流式的，一次 decode 可能只拿到半帧或多帧粘在一起。 每次 decode 先把新字节追加进来，解析完完整帧后把残余写回。
     */
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

    // 只记录本次解码开头的旧半帧是否失效。后面的坏帧不改变已经解出的首帧归属。
    private boolean discardedPartialFrame;
    // 缓存开头有多少字节落在上一次校验失败的范围内。长度损坏时，真帧头可能与坏帧重叠。
    private int overlapBytes;

    public LengthFieldProtocol() {
        this(StandardCharsets.UTF_8);
    }

    /**
     * 指定二进制协议处理文本时使用的字符集。
     *
     * @param charset 命令和响应的文本编码，不改变长度字段与校验字节的格式
     */
    public LengthFieldProtocol(Charset charset) {
        this.charset = Objects.requireNonNull(charset, "charset");
    }

    /**
     * 计算校验和 —— 逐字节异或（XOR）。
     *
     * <p>协议约定从帧头异或到正文最后一字节，不包含末尾的校验值。
     * 这是简单的异或校验，多处错误可能互相抵消，不提供身份验证。
     *
     * @param a   原始字节数组
     * @param off 起始偏移（inclusive，参与校验）
     * @param len 参与校验的字节数（exclusive 终点 = off + len）
     * @return 8 位校验值
     */
    private static byte checksum(byte[] a, int off, int len) {
        byte x = 0;
        for (int i = off; i < off + len; i++) x ^= a[i];
        return x;
    }

    /**
     * 把 {@link Command} 组装成完整二进制帧。
     *
     * <pre>
     *  总帧长度 = 1(STX) + 2(LEN) + payload.length + 1(XOR)
     *                                    └─ XOR 覆盖前 N-1 字节，自身不参与校验 ─┘
     * </pre>
     *
     * @param command 待组帧的原始正文，最多 65535 字节，不含帧头和 XOR 校验值
     * @throws IllegalArgumentException payload 超过 65535 字节时抛出（长度字段只有 2 字节）
     */
    @Override
    public byte[] encode(Command command) {
        byte[] payload = command.payload();
        // LEN 是无符号 16 位整数，最大 65535
        if (payload.length > MAX_PAYLOAD_LEN)
            throw new IllegalArgumentException("payload too large (max 65535 bytes)");

        // ① 分配总帧长度
        byte[] out = new byte[1 + 2 + payload.length + 1];

        // ② 写帧头 Magic Byte
        out[0] = STX;

        // ③ 大端写 payload 长度（高字节在前）
        out[1] = (byte) (payload.length >>> 8); // 高 8 位
        out[2] = (byte) payload.length; // 低 8 位

        // ④ 拷贝 payload 到帧体
        System.arraycopy(payload, 0, out, 3, payload.length);

        // ⑤ 写 XOR：对 STX + LEN + PAYLOAD 共 (frameLen - 1) 字节做异或
        out[out.length - 1] = checksum(out, 0, out.length - 1);

        return out;
    }

    /**
     * 把一段 TCP 原始字节流切分成若干个完整的 {@link Response} 帧。
     *
     * <h4>核心循环逻辑</h4>
     *
     * <pre>
     *   ① 内层 cursor++ 跳过非 STX 字节，定位下一帧头
     *          │
     *          ▼
     *   ② 不足最小帧长时保留半帧，坏帧内的重叠候选暂存到下一批
     *          │
     *          ▼
     *   ③ BigEndian 读出 payloadLen = (LEN_H &lt;&lt; 8) | LEN_L
     *          │
     *          ▼
     *   ④ 正常帧未收全则等待下一批，坏帧内部的伪帧头继续跳过
     *          │
     *          ▼
     *   ⑤ XOR 校验 ── pass → 切出完整帧，cursor 前进整帧长度
     *              ── fail  → 检查帧尾边界，必要时逐字节恢复同步
     * </pre>
     *
     * <h4>拆包 / 粘包场景举例</h4>
     *
     * <pre>
     *  场景1 拆包：完整帧被拆成两次 read
     *    read1 → [AA 00 03]          → buffer 累计，cursor+frameLen 不够，break
     *    read2 → [48 49 21 89]       → buffer=[AA 00 03 48 49 21 89]，整帧 OK
     *
     *  场景2 粘包：两帧粘在一起
     *    decode 会在一次调用里产出两个 Response
     * </pre>
     *
     * @param data   本次读取的原始字节数组，允许只传其中一段
     * @param offset 有效数据的起始下标，从零开始，包含该位置
     * @param length 从起点开始的有效字节数，非负且不能超出数组剩余范围
     */
    @Override
    public synchronized List<Response> decode(byte[] data, int offset, int length) {
        int previous = buffer.size();
        discardedPartialFrame = false;
        // 一次性追加，避免逐字节 write 的多次内在数组扩展检查
        buffer.write(data, offset, length);

        List<Response> result = new ArrayList<>();
        byte[] all = buffer.toByteArray();
        // cursor 之前的字节已消费或被判为噪声。遇到半帧时停在帧头，
        // 这样回写 [cursor, all.length) 会同时保留长度字段和已经到达的正文。
        int cursor = 0;
        int rejectedEnd = overlapBytes;
        int candidate = -1;

        while (true) {
            // 坏帧声明的边界正好是下一帧头时，不能把它当成内部伪帧的校验字节。
            if (cursor < rejectedEnd && rejectedEnd < all.length && all[rejectedEnd] == STX) {
                cursor = rejectedEnd;
            }
            // ① 内层循环：跳过所有不是 STX 的字节，定位下一帧头
            while (cursor < all.length && all[cursor] != STX) cursor++;

            // ② 最小帧包含帧头、两字节长度和校验值，正文允许为空。
            if (all.length - cursor < 4) break;

            // ③ 大端无符号 16 位读出 payload 长度
            //    & 0xFF 是因为 Java byte 是有符号的（-128~127），必须转成无符号再参与位运算
            int payloadLen = ((all[cursor + 1] & 0xFF) << 8) | (all[cursor + 2] & 0xFF);

            // ④ 计算整帧长度。两个无符号字节拼出的长度天然在 0 到 65535 之间。
            int frameLen = 1 + 2 + payloadLen + 1;

            // ⑤ 普通半帧直接等待。重叠帧未到齐时记住起点，继续寻找已到齐的合法帧，
            // 避免内部伪长度挡住真正的响应。完全落在坏帧内部的候选不单独交付。
            int frameEnd = cursor + frameLen;
            if (frameEnd > all.length) {
                if (cursor >= rejectedEnd) break;
                if (candidate < 0) candidate = cursor;
                cursor++;
                continue;
            }
            if (frameEnd <= rejectedEnd) {
                cursor++;
                continue;
            }

            // ⑥ XOR 校验（校验范围 = STX ~ PAYLOAD，XOR 自身不参与校验）
            byte expected = checksum(all, cursor, frameLen - 1);
            byte actual = all[cursor + frameLen - 1];
            if (expected != actual) {
                if (cursor >= rejectedEnd) {
                    rejectedEnd = frameEnd;
                    candidate = -1;
                }
                cursor++;
                continue;
            }

            // ⑦ 校验通过 → 切出完整帧，构造 BinaryResponse（body = payload，去掉 STX+LEN+XOR）
            byte[] frameBytes = Arrays.copyOfRange(all, cursor, frameEnd);
            byte[] payload = Arrays.copyOfRange(all, cursor + 3, cursor + 3 + payloadLen);
            if (result.isEmpty()) discardedPartialFrame = previous > 0 && cursor >= previous;
            result.add(new BinaryResponse(frameBytes, charset, payload));
            candidate = -1;
            cursor = frameEnd;
        }

        // 清理 buffer，把还没消费的残余字节（半截帧）写回去，留待下一次 decode 继续拼接
        if (candidate >= 0) cursor = candidate;
        if (result.isEmpty()) discardedPartialFrame = previous > 0 && cursor >= previous;
        overlapBytes = Math.max(0, rejectedEnd - cursor);
        buffer.reset();
        if (cursor < all.length) buffer.write(all, cursor, all.length - cursor);

        return result;
    }

    @Override
    public Charset charset() {
        return charset;
    }

    @Override
    public synchronized boolean discardedPartialFrame() {
        return discardedPartialFrame;
    }

    /** 切换物理连接时清理半帧及归属标记。 */
    @Override
    public synchronized void clearCache() {
        overlapBytes = 0;
        discardedPartialFrame = false;
        buffer.reset();
    }

    /**
     * 返回跨包缓存的字节快照（副本），便于调试输出半截帧内容。
     */
    @Override
    public synchronized byte[] getBufferData() {
        return buffer.toByteArray();
    }

    @Override
    public synchronized boolean hasPartialFrame() {
        return buffer.size() != 0;
    }
}
