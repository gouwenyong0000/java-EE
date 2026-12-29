import java.lang.foreign.*;
import java.lang.invoke.*;
import java.util.function.IntUnaryOperator;
import static java.lang.foreign.ValueLayout.*;

public class FfmLab implements Lab {
    private static final Linker LINKER = Linker.nativeLinker();
    private static final StructLayout POINT = MemoryLayout.structLayout(
            JAVA_INT.withName("x"), MemoryLayout.paddingLayout(4), JAVA_DOUBLE.withName("y"));
    private static final long Y = POINT.byteOffset(MemoryLayout.PathElement.groupElement("y"));
    private static final FunctionDescriptor VISITOR =
            FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS);

    private final SymbolLookup symbols;

    FfmLab(Arena lifetime) throws Throwable {
        symbols = SymbolLookup.libraryLookup(Lab.library("lab"), lifetime);
        Lab.check(POINT.byteSize() == (int) bind("point_size", JAVA_INT).invokeExact());
        Lab.check(Y == (int) bind("point_y_offset", JAVA_INT).invokeExact());
    }

    private MethodHandle bind(String name, MemoryLayout result, MemoryLayout... args) {
        FunctionDescriptor type = result == null ? FunctionDescriptor.ofVoid(args)
                                                : FunctionDescriptor.of(result, args);
        return LINKER.downcallHandle(symbols.find(name).orElseThrow(), type);
    }

    public int greetBytes(byte[] name, byte[] out) throws Throwable {
        if (name.length == 0 || name[name.length - 1] != 0 || out.length == 0) return -1;
        MethodHandle greet = bind("greet", JAVA_INT, ADDRESS, ADDRESS, JAVA_INT);
        try (Arena temp = Arena.ofConfined()) {
            MemorySegment src = temp.allocateFrom(JAVA_BYTE, name);
            MemorySegment dst = temp.allocate(out.length);
            int n = (int) greet.invokeExact(src, dst, out.length);
            if (n >= 0) MemorySegment.ofArray(out).copyFrom(dst);
            return n;
        }
    }

    public void reverse(int[] items) throws Throwable {
        if (items.length < 2) return;
        MethodHandle reverse = bind("reverse_items", null, ADDRESS, JAVA_INT);
        try (Arena temp = Arena.ofConfined()) {
            MemorySegment data = temp.allocateFrom(JAVA_INT, items);
            reverse.invokeExact(data, items.length);
            MemorySegment.ofArray(items).copyFrom(data);
        }
    }

    public Point change(Point input) throws Throwable {
        MethodHandle change = bind("swap_sign", null, ADDRESS);
        try (Arena temp = Arena.ofConfined()) {
            MemorySegment p = temp.allocate(POINT);
            p.set(JAVA_INT, 0, input.x());
            p.set(JAVA_DOUBLE, Y, input.y());
            change.invokeExact(p);
            return new Point(p.get(JAVA_INT, 0), p.get(JAVA_DOUBLE, Y));
        }
    }

    public int readBox(int value) throws Throwable {
        MethodHandle create = bind("box_new", ADDRESS, JAVA_INT);
        MethodHandle read = bind("box_read", JAVA_INT, ADDRESS, ADDRESS);
        MethodHandle free = bind("box_free", null, ADDRESS);
        MemorySegment box = (MemorySegment) create.invokeExact(value);
        if (box.equals(MemorySegment.NULL)) throw new IllegalStateException("box_new failed");
        try (Arena temp = Arena.ofConfined()) {
            MemorySegment out = temp.allocate(JAVA_INT);
            Lab.check((int) read.invokeExact(box, out) == 0);
            return out.get(JAVA_INT, 0);
        } finally {
            free.invokeExact(box);
        }
    }

    private static int onVisit(Guard guard, int value, MemorySegment context) {
        return guard.apply(value);
    }

    public long visit(IntUnaryOperator action) throws Throwable {
        Guard guard = new Guard(action);
        MethodHandle target = MethodHandles.lookup().findStatic(FfmLab.class, "onVisit",
                MethodType.methodType(int.class, Guard.class, int.class, MemorySegment.class))
                .bindTo(guard);
        MethodHandle visit = bind("visit_three", JAVA_LONG, ADDRESS, ADDRESS);
        try (Arena temp = Arena.ofConfined()) {
            MemorySegment stub = LINKER.upcallStub(target, VISITOR, temp);
            long total = (long) visit.invokeExact(stub, MemorySegment.NULL);
            return guard.finish(total);
        }
    }

    public static void main(String[] args) throws Throwable {
        try (Arena lifetime = Arena.ofConfined()) {
            new FfmLab(lifetime).run();
        }
    }
}
