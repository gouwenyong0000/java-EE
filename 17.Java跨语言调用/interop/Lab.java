import java.nio.file.Path;
import java.util.Arrays;
import java.util.function.IntUnaryOperator;
import static java.nio.charset.StandardCharsets.UTF_8;

interface Lab {
    record Point(int x, double y) {}

    static Path library(String name) {
        return Path.of("target", System.mapLibraryName(name)).toAbsolutePath();
    }

    static void check(boolean ok) {
        if (!ok) throw new AssertionError("unexpected result");
    }

    default String greet(String name) throws Throwable {
        if (name.indexOf(0) >= 0) throw new IllegalArgumentException("embedded NUL");
        byte[] input = name.getBytes(UTF_8);
        byte[] output = new byte[Math.addExact(input.length, 5)];
        int n = greetBytes(Arrays.copyOf(input, input.length + 1), output);
        if (n < 0 || n >= output.length || output[n] != 0)
            throw new IllegalStateException("invalid C string");
        return new String(output, 0, n, UTF_8);
    }

    int greetBytes(byte[] name, byte[] out) throws Throwable;
    void reverse(int[] items) throws Throwable;
    Point change(Point point) throws Throwable;
    int readBox(int value) throws Throwable;
    long visit(IntUnaryOperator action) throws Throwable;

    // One guard per synchronous call. Negative results signal failure to C.
    final class Guard {
        private final IntUnaryOperator action;
        private Throwable failure;

        Guard(IntUnaryOperator action) { this.action = action; }

        public int apply(int value) {
            try {
                int result = action.applyAsInt(value);
                if (result < 0) throw new IllegalArgumentException("negative result");
                return result;
            } catch (Throwable t) {
                failure = t;
                return -1;
            }
        }

        long finish(long result) throws Throwable {
            if (failure != null) throw failure;
            if (result < 0) throw new IllegalStateException("callback failed");
            return result;
        }
    }

    default void run() throws Throwable {
        String name = "\u4f60\u597d\uD83D\uDE00";
        String text = greet(name);
        check(text.equals("Hi, " + name) && greet("").equals("Hi, "));
        check(greetBytes(new byte[]{65, 0}, new byte[5]) == -1);
        try {
            greet("A\0B");
            throw new AssertionError("NUL accepted");
        } catch (IllegalArgumentException expected) {
            check("embedded NUL".equals(expected.getMessage()));
        }
        System.out.println("UTF-8 bytes = " + text.getBytes(UTF_8).length);

        int[] items = {10, -2, 34};
        reverse(items);
        check(Arrays.equals(items, new int[]{34, -2, 10}));
        reverse(new int[0]);
        System.out.println("array = " + Arrays.toString(items));

        Point point = change(new Point(7, 2.5));
        check(point.equals(new Point(-7, -2.5)));
        check(change(new Point(Integer.MIN_VALUE, 1)).equals(new Point(Integer.MIN_VALUE, -1)));
        System.out.println("point = " + point);

        int value = readBox(42);
        check(value == 42 && readBox(-1) == -1);
        System.out.println("box = " + value);

        long total = visit(i -> i * 2);
        check(total == 12);
        System.out.println("callback = " + total);
        int[] calls = {0};
        RuntimeException failure = new RuntimeException("stop");
        try {
            visit(i -> {
                calls[0]++;
                if (i == 2) throw failure;
                return i;
            });
            throw new AssertionError("callback exception lost");
        } catch (RuntimeException caught) {
            check(caught == failure && calls[0] == 2);
        }
        System.out.println("callback error handled after 2 calls");
        System.out.println(getClass().getSimpleName() + " PASS");
    }
}
