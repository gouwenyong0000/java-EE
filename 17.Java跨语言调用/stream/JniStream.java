final class JniStream extends Pipeline {
    static { System.load(library("streamjni")); }
    private long handle;
    private native long open0(int producers, int count);
    private static native void stop0(long h);
    private static native int join0(long h);
    boolean open(int p, int n) { return (handle = open0(p, n)) != 0; }
    void stop() { stop0(handle); }
    int join() { return join0(handle); }

    public static void main(String[] args) throws Throwable {
        Demo.run("JNI", JniStream::new, args);
    }
}
