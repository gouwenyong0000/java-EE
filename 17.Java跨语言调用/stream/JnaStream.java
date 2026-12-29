import com.sun.jna.*;

public final class JnaStream extends Pipeline {
    public interface Emit extends Callback {
        int invoke(Pointer data, int size);
    }
    public interface Api extends Library {
        Pointer streams_open(Emit emit, int producers, int count);
        void streams_stop(Pointer group);
        int streams_join(Pointer group);
    }
    private static final Api API = Native.load(library("stream"), Api.class);
    private Pointer group;
    private final Emit callback = (data, size) -> {
        try {
            if (size != WIDTH || data == null) throw new IllegalArgumentException("payload");
            return accept(data.getByteArray(0, size));
        } catch (Throwable t) { return fail(t); }
    };

    boolean open(int p, int n) {
        group = API.streams_open(callback, p, n);
        return group != null;
    }
    void stop() { API.streams_stop(group); }
    int join() { return API.streams_join(group); }

    public static void main(String[] args) throws Throwable {
        Demo.run("JNA", JnaStream::new, args);
    }
}
