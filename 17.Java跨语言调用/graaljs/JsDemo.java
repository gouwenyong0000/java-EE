import java.nio.file.Files;
import java.nio.file.Path;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;

public class JsDemo {
    public static void main(String[] args) throws Exception {
        String script = Files.readString(Path.of("rules.js"));
        try (Context js = Context.newBuilder("js")
                .allowHostAccess(HostAccess.NONE)
                .allowHostClassLookup(name -> false)
                .build()) {
            js.eval("js", script);
            Value inspect = js.getBindings("js").getMember("inspect");
            if (inspect == null || !inspect.canExecute()) {
                throw new IllegalStateException("Missing function inspect");
            }
            String[] inputs = args.length == 0
                    ? new String[]{"\u4f60\u597d Java", "A\uD83D\uDE00B"} : args;
            for (String text : inputs) {
                Value result = inspect.execute(text);
                int size = result.getMember("size").asInt();
                boolean accepted = result.getMember("accepted").asBoolean();
                System.out.println("count = " + size + ", accepted = " + accepted);
            }
        } catch (PolyglotException e) {
            System.err.println("JS error: " + e.getMessage());
            throw e;
        }
    }
}
