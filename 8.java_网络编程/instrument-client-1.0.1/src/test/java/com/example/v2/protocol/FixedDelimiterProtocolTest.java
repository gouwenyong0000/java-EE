package com.example.v2.protocol;

import com.example.v2.core.model.Command;
import com.example.v2.core.model.Response;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** 直接向解码器分批输入字节，确保拆分位置不依赖操作系统如何分配 TCP 数据。 */
@DisplayName("文本协议：读到完整的行结束符才返回一帧")
class FixedDelimiterProtocolTest {
    private final FixedDelimiterProtocol crlf = FixedDelimiterProtocol.crlf(UTF_8);
    private final ProtocolDecoder decoder = crlf.newDecoder();

    private List<Response> receive(String chunk) {
        byte[] bytes = chunk.getBytes(UTF_8);
        return decoder.decode(bytes, 0, bytes.length);
    }

    @Test
    @DisplayName("发送时只写命令正文，协议负责附加 CRLF 或 LF")
    void encodeLineEnding() {
        Command ping = Command.text("PING");
        assertArrayEquals("PING\r\n".getBytes(UTF_8), crlf.newEncoder().encode(ping));
        var lf = FixedDelimiterProtocol.lf(UTF_8);
        assertArrayEquals("PING\n".getBytes(UTF_8), lf.newEncoder().encode(ping));
    }

    @Test
    @DisplayName("完整帧保留行尾，正文不带行尾")
    void frameAndBody() {
        var reply = receive("PONG\r\n").get(0);
        assertArrayEquals("PONG\r\n".getBytes(UTF_8), reply.bytes());
        assertArrayEquals("PONG".getBytes(UTF_8), reply.body());
        assertEquals("PONG", reply.text());
    }

    @Test
    @DisplayName("拆包：正文和 CRLF 都分开到达")
    void fragmentedLine() {
        assertTrue(receive("PO").isEmpty());
        assertTrue(receive("NG\r").isEmpty());
        assertEquals("PONG", receive("\n").get(0).text());
    }

    @Test
    @DisplayName("粘包：两条完整读数和半条读数先后返回")
    void multipleLines() {
        var first = receive("A\r\nB\r\nC");
        assertEquals(List.of("A", "B"), first.stream().map(Response::text).toList());
        assertEquals("CD", receive("D\r\n").get(0).text());
    }

    @Test
    @DisplayName("空行也是完整的一帧")
    void emptyLine() {
        assertEquals("", receive("\r\n").get(0).text());
    }

    @Test
    @DisplayName("上限按单帧的正文字节数计算，允许分隔符跨越两次读取")
    void limitPerFrame() {
        var limited = crlf.withMaxFrameLength(1).newDecoder();
        byte[] input = "A\r\nB\r\n".getBytes(UTF_8);
        assertEquals("A", limited.decode(input, 0, 5).get(0).text());
        assertEquals("B", limited.decode(input, 5, 1).get(0).text());
    }

    @Test
    @DisplayName("单帧正文超长，无论行尾是否到达都要拒绝")
    void oversizedLine() {
        var limited = crlf.withMaxFrameLength(4);
        byte[] input = "12345\r\n".getBytes(UTF_8);
        assertThrows(ProtocolException.class, () -> limited.newDecoder().decode(input, 0, 5));
        assertThrows(ProtocolException.class, () -> limited.newDecoder().decode(input, 0, input.length));
        assertEquals("12345", receive("12345\r\n").get(0).text(), "原协议的上限不变");
    }

    @Test
    @DisplayName("主动清空半帧后，从新数据开始解码")
    void resetClearsPartialLine() {
        assertTrue(receive("OLD").isEmpty());
        decoder.reset();
        assertEquals("NEW", receive("NEW\r\n").get(0).text());
    }

