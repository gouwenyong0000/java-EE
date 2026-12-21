package com.example.v2.api;

import com.example.v2.core.model.Response;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ResponseMatcherTest {
    private final Response voltage = new Response("VOLT:3.30\r\n".getBytes(UTF_8), "VOLT:3.30".getBytes(UTF_8));

    @Test
    @DisplayName("已知正文时用精确匹配，只关心关键字时用包含匹配")
    void exactAndPartialText() {
        assertTrue(ResponseMatcher.equalsText("VOLT:3.30").matches(voltage));
        assertFalse(ResponseMatcher.equalsText("VOLT").matches(voltage));
        assertTrue(ResponseMatcher.contains("VOLT").matches(voltage));
    }

    @Test
    @DisplayName("正则需要覆盖完整正文，不匹配行尾 CRLF")
    void regexMatchesWholeBody() {
        assertTrue(ResponseMatcher.regex("VOLT:\\d+\\.\\d+").matches(voltage));
        assertFalse(ResponseMatcher.regex("\\d+\\.\\d+").matches(voltage));
        assertFalse(ResponseMatcher.regex("VOLT:.*\\r\\n").matches(voltage));
    }

    @Test
    @DisplayName("any 也会接收告警，设备主动上报时应该指定条件")
    void anyAcceptsUnsolicitedFrames() {
        byte[] alarm = "ALARM".getBytes(UTF_8);
        var response = new Response(alarm, alarm);
        assertTrue(ResponseMatcher.any().matches(response));
        assertFalse(ResponseMatcher.contains("VOLT").matches(response));
    }
}
