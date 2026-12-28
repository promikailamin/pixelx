package pro.pixelx.ui;

import android.content.Context;
import android.util.Log;

import pro.pixelx.Builder;
import pro.pixelx.editor.AndroidIndex;

/** Loads the Android and AndroidX classes for code completion, once per process. */
public final class Suggestions {
    private static boolean started;

    private Suggestions() {}

    public static synchronized void load(Context context) {
        if (started) return;
        started = true;
        Context app = context.getApplicationContext();
        new Thread(() -> {
            try {
                AndroidIndex.load(Builder.android_jar(app, line -> {}), Builder.androidx_jars(app));
            } catch (Exception e) {
                Log.e("PixelX", "No Android code suggestions", e);
            }
        }).start();
    }
}
