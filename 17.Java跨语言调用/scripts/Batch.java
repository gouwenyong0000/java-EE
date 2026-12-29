import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

public class Batch {
    public static void main(String[] args) throws Exception {
        String python = System.getenv().getOrDefault("PYTHON", "python");
        Process child = new ProcessBuilder(python, "-X", "utf8", "batch.py")
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            String json = "[\"Java\",\"Python\",\"JS\"]";
            try (var input = child.getOutputStream()) {
                input.write(json.getBytes(StandardCharsets.UTF_8));
            }
            if (!child.waitFor(5, TimeUnit.SECONDS)) throw new IllegalStateException("Timeout");
            if (child.exitValue() != 0) throw new IllegalStateException("exit=" + child.exitValue());
            try (var reader = child.inputReader(StandardCharsets.UTF_8)) {
                System.out.println("total = " + Integer.parseInt(reader.readLine()));
            }
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor();
        }
    }
}
