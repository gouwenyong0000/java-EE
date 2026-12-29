public class NativeSum {
    static {
        System.loadLibrary("sum");
    }

    public static native long add(int a, int b);

    public static void main(String[] args) {
        System.out.println(add(20, 22));
        System.out.println(add(Integer.MAX_VALUE, 1));
    }
}
