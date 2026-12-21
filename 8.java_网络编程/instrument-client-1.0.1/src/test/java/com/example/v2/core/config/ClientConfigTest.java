package com.example.v2.core.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static java.time.Duration.ZERO;
import static org.junit.jupiter.api.Assertions.*;

class ClientConfigTest {
    private static final Duration SECOND = Duration.ofSeconds(1);

    @Test
    @DisplayName("默认建连 5 秒、等响应 10 秒，最多额外尝试建连 3 次")
    void defaults() {
        var config = ClientConfig.defaults();
        assertEquals(Duration.ofSeconds(5), config.connectTimeout());
        assertEquals(Duration.ofSeconds(10), config.responseTimeout());
        assertEquals(3, config.maxReconnectAttempts());
    }

    @Test
    @DisplayName("建连与响应超时必须为正，Socket 的建连时限至少为 1 毫秒")
    void timeoutRanges() {
        assertThrows(IllegalArgumentException.class, () -> new ClientConfig(ZERO, SECOND, ZERO, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new ClientConfig(Duration.ofNanos(1), SECOND, ZERO, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new ClientConfig(SECOND, ZERO, ZERO, 0, 1));
    }

    @Test
    @DisplayName("可以禁用重连，队列至少能放一帧")
    void retriesAndCapacity() {
        assertDoesNotThrow(() -> new ClientConfig(SECOND, SECOND, ZERO, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new ClientConfig(SECOND, SECOND, SECOND.negated(), 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new ClientConfig(SECOND, SECOND, ZERO, -1, 1));
        assertThrows(IllegalArgumentException.class, () -> new ClientConfig(SECOND, SECOND, ZERO, 0, 0));
    }
}
