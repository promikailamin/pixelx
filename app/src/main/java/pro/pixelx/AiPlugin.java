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
    private static final String API_KEY = "pro.pixelx.ai.api";
    private static final int API = 1;
    private static final ExecutorService THREAD = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pixelx-ai");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    private static final Handler UI = new Handler(Looper.getMainLooper());

    // Written on THREAD only.
    private static volatile Object engine;
    private static Method complete, cancel;
    private static long loadedAt;
    private static volatile int latest;

    private AiPlugin() {}

    private static PackageInfo info(Context context) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(PACKAGE, PackageManager.GET_META_DATA);
            android.os.Bundle meta = info.applicationInfo.metaData;
            return meta != null && meta.getInt(API_KEY) == API ? info : null;
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    public static boolean installed(Context context) {
        return info(context) != null;
    }

    /**
     * Asks for the code after the cursor: the rest of the line and perhaps more lines. The answer
     * comes on the UI thread, again each time it has grown, until a newer request is made.
     */
    public static void complete(Context context, String facts, String prefix, Consumer<String> answer) {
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
                show.accept((String) complete.invoke(engine, facts, prefix, 80, 0.3f, show));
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
        engine = null;
        ClassLoader loader = new PathClassLoader(info.applicationInfo.sourceDir,
                ClassLoader.getSystemClassLoader().getParent());
        Class<?> type = loader.loadClass("pro.pixelx.ai.Engine");
        complete = type.getMethod("complete", String.class, String.class, int.class, float.class,
                Consumer.class);
        cancel = type.getMethod("cancel");
        try (InputStream model = app.createPackageContext(PACKAGE, 0).getAssets().open("pixelx-ai.bin")) {
            engine = type.getConstructor(InputStream.class).newInstance(model);
        }
        loadedAt = info.lastUpdateTime;
        return true;
    }
}
