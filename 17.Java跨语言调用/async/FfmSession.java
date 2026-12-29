import java.lang.foreign.*;
import java.lang.invoke.*;
import java.nio.file.Path;
import java.util.function.IntConsumer;
import static java.lang.foreign.ValueLayout.*;

final class FfmSession extends Session {
    private static final Linker LINKER = Linker.nativeLinker();
    private static final SymbolLookup LIB =
            SymbolLookup.libraryLookup(Path.of(library("worker")), Arena.global());
    private static MethodHandle bind(String name, FunctionDescriptor type) {
        return LINKER.downcallHandle(LIB.find(name).orElseThrow(), type);
    }
    private static final MethodHandle START = bind("subscribe",
            FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, JAVA_INT));
    private static final MethodHandle STOP = bind("request_stop",
            FunctionDescriptor.ofVoid(ADDRESS));
    private static final MethodHandle JOIN = bind("join_unregister",
            FunctionDescriptor.of(JAVA_INT, ADDRESS));

    private Arena arena;
    private MemorySegment job;

    FfmSession(IntConsumer listener) { super(listener); }

    private int onEvent(int event, MemorySegment context) {
        return dispatch(event);
    }

    boolean register(int count) throws Throwable {
        arena = Arena.ofShared();
        MethodHandle target = MethodHandles.lookup().findVirtual(FfmSession.class, "onEvent",
                MethodType.methodType(int.class, int.class, MemorySegment.class)).bindTo(this);
        MemorySegment stub = LINKER.upcallStub(target,
                FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS), arena);
        job = (MemorySegment) START.invokeExact(stub, MemorySegment.NULL, count);
        return !job.equals(MemorySegment.NULL);
    }
    void stopNative() throws Throwable { STOP.invokeExact(job); }
    int joinNative() throws Throwable { return (int) JOIN.invokeExact(job); }
    void release() {
        if (arena != null) arena.close();
        job = null;
    }

    public static void main(String[] args) throws Exception {
        Demo.run(FfmSession::new);
    }
}
