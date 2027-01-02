package pro.pixelx.ui;

import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Installs an APK silently via root ({@code su} + {@code pm install -r -t -S <size>}) when root
 * access is available and granted. If the device has no root, root is declined, or install fails,
 * the caller falls back to the standard system installer flow.
 */
final class RootInstaller {
    interface Callback {
        void onSuccess();
        void onFallback(String reason);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final String[] SU_PATHS = {
            "/system/bin/su", "/system/xbin/su", "/sbin/su",
            "/su/bin/su", "/system/sd/xbin/su", "/data/local/bin/su",
            "/data/local/xbin/su", "/data/local/su", "/product/bin/su",
            "/apex/com.android.runtime/bin/su"
    };

    private RootInstaller() {}

    static boolean isRootAvailable() {
        for (String p : SU_PATHS) {
            if (new File(p).exists()) return true;
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String dir : pathEnv.split(":")) {
                if (!dir.isEmpty() && new File(dir, "su").exists()) return true;
            }
        }
        return false;
    }

    static void tryInstall(File apk, Callback callback) {
        if (apk == null || !apk.isFile() || !isRootAvailable()) {
            MAIN.post(() -> callback.onFallback("Root not available"));
            return;
        }
        new Thread(() -> {
            Result r = run(installCommand(apk), 120);
            boolean ok = r.ok && r.output.toLowerCase(Locale.ROOT).contains("success");
            MAIN.post(() -> {
                if (ok) callback.onSuccess();
                else callback.onFallback(r.output.isEmpty() ? "Root denied or failed" : r.output);
            });
        }, "pixelx-root-install").start();
    }

    /** Installs a built app and opens it. The callback's reason says what went wrong. */
    static void installAndLaunch(File apk, String packageName, Callback callback) {
        new Thread(() -> {
            Result r = run(installCommand(apk), 120);
            String error = null;
            if (!r.ok || !r.output.toLowerCase(Locale.ROOT).contains("success")) {
                error = "Install failed: " + (r.output.isEmpty() ? "root denied" : r.output);
            } else {
                Result start = run("am start -n \"$(cmd package resolve-activity --brief"
                        + " -a android.intent.action.MAIN -c android.intent.category.LAUNCHER "
                        + shellQuote(packageName) + " | tail -n 1)\"", 30);
                if (!start.ok || start.output.contains("Error")) {
                    error = "Installed, but could not open it (no launcher activity?): " + start.output;
                }
            }
            String failed = error;
            MAIN.post(() -> {
                if (failed == null) callback.onSuccess();
                else callback.onFallback(failed);
            });
        }, "pixelx-root-run").start();
    }

    /**
     * Updates PixelX itself. Android stops the app while it is replaced, so the work is left to a
     * root shell that outlives it and opens the new version. The callback only hears of a failure
     * to start.
     */
    static void updateSelf(File apk, String packageName, Callback callback) {
        new Thread(() -> {
            String copy = "/data/local/tmp/pixelx-update.apk";
            String then = "sleep 1; pm install -r " + copy + "; rm -f " + copy
                    + "; am start -n " + packageName + "/.MainActivity";
            Result r = run("cp " + shellQuote(apk.getAbsolutePath()) + " " + copy
                    + " && { nohup sh -c " + shellQuote(then) + " >/dev/null 2>&1 & }", 30);
            MAIN.post(() -> {
                if (!r.ok) callback.onFallback(r.output.isEmpty() ? "Root denied or failed" : r.output);
            });
        }, "pixelx-root-update").start();
    }

    /** Asks for root, so the prompt appears when the setting is turned on, not in the middle of a build. */
    static void check(Callback callback) {
        new Thread(() -> {
            Result r = run("id", 60);
            MAIN.post(() -> {
                if (r.ok && r.output.contains("uid=0")) callback.onSuccess();
                else callback.onFallback("Root was not granted");
            });
        }, "pixelx-root-check").start();
    }

    private static String installCommand(File apk) {
        return "cat " + shellQuote(apk.getAbsolutePath()) + " | pm install -r -t -S " + apk.length();
    }

    private static final class Result {
        final boolean ok;
        final String output;
        Result(boolean ok, String output) {
            this.ok = ok;
            this.output = output;
        }
    }

    /** One command in a root shell. Not for the main thread. */
    private static Result run(String command, int seconds) {
        Process proc = null;
        try {
            proc = new ProcessBuilder("su").redirectErrorStream(true).start();
            try (OutputStream os = proc.getOutputStream()) {
                os.write((command + "\nexit\n").getBytes(StandardCharsets.UTF_8));
            }
            // what these commands print is short, so it cannot fill the pipe before they end
            if (!proc.waitFor(seconds, TimeUnit.SECONDS)) return new Result(false, "Root request timed out");
            StringBuilder out = new StringBuilder();
            try (BufferedReader in = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = in.readLine()) != null; ) out.append(line).append('\n');
            }
            return new Result(proc.exitValue() == 0, out.toString().trim());
        } catch (Exception e) {
            return new Result(false, e.getMessage() != null ? e.getMessage() : "Root denied");
        } finally {
            if (proc != null) proc.destroy();
        }
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
