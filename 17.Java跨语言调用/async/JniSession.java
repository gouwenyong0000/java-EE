import java.util.function.IntConsumer;

final class JniSession extends Session {
    static { System.load(library("workerjni")); }
    private long handle;

    JniSession(IntConsumer listener) { super(listener); }

    private native long subscribe(int count);
    private static native void stop(long handle);
    private static native int join(long handle);

    boolean register(int count) {
        handle = subscribe(count);
        return handle != 0;
    }
    void stopNative() { stop(handle); }
    int joinNative() { return join(handle); }
    void release() { handle = 0; }

    public static void main(String[] args) throws Exception {
        Demo.run(JniSession::new);
    }
}
