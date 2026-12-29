package com.example.v2;

import com.example.v2.api.InstrumentClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;
import java.util.spi.ToolProvider;

import static org.junit.jupiter.api.Assertions.*;

/** 从实际编译产物检查依赖，涵盖全限定名、方法签名及内部类。 */
class ArchitectureTest {
    // 按完整包名核对。传输实现只能由客户端工厂装配，单机引擎只能访问传输契约。
    private static final Map<String, Set<String>> ALLOWED = Map.ofEntries(
            Map.entry("exception", Set.of()),
            Map.entry("model", Set.of("exception")),
            Map.entry("config", Set.of("model")),
            Map.entry("api", Set.of("model", "exception")),
            Map.entry("protocol", Set.of("model", "exception")),
            Map.entry("transport", Set.of()),
            Map.entry("transport.tcp", Set.of("transport", "exception")),
            Map.entry("transport.serial", Set.of("transport", "exception")),
            Map.entry("engine", Set.of("api", "config", "model", "exception", "protocol", "transport")),
            Map.entry("client", Set.of("api", "config", "model", "exception", "protocol", "engine",
                    "transport", "transport.tcp", "transport.serial")),
            Map.entry("example", Set.of("client", "api", "config", "model", "protocol")));

    @Test
    @DisplayName("包之间无循环依赖，客户端只依赖传输接口")
    void packagesAreAcyclicAndOnlyDependOnAllowedLayers() throws Exception {
        var root = Path.of(InstrumentClient.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var output = new StringWriter();
        var writer = new PrintWriter(output, true);
        var jdeps = ToolProvider.findFirst("jdeps").orElseThrow();
        assertEquals(0, jdeps.run(writer, writer, "-verbose:package", "-filter:none",
                root.resolve("com/example/v2").toString()), output::toString);
        var pattern = Pattern.compile("com\\.example\\.v2\\.([\\w.]+)\\s+->\\s+com\\.example\\.v2\\.([\\w.]+)");
        var edges = pattern.matcher(output.toString());
        Map<String, Set<String>> graph = new HashMap<>();
        while (edges.find()) {
            String source = edges.group(1);
            String target = edges.group(2);
            if (source.equals(target)) continue;
            graph.computeIfAbsent(source, key -> new HashSet<>()).add(target);
            assertTrue(ALLOWED.getOrDefault(source, Set.of()).contains(target), source + " -> " + target);
        }
        assertTrue(graph.getOrDefault("engine", Set.of()).contains("api"), output::toString);
        assertTrue(graph.getOrDefault("client", Set.of()).contains("engine"), output::toString);
        var done = new HashSet<String>();
        for (var source : graph.keySet()) visit(source, graph, new LinkedHashSet<>(), done);
    }

    private void visit(String node, Map<String, Set<String>> graph, Set<String> path, Set<String> done) {
        if (done.contains(node)) return;
        assertTrue(path.add(node), () -> "包循环 " + path + " -> " + node);
        for (String next : graph.getOrDefault(node, Set.of())) visit(next, graph, path, done);
        path.remove(node);
        done.add(node);
    }
}
