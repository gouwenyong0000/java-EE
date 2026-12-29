package com.example;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** 两版默认二进制协议共用线上的固定样本，避免编码器与解码器同时出错却互相抵消。 */
class LengthFieldRecoveryTest {
    private static final HexFormat HEX = HexFormat.ofDelimiter(" ");
    private static final String OK = "aa 00 02 4f 4b ac";

    @ParameterizedTest(name = "坏帧 {0} 后紧接 OK，枚举全部单切点和逐字节输入")
    @ValueSource(strings = {
            "aa 00 01",             // 错误长度覆盖了下一帧的 AA 00
            "aa 00 03 aa 01 00 01", // 内部伪帧声明 256 字节
            "aa 00 03 aa 00 01 01", // 内部伪帧恰好能借下一帧头 AA 通过校验
            "aa 00 00 00"           // 空正文的校验失败，后面直接跟合法帧
    })
    void recoverAcrossReads(String bad) {
        byte[] bytes = HEX.parseHex(bad + " " + OK);
        // 0 表示逐字节喂入，其余值表示第一次 read 的长度，含整段一次到齐。
        for (int split = 0; split <= bytes.length; split++) {
            var v1 = new com.example.v1.protocol.LengthFieldProtocol();
            var v2 = com.example.v2.protocol.LengthFieldProtocol.defaults(UTF_8).newDecoder();
            var first = new ArrayList<String>();
            var second = new ArrayList<String>();
            for (int offset = 0; offset < bytes.length; ) {
                int count = offset == 0 ? split : bytes.length - offset;
                if (split == 0) count = 1;
                v1.decode(bytes, offset, count).forEach(frame -> first.add(HEX.formatHex(frame.bytes())));
                v2.decode(bytes, offset, count).forEach(frame -> second.add(HEX.formatHex(frame.bytes())));
                offset += count;
            }
            String where = split == 0 ? "逐字节" : "切点 " + split;
            assertAll(where,
                    () -> assertEquals(List.of(OK), first, "V1 完整帧"),
                    () -> assertFalse(v1.hasPartialFrame(), "V1 残余数据"),
                    () -> assertEquals(List.of(OK), second, "V2 完整帧"),
                    () -> assertFalse(v2.hasPartialFrame(), "V2 残余数据"));
        }
    }

    @Test
    @DisplayName("丢弃上批的伪帧头后，新帧分两次补齐，保持新请求的归属")
    void invalidHistoryThenNewPartial() {
        var v1 = new com.example.v1.protocol.LengthFieldProtocol();
        var v2 = com.example.v2.protocol.LengthFieldProtocol.defaults(UTF_8).newDecoder();
        byte[] bad = HEX.parseHex("aa 00 03 aa 01 00 01");
        byte[] ok = HEX.parseHex(OK);
        assertTrue(v1.decode(bad, 0, bad.length).isEmpty());
        assertTrue(v2.decode(bad, 0, bad.length).isEmpty());
        assertTrue(v1.decode(ok, 0, 2).isEmpty());
        assertTrue(v2.decode(ok, 0, 2).isEmpty());
        assertTrue(v1.discardedPartialFrame());
        assertTrue(v2.discardedPartialFrame());
        assertArrayEquals(ok, v1.decode(ok, 2, 4).get(0).bytes());
        assertArrayEquals(ok, v2.decode(ok, 2, 4).get(0).bytes());
        assertFalse(v1.discardedPartialFrame());
        assertFalse(v2.discardedPartialFrame());
    }

    @Test
    @DisplayName("重置后不能用旧的坏帧边界跳过新连接的空正文帧")
    void resetAlsoClearsOverlap() {
        var v1 = new com.example.v1.protocol.LengthFieldProtocol();
        var v2 = com.example.v2.protocol.LengthFieldProtocol.defaults(UTF_8).newDecoder();
        byte[] bad = HEX.parseHex("aa 00 03 aa 01 00 01");
        assertTrue(v1.decode(bad, 0, bad.length).isEmpty());
        assertTrue(v2.decode(bad, 0, bad.length).isEmpty());
        v1.clearCache();
        v2.reset();
        assertFalse(v1.hasPartialFrame());
        assertFalse(v2.hasPartialFrame());
        byte[] empty = HEX.parseHex("aa 00 00 aa");
        assertArrayEquals(empty, v1.decode(empty, 0, empty.length).get(0).bytes());
        assertArrayEquals(empty, v2.decode(empty, 0, empty.length).get(0).bytes());
    }
}
