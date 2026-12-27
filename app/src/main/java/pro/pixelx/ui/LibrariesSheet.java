package pro.pixelx.ui;

import android.app.Dialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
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
import pro.pixelx.R;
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
        View box = ui.inflate(R.layout.sheet_libraries);
        LinearLayout rows = box.findViewById(R.id.rows);
        ScrollView scroll = box.findViewById(R.id.scroll);
        EditText input = box.findViewById(R.id.coordinate);
        TextView progress = box.findViewById(R.id.progress);
        TextView button = box.findViewById(R.id.download);

        Runnable[] fill = new Runnable[1];
        fill[0] = () -> {
            progress.setText(status);
            button.setText(running == null ? "Download" : "Stop");
            rows.removeAllViews();
            List<String> all;
            try {
                all = Libraries.list(cache(context), projects(context));
            } catch (IOException e) {
                progress.setText(e.getMessage());
                return;
            }
            if (all.isEmpty()) {
                ((TextView) ui.add(rows, R.layout.item_note)).setText(R.string.no_downloads);
            }
            for (String item : all) {
                View row = ui.add(rows, R.layout.item_library);
                ((TextView) row.findViewById(R.id.name)).setText(item);
                row.findViewById(R.id.remove).setOnClickListener(v -> remove(ui, context, item, fill[0]));
            }
            scroll.getLayoutParams().height = all.size() > 4 ? ui.dp(220) : ViewGroup.LayoutParams.WRAP_CONTENT;
            scroll.requestLayout();
        };
        button.setOnClickListener(v -> {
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
