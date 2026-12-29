import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;

// One registration, one native worker, one Java owner.
abstract class Session implements AutoCloseable {
    private static final Set<Session> LIVE = ConcurrentHashMap.newKeySet();
    private final Thread owner = Thread.currentThread();
    private final AtomicReference<Throwable> error = new AtomicReference<>();
    private final IntConsumer listener;
    private boolean closed;

    Session(IntConsumer listener) {
        this.listener = listener;
    }

    static String library(String name) {
        return Path.of("target", System.mapLibraryName(name)).toAbsolutePath().toString();
    }

    // Entered by the C worker. No exception may cross the callback boundary.
    public final int dispatch(int event) {
        try {
            if (Thread.currentThread() == owner) throw new AssertionError("not a worker");
            listener.accept(event);
            return 0;
        } catch (Throwable cause) {
            error.compareAndSet(null, cause);
            return -1;
        }
    }

    abstract boolean register(int count) throws Throwable;
    abstract void stopNative() throws Throwable;
    abstract int joinNative() throws Throwable;
    void release() {}

    final Session start(int count) {
        checkOwner();
        if (closed || !LIVE.add(this)) throw new IllegalStateException("already used");
        try {
            if (!register(count)) throw new IllegalStateException("registration failed");
            return this;
        } catch (Throwable t) {
            dispose(); // register must not throw after successfully starting the worker
            throw unchecked(t);
        }
    }

    private void checkOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("owner thread only");
    }

    final void requestStop() {
        checkOwner();
        if (closed) return;
        if (!LIVE.contains(this)) throw new IllegalStateException("not started");
        try { stopNative(); }
        catch (Throwable t) { throw unchecked(t); }
    }

    final int awaitAndUnregister() {
        checkOwner();
        if (closed) throw new IllegalStateException("already closed");
        if (!LIVE.contains(this)) throw new IllegalStateException("not started");
        int status;
        try { status = joinNative(); }
        catch (Throwable t) { throw unchecked(t); }
        if (status < 0) throw new IllegalStateException("join failed; registration retained");
        dispose();
        Throwable cause = error.get();
        if (cause != null) throw unchecked(cause);
        if (status == 1) throw new IllegalStateException("native callback failed");
        return status;
    }

    private void dispose() {
        closed = true;
        LIVE.remove(this);
        release();
    }

    @Override public final void close() {
        checkOwner();
        if (!closed && LIVE.contains(this)) {
            requestStop();
            awaitAndUnregister();
        }
    }

    static int liveCount() { return LIVE.size(); }

    private static RuntimeException unchecked(Throwable t) {
        if (t instanceof Error e) throw e;
        return t instanceof RuntimeException r ? r : new IllegalStateException(t);
    }
}
