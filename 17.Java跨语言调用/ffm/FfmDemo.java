import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;
import static java.lang.foreign.ValueLayout.*;

public class FfmDemo {
    private final MethodHandle add;
    private final MethodHandle sumArray;

    FfmDemo(Path library, Arena lifetime) {
        SymbolLookup symbols = SymbolLookup.libraryLookup(library, lifetime);
        Linker linker = Linker.nativeLinker();
        add = linker.downcallHandle(
                symbols.find("add").orElseThrow(),
                FunctionDescriptor.of(JAVA_LONG, JAVA_INT, JAVA_INT));
        sumArray = linker.downcallHandle(
                symbols.find("sum_array").orElseThrow(),
                FunctionDescriptor.of(JAVA_LONG, ADDRESS, JAVA_INT));
    }

    long add(int a, int b) throws Throwable {
        return (long) add.invokeExact(a, b);
    }

    long sum(int[] items) throws Throwable {
        if (items.length == 0) return 0;
        try (Arena buffer = Arena.ofConfined()) {
            MemorySegment data = buffer.allocateFrom(JAVA_INT, items);
            return (long) sumArray.invokeExact(data, items.length);
        }
    }

    public static void main(String[] args) throws Throwable {
        Path library = Path.of("target", System.mapLibraryName("calc")).toRealPath();
        try (Arena lifetime = Arena.ofConfined()) {
            FfmDemo calc = new FfmDemo(library, lifetime);
            System.out.println(calc.add(20, 22));
            System.out.println(calc.add(Integer.MAX_VALUE, 1));
            System.out.println(calc.sum(new int[]{10, -2, 34}));
            System.out.println(calc.sum(new int[0]));
        }
    }
}