    @Test
    @DisplayName("即使长度为零，也必须校验读取起点")
    void invalidSlice() {
        byte[] input = new byte[2];
        assertThrows(IndexOutOfBoundsException.class, () -> decoder.decode(input, 3, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> decoder.decode(input, 1, Integer.MAX_VALUE));
        assertTrue(decoder.decode(input, 2, 0).isEmpty());
    }

    @Test
    void largeLineInSmallChunksAndSplitCrLf() {
        byte[] bytes = "0123456789abcdef".getBytes(UTF_8);
        for (int i = 0; i < 65536; i++) assertTrue(decoder.decode(bytes, 0, bytes.length).isEmpty());
        assertTrue(receive("\r").isEmpty());
        assertTrue(decoder.hasPartialFrame());
        assertEquals(1024 * 1024 + 2, receive("\n").get(0).length());
        assertFalse(decoder.hasPartialFrame());
        receive("A\r");
        decoder.reset();
        assertEquals("\nB", receive("\nB\r\n").get(0).text());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("主分隔符用于发送，接收兼容 CRLF、LF 和二进制结束符")
    void alternativeDelimiters(boolean kmp) {
        byte[] primary = "\r\n".getBytes(UTF_8);
        byte[] binary = {0, (byte) 0xff};
        var protocol = FixedDelimiterProtocol.of(primary, UTF_8, new byte[]{10}, binary);
        if (kmp) protocol = protocol.withKmp();
        primary[0] = 0;
        binary[0] = 1;
        assertArrayEquals("A\r\n".getBytes(UTF_8), protocol.newEncoder().encode(Command.text("A")));
        var input = new byte[]{'A', 13, 10, 'B', 10, 0, (byte) 0xff};
        var frames = protocol.newDecoder().decode(input, 0, input.length);
        assertEquals(List.of("A", "B", ""), frames.stream().map(Response::text).toList());
        assertArrayEquals(new byte[]{0, (byte) 0xff}, frames.get(2).bytes());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("重叠前缀跨任意切分位置，连续分隔符形成空帧")
    void overlappingPrefixes(boolean kmp) {
        var protocol = FixedDelimiterProtocol.of("AAB".getBytes(UTF_8), UTF_8).withMaxFrameLength(1);
        if (kmp) protocol = protocol.withKmp();
        byte[] data = "AAABAABXAAB".getBytes(UTF_8);
        for (int chunk = 1; chunk <= data.length; chunk++) {
            var dec = protocol.newDecoder();
            var frames = new java.util.ArrayList<Response>();
            for (int i = 0; i < data.length; i += chunk) {
                frames.addAll(dec.decode(data, i, Math.min(chunk, data.length - i)));
            }
            assertEquals(List.of("A", "", "X"), frames.stream().map(Response::text).toList());
            assertFalse(dec.hasPartialFrame());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void prefixMismatchRestoresBodyLimit(boolean kmp) {
        var p = FixedDelimiterProtocol.of("<END>".getBytes(UTF_8), UTF_8);
        var dec = (kmp ? p.withKmp() : p).withMaxFrameLength(1).newDecoder();
        assertTrue(dec.decode("A<EN".getBytes(UTF_8), 0, 4).isEmpty());
        assertThrows(ProtocolException.class, () -> dec.decode(new byte[]{'X'}, 0, 1));
        assertFalse(dec.hasPartialFrame());
        assertEquals("A", dec.decode("A<END>".getBytes(UTF_8), 0, 6).get(0).text());
        assertThrows(IllegalArgumentException.class, () -> FixedDelimiterProtocol.of(new byte[0], UTF_8));
        assertThrows(IllegalArgumentException.class, () -> FixedDelimiterProtocol.of(new byte[]{0}, UTF_8, new byte[0]));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("同一个协议创建的两个解码器独立保存分隔符进度")
    void decoderProgressIsLocal(boolean kmp) {
        var base = FixedDelimiterProtocol.of("AAB".getBytes(UTF_8), UTF_8);
        var shared = kmp ? base.withKmp() : base;
        var left = shared.newDecoder();
        var right = shared.newDecoder();
        assertTrue(left.decode("LAA".getBytes(UTF_8), 0, 3).isEmpty());
        assertTrue(right.decode("B".getBytes(UTF_8), 0, 1).isEmpty());
        right.reset();
        assertEquals("L", left.decode("B".getBytes(UTF_8), 0, 1).get(0).text());
        assertEquals("R", right.decode("RAAB".getBytes(UTF_8), 0, 4).get(0).text());
    }
}
