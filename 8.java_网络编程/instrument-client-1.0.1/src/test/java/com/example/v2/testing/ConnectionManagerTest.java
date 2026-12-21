package com.example.v2.testing;

import com.example.v2.bootstrap.ConnectionManager;
import com.example.v2.core.config.ClientConfig;
import com.example.v2.core.exception.ConnectionException;
import com.example.v2.protocol.FixedDelimiterProtocol;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.NoSuchElementException;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ConnectionManagerTest {
    @Test
    @Timeout(30)
    @DisplayName("两台仪器使用相同命令：移除电压表不影响电流表，管理器关闭时释放剩余连接")
    void twoIndependentDevices() throws Exception {
        var protocol = FixedDelimiterProtocol.crlf(UTF_8);
        var config = ClientConfig.defaults();
        try (var meterA = new TestInstrument(); var meterB = new TestInstrument()) {
            var manager = new ConnectionManager();
            try (manager) {
                var a = manager.add(meterA.address(), protocol, config);
                var b = manager.add(meterB.address(), protocol, config);
                var voltage = manager.get(a);
                var current = manager.get(b);
                meterA.onConnection(peer -> {
                    peer.expect("READ?");
                    peer.reply("3.3V");
                    peer.expectDisconnect();
                });
                meterB.onConnection(peer -> {
                    peer.expect("READ?");
                    peer.reply("2A");
                    peer.expectDisconnect();
                });

                voltage.connect();
                current.connect();

                assertEquals("3.3V", voltage.sendAndRegex("READ?", ".*V").text());
                manager.remove(a);
                assertThrows(ConnectionException.class, voltage::connect);
                assertTrue(manager.find(a).isEmpty());
                assertThrows(NoSuchElementException.class, () -> manager.get(a));
                assertEquals(Set.of(b), manager.ids());
                assertEquals("2A", current.sendAndRegex("READ?", ".*A").text());
            }
            assertTrue(manager.ids().isEmpty());
            assertThrows(IllegalStateException.class, () -> manager.add(meterA.address(), protocol, config));
        }
    }
}
