import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

abstract class Pipeline {
    static final int WIDTH = 64;
    private static final byte[] END = new byte[0];
    private static final Set<Pipeline> LIVE = ConcurrentHashMap.newKeySet();
    enum Policy { WAIT, DROP }
    record Result(long received, long accepted, long dropped, long processed, long nanos) {
        double rate() { return processed * 1e9 / nanos; }
    }
    @FunctionalInterface interface Handler { void process(byte[] data) throws Exception; }
    @FunctionalInterface interface Control { void afterOpen(Pipeline pipeline) throws Throwable; }

    private final LongAdder received = new LongAdder(), accepted = new LongAdder();
    private final LongAdder dropped = new LongAdder(), processed = new LongAdder();
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    final CountDownLatch full = new CountDownLatch(1);
    CyclicBarrier overlapProbe; // set only in the one-event concurrency test
    private volatile ArrayBlockingQueue<byte[]> queue;
    private Policy policy;
    private Handler handler;

    static String library(String name) {
        return Path.of("target", System.mapLibraryName(name)).toAbsolutePath().toString();
    }

    abstract boolean open(int producers, int count) throws Throwable;
    abstract void stop() throws Throwable;
    abstract int join() throws Throwable;
    void release() {}

    final int fail(Throwable t) {
        failure.compareAndSet(null, t);
        return -1;
    }

    // Called concurrently from C. The caller has already made a private Java copy.
    public final int accept(byte[] data) {
        try {
            ArrayBlockingQueue<byte[]> q = queue;
            if (failure.get() != null) return -1;
            if (overlapProbe != null) overlapProbe.await(10, TimeUnit.SECONDS);
            received.increment();
            if (!q.offer(data)) {
                if (policy == Policy.DROP) {
                    dropped.increment();
                    full.countDown();
                    return 0;
                }
                full.countDown();
                while (!q.offer(data, 20, TimeUnit.MILLISECONDS)) {
                    if (failure.get() != null) return -1;
                }
            }
            accepted.increment();
            return 0;
        } catch (Throwable t) {
            if (t instanceof InterruptedException) Thread.currentThread().interrupt();
            return fail(t);
        }
    }

    private void consume() {
        while (true) {
            try {
                byte[] data = queue.take();
                if (data == END) return;
                // On failure keep draining so producers can return and join.
                if (failure.get() == null) {
                    handler.process(data);
                    processed.increment();
                }
            } catch (Throwable t) { fail(t); }
        }
    }

    // Called once, by the control thread. Only this thread uses native handles.
    final Result run(int producers, int perProducer, int consumers, int capacity,
                     Policy policy, Handler handler, Control control) throws Throwable {
        if (queue != null || consumers <= 0) throw new IllegalStateException("configuration");
        this.policy = policy;
        this.handler = handler;
        queue = new ArrayBlockingQueue<>(capacity);
        ExecutorService pool = Executors.newFixedThreadPool(consumers);
        int started = 0;
        boolean active = false;
        long begin = System.nanoTime();
        LIVE.add(this);
        try {
            for (; started < consumers; started++) pool.execute(this::consume);
            active = open(producers, perProducer);
            if (!active) throw new IllegalStateException("native open failed");
            try {
                control.afterOpen(this);
            } catch (Throwable t) {
                fail(t);
                stop();
            }
            int status = join();
            if (status < 0) throw new IllegalStateException("join failed; native resources retained");
            active = false;
            if (status != 0) fail(new IllegalStateException("producer failed"));
        } finally {
            // A failed join cannot prove the callback is gone. Retain its resources.
            try {
                if (active) fail(new IllegalStateException("native state unknown"));
                else {
                    LIVE.remove(this);
                    release();
                }
            } finally {
                drain(pool, started);
            }
        }
        long elapsed = System.nanoTime() - begin;
        if (failure.get() != null) throw failure.get();
        Result r = new Result(received.sum(), accepted.sum(), dropped.sum(), processed.sum(), elapsed);
        if (r.received != r.accepted + r.dropped || r.accepted != r.processed || !queue.isEmpty())
            throw new AssertionError(r);
        return r;
    }

    private void drain(ExecutorService pool, int workers) {
        boolean interrupted = false;
        for (int i = 0; i < workers; ) {
            try {
                queue.put(END);
                i++;
            } catch (InterruptedException ex) { interrupted = true; }
        }
        pool.shutdown();
        while (!pool.isTerminated()) {
            try { pool.awaitTermination(1, TimeUnit.SECONDS); }
            catch (InterruptedException ex) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}
