package bench;

import com.sun.jna.Library;
import com.sun.jna.Native;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;
import static java.lang.foreign.ValueLayout.*;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 5, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Fork(value = 2, jvmArgsAppend = "--enable-native-access=ALL-UNNAMED")
public class NativeBench {
    public interface Calc extends Library {
        long add(int a, int b);
        long sum_array(int[] data, int length);
    }

    private static native long addNative(int a, int b);
    private static native long sumNative(int[] data);

    private static final Path LIB = Path.of("target", System.mapLibraryName("benchcalc")).toAbsolutePath();
    static { System.load(LIB.toString()); }
    private static final Calc JNA = Native.load(LIB.toString(), Calc.class);
    private static final SymbolLookup SYMBOLS = SymbolLookup.loaderLookup();
    private static final MethodHandle ADD = Linker.nativeLinker().downcallHandle(
            SYMBOLS.find("add").orElseThrow(),
            FunctionDescriptor.of(JAVA_LONG, JAVA_INT, JAVA_INT));
    private static final MethodHandle SUM = Linker.nativeLinker().downcallHandle(
            SYMBOLS.find("sum_array").orElseThrow(),
            FunctionDescriptor.of(JAVA_LONG, ADDRESS, JAVA_INT));

    private int a = 20, b = 22;
    private final int[] data = new int[1024];
    private Arena arena;
    private MemorySegment cached;

    @Setup
    public void setup() throws Throwable {
        long expected = 0;
        for (int i = 0; i < data.length; i++) {
            data[i] = i - 100;
            expected += data[i];
        }
        arena = Arena.ofConfined();
        cached = arena.allocateFrom(JAVA_INT, data);
        if (jniAdd() != 42 || jnaAdd() != 42 || ffmAdd() != 42 ||
                jniSum() != expected || jnaSum() != expected ||
                ffmSum() != expected || ffmCached() != expected) {
            throw new AssertionError("C result mismatch");
        }
    }

    @TearDown public void close() { arena.close(); }

    @Benchmark public long jniAdd() { return addNative(a, b); }
    @Benchmark public long jnaAdd() { return JNA.add(a, b); }
    @Benchmark public long ffmAdd() throws Throwable { return (long) ADD.invokeExact(a, b); }

    @Benchmark public long jniSum() { return sumNative(data); }
    @Benchmark public long jnaSum() { return JNA.sum_array(data, data.length); }
    @Benchmark public long ffmSum() throws Throwable {
        try (Arena temp = Arena.ofConfined()) {
            MemorySegment copy = temp.allocateFrom(JAVA_INT, data);
            return (long) SUM.invokeExact(copy, data.length);
        }
    }

    @Benchmark public long ffmCached() throws Throwable {
        return (long) SUM.invokeExact(cached, data.length);
    }
}
