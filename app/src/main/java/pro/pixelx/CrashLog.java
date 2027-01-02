package pro.pixelx;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** The last error that was not handled: kept in a file, shown once, with a button to copy it. */
public final class CrashLog {
    private CrashLog() {}

    private static File file(Context context) {
        return new File(context.getFilesDir(), "crash.txt");
    }

    public static void write(Context context, Throwable error) {
        try {
            Files.write(file(context).toPath(), Log.getStackTraceString(error).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.e("PixelX", "Can't keep the crash report", e);
        }
    }

    static void show(Activity activity) {
        File file = file(activity);
        if (!file.isFile()) return;
        String text;
        try {
            text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return;
        } finally {
            file.delete();
        }
        new AlertDialog.Builder(activity)
                .setTitle("PixelX crashed last time")
                .setMessage(text)
                .setPositiveButton("Copy", (d, w) ->
                        ((ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE))
                                .setPrimaryClip(ClipData.newPlainText("crash", text)))
                .setNegativeButton("Close", null)
                .show();
    }
}
