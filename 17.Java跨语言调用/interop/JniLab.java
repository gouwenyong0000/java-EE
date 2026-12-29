import java.util.function.IntUnaryOperator;

public class JniLab implements Lab {
    static { System.load(Lab.library("labjni").toString()); }

    public native int greetBytes(byte[] name, byte[] out);
    public native void reverse(int[] items);
    public native Point change(Point point);
    public native int readBox(int value);
    private native long visitNative(Guard guard);

    public long visit(IntUnaryOperator action) throws Throwable {
        Guard guard = new Guard(action);
        return guard.finish(visitNative(guard));
    }

    public static void main(String[] args) throws Throwable {
        new JniLab().run();
    }
}
