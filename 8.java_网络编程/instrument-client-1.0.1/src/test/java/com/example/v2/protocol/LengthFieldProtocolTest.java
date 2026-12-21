package com.example.v2.protocol;

import com.example.v2.core.model.Command;
import com.example.v2.core.model.Response;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HexFormat;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** 二进制协议测试使用固定的十六进制样本，能逐字节核对输入和输出。 */
@DisplayName("长度字段协议：帧头、长度、正文、异或校验")
class LengthFieldProtocolTest {
    private final HexFormat hex = HexFormat.ofDelimiter(" ");
    private final LengthFieldProtocol protocol = LengthFieldProtocol.defaults(UTF_8);
    private final ProtocolDecoder decoder = protocol.newDecoder();

    /** 每调用一次就模拟一次 Socket 读取，沿用同一个解码器。 */
    private List<Response> receive(String bytes) {
        byte[] chunk = hex.parseHex(bytes);
        return decoder.decode(chunk, 0, chunk.length);
    }

    @Test
    @DisplayName("字符 A 的编码为 AA 00 01 41 EA，响应正文只保留 41")
    void knownFrame() {
        // 0xAA ^ 0x00 ^ 0x01 ^ 0x41 = 0xEA
        byte[] expected = hex.parseHex("aa 00 01 41 ea");
        assertArrayEquals(expected, protocol.newEncoder().encode(Command.text("A")));

        Response reply = receive("aa 00 01 41 ea").get(0);
        assertArrayEquals(expected, reply.bytes());
        assertEquals("A", reply.text());
    }

    @Test
    @DisplayName("拆包：长度字段和数据分三次到达，收到校验字节后才返回")
    void fragmentedFrame() {
        assertTrue(receive("aa 00").isEmpty());
        assertTrue(receive("02 41 42").isEmpty());
        assertEquals("AB", receive("ab").get(0).text());
    }

    @Test
    @DisplayName("粘包：一次读取两帧和下一帧的开头")
    void multipleFramesAndPartialTail() {
        var frames = receive("aa 00 01 41 ea aa 00 01 42 e9 aa");
        assertEquals(List.of("A", "B"), frames.stream().map(Response::text).toList());
        assertEquals("A", receive("00 01 41 ea").get(0).text());
    }

    @Test
    @DisplayName("帧前及帧间的噪声不影响后面的合法帧")
    void ignoreNoise() {
        assertTrue(receive("00 ff 00 01").isEmpty());
        var frames = receive("ff aa 00 01 41 ea 00 11 aa 00 01 42 e9");
        assertEquals(List.of("A", "B"), frames.stream().map(Response::text).toList());
    }

    @Test
    @DisplayName("连续两次校验失败，跳过坏帧并恢复同步")
    void skipBadChecksums() {
        var frames = receive("aa 00 01 41 00 aa 00 01 42 00 aa 00 01 41 ea");
        assertEquals(1, frames.size());
        assertEquals("A", frames.get(0).text());
    }

    @Test
    @DisplayName("伪帧头的长度超限，从下一个 AA 重新同步")
    void recoverFromInvalidLength() {
        var limited = new LengthFieldProtocol(UTF_8, 8).newDecoder();
        byte[] input = hex.parseHex("aa aa 00 01 41 ea");
        assertEquals("A", limited.decode(input, 0, input.length).get(0).text());
    }

    @Test
    @DisplayName("重置解码器时清除未收完的半帧")
    void resetAfterPartialFrame() {
        assertTrue(receive("aa 00 08 01").isEmpty());
        decoder.reset();
        assertEquals("B", receive("aa 00 01 42 e9").get(0).text());
    }

    @ParameterizedTest(name = "正文 {0} 字节，帧长多 4 字节")
    @ValueSource(ints = {0, 1, 255, 256, 65534, 65535})
    void unsignedLength(int size) {
        byte[] payload = new byte[size];
        byte[] frame = protocol.newEncoder().encode(Command.of(payload));
        assertEquals(size + 4, frame.length);
        assertEquals(size >>> 8, Byte.toUnsignedInt(frame[1]));
        assertEquals(size & 255, Byte.toUnsignedInt(frame[2]));
        assertArrayEquals(payload, decoder.decode(frame, 0, frame.length).get(0).body());
    }

    @Test
    @DisplayName("正文可以等于上限，超过上限时编码失败")
    void payloadLimit() {
        var encoder = new LengthFieldProtocol(UTF_8, 2).newEncoder();
        assertEquals(6, encoder.encode(Command.text("AB")).length);
        assertThrows(ProtocolException.class, () -> encoder.encode(Command.text("ABC")));
        assertThrows(IllegalArgumentException.class, () -> new LengthFieldProtocol(UTF_8, -1));
        assertThrows(IllegalArgumentException.class, () -> new LengthFieldProtocol(UTF_8, 65536));
    }

    @Test
    @DisplayName("解码前检查数组切片，拒绝负数、越界和整数溢出")
    void invalidSlice() {
        byte[] data = new byte[4];
        assertThrows(IndexOutOfBoundsException.class, () -> decoder.decode(data, -1, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> decoder.decode(data, 2, 3));
        assertThrows(IndexOutOfBoundsException.class, () -> decoder.decode(data, 0, -1));
        assertThrows(IndexOutOfBoundsException.class, () -> decoder.decode(data, Integer.MAX_VALUE, 2));
    }
}
