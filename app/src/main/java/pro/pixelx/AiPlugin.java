package pro.pixelx;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import dalvik.system.PathClassLoader;

/** The separate "PixelX AI" app (repository pixelx_ai): a small model that writes what comes next. */
public final class AiPlugin {
    private static final String PACKAGE = "pro.pixelx.ai";
    private static final ExecutorService THREAD = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pixelx-ai");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    private static final Handler UI = new Handler(Looper.getMainLooper());

    // Written on THREAD only.
    private static volatile Object engine;
    private static Method complete, cancel, fix, close;    // fix, close: newer plugins only
    private static volatile Method fill;
    private static boolean repairs;      // fix takes the error's kind and the lines below
    private static long loadedAt;
    private static volatile int latest;

    private AiPlugin() {}

    private static PackageInfo info(Context context) {
        if (!Plugins.AI.usable(context)) return null;
        try {
            return context.getPackageManager().getPackageInfo(PACKAGE, 0);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    public static boolean installed(Context context) {
        return info(context) != null;
    }

    /**
     * Loads the model in the background, so that the first suggestion does not wait for it. One
     * throwaway run also lets the runtime compile the model's loops before they are needed.
     */
    static void preload(Context context) {
        Context app = context.getApplicationContext();
        THREAD.execute(() -> {
            try {
                if (engine != null || !new Settings(app).ai() || !load(app)) return;
                // A certainty above 1 is never reached: the text is read, nothing is written.
                complete.invoke(engine, "", "public class Main {\n    private int count;\n    ", 80, 3f, null);
            } catch (Exception | OutOfMemoryError | LinkageError e) {     // never worth a crash
                Log.e("PixelX", "PixelX AI failed to load", e);
            }
        });
    }

    /** Frees the model, after the plugin was turned off. */
    static void unload() {
        stop();
        THREAD.execute(AiPlugin::drop);
    }

    /** The C runner keeps its memory outside the Java heap, so it is freed by hand. */
    private static void drop() {
        Object old = engine;
        engine = null;
        if (old != null && close != null) {
            try {
                close.invoke(old);
            } catch (ReflectiveOperationException e) {
                Log.e("PixelX", "PixelX AI did not close", e);
            }
        }
    }

    /**
     * True when the loaded plugin reads the code below the cursor too. Its model was trained on
     * real projects and can use a wide summary; the older one only knows layouts and classes.
     */
    public static boolean readsMuch() {
        return engine != null && fill != null;
    }

    /** True unless the installed plugin is too old to repair lines. */
    public static boolean fixes(Context context) {
        PackageInfo info = info(context);
        return info != null && (engine == null || loadedAt != info.lastUpdateTime || fix != null);
    }

    /**
     * Asks for other ways to write a broken line. The candidates, possibly none, come on the UI
     * thread; the caller has to check them, the model only proposes.
     */
    public static void fix(Context context, String facts, String prefix, String broken, String after,
                           String code, Consumer<String[]> answer) {
        Context app = context.getApplicationContext();
        int request = stop();
        THREAD.execute(() -> {
            String[] found = new String[0];
            try {
                if (request == latest && load(app) && fix != null)
                    found = (String[]) (repairs ? fix.invoke(engine, facts, prefix, broken, after, code, 5)
                            : fix.invoke(engine, facts, prefix, broken, 5));
            } catch (Exception | OutOfMemoryError | LinkageError e) {
                Log.e("PixelX", "PixelX AI failed", e);
            }
            String[] result = found;
            UI.post(() -> answer.accept(result));
        });
    }

    /**
     * Asks for the code after the cursor: the rest of the line and perhaps more lines. The answer
     * comes on the UI thread, again each time it has grown, until a newer request is made.
     */
    public static void complete(Context context, String facts, String prefix, String suffix,
                                Consumer<String> answer) {
        Context app = context.getApplicationContext();
        int request = stop();
        THREAD.execute(() -> {
            if (request != latest) return;
            try {
                if (!load(app) || request != latest) return;
                Consumer<String> show = added -> {
                    if (!added.isEmpty()) UI.post(() -> {
                        if (request == latest) answer.accept(added);
                    });
                };
                show.accept((String) (fill != null
                        ? fill.invoke(engine, facts, prefix, suffix, 80, 0.3f, show)
                        : complete.invoke(engine, facts, prefix, 80, 0.3f, show)));
            } catch (Exception | OutOfMemoryError | LinkageError e) {     // never worth a crash
                Log.e("PixelX", "PixelX AI failed", e);
            }
        });
    }

    /** Forgets the running request; returns the number of the next one. */
    public static int stop() {
        int next = ++latest;
        Object running = engine;
        if (running != null) {
            try {
                cancel.invoke(running);
            } catch (ReflectiveOperationException e) {
                Log.e("PixelX", "PixelX AI did not stop", e);
            }
        }
        return next;
    }

    private static boolean load(Context app) throws Exception {
        PackageInfo info = info(app);
        if (info == null) return false;
        if (engine != null && loadedAt == info.lastUpdateTime) return true;
        drop();
        ClassLoader loader = new PathClassLoader(info.applicationInfo.sourceDir,
                info.applicationInfo.nativeLibraryDir, ClassLoader.getSystemClassLoader().getParent());
        Class<?> type = loader.loadClass("pro.pixelx.ai.Engine");
        complete = type.getMethod("complete", String.class, String.class, int.class, float.class,
                Consumer.class);
        cancel = type.getMethod("cancel");
        try {
            // plugins whose model can also read what comes after the cursor
            fill = type.getMethod("fill", String.class, String.class, String.class, int.class, float.class,
                    Consumer.class);
        } catch (NoSuchMethodException e) {
            fill = null;
        }
        repairs = false;
        try {
            close = type.getMethod("close");
            try {
                fix = type.getMethod("repair", String.class, String.class, String.class, String.class,
                        String.class, int.class);
                repairs = true;
            } catch (NoSuchMethodException e) {
                fix = type.getMethod("fix", String.class, String.class, String.class, int.class);
            }
        } catch (NoSuchMethodException e) {
            fix = close = null;
        }
        try (InputStream model = app.createPackageContext(PACKAGE, 0).getAssets().open("pixelx-ai.bin")) {
            engine = type.getConstructor(InputStream.class).newInstance(model);
        }
        loadedAt = info.lastUpdateTime;
        return true;
    }
}
