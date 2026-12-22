package com.example.v2.protocol;

import com.example.v2.core.model.Response;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * 行分隔符协议实现，使用指定的字节序列作为帧分隔符。
 * 有状态的增量分隔符解码器：每次 decode() 把收到的数据追加到内部缓冲区，
 * 扫描完整分隔符，输出一条或多条 Response，并保留末尾未完成的数据。
 *
 * <p>协议格式：</p>
 * <pre>
 * [数据][分隔符]
 * </pre>
 *
 * <p>例如使用 CRLF (\r\n) 作为分隔符：</p>
 * <pre>
 * 命令: "PING"  -> 编码为: [P,I,N,G,\r,\n]
 * 响应: "OK"    ← 接收自: [O,K,\r,\n]
 * </pre>
 *
 * <p>支持的特性：</p>
 * <ul>
 *   <li>分片处理：数据可能被分割成多个包，解码器会缓存不完整的数据</li>
 *   <li>粘包处理：多个响应可能在一个包中，解码器会逐一解析</li>
 *   <li>最大帧长度限制：防止恶意数据导致内存溢出</li>
 * </ul>
 *
 * <p>使用示例：</p>
 * <pre>{@code
 * // 创建使用 CRLF 分隔的协议
 * Protocol protocol = FixedDelimiterProtocol.crlf(StandardCharsets.UTF_8);
 *
 * // 创建使用 LF 分隔的协议
 * Protocol protocol2 = FixedDelimiterProtocol.lf(StandardCharsets.UTF_8);
 *
 * // 创建自定义最大帧长度的协议
 * Protocol protocol3 = FixedDelimiterProtocol.crlf(StandardCharsets.UTF_8).withMaxFrameLength(4096);
 * }</pre>
 *
 * @see Protocol
 * @see ProtocolEncoder
 * @see ProtocolDecoder
 */
public final class FixedDelimiterProtocol implements Protocol {

    private final byte[] delimiter;
    private final Charset charset;
    private final int maxFrameLength;

    /**
     * 私有构造函数。
     *
     * @param delimiter      分隔符字节数组
     * @param charset        字符编码
     * @param maxFrameLength 最大帧长度
     */
    private FixedDelimiterProtocol(byte[] delimiter, Charset charset, int maxFrameLength) {
        this.delimiter = delimiter.clone();
        this.charset = Objects.requireNonNull(charset);
        this.maxFrameLength = maxFrameLength;

        if (delimiter.length == 0) {
            throw new IllegalArgumentException("delimiter is empty");
        }
        if (maxFrameLength <= 0) {
            throw new IllegalArgumentException("maxFrameLength too small");
        }
    }

    /**
     * 创建使用 CRLF (\r\n) 作为分隔符的协议。
     *
     * @param charset 字符编码
     * @return 新的 FixedDelimiterProtocol 实例
     */
    public static FixedDelimiterProtocol crlf(Charset charset) {
        return new FixedDelimiterProtocol(new byte[]{'\r', '\n'}, charset, 1024 * 1024);
    }

    /**
     * 创建使用 LF (\n) 作为分隔符的协议。
     *
     * @param charset 字符编码
     * @return 新的 FixedDelimiterProtocol 实例
     */
    public static FixedDelimiterProtocol lf(Charset charset) {
        return new FixedDelimiterProtocol(new byte[]{'\n'}, charset, 1024 * 1024);
    }

    /**
     * 创建一个带有自定义最大帧长度的协议副本。
     *
     * @param max 新的最大帧长度
     * @return 新的 FixedDelimiterProtocol 实例
     */
    public FixedDelimiterProtocol withMaxFrameLength(int max) {
        return new FixedDelimiterProtocol(delimiter, charset, max);
    }

    /**
     * 获取协议使用的字符编码。
     *
     * @return 字符编码
     */
    @Override
    public Charset charset() {
        return charset;
    }

    /**
     * 创建编码器。
     * <p>
     * 编码逻辑：在命令数据后追加分隔符。
     */
    @Override
    public ProtocolEncoder newEncoder() {
        return command -> {
            byte[] body = command.bytes();
            byte[] out = Arrays.copyOf(body, body.length + delimiter.length);
            System.arraycopy(delimiter, 0, out, body.length, delimiter.length);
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
        return new Decoder(delimiter, maxFrameLength);
    }

    /**
     * 行协议解码器内部类。
     * <p>
     * 维护一个 ByteArrayOutputStream 作为缓冲区，累积接收到的数据，
     * 直到找到完整的分隔符才进行解码。
     */
    private static final class Decoder implements ProtocolDecoder {

        private final byte[] delimiter;
        // 上限按接收正文的字节数计算，排除终止符。一个 read 可以包含多条合法的短帧。
        private final int maxBodyBytes;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        Decoder(byte[] delimiter, int maxBodyBytes) {
            this.delimiter = delimiter.clone();
            this.maxBodyBytes = maxBodyBytes;
        }

        /**
         * 解码数据，查找分隔符并提取响应。
         * <p>
         * 解码流程：
         * 1. 将新数据追加到缓冲区
         * 2. 在缓冲区中查找分隔符
         * 3. 每找到一个分隔符，提取其前面的内容作为响应
         * 4. 保留分隔符之后的数据，继续累积
         */
        @Override
        public synchronized List<Response> decode(byte[] data, int offset, int length) {
            Objects.checkFromIndexSize(offset, length, data.length);
            if (length == 0) return List.of();

            buffer.write(data, offset, length);

            byte[] bytes = buffer.toByteArray();
            List<Response> out = new ArrayList<>();
            // start 指向下一帧开头，pos 是分隔符起点，frameEnd 是包含分隔符后的排他上界。
            // decode 与 reset 互斥，确保清空缓冲区不会打断当前批次的切帧和尾部回写。
            int start = 0;

            while (true) {
                int pos = indexOf(bytes, delimiter, start);
                if (pos < 0) {
                    break;
                }

                // 检查帧长度是否超过最大限制
                if (pos - start > maxBodyBytes) {
                    throw new ProtocolException("line frame exceeds max length: " + maxBodyBytes);
                }

                int frameEnd = pos + delimiter.length;
                byte[] frame = Arrays.copyOfRange(bytes, start, frameEnd);
                byte[] body = Arrays.copyOfRange(bytes, start, pos);
                out.add(new Response(frame, body));

                start = frameEnd;
            }

            // 保留未处理的字节（可能是分隔符的一部分或不完整帧）
            if (start > 0) {
                buffer.reset();
                buffer.write(bytes, start, bytes.length - start);
            }

            // CRLF 可能刚好被拆在两次读取中。末尾的 CR 暂时不计入正文。
            int remaining = bytes.length - start;
            if (delimiter.length == 2 && remaining > 0 && bytes[bytes.length - 1] == delimiter[0]) {
                remaining--;
            }
            if (remaining > maxBodyBytes) {
                throw new ProtocolException("line frame exceeds max length: " + maxBodyBytes);
            }

            return out;
        }


        /**
         * 在字节数组中查找目标序列。
         */
        private static int indexOf(byte[] data, byte[] target, int from) {
            outer:
            for (int i = from; i <= data.length - target.length; i++) {
                for (int j = 0; j < target.length; j++) {
                    if (data[i + j] != target[j]) {
                        continue outer;
                    }
                }
                return i;
            }
            return -1;
        }

        @Override
        public synchronized void reset() {
            buffer.reset();
        }
    }
}