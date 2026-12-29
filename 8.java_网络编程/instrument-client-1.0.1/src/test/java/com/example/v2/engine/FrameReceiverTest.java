package com.example.v2.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.example.v2.protocol.DelimiterProtocol;
import com.example.v2.transport.Connection;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

class FrameReceiverTest {

    @Test
    @DisplayName("线程启动前调用 stop —— 接收器不会重新进入读取循环")
    void stopBeforeRunPreventsReading() {
        AtomicInteger readCount = new AtomicInteger();
        AtomicReference<Throwable> reportedError = new AtomicReference<>();
        Connection connection = new Connection() {
            @Override
            public void connect() {
            }

            @Override
            public int read(byte[] buffer) throws IOException {
                readCount.incrementAndGet();
                throw new IOException("unexpected read");
            }

            @Override
            public void write(byte[] data) {
            }

            @Override
            public boolean isConnected() {
                return true;
            }

            @Override
            public void close() {
            }
        };
        try (var dispatcher = new ResponseRouter(1)) {
            FrameReceiver receiver = new FrameReceiver(connection,
                    DelimiterProtocol.crlf(StandardCharsets.UTF_8).newDecoder(),
                    new PendingRequests(), dispatcher, 16, reportedError::set);

            receiver.stop();
            receiver.run();

            assertEquals(0, readCount.get());
            assertNull(reportedError.get());
        }
    }
}
