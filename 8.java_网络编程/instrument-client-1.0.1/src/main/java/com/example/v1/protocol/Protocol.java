package com.example.v1.protocol;

import com.example.v1.model.Command;
import com.example.v1.model.Response;

import java.nio.charset.Charset;
import java.util.List;

/**
 * 协议层规定命令和应答在字节流中的表示方式。通信层只负责发送编码后的字节、
 * 读取数据和分发完整帧。业务适配层通过 ClientITF 决定发送哪条命令以及如何使用结果。
 *
 * <p>每个客户端独占一个协议实例。发送线程调用 encode，接收线程调用 decode，
 * 两者可能并行。解码器保留未完成的字节，换连接时由通信层清空缓存。
 * 一次 read 可能只包含一个字符的部分字节，也可能包含多帧，所以先按字节分帧再转文本。
 *
 * <p>接收线程在同一个协议锁内完成 decode、旧半帧归属判断和尾部快照，
 * 随后释放协议锁，再进入客户端锁分发。换连接时 clearCache 也取得协议锁。
 * 自定义 encode 应使用局部变量，避免改动接收缓存。解码时不要等待下一次网络读取，
 * 否则当前接收线程无法继续收包，重连线程也可能一直等不到协议锁。
 *
 * @see LineProtocol CRLF 分隔的文本协议
 * @see LengthFieldProtocol 帧头、长度、正文和异或校验组成的二进制协议
 */
public interface Protocol {

    /**
     * 编码：把业务层的 {@link Command} → 可直接 write 到 socket 的原始字节。
     *
     * <p>为什么这一步在协议层而不是 Engine 层？因为不同协议的"命令格式"完全不同：
     * <ul>
     *   <li>LineProtocol：{@code "MEAS:VOLT?"} → {@code [MEAS:VOLT?\r\n]}</li>
     *   <li>LengthFieldProtocol：{@code [0xAA][LEN_H][LEN_L][PAYLOAD][XOR]}</li>
     * </ul>
     * Engine 只负责"把 byte[] 发出去"，不负责"byte[] 应该长什么样"。
     *
     * @param command 业务层的命令载荷（已经是 byte[]，可以是文本也可以是二进制）
     * @return 完整帧的字节数组（已经包含帧头/分隔符/XOR 等协议层附加字段）
     */
    byte[] encode(Command command);

    /**
     * 解码：把一次 TCP read 拿到的原始字节 → 切出若干个完整的 {@link Response} 帧。
     *
     * <h4>参数为什么是 (byte[] data, int offset, int length) 而不是 (byte[] data)</h4>
     * <p>Engine 的接收线程用的是固定大小的 readBuffer（8192 字节），一次 in.read() 可能读不满整个 buffer，
     * 所以只有 [offset, offset+length) 区间是有效数据。直接传子数组可以省一次 copy。
     *
     * <h4>为什么返回 List 而不是单个 Response</h4>
     * <p>因为**粘包**：TCP 是流式的，一次 read 可能拿到两帧甚至更多帧粘在一起。
     * decode 需要全部切出来一次性返回。同样，**拆包**时如果 buffer 里只有半截帧，返回空 List。
     *
     * <h4>decode 内部必须做什么</h4>
     * <pre>
     *  decode(data, off, len):
     *    ① 把 data[off..off+len) 追加到自己的跨包缓存里
     *    ② 从缓存里切出所有完整帧 → 构造 Response 对象
     *    ③ 把没切完的残余（半帧）留在缓存里
     *    ④ 返回切出来的完整帧列表（可能是空 List）
     * </pre>
     *
     * @param data   原始字节数组（通常是 Engine 的接收线程 readBuffer）
     * @param offset 有效数据在 data 中的起始偏移（inclusive）
     * @param length 有效数据长度
     * @return 本次成功切出的完整响应帧列表（空 List = 还在等更多字节凑帧）
     */
    List<Response> decode(byte[] data, int offset, int length);

    /**
     * 返回本协议使用的字符集。
     *
     * <p>协议用该字符集生成 {@link Response#text()}，调用方可按文本内容匹配响应。
     */
    Charset charset();

    /** 建立新的物理连接时清除旧字节。同一连接的相邻命令之间必须保留未完成的推送。 */
    void clearCache();

    /**
     * 最近一次 decode 是否丢弃了上次留下的半帧。若丢弃，首个有效帧或新半帧归本批读取。
     * 不会跳过旧半帧的协议沿用默认值。调用方在同一协议锁内完成解码和查询。
     */
    default boolean discardedPartialFrame() {
        return false;
    }

    /** 判断下一次解码是否需要接续旧帧。协议实现可直接检查长度，避免复制缓存。 */
    default boolean hasPartialFrame() {
        return getBufferData().length != 0;
    }

    /**
     * 返回协议内部跨包缓存的当前字节快照（副本），供客户端保留本次请求的尾部半帧。
     *
     * <p>典型用途：当一次 TCP read 没有凑出完整帧时，Engine 层可以调用本方法
     * 把"半截帧"的字节内容打到日志里，帮助排查为什么匹配不上响应。
     *
     * <p>注意：返回的是副本，调用方修改不会影响协议内部状态。
     */
    byte[] getBufferData();

    /**
     * 从响应中提取业务载荷（body）。
     *
     * <p>这是一个便捷方法，语义等价于 {@code response.body()}，但放在 Protocol 接口上
     * 是为了强调"不同协议的 body 含义不同"这一语义：
     * <ul>
     *   <li>LineProtocol：去掉终止符后的文本字节</li>
     *   <li>LengthFieldProtocol：去掉 STX + LEN + XOR 后的 payload 字节</li>
     * </ul>
     *
     * @param response 协议解码产出的响应对象
     * @return 业务载荷字节（已剥离协议层帧头/分隔符/校验字段）
     */
    default byte[] body(Response response) {
        return response.body();
    }

}
