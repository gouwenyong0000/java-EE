import java.nio.file.*;
import java.util.List;
import java.util.concurrent.TimeUnit;

public class Call {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            throw new IllegalArgumentException("Usage: java Call.java py|js \"text\"");
        }
        List<String> command = switch (args[0]) {
            case "py" -> List.of(System.getenv().getOrDefault("PYTHON", "python"),
                                 "-X", "utf8", "count.py", args[1]);
            case "js" -> List.of("node", "count.js", args[1]);
            default -> throw new IllegalArgumentException("Choose py or js");
        };
        int count = run(command);
        System.out.println("count = " + count);
    }

    static int run(List<String> command) throws Exception {
        Path dir = Files.createTempDirectory("java-call-");
        Path out = dir.resolve("out.txt");
        Path err = dir.resolve("err.txt");
        try {
            Process child = new ProcessBuilder(command)
                    .redirectOutput(out.toFile())
                    .redirectError(err.toFile())
                    .start();
            try {
                child.getOutputStream().close(); // 本例用命令行传参，关闭子进程的标准输入
                if (!child.waitFor(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Timeout after 5 seconds");
                }
                String log = Files.readString(err).strip();
                if (child.exitValue() != 0) {
                    throw new IllegalStateException("exit=" + child.exitValue() + " " + log);
                }
                if (!log.isEmpty()) System.err.println(log);
                return Integer.parseInt(Files.readString(out).strip());
            } finally {
                if (child.isAlive()) child.destroyForcibly().waitFor();
            }
        } finally {
            Files.deleteIfExists(out);
            Files.deleteIfExists(err);
            Files.deleteIfExists(dir);
        }
    }
}
