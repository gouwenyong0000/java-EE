package com.example.v2.protocol;

import com.example.v2.core.model.Command;
import com.example.v2.core.model.Response;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.ByteOrder;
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
    @DisplayName("外层尚缺校验位时，即使正文含有效内嵌帧也不提前拆分")
    void nestedFrameIsPayload() {
        byte[] nested = hex.parseHex("aa 00 01 41 ea");
        assertTrue(receive("aa 00 05 aa 00 01 41 ea").isEmpty());
        assertTrue(decoder.hasPartialFrame());
        var frames = receive("af");
        assertEquals(1, frames.size());
        assertArrayEquals(nested, frames.get(0).body());
        assertFalse(decoder.hasPartialFrame());
    }

    @Test
    @DisplayName("多字节帧头只匹配到第一个字节时，不提前丢弃重叠候选")
    void partialPrefixAtRejectedBoundary() {
        var protocol = LengthFieldProtocol.builder(UTF_8, 255).prefix((byte) 0xaa, (byte) 0xbb)
                .lengthField(1, ByteOrder.BIG_ENDIAN).build();
        // 坏帧的末尾是 44。它后面的 AA 是合法正文的最后一字节，下一字节 FD 才能排除 AA BB。
        byte[] data = hex.parseHex("aa bb 03 aa bb 02 44 aa fd");
        for (int cut = 1; cut < data.length; cut++) {
            var reader = protocol.newDecoder();
            assertTrue(reader.decode(data, 0, cut).isEmpty());
            var frames = reader.decode(data, cut, data.length - cut);
            assertEquals(1, frames.size(), "切点 " + cut);
            assertArrayEquals(hex.parseHex("44 aa"), frames.get(0).body());
            assertFalse(reader.hasPartialFrame());
        }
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

    @Test
    void invalidOldPrefixDoesNotOwnNewFrame() {
        assertTrue(receive("aa 00 01 41").isEmpty());
        assertTrue(decoder.hasPartialFrame());
        assertEquals("B", receive("00 aa 00 01 42 e9").get(0).text());
        assertTrue(decoder.discardedPartialFrame());
        assertFalse(decoder.hasPartialFrame());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 8})
    @DisplayName("无帧头、无校验，逐字节拆包验证两种字节序")
    void prefixFreeLengths(int width) {
        for (var order : List.of(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            var p = new LengthFieldProtocol(UTF_8, 255, new byte[0], order, width, 0, false);
            byte[] bytes = p.newEncoder().encode(Command.text("AB"));
            assertEquals(width + 2, bytes.length);
            assertEquals(2, bytes[order == ByteOrder.BIG_ENDIAN ? width - 1 : 0]);
            var dec = p.newDecoder();
            for (int i = 0; i < bytes.length - 1; i++) assertTrue(dec.decode(bytes, i, 1).isEmpty());
            var reply = dec.decode(bytes, bytes.length - 1, 1).get(0);
            assertEquals("AB", reply.text());
            assertArrayEquals(bytes, reply.bytes());
            assertFalse(dec.hasPartialFrame());
            assertEquals(2, dec.decode(new byte[2 * width], 0, 2 * width).size());
        }
    }

    @Test
    @DisplayName("小端长度包含完整帧，前缀一半出现在上批末尾")
    void wholeFrameLength() {
        byte[] prefix = hex.parseHex("55 aa");
        var p = new LengthFieldProtocol(UTF_8, 100, prefix, ByteOrder.LITTLE_ENDIAN, 2, -4, false);
        prefix[0] = 0;
        assertArrayEquals(hex.parseHex("55 aa 05 00 41"), p.newEncoder().encode(Command.text("A")));
        var dec = p.newDecoder();
        assertTrue(dec.decode(hex.parseHex("00 55 55"), 0, 3).isEmpty());
        var input = hex.parseHex("aa 05 00 41 55 aa 04 00");
        assertEquals(List.of("A", ""), dec.decode(input, 0, input.length).stream().map(Response::text).toList());
    }

    @Test
    @DisplayName("恶意超长或负调整后的无效长度直接失败，不按声明长度申请内存")
    void malformedUnmarkedLength() {
        var p = new LengthFieldProtocol(UTF_8, 16, new byte[0], ByteOrder.BIG_ENDIAN, 8, -8, false);
        var dec = p.newDecoder();
        for (String length : List.of("ff ff ff ff ff ff ff ff", "7f ff ff ff ff ff ff ff", "00 00 00 00 00 00 00 07")) {
            assertThrows(ProtocolException.class, () -> dec.decode(hex.parseHex(length), 0, 8));
            assertFalse(dec.hasPartialFrame());
        }
        assertThrows(IllegalArgumentException.class, () ->
                new LengthFieldProtocol(UTF_8, 255, new byte[0], ByteOrder.BIG_ENDIAN, 1, -1, false));
        assertThrows(IllegalArgumentException.class, () ->
                new LengthFieldProtocol(UTF_8, 16, new byte[0], ByteOrder.BIG_ENDIAN, 5, 0, false));
    }

    @Test
    void threeByteLengthAndCustomXor() {
        var p = new LengthFieldProtocol(UTF_8, 70000, new byte[]{0x55}, ByteOrder.LITTLE_ENDIAN, 3, 1, true);
        byte[] payload = new byte[0x010203];
        byte[] bytes = p.newEncoder().encode(Command.of(payload));
        assertArrayEquals(hex.parseHex("55 03 02 01"), java.util.Arrays.copyOf(bytes, 4));
        assertEquals(0x55, bytes[bytes.length - 1]);
        var dec = p.newDecoder();
        assertTrue(dec.decode(bytes, 0, 4096).isEmpty());
        assertArrayEquals(payload, dec.decode(bytes, 4096, bytes.length - 4096).get(0).body());
    }

    @Test
    @DisplayName("构建器和原构造器生成相同的默认帧及自定义小端帧")
    void builderPreservesWireFormat() {
        var command = Command.text("A");
        var standard = LengthFieldProtocol.builder(UTF_8, 65535).build();
        assertArrayEquals(protocol.newEncoder().encode(command), standard.newEncoder().encode(command));

        var custom = LengthFieldProtocol.builder(UTF_8, 4096)
                .prefix((byte) 0x55, (byte) 0xAA)
                .lengthField(2, ByteOrder.LITTLE_ENDIAN)
                .lengthAdjustment(-4)
                .xorChecksum(false)
                .build();
        byte[] sample = hex.parseHex("55 aa 05 00 41");
        assertArrayEquals(sample, custom.newEncoder().encode(command));
        assertEquals("A", custom.newDecoder().decode(sample, 0, sample.length).get(0).text());
    }

    @Test
    @DisplayName("复用构建器不影响已创建协议，关闭校验时自动扣除尾部开销")
    void builderSeparatesSnapshotsAndAdjustment() {
        byte[] prefix = {0x55};
        var builder = LengthFieldProtocol.builder(UTF_8, 32).prefix(prefix);
        prefix[0] = 0;
        var first = builder.build();
        var second = builder.prefix().xorChecksum(false).build();
        var third = builder.lengthAdjustment(0).xorChecksum(true).build();
        var command = Command.text("A");
        assertArrayEquals(hex.parseHex("55 00 01 41 15"), first.newEncoder().encode(command));
        assertArrayEquals(hex.parseHex("00 01 41"), second.newEncoder().encode(command));
        assertArrayEquals(hex.parseHex("00 02 41 43"), third.newEncoder().encode(command));
        assertThrows(IllegalArgumentException.class, () -> LengthFieldProtocol.builder(UTF_8, 256)
                .lengthField(1, ByteOrder.BIG_ENDIAN).build());
    }
}
