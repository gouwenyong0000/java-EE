package com.example.v2.integration;

import com.example.v2.api.ResponseMatcher;
import com.example.v2.client.InstrumentClients;
import com.example.v2.client.DeviceGroup;
import com.example.v2.model.*;
import org.junit.jupiter.api.Test;

import java.io.*;
import java.lang.management.ManagementFactory;
import java.net.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

/** 默认短测。通过系统属性延长同一进程的运行时间，逐轮校验设备和请求归属。 */
class DeviceSoakTest {
    private final AtomicInteger opened = new AtomicInteger();
    private final AtomicInteger released = new AtomicInteger();
    private final Set<Long> baseline = new HashSet<>();

    private int liveWorkers() {
        int count = 0;
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            String name = thread.getName();
            if (!baseline.contains(thread.getId()) && (name.startsWith("instrument-v2-receiver-")
                    || name.startsWith("instrument-v2-devices-") || name.startsWith("soak-peer-"))) count++;
        }
        return count;
    }

    private void sample(PrintWriter csv, String phase, int round, long requests, long worstP99) {
        if (Boolean.getBoolean("v2.soak.gc")) System.gc();
        csv.printf("%d,%d,%s,%d,%d,%d,%d,%d,%d,%d,%d%n", System.currentTimeMillis(),
                ProcessHandle.current().pid(), phase, round, requests, opened.get(), released.get(),
                liveWorkers(), ManagementFactory.getThreadMXBean().getThreadCount(),
                ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(), worstP99);
        assertFalse(csv.checkError(), "不能写入采样文件");
    }

    /** 每台模拟仪器有自己的端口和应答前缀，断线后仍接受下一次连接。 */
    private void serve(ServerSocket server, String id) throws IOException {
        while (!server.isClosed()) {
            Socket socket;
            try { socket = server.accept(); }
            catch (SocketException stopped) {
                if (server.isClosed()) return;
                throw stopped;
            }
            opened.incrementAndGet();
            try (socket; var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), UTF_8))) {
                socket.setSoTimeout(30000);
                for (String cmd; (cmd = reader.readLine()) != null;) {
                    if ("DROP".equals(cmd)) break;
                    socket.getOutputStream().write((id + "/" + cmd + "\r\n").getBytes(UTF_8));
                }
            } finally { released.incrementAndGet(); }
        }
    }

    @Test
    void repeatedBatchesAndFaultRecoveryInOneJvm() throws Exception {
        int devices = Integer.getInteger("v2.devices", 4);
        int seconds = Integer.getInteger("v2.soak.seconds", 0);
        int interval = Integer.getInteger("v2.soak.sampleSeconds", 30);
        int pause = Integer.getInteger("v2.soak.pauseMs", 10);
        assertTrue(devices > 0 && seconds >= 0 && interval > 0 && pause >= 0 && pause < 10000);
        var peers = Executors.newFixedThreadPool(devices, r -> {
            var t = new Thread(r);
            t.setName("soak-peer-" + t.getId());
            t.setDaemon(true);
            return t;
        });
        Thread.getAllStackTraces().keySet().forEach(t -> baseline.add(t.getId()));
        var ports = new ArrayList<ServerSocket>();
        var scripts = new ArrayList<Future<?>>();
        var once = new RequestOptions(Duration.ofSeconds(5), false, 0);
        int rounds = 0;
        int faults = 0;
        long maxP99 = 0;
        var path = Path.of("target", "v2-soak-" + devices + ".csv");
        try (var csv = new PrintWriter(Files.newBufferedWriter(path, UTF_8))) {
            csv.println("epochMs,pid,phase,round,verified,accepted,released,ownedThreads,jvmThreads,heapBytes,maxDeviceP99Nanos");
            sample(csv, "start", 0, 0, 0);
            try (var group = InstrumentClients.group(Math.min(devices, 16), devices * 2)) {
                for (int i = 0; i < devices; i++) {
                    String id = "D" + i;
                    var server = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
                    ports.add(server);
                    scripts.add(peers.submit(() -> { serve(server, id); return null; }));
                    group.register(id, InstrumentClients.tcp("127.0.0.1", server.getLocalPort()));
                }
                group.connectAll().get(30, SECONDS).forEach((id, result) -> assertTrue(result.success(), id));
                long start = System.nanoTime();
                long nextSample = start;
                do {
                    // 每隔一百轮轮换一台故障设备，下一批必须自动恢复，其他设备无需重连。
                    if (rounds % 100 == 1) {
                        String id = "D" + (faults++ % devices);
                        var lost = group.query(Map.of(id, Command.text("DROP")), ResponseMatcher.any(), once)
                                .get(10, SECONDS).get(id);
                        assertInstanceOf(com.example.v2.exception.ConnectionException.class, lost.error());
                    }
                    String query = "Q" + rounds++;
                    var replies = group.queryAll(Command.text(query), ResponseMatcher.any(), once).get(30, SECONDS);
                    assertEquals(devices, replies.size());
                    replies.forEach((id, result) -> {
                        if (!result.success()) throw new AssertionError(id + "/" + query, result.error());
                        assertEquals(id + "/" + query, result.value().text());
                    });
                    if (System.nanoTime() >= nextSample || rounds == 5) {
                        var metrics = group.metrics().values();
                        assertEquals(0, metrics.stream().mapToInt(ClientMetrics::inFlight).sum());
                        maxP99 = metrics.stream().mapToLong(ClientMetrics::p99LatencyNanos).max().orElseThrow();
                        sample(csv, "load", rounds, (long) rounds * devices, maxP99);
                        nextSample = System.nanoTime() + SECONDS.toNanos(interval);
                    }
                    if (pause > 0) Thread.sleep(pause);
                } while (rounds < 5 || System.nanoTime() - start < SECONDS.toNanos(seconds));
                assertEquals(faults, group.metrics().values().stream().mapToLong(ClientMetrics::reconnects).sum());
                assertEquals(devices + faults, opened.get());
            } finally {
                for (var port : ports) port.close();
                peers.shutdown();
                if (!peers.awaitTermination(5, SECONDS)) peers.shutdownNow();
            }
            for (var script : scripts) script.get(2, SECONDS);
            long limit = System.nanoTime() + SECONDS.toNanos(5);
            while (liveWorkers() != 0 && System.nanoTime() < limit) Thread.sleep(20);
            sample(csv, "closed", rounds, (long) rounds * devices, maxP99);
            assertEquals(opened.get(), released.get());
            assertEquals(0, liveWorkers());
        }
    }
}
