package pro.pixelx;

import android.app.Application;

/** Keeps the report of a crash, to be shown the next time the app opens. */
public class PixelXApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        Thread.UncaughtExceptionHandler system = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            CrashLog.write(this, error);
            if (system != null) system.uncaughtException(thread, error);
        });
    }
}
