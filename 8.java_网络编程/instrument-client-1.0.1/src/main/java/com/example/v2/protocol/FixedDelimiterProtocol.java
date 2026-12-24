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
        // ① 保存分隔符副本，外部数组变化不会改变后续识别帧边界的规则。
        this.delimiter = delimiter.clone();
        // ② 校验并记录文本字符集，客户端编码和匹配时都从这里获取配置。
        this.charset = Objects.requireNonNull(charset);
        // ③ 保存接收正文的字节上限，计算时不包含分隔符。
        this.maxFrameLength = maxFrameLength;

        // ④ 拒绝空分隔符，否则每轮都可能在原位置命中，切帧游标无法前进。
        if (delimiter.length == 0) {
            throw new IllegalArgumentException("delimiter is empty");
        }
        // ⑤ 要求配置上限为正。实际帧仍可只有分隔符，解码后正文长度为零。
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
        // ① 使用回车和换行两个字节共同结束一帧，默认接收正文最多 1 MiB。
        return new FixedDelimiterProtocol(new byte[]{'\r', '\n'}, charset, 1024 * 1024);
    }

    /**
     * 创建使用 LF (\n) 作为分隔符的协议。
     *
     * @param charset 字符编码
     * @return 新的 FixedDelimiterProtocol 实例
     */
    public static FixedDelimiterProtocol lf(Charset charset) {
        // ① 仅以换行字节作为边界。若对端发送回车加换行，前面的回车会保留在正文中。
        return new FixedDelimiterProtocol(new byte[]{'\n'}, charset, 1024 * 1024);
    }

    /**
     * 创建一个带有自定义最大帧长度的协议副本。
     *
     * @param max 新的最大帧长度
     * @return 新的 FixedDelimiterProtocol 实例
     */
    public FixedDelimiterProtocol withMaxFrameLength(int max) {
        // ① 沿用字符集和分隔符创建新配置，已经使用原协议的连接不会被修改。
        return new FixedDelimiterProtocol(delimiter, charset, max);
    }

    /**
     * 获取协议使用的字符编码。
     *
     * @return 字符编码
     */
    @Override
    public Charset charset() {
        // ① 返回协议约定的文本编码，避免上层依赖操作系统默认字符集。
        return charset;
    }

    /**
     * 创建编码器。
     * <p>
     * 编码逻辑：在命令数据后追加分隔符。
     */
    @Override
    public ProtocolEncoder newEncoder() {
        // ① 返回按命令组帧的编码策略，分隔符来自当前协议配置。
        return command -> {
            // ② 取得命令正文的字节副本。调用方应只传正文，编码器会统一追加终止符。
            byte[] body = command.bytes();
            // ③ 先复制正文并在数组尾部预留完整分隔符所需的空间。
            byte[] out = Arrays.copyOf(body, body.length + delimiter.length);
            // ④ 从正文结束处写入分隔符，原始命令对象保持不变。
            System.arraycopy(delimiter, 0, out, body.length, delimiter.length);
            // ⑤ 返回可直接写入传输层的完整帧，接收方向的长度检查由解码器负责。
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
        // ① 每个会话取得独立解码缓存，旧连接残留的半行不会拼入新连接。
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
            // ① 复制边界字节，保证多次读取期间使用相同的切帧规则。
            this.delimiter = delimiter.clone();
            // ② 保存单帧正文上限，后面分别校验已经切出的正文和未结束的尾部。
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
            // ① 在解码器锁内先校验本次有效区间，避免非法参数污染已有半帧。reset() 与本方法互斥。
            Objects.checkFromIndexSize(offset, length, data.length);
            // ② 没有新字节就返回空列表，已有尾部继续等待下一次读取。
            if (length == 0) return List.of();

            // ③ 将本次有效数据追加到上次的尾部，跨两次读取的分隔符也能在一起搜索。
            buffer.write(data, offset, length);

            // ④ 取出连续字节快照。后面重置缓冲区再回写尾部时，仍可从快照复制数据。
            byte[] bytes = buffer.toByteArray();
            // ⑤ 按原始顺序收集完整帧，避免把一次 read() 当成一条消息。
            List<Response> out = new ArrayList<>();
            // ⑥ start 指向尚未处理的第一字节，初始包含上次保留的半帧。
            int start = 0;

            while (true) {
                // ⑦ 从 start 搜索下一个完整分隔符，pos 指向分隔符首字节。
                int pos = indexOf(bytes, delimiter, start);
                // ⑧ 未找到完整边界就停止切帧，剩余字节可能是正文，也可能包含分隔符前缀。
                if (pos < 0) {
                    break;
                }

                // ⑨ 两个位置之差是当前正文长度。逐帧判断，允许一次读入多条总长度超过上限的合法短帧。
                if (pos - start > maxBodyBytes) {
                    throw new ProtocolException("line frame exceeds max length: " + maxBodyBytes);
                }

                // ⑩ 计算包含分隔符后的排他上界，同时也是下一帧的起点。
                int frameEnd = pos + delimiter.length;
                // ⑪ 原始帧复制到 frameEnd，保留线上收到的分隔符。
                byte[] frame = Arrays.copyOfRange(bytes, start, frameEnd);
                // ⑫ 正文只复制到 pos，连续两个分隔符之间会得到空正文。
                byte[] body = Arrays.copyOfRange(bytes, start, pos);
                // ⑬ 将两个视图放进同一条响应，业务匹配正文时无需手动剥离换行符。
                out.add(new Response(frame, body));

                // ⑭ 越过整个分隔符继续搜索，确保同一批里的后续完整帧也能立即返回。
                start = frameEnd;
            }

            // ⑮ 只有消费过完整帧才重建缓存。若一直没有分隔符，原缓存已包含全部数据，无需重复回写。
            if (start > 0) {
                // ⑯ 先清掉已消费的数据，再从快照的 start 处复制剩余字节，尾部为空时缓存自然归零。
                buffer.reset();
                buffer.write(bytes, start, bytes.length - start);
            }

            // ⑰ 计算尚未切出的长度，防止对端持续发送无分隔符数据导致缓存不断增长。
            int remaining = bytes.length - start;

            // ⑱ CRLF 模式下，最后一个 CR 可能是跨读取的边界前缀。只在检查长度时暂扣一个字节，
            // 缓存中的 CR 仍保留，下一批若跟随 LF 就能组成完整分隔符。
            if (delimiter.length == 2 && remaining > 0 && bytes[bytes.length - 1] == delimiter[0]) {
                remaining--;
            }
            // ⑲ 扣除可能的边界前缀后若仍然超限，立即报告协议异常，无需继续等待换行。
            if (remaining > maxBodyBytes) {
                throw new ProtocolException("line frame exceeds max length: " + maxBodyBytes);
            }

            // ⑳ 只返回已确定边界的响应，未完成的尾部由当前解码器留到下一轮。
            return out;
        }


        /**
         * 在字节数组中查找目标序列。
         */
        private static int indexOf(byte[] data, byte[] target, int from) {
            // ① 给外层搜索循环加标签，便于内层遇到不匹配时直接尝试下一个起点。
            outer:
            // ② 只扫描还能容纳整个目标序列的位置，数组末尾不完整的分隔符留到下一次拼接。
            for (int i = from; i <= data.length - target.length; i++) {
                // ③ 从候选位置逐字节比较，要求分隔符连续且完整。
                for (int j = 0; j < target.length; j++) {
                    // ④ 任一字节不同就回到外层，将候选起点后移一位，避免漏掉相邻的边界。
                    if (data[i + j] != target[j]) {
                        continue outer;
                    }
                }
                // ⑤ 所有字节都相同才返回起始下标，由调用者决定正文和原始帧的范围。
                return i;
            }
            // ⑥ 扫描结束仍未命中就返回负值，调用者据此保留尾部。
            return -1;
        }

        @Override
        public synchronized void reset() {
            // ① 持有解码器锁清空累计字节，后续输入从新帧开始，底层已分配空间仍可复用。
            buffer.reset();
        }
    }
}