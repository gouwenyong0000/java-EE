import com.sun.jna.Library;
import com.sun.jna.Native;
import java.nio.file.Path;

public class JnaDemo {
    public interface Calc extends Library {
        long add(int a, int b);
        long sum_array(int[] items, int size);
    }

    static long sum(Calc calc, int[] items) {
        return items.length == 0 ? 0 : calc.sum_array(items, items.length);
    }

    public static void main(String[] args) throws Exception {
        Path library = Path.of("target", System.mapLibraryName("calc")).toRealPath();
        Calc calc = Native.load(library.toString(), Calc.class);
        System.out.println(calc.add(20, 22));
        System.out.println(calc.add(Integer.MAX_VALUE, 1));
        System.out.println(sum(calc, new int[]{10, -2, 34}));
    }
}
