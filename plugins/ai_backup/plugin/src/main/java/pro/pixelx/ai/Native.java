package pro.pixelx.ai;

/** The C runner (cpp/pxai.c). Where its library is missing, Model computes in Java. */
final class Native {
    static final boolean LOADED = load();

    private static boolean load() {
        try {
            if (Boolean.getBoolean("pxai.java")) return false;
            System.loadLibrary("pxai");
            return true;
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    static native long create(int vocab, int dim, int layers, int heads, int ff, int ctx);
    static native void matrix(long model, int which, int rows, int cols, float[] scale, byte[] weights);
    static native void norm(long model, int which, float[] weight);
    static native float[] step(long model, int token, int pos);
    static native float[] logits(long model, float[] state);
    static native void free(long model);
}
