package pro.pixelx.ui;

import android.app.Dialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;

import pro.pixelx.Haptics;
import pro.pixelx.pipeline.CancelToken;
import pro.pixelx.pipeline.Dependencies;
import pro.pixelx.pipeline.Libraries;
import pro.pixelx.pipeline.ProjectConfig;

/** Downloads libraries for all projects and lists what is on the device. */
final class LibrariesSheet {
    // A download outlives the sheet, so its state is shared.
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static CancelToken running;
    private static String status = "";
    private static Runnable watcher;

    private LibrariesSheet() {}

    static File cache(Context c) {
        return new File(c.getFilesDir(), "maven");
    }

    static File projects(Context c) {
        return new File(c.getFilesDir(), "projects");
    }

    static void show(Ui ui) {
        Context context = ui.context.getApplicationContext();
        LinearLayout box = ui.column();
        LinearLayout rows = ui.column();
        ScrollView scroll = new ScrollView(ui.context);
        scroll.addView(rows);
        box.addView(scroll, Ui.size(Ui.MATCH, Ui.WRAP));
        EditText input = ui.input("group:name:version", "");
        box.addView(input, ui.margins(Ui.size(Ui.MATCH, Ui.WRAP), 0, 8, 0, 8));
        TextView progress = ui.label("", 13, ui.subtle);
        box.addView(progress, ui.margins(Ui.size(Ui.MATCH, Ui.WRAP), 4, 0, 0, 8));
        TextView[] button = new TextView[1];

        Runnable[] fill = new Runnable[1];
        fill[0] = () -> {
            progress.setText(status);
            button[0].setText(running == null ? "Download" : "Stop");
            rows.removeAllViews();
            List<String> all;
            try {
                all = Libraries.list(cache(context), projects(context));
            } catch (IOException e) {
                progress.setText(e.getMessage());
                return;
            }
            if (all.isEmpty()) rows.addView(ui.label("Nothing downloaded yet.", 14, ui.subtle));
            for (String item : all) {
                LinearLayout row = ui.row();
                row.addView(ui.label(item, 14, ui.text), Ui.weighted(0, Ui.WRAP));
                TextView remove = ui.key("Remove", () -> remove(ui, context, item, fill[0]));
                remove.setTextColor(ui.danger);
                row.addView(remove);
                rows.addView(row);
            }
            scroll.getLayoutParams().height = all.size() > 4 ? ui.dp(220) : Ui.WRAP;
            scroll.requestLayout();
        };
        button[0] = ui.button("Download", true, () -> {
            if (running != null) {
                running.cancel();
                return;
            }
            String found = Dependencies.parse(input.getText().toString());
            if (found == null) {
                Ui.toast(ui.context, "Enter it like com.google.code.gson:gson:2.11.0");
                return;
            }
            input.setText("");
            download(context, found);
        });
        box.addView(button[0]);

        watcher = fill[0];
        Dialog d = ui.sheet("Libraries", box);
        d.setOnDismissListener(x -> {
            if (watcher == fill[0]) watcher = null;
        });
        fill[0].run();
    }

    private static void remove(Ui ui, Context context, String item, Runnable redraw) {
        try {
            File[] dirs = projects(context).listFiles(File::isDirectory);
            if (dirs != null) {
                for (File dir : dirs) {
                    if (ProjectConfig.dependencies(dir).contains(item)) {
                        Ui.toast(ui.context, "Used by " + pro.pixelx.project.Projects.label(dir));
                        return;
                    }
                }
            }
            Libraries.remove(cache(context), projects(context), item);
        } catch (IOException e) {
            Ui.toast(ui.context, e.getMessage());
        }
        redraw.run();
    }

    private static void download(Context context, String coordinate) {
        CancelToken cancel = new CancelToken();
        running = cancel;
        show("Downloading " + coordinate + "…");
        new Thread(() -> {
            String result;
            try {
                File lock = new File(cache(context), "locks/" + coordinate.replace(':', '_') + ".lock");
                int count = new Dependencies(cache(context), line -> MAIN.post(() -> show(line)), cancel)
                        .resolve(Collections.singletonList(coordinate), lock).size();
                Libraries.add(cache(context), projects(context), coordinate);
                result = "Downloaded " + coordinate + " (" + count + " files)";
                Haptics.success(context);
            } catch (CancellationException e) {
                result = "Download stopped";
            } catch (Exception e) {
                result = "Download failed: " + e.getMessage();
                Haptics.failure(context);
            }
            String done = result;
            MAIN.post(() -> {
                running = null;
                show(done);
                Ui.toast(context, done);
            });
        }).start();
    }

    private static void show(String line) {
        status = line;
        if (watcher != null) watcher.run();
    }
}
