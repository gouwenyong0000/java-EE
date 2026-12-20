package com.example.v2.bootstrap;

import com.example.v2.api.InstrumentClient;

import static org.junit.jupiter.api.Assertions.*;

import com.example.v2.core.config.ClientConfig;
import com.example.v2.core.model.ConnectionState;
import com.example.v2.protocol.FixedDelimiterProtocol;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;

class ConnectionManagerTest {
    @Test
    void removeClosesOnlyTheSelectedClientAndCloseReleasesTheRest() {
        var address = new InetSocketAddress("127.0.0.1", 9000);
        var protocol = FixedDelimiterProtocol.lf(StandardCharsets.UTF_8);
        var config = ClientConfig.defaults();
        var manager = new ConnectionManager();
        InstrumentClient second;
        try (manager) {
            UUID firstId = manager.add(address, protocol, config);
            UUID secondId = manager.add(address, protocol, config);
            InstrumentClient first = manager.get(firstId);
            second = manager.get(secondId);

            manager.remove(firstId);
            assertTrue(manager.find(firstId).isEmpty());
            assertEquals(Set.of(secondId), manager.ids());
            assertEquals(ConnectionState.CLOSED, first.diagnostics().currentState());
            assertEquals(ConnectionState.NEW, second.diagnostics().currentState());
        }
        assertTrue(manager.ids().isEmpty());
        assertThrows(IllegalStateException.class, () -> manager.add(address, protocol, config));
        assertEquals(ConnectionState.CLOSED, second.diagnostics().currentState());
    }
}
