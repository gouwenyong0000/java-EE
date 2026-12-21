package com.example.v2.protocol;

import com.example.v2.core.model.Command;
import com.example.v2.core.model.Response;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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
}
