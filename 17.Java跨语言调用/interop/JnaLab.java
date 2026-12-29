import com.sun.jna.*;
import com.sun.jna.ptr.IntByReference;
import java.lang.ref.Reference;
import java.util.function.IntUnaryOperator;

public class JnaLab implements Lab {
    public interface Visitor extends Callback {
        int invoke(int value, Pointer context);
    }

    @Structure.FieldOrder({"x", "y"})
    public static class NativePoint extends Structure {
        public int x;
        public double y;
        int offsetY() { return fieldOffset("y"); }
    }

    public interface Api extends Library {
        int greet(byte[] name, byte[] out, int capacity);
        void reverse_items(int[] data, int count);
        int point_size();
        int point_y_offset();
        void swap_sign(NativePoint point);
        Pointer box_new(int value);
        int box_read(Pointer box, IntByReference out);
        void box_free(Pointer box);
        long visit_three(Visitor visitor, Pointer context);
    }

    private final Api api = Native.load(Lab.library("lab").toString(), Api.class);

    public int greetBytes(byte[] name, byte[] out) {
        if (name.length == 0 || name[name.length - 1] != 0 || out.length == 0) return -1;
        return api.greet(name, out, out.length);
    }

    public void reverse(int[] items) {
        if (items.length > 1) api.reverse_items(items, items.length);
    }

    public Point change(Point input) {
        NativePoint p = new NativePoint();
        Lab.check(p.size() == api.point_size() && p.offsetY() == api.point_y_offset());
        p.x = input.x();
        p.y = input.y();
        api.swap_sign(p);
        return new Point(p.x, p.y);
    }

    public int readBox(int value) {
        Pointer box = api.box_new(value);
        if (box == null) throw new IllegalStateException("box_new failed");
        try {
            IntByReference out = new IntByReference();
            Lab.check(api.box_read(box, out) == 0);
            return out.getValue();
        } finally {
            api.box_free(box);
        }
    }

    public long visit(IntUnaryOperator action) throws Throwable {
        Guard guard = new Guard(action);
        Visitor visitor = (value, context) -> guard.apply(value);
        try {
            return guard.finish(api.visit_three(visitor, null));
        } finally {
            Reference.reachabilityFence(visitor);
        }
    }

    public static void main(String[] args) throws Throwable {
        new JnaLab().run();
    }
}
