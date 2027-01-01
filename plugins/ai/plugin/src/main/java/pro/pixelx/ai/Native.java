package pro.pixelx.ai;

/** cpp/qwen.cpp. */
final class Native {
    static {
        System.loadLibrary("qwen");
    }

    private Native() {}

    static native long open(String path, int context, int threads);
    static native void free(long runner);
    static native void cancel(long runner, boolean on);
    static native int[] tokenize(long runner, byte[] utf8, boolean special);
    static native boolean feed(long runner, int[] tokens);
    static native int pick(long runner, int rank, float[] info);
    static native boolean accept(long runner, int token);
    static native boolean end(long runner, int token);
    static native byte[] piece(long runner, int token);
}
