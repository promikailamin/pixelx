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
            Process proc = null;
            boolean ok = false;
            String output = "";
            try {
                String path = apk.getAbsolutePath();
                long size = apk.length();
                String cmd = "cat " + shellQuote(path) + " | pm install -r -t -S " + size + "\nexit\n";

                proc = new ProcessBuilder("su")
                        .redirectErrorStream(true)
                        .start();

                OutputStream os = proc.getOutputStream();
                os.write(cmd.getBytes(StandardCharsets.UTF_8));
                os.flush();
                os.close();

                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(line);
                    }
                }

                boolean finished = proc.waitFor(60, TimeUnit.SECONDS);
                if (!finished) {
                    proc.destroyForcibly();
                    output = "Root request timed out";
                } else {
                    int code = proc.exitValue();
                    output = sb.toString().trim();
                    ok = code == 0 && output.toLowerCase(Locale.ROOT).contains("success");
                }
            } catch (Throwable e) {
                output = e.getMessage() != null ? e.getMessage() : "Root denied";
            } finally {
                if (proc != null) {
                    try { proc.destroy(); } catch (Throwable ignored) {}
                }
            }

            final boolean success = ok;
            final String reason = output.isEmpty() ? "Root denied or failed" : output;
            MAIN.post(() -> {
                if (success) callback.onSuccess();
                else callback.onFallback(reason);
            });
        }, "pixelx-root-install").start();
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
