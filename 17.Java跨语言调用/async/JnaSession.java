import com.sun.jna.*;
import java.util.function.IntConsumer;

public final class JnaSession extends Session {
    public interface Listener extends Callback {
        int invoke(int event, Pointer context);
    }
    public interface Api extends Library {
        Pointer subscribe(Listener listener, Pointer context, int count);
        void request_stop(Pointer job);
        int join_unregister(Pointer job);
    }

    private static final Api API = Native.load(library("worker"), Api.class);
    private Listener callback;
    private Pointer job;

    JnaSession(IntConsumer listener) { super(listener); }

    boolean register(int count) {
        callback = (event, context) -> dispatch(event);
        job = API.subscribe(callback, null, count);
        return job != null;
    }

    void stopNative() { API.request_stop(job); }
    int joinNative() { return API.join_unregister(job); }
    void release() {
        callback = null;
        job = null;
    }

    public static void main(String[] args) throws Exception {
        Demo.run(JnaSession::new);
    }
}
