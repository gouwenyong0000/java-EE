package com.example.v1.protocol;

import com.example.v1.model.Command;
import com.example.v1.model.Response;
import com.example.v1.model.StringResponse;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * 终止符分隔的文本协议，默认使用 UTF-8 和 CRLF。
 *
 * <p>例如仪器连续发来 "A\r\nB\r" 和 "\nC\r\n"，第一次返回 A 并保留 B\r，
 * 第二次接续上次的结尾，依次返回 B 和 C。text() 包含终止符，body() 只有正文。
 * 同一实例持有一条字节流的解码状态，每台仪器应使用独立实例。
 */
public final class LineProtocol implements Protocol {
    /** 包含终止符在内的单帧上限，一次读取可以包含多帧。 */
    private static final int MAX_FRAME_BYTES = 1024 * 1024;
    private final Charset charset;
    private final byte[] terminator;

    /** 跨包缓存。完整帧交给调用方，只保留末尾尚未收到终止符的字节。 */
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

    public LineProtocol() {
        this(StandardCharsets.UTF_8, "\r\n");
    }

    /**
     * 创建使用指定字符集和终止符的文本协议。
     *
     * @param charset    编码命令、终止符和解释响应文本时使用的字符集
     * @param terminator 帧尾标记，按指定字符集编码后长度须为 1 字节至 1 MiB
     */
    public LineProtocol(Charset charset, String terminator) {
        this.charset = Objects.requireNonNull(charset, "charset");
        this.terminator = Objects.requireNonNull(terminator, "terminator").getBytes(charset);
        if (this.terminator.length == 0 || this.terminator.length > MAX_FRAME_BYTES) {
            throw new IllegalArgumentException("invalid terminator length");
        }
    }

    /**
     * 将命令正文与终止符拼成完整帧。
     *
     * @param command 不含终止符的正文，追加终止符后整帧不能超过 1 MiB
     */
    @Override
    public byte[] encode(Command command) {
        byte[] payload = command.payload();
        if (payload.length > MAX_FRAME_BYTES - terminator.length) {
            throw new IllegalArgumentException("line frame exceeds 1 MiB");
        }
        byte[] frame = Arrays.copyOf(payload, payload.length + terminator.length);
        System.arraycopy(terminator, 0, frame, payload.length, terminator.length);
        return frame;
    }

    /**
     * 从指定位置开始查找第一个完整的终止符，未找到时返回 -1。
     *
     * @param source 包含旧半帧及本批新数据的字节数组
     * @param target 要查找的非空终止符字节序列
     * @param from   从零开始的搜索起点，包含该位置
     */
    private static int indexOf(byte[] source, byte[] target, int from) {
        for (int i = from; i <= source.length - target.length; i++) {
            boolean match = true;
            for (int j = 0; j < target.length; j++) {
                if (source[i + j] != target[j]) {
                    match = false;
                    break;
                }
            }
            if (match) return i;
        }
        return -1;
    }

    /**
     * 按终止符切分完整帧，末尾未完成的字节留待下次调用。
     * <p>协议实例的监视器保护追加、切帧和回写全过程。切换连接时 clearCache 使用同一把锁。
     *
     * @param data   本次读取的原始字节数组，允许只传其中一段
     * @param offset 有效数据的起始下标，从零开始，包含该位置
     * @param length 从起点开始的有效字节数，非负且不能超出数组剩余范围
     */
    @Override
    public synchronized List<Response> decode(byte[] data, int offset, int length) {
        // ① 把本次收到的有效字节追加到上一批留下的半帧后面。
        buffer.write(data, offset, length);

        byte[] all = buffer.toByteArray();
        List<Response> result = new ArrayList<>();
        // frameStart 指向尚未消费的第一个字节，idx 是终止符起点，frameEnd 是完整帧的排他上界。
        // 先按字节识别行尾，再对完整帧解码。这样多字节字符即使跨两次读取也能还原。
        int frameStart = 0;
        int idx;

        // ② 每找到一个终止符就切出一帧，继续处理同一批数据中的后续帧。
        while ((idx = indexOf(all, terminator, frameStart)) >= 0) {
            int frameEnd = idx + terminator.length;
            if (frameEnd - frameStart > MAX_FRAME_BYTES) {
                buffer.reset();
                throw new IllegalArgumentException("line frame exceeds 1 MiB");
            }
            byte[] frame = new byte[frameEnd - frameStart];
            System.arraycopy(all, frameStart, frame, 0, frame.length);
            // body = 去掉终止符后的业务文本字节
            byte[] body = new byte[idx - frameStart];
            System.arraycopy(all, frameStart, body, 0, body.length);
            result.add(new StringResponse(frame, charset, body));
            frameStart = frameEnd; // 游标前进到下一帧起点
        }

        // ③ 只回写未完成的尾部。达到单帧上限仍未见终止符时，清空缓存并报告错误。
        buffer.reset();
        if (all.length - frameStart >= MAX_FRAME_BYTES) {
            throw new IllegalArgumentException("line frame exceeds 1 MiB without terminator");
        }
        if (frameStart < all.length) buffer.write(all, frameStart, all.length - frameStart);

        return result;
    }

    @Override
    public Charset charset() {
        return charset;
    }

    @Override
    public synchronized void clearCache() {
        buffer.reset();
    }

    @Override
    public synchronized boolean hasPartialFrame() {
        return buffer.size() != 0;
    }

    @Override
    public synchronized byte[] getBufferData() {
        return buffer.toByteArray();
    }
}
