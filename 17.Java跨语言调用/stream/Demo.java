import java.util.Locale;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Supplier;

final class Demo {
    static void check(boolean ok) {
        if (!ok) throw new AssertionError("check failed");
    }

    // Record every (producer, sequence) exactly once and verify all payload bytes.
    static Pipeline.Handler verifier(int p, int count) {
        AtomicIntegerArray seen = new AtomicIntegerArray(p * count);
        return data -> {
            check(data.length == Pipeline.WIDTH);
            int id = data[0] & 255;
            int seq = 0;
            for (int i = 0; i < 4; i++) seq |= (data[i+1] & 255) << (8*i);
            check(id < p && seq >= 0 && seq < count);
            for (int i = 5; i < data.length; i++) check(data[i] == (byte)(seq ^ id));
            check(seen.compareAndSet(id * count + seq, 0, 1));
        };
    }

    static void run(String name, Supplier<Pipeline> create, String[] args) throws Throwable {
        if (args.length > 0 && args[0].equals("bench")) {
            benchmark(name, create);
            return;
        }
        Pipeline probe = create.get();
        probe.overlapProbe = new CyclicBarrier(4);
        check(probe.run(4, 1, 2, 4, Pipeline.Policy.WAIT, verifier(4, 1),
                s -> {}).processed() == 4);
        System.out.println(name + " concurrent callbacks = 4");
        var normal = create.get().run(4, 1000, 2, 128, Pipeline.Policy.WAIT,
                verifier(4, 1000), s -> {});
        check(normal.processed() == 4000 && normal.dropped() == 0);
        System.out.println(name + " verified = " + normal.processed());

        for (Pipeline.Policy policy : Pipeline.Policy.values()) {
            CountDownLatch gate = new CountDownLatch(1);
            Pipeline.Handler verify = verifier(4, 1000);
            var r = create.get().run(4, 1000, 1, 2, policy, bytes -> {
                check(gate.await(15, TimeUnit.SECONDS));
                verify.process(bytes);
            }, s -> {
                try {
                    check(s.full.await(10, TimeUnit.SECONDS));
                    if (policy == Pipeline.Policy.WAIT) s.stop();
                } finally { gate.countDown(); }
            });
            if (policy == Pipeline.Policy.WAIT) {
                check(r.dropped() == 0 && r.processed() > 0 && r.processed() < 4000);
            } else {
                check(r.dropped() > 0 && r.received() == 4000);
            }
            System.out.printf("%s received=%d processed=%d dropped=%d%n",
                    policy, r.received(), r.processed(), r.dropped());
        }

        RuntimeException fault = new RuntimeException("consumer failed");
        try {
            create.get().run(4, 500, 2, 2, Pipeline.Policy.WAIT, data -> { throw fault; }, s -> {});
            throw new AssertionError("lost error");
        } catch (RuntimeException e) { check(e == fault); }
        System.out.println(name + " PASS: consumer failure propagated after shutdown");
    }

    static void benchmark(String name, Supplier<Pipeline> create) throws Throwable {
        int total = 32000;
        for (int p : new int[]{1, 4}) {
            for (int round = -1; round <= 5; round++) {
                var r = create.get().run(p, total / p, 2, 256, Pipeline.Policy.WAIT,
                        verifier(p, total / p), s -> {});
                check(r.processed() == total && r.dropped() == 0);
                if (round > 0) System.out.printf(Locale.ROOT, "%s,%d,%d,%d,%d,%.1f%n",
                        name, p, round, total, r.nanos(), r.rate());
            }
        }
    }
}
