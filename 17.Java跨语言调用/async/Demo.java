import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.IntConsumer;

final class Demo {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("unexpected result");
    }

    static void run(Function<IntConsumer, Session> factory) throws Exception {
        List<Integer> events = new CopyOnWriteArrayList<>();
        Session normal = factory.apply(events::add);
        try (Session s = normal.start(3)) {
            check(s.awaitAndUnregister() == 0);
            check(events.equals(List.of(1, 2, 3)));
            System.out.println("completed on worker: " + events);
        }
        normal.close(); // repeated close must not double-free

        Session[] self = new Session[1];
        self[0] = factory.apply(event -> self[0].close());
        try (Session s = self[0].start(1)) {
            s.awaitAndUnregister();
            throw new AssertionError("worker closed itself");
        } catch (IllegalStateException rejection) {
            check("owner thread only".equals(rejection.getMessage()));
            System.out.println("self-join rejected");
        }

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        Session slow = factory.apply(event -> {
            calls.incrementAndGet();
            entered.countDown();
            try {
                check(resume.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(ex);
            }
        });
        try (Session s = slow.start(3)) {
            try {
                check(entered.await(10, TimeUnit.SECONDS));
                s.requestStop(); // callback #1 is still inside Java
                s.requestStop();
            } finally {
                resume.countDown();
            }
            check(s.awaitAndUnregister() == 2);
            check(calls.get() == 1);
            System.out.println("stopped during callback: 1 event");
        }

        RuntimeException expected = new RuntimeException("event 2 failed");
        calls.set(0);
        try (Session s = factory.apply(event -> {
            calls.incrementAndGet();
            if (event == 2) throw expected;
        }).start(3)) {
            s.awaitAndUnregister();
            throw new AssertionError("failure lost");
        } catch (RuntimeException actual) {
            check(actual == expected && calls.get() == 2);
            System.out.println("exception delivered to owner: " + actual.getMessage());
        }

        try {
            factory.apply(event -> {}).start(0);
            throw new AssertionError("invalid registration accepted");
        } catch (IllegalStateException expectedFailure) {
            check("registration failed".equals(expectedFailure.getMessage()));
        }
        for (int i = 0; i < 20; i++) {
            try (Session s = factory.apply(event -> {}).start(3)) {
                // Immediate close may race with natural completion. Both are valid.
            }
        }
        check(Session.liveCount() == 0);
        System.out.println(normal.getClass().getSimpleName() + " PASS, live sessions = 0");
    }
}
