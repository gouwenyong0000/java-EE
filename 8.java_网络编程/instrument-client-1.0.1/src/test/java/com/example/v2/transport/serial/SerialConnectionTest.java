package com.example.v2.transport.serial;

import com.example.v2.client.InstrumentClients;
import com.example.v2.engine.DefaultInstrumentClient;
import com.example.v2.config.ClientConfig;
import com.example.v2.exception.ConnectionException;
import com.example.v2.exception.ErrorCode;
import com.example.v2.protocol.DelimiterProtocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(8)
class SerialConnectionTest {
    private static class Stub implements SerialConnection.Port {
        final BlockingQueue<String> input = new LinkedBlockingQueue<>();
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final AtomicInteger closes = new AtomicInteger();
        volatile boolean open;

        public boolean open() { return open = true; }
        public boolean isOpen() { return open; }
        public int read(byte[] data) {
            try {
                String part = input.take();
                if (!open) return -1;
                byte[] value = part.getBytes(UTF_8);
                System.arraycopy(value, 0, data, 0, value.length);
                return value.length;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return -1;
            }
        }
        public int write(byte[] data, int offset, int length) {
            int n = Math.min(2, length);
            bytes.write(data, offset, n);
            if (length == n) {
                input.add("PO");
                input.add("");
                input.add("NG\r\n");
            }
            return n;
        }
        public boolean close() {
            open = false;
            input.offer("");
            closes.incrementAndGet();
            return true;
        }
    }

    @Test
    void shortWritesIdleReadAndNewHandleOnReconnect() {
        Stub first = new Stub();
        Stub second = new Stub();
        var ports = new java.util.ArrayDeque<>(java.util.List.of(first, second));
        try (var client = new DefaultInstrumentClient(DelimiterProtocol.crlf(UTF_8), ClientConfig.defaults(),
                () -> new SerialConnection(ports.remove()))) {
            for (var port : java.util.List.of(first, second)) {
                client.connect();
                assertEquals("PONG", client.sendAndRegex("PING", "PONG").text());
                assertArrayEquals("PING\r\n".getBytes(UTF_8), port.bytes.toByteArray());
                client.disconnect();
                assertEquals(1, port.closes.get());
            }
        }
    }

    @Test
    void closeDuringOpenCannotPublishHandle() throws Exception {
        var opening = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var stub = new Stub() {
            @Override public boolean open() {
                opening.countDown();
                try { assertTrue(proceed.await(3, SECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return super.open();
            }
        };
        var connection = new SerialConnection(stub);
        var task = CompletableFuture.runAsync(connection::connect);
        try {
            assertTrue(opening.await(2, SECONDS));
            connection.close();
        } finally { proceed.countDown(); }
        assertInstanceOf(ConnectionException.class, assertThrows(ExecutionException.class,
                () -> task.get(2, SECONDS)).getCause());
        assertFalse(connection.isConnected());
        connection.close();
        assertEquals(1, stub.closes.get());
    }

    @Test
    void zeroProgressAndClosedDriverAreNotRetried() throws Exception {
        var stub = new Stub() {
            @Override public int write(byte[] data, int offset, int length) { return 0; }
        };
        try (var connection = new SerialConnection(stub)) {
            connection.connect();
            stub.input.add("");
            assertThrows(SocketTimeoutException.class, () -> connection.read(new byte[8]));
            assertThrows(IOException.class, () -> connection.write(new byte[5]));
            var waiting = new FutureTask<>(() -> connection.read(new byte[8]));
            new Thread(waiting).start();
            connection.close();
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class,
                    () -> waiting.get(2, SECONDS)).getCause());
            assertThrows(ConnectionException.class, connection::connect);
        }
        assertEquals(1, stub.closes.get());
    }

    @Test
    void partialOpenFailureReleasesHandleAndInvalidParametersFailEarly() {
        var stub = new Stub() {
            @Override public boolean open() { open = true; return false; }
        };
        var connection = new SerialConnection(stub);
        assertEquals(ErrorCode.CONNECT_FAILED, assertThrows(ConnectionException.class, connection::connect).errorCode());
        assertEquals(1, stub.closes.get());
        var protocol = DelimiterProtocol.crlf(UTF_8);
        assertThrows(IllegalArgumentException.class,
                () -> InstrumentClients.serial(" ", 9600, protocol, ClientConfig.defaults()));
        assertThrows(IllegalArgumentException.class,
                () -> InstrumentClients.serial("COM1", 0, protocol, ClientConfig.defaults()));
        try (var unopened = InstrumentClients.serial("EXAMPLE", 9600, protocol, ClientConfig.defaults())) {
            assertFalse(unopened.isConnected());
        }
    }
}
