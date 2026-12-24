package com.example.v2.protocol;

import com.example.v2.core.model.Response;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * 固定分隔符协议。首个完整匹配的字节序列结束当前帧，正文中的相同序列需要由上层转义。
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
 * // 任意非空字节序列都可以作为分隔符，字符集只用于正文。
 * Protocol custom = FixedDelimiterProtocol.of("<END>".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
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

    private final byte[][] delimiters;
    // 默认直接遍历，只有显式启用 KMP 时才分配前缀表。
    private final int[][] prefixes;
    private final Charset charset;
    private final int maxFrameLength;

    /**
     * 保存收发分隔符配置，并按需预计算匹配表。
     *
     * @param delimiters     非空分隔符列表，每项至少一个字节。首项用于发送，所有项都用于接收
     * @param charset        命令和响应正文的字符集，分隔符直接按字节比较
     * @param maxFrameLength 单帧接收正文的正字节数上限，不含分隔符
     * @param useKmp         为 {@code true} 时构建 KMP 前缀表，否则使用直接遍历
     */
    private FixedDelimiterProtocol(byte[][] delimiters, Charset charset, int maxFrameLength, boolean useKmp) {
        // ① 每条分隔符至少包含一个字节，空分隔符会让切帧位置停在原地。
        this.charset = Objects.requireNonNull(charset, "charset");
        if (maxFrameLength <= 0) throw new IllegalArgumentException("maxFrameLength must be positive");
        this.maxFrameLength = maxFrameLength;
        this.delimiters = new byte[delimiters.length][];
        this.prefixes = useKmp ? new int[delimiters.length][] : null;
        for (int n = 0; n < delimiters.length; n++) {
            // ② 复制原始字节，避免调用方修改配置后，编码内容与解码时的前缀表不一致。
            byte[] delimiter = Objects.requireNonNull(delimiters[n], "delimiter").clone();
            if (delimiter.length == 0) throw new IllegalArgumentException("delimiter is empty");
            this.delimiters[n] = delimiter;
            if (!useKmp) continue;

            // ③ KMP 前缀表只与分隔符有关，可供各连接只读共享。以 ABAB 为例，
            // 匹配到末尾时，最后两个字节 AB 仍是可复用的前缀，因此 prefix[3] 为 2。
            int[] prefix = new int[delimiter.length];
            for (int i = 1, matched = 0; i < delimiter.length; i++) {
                while (matched > 0 && delimiter[i] != delimiter[matched]) matched = prefix[matched - 1];
                if (delimiter[i] == delimiter[matched]) matched++;
                prefix[i] = matched;
            }
            prefixes[n] = prefix;
        }
    }

    /**
     * 发送使用第一个分隔符，接收同时识别所有配置的分隔符。默认接收正文上限为 1 MiB。
     * 流式读取时遇到完整分隔符立即切帧，同时结束时取最长匹配，例如 CRLF 优先于 LF。
     *
     * @param delimiter    编码时追加的非空分隔字节，接收时也参与匹配
     * @param charset      正文使用的字符集，不会对分隔字节进行转码
     * @param alternatives 仅供接收的可选分隔符，每个序列至少一个字节，构造时复制
     */
    public static FixedDelimiterProtocol of(byte[] delimiter, Charset charset, byte[]... alternatives) {
        // ① 将发送分隔符置于首位，备选序列只扩展接收范围。
        byte[][] all = new byte[alternatives.length + 1][];
        all[0] = delimiter;
        System.arraycopy(alternatives, 0, all, 1, alternatives.length);
        return new FixedDelimiterProtocol(all, charset, 1024 * 1024, false);
    }

    /**
     * 创建使用 CRLF (\r\n) 作为分隔符的协议。
     *
     * @param charset 字符编码
     * @return 新的 FixedDelimiterProtocol 实例
     */
    public static FixedDelimiterProtocol crlf(Charset charset) {
        // ① 使用回车和换行两个字节共同结束一帧，默认接收正文最多 1 MiB。
        return of(new byte[]{'\r', '\n'}, charset);
    }

    /**
     * 创建使用 LF (\n) 作为分隔符的协议。
     *
     * @param charset 字符编码
     * @return 新的 FixedDelimiterProtocol 实例
     */
    public static FixedDelimiterProtocol lf(Charset charset) {
        // ① 仅以换行字节作为边界。若对端发送回车加换行，前面的回车会保留在正文中。
        return of(new byte[]{'\n'}, charset);
    }

    /**
     * 创建一个带有自定义最大帧长度的协议副本。
     *
     * @param max 新的接收正文上限，单位为字节，必须为正数，不包含分隔符
     * @return 新的 FixedDelimiterProtocol 实例
     */
    public FixedDelimiterProtocol withMaxFrameLength(int max) {
        // ① 沿用字符集和分隔符创建新配置，已经使用原协议的连接不会被修改。
        return new FixedDelimiterProtocol(delimiters, charset, max, prefixes != null);
    }

    /** 长分隔符或重复前缀较多时可显式启用 KMP，默认使用直接遍历。 */
    public FixedDelimiterProtocol withKmp() {
        // ① 保留分隔符、字符集和长度上限，已有解码器继续按原配置工作。
        return prefixes == null ? new FixedDelimiterProtocol(delimiters, charset, maxFrameLength, true) : this;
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
        byte[] delimiter = delimiters[0];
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
        // ① 每个会话取得独立解码缓存，旧连接残留的半帧不会拼入新连接。
        return new Decoder();
    }

    /**
     * 策略模式。每个解码器创建时选定匹配算法，切帧循环只使用匹配结果。
     * 返回完整分隔符长度表示命中，超出正文上限时还要报告可暂时扣除的尾部长度。
     */
    @FunctionalInterface
    private interface DelimiterMatcher {
        /**
         * 检查指定分隔符与当前缓存尾部的匹配长度。
         *
         * @param index 当前协议分隔符数组的下标，从零开始
         */
        int match(int index);

        // 直接遍历只读缓存，不额外保存进度。有状态的策略在帧结束或主动清空时覆盖此方法。
        default void reset() {}
    }

    /** 按会话保存未完成帧。两种算法共用同一套切帧、长度检查和重置逻辑。 */
    private final class Decoder implements ProtocolDecoder {
        private byte[] buffer = new byte[256];
        private int size;
        // 默认直接遍历。只有显式调用 withKmp() 才创建带有会话独立进度的匹配器。
        private final DelimiterMatcher matcher = prefixes == null ? this::scan : new KmpMatcher();

        /**
         * 按配置的分隔符切帧并保留末尾未完成的数据。
         *
         * @param data   本次读取的原始字节数组，允许只传其中一段
         * @param offset 有效数据的起始下标，从零开始，包含该位置
         * @param length 从起点开始的有效字节数，非负且不能超出数组剩余范围
         */
        @Override
        public synchronized List<Response> decode(byte[] data, int offset, int length) {
            // ① 与 reset 共用解码器锁。先校验输入范围，零长度读取不改变半帧。
            Objects.checkFromIndexSize(offset, length, data.length);
            if (length == 0) return List.of();

            List<Response> out = new ArrayList<>();
            for (int i = offset; i < offset + length; i++) {
                // ② 只追加本次的新字节。旧半帧留在原处，跨批次的分隔符也能直接比较。
                if (size == buffer.length) buffer = Arrays.copyOf(buffer, Math.multiplyExact(size, 2));
                buffer[size++] = data[i];

                // ③ 多个分隔符在同一位置结束时取最长者，避免 LF 抢先截断 CRLF。
                int complete = 0;
                int suffix = 0;
                for (int n = 0; n < delimiters.length; n++) {
                    byte[] delimiter = delimiters[n];
                    int k = matcher.match(n);
                    if (k == delimiter.length) complete = Math.max(complete, k);
                    suffix = Math.max(suffix, k);
                }

                // ④ 只统计确定属于正文的字节。若候选前缀失配，原先暂扣的字节随即计入正文。
                int bodyLength = size - (complete > 0 ? complete : suffix);
                if (bodyLength > maxFrameLength) {
                    reset();
                    throw new ProtocolException("frame body exceeds max length: " + maxFrameLength);
                }
                if (complete == 0) continue;

                // ⑤ 原帧包含终止符，正文不包含。取出后清空本帧状态，继续处理同批的下一帧。
                out.add(new Response(Arrays.copyOf(buffer, size), Arrays.copyOf(buffer, bodyLength)));
                reset();
            }
            return out;
        }

        /**
         * 默认路径。每来一个字节，只检查以它结束的候选分隔符。
         *
         * @param index 从零开始的分隔符下标，指定本次遍历要比较的字节序列
         */
        private int scan(int index) {
            byte[] delimiter = delimiters[index];
            // ① 从后往前比较完整分隔符。常见的单字节、双字节分隔符通常只需比较最后一个字节。
            if (size >= delimiter.length) {
                int i = delimiter.length - 1;
                while (i >= 0 && buffer[size - delimiter.length + i] == delimiter[i]) i--;
                if (i < 0) return delimiter.length;
            }

            // ② 正文未超限时无需计算半个分隔符的长度。下一字节到达后仍可直接检查缓存尾部。
            if (size <= maxFrameLength) return 0;
            // ③ 例如正文恰好到达上限，尾部又收到 <EN。它仍可能组成 <END>，暂不报告超长。
            for (int k = Math.min(size, delimiter.length - 1); k >= size - maxFrameLength; k--) {
                if (Arrays.equals(buffer, size - k, size, delimiter, 0, k)) return k;
            }
            return 0;
        }

        /** 前缀表属于不可变协议配置，匹配进度只在当前解码器锁内访问。 */
        private final class KmpMatcher implements DelimiterMatcher {
            private final int[] matched = new int[delimiters.length];

            /**
             * 用当前解码器的 KMP 状态匹配最新字节。
             *
             * @param n 分隔符下标，同时定位该分隔符的前缀表和独立匹配进度
             */
            @Override
            public int match(int n) {
                // ① 失配时逐步缩短候选前缀。例如 AAB 已匹配 AA 后再读到 A，仍能保留尾部 AA。
                byte next = buffer[size - 1];
                byte[] delimiter = delimiters[n];
                int k = matched[n];
                while (k > 0 && next != delimiter[k]) k = prefixes[n][k - 1];
                // ② 命中时前进一步，保存进度供下一个字节继续使用。
                if (next == delimiter[k]) k++;
                matched[n] = k;
                return k;
            }

            @Override
            public void reset() {
                // ① 所有备选分隔符同时清零，下一帧不能借用上一帧的尾部。
                Arrays.fill(matched, 0);
            }
        }

        @Override
        public synchronized void reset() {
            // ① 清空有效字节数并复用缓冲区，KMP 模式还需要清除上一帧的匹配进度。
            size = 0;
            matcher.reset();
        }

        @Override
        public synchronized boolean hasPartialFrame() {
            // ① 完整帧已经取出，剩余有效字节全都属于未完成的尾部。
            return size > 0;
        }
    }
}
