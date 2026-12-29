import jep.Interpreter;
import jep.SharedInterpreter;
import java.util.List;
import java.nio.file.Files;
import java.nio.file.Path;

public class JepDemo {
    public static void main(String[] args) throws Exception {
        String script = Files.readString(Path.of("analysis.py"));
        try (Interpreter py = new SharedInterpreter()) {
            py.exec(script);
            String text = args.length == 0 ? "\u4f60\u597d Java" : args[0];
            py.set("text", text);
            py.exec("n = count(text)");
            System.out.println("count = " + py.getValue("n", Long.class));
            Object result = py.invoke("total", List.of("Java", "Python", "JS"));
            System.out.println("total = " + ((Number) result).longValue());
        }
    }
}
