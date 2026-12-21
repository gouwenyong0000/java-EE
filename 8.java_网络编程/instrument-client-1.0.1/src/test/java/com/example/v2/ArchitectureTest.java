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
    private static final Map<String, Set<String>> ALLOWED = Map.of(
            "core", Set.of(),
            "api", Set.of("core", "protocol"),
            "protocol", Set.of("core"),
            "transport", Set.of("core"),
            "client", Set.of("api", "core", "protocol", "transport"),
            "bootstrap", Set.of("api", "core", "protocol", "client", "transport"),
            "example", Set.of("bootstrap", "api", "core", "protocol"));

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
            String from = source.split("\\.")[0];
            String to = target.split("\\.")[0];
            String message = source + " -> " + target;
            assertTrue(from.equals(to) || ALLOWED.getOrDefault(from, Set.of()).contains(to), message);
            if (from.equals("client")) assertFalse(target.startsWith("transport.tcp"), message);
        }
        assertTrue(graph.getOrDefault("client", Set.of()).contains("api"), output::toString);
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
