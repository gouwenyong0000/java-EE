package com.example.v2.core.diagnostics;

import com.example.v2.core.metrics.ClientMetrics;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class ClientDiagnosticsTest {
    @Test
    void identicalCommandsCanFinishInReverseOrder() {
        var diagnostics = new ClientDiagnostics(new InetSocketAddress(0));
        var first = diagnostics.beginRequest("Q", 1);
        var second = diagnostics.beginRequest("Q", 2);
        diagnostics.finishRequest(second, Duration.ofSeconds(1), "timeout");
        diagnostics.finishRequest(first, Duration.ofMillis(10), null);
        var report = diagnostics.getReport();
        assertEquals(2, report.recentRequests().size());
        assertTrue(first.isSuccess());
        assertFalse(second.isSuccess());
        assertEquals("timeout", report.lastError());
        assertEquals(1, report.totalErrors());
    }

    @Test
    void historyIsBoundedAndClearDoesNotResetSharedMetrics() {
        var metrics = new ClientMetrics();
        var diagnostics = new ClientDiagnostics(new InetSocketAddress(0), metrics);
        for (int i = 0; i < 200; i++) diagnostics.recordRequestSent("Q", i);
        metrics.reconnect();
        var report = diagnostics.getReport();
        assertEquals(200, report.totalRequests());
        assertEquals(128, report.recentRequests().size());
        assertEquals(72, report.recentRequests().get(0).sentAtNanos());
        assertEquals(1, report.reconnectCount());
        diagnostics.clear();
        assertEquals(0, diagnostics.getReport().reconnectCount());
        assertEquals(1, metrics.snapshot().reconnects());
    }
}
