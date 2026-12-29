import java.lang.foreign.*;
import java.lang.invoke.*;
import java.nio.file.Path;
import static java.lang.foreign.ValueLayout.*;

final class FfmStream extends Pipeline {
    private static final Linker LINKER = Linker.nativeLinker();
    private static final SymbolLookup LIB =
            SymbolLookup.libraryLookup(Path.of(library("stream")), Arena.global());
    private static MethodHandle bind(String name, FunctionDescriptor type) {
        return LINKER.downcallHandle(LIB.find(name).orElseThrow(), type);
    }
    private static final MethodHandle OPEN = bind("streams_open",
            FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT, JAVA_INT));
    private static final MethodHandle STOP = bind("streams_stop", FunctionDescriptor.ofVoid(ADDRESS));
    private static final MethodHandle JOIN = bind("streams_join", FunctionDescriptor.of(JAVA_INT, ADDRESS));

    private Arena arena;
    private MemorySegment group;

    private int onData(MemorySegment data, int size) {
        try {
            if (size != WIDTH || data.address() == 0) throw new IllegalArgumentException("payload");
            return accept(data.reinterpret(size).toArray(JAVA_BYTE));
        } catch (Throwable t) { return fail(t); }
    }

    boolean open(int p, int n) throws Throwable {
        arena = Arena.ofShared();
        MethodHandle target = MethodHandles.lookup().findVirtual(FfmStream.class, "onData",
                MethodType.methodType(int.class, MemorySegment.class, int.class)).bindTo(this);
        MemorySegment stub = LINKER.upcallStub(target,
                FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT), arena);
        group = (MemorySegment) OPEN.invokeExact(stub, p, n);
        return !group.equals(MemorySegment.NULL);
    }
    void stop() throws Throwable { STOP.invokeExact(group); }
    int join() throws Throwable { return (int) JOIN.invokeExact(group); }
    void release() { if (arena != null) arena.close(); }

    public static void main(String[] args) throws Throwable {
        Demo.run("FFM", FfmStream::new, args);
    }
}
