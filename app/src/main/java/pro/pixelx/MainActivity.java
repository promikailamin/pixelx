package pro.pixelx;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.AssetManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;


/**
 * One screen: [Build sample app] [Install], and a log.
 * Building is done by {@link Builder}; this class is only the screen.
 */
public class MainActivity extends Activity implements Builder.Listener {
    private static final String TAG = "PixelX";

    private Builder builder;        // the running or latest build
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView log_view;
    private ScrollView scroll;
    private Button build_button;
    private Button cancel_button;
    private Button install_button;
    private CheckBox use_androidx;
    private Spinner project_picker;
    /** Copied from assets/ into files/projects/ when missing; after that they are yours to edit. */
    private static final String[] SAMPLES = {"sample", "sample_androidx"};
    /** Every folder in files/projects/. */
    private final List<String> projects = new ArrayList<>();
    private ArrayAdapter<String> project_list;
    private File built_apk;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad * 2, pad, pad);

        project_picker = new Spinner(this);
        project_list = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, projects);
        project_picker.setAdapter(project_list);
        root.addView(project_picker);

        build_button = new Button(this);
        build_button.setText("Build project");
        build_button.setOnClickListener(v -> start_build());
        root.addView(build_button);

        cancel_button = new Button(this);
        cancel_button.setText("Cancel build");
        cancel_button.setEnabled(false);
        cancel_button.setOnClickListener(v -> {
            if (builder != null && builder.cancel()) cancel_button.setEnabled(false);
        });
        root.addView(cancel_button);

        install_button = new Button(this);
        install_button.setText("Install built APK");
        install_button.setEnabled(false);
        install_button.setOnClickListener(v -> install());
        root.addView(install_button);

        use_androidx = new CheckBox(this);
        use_androidx.setText("Use androidx in this project");
        use_androidx.setOnCheckedChangeListener((v, on) -> {
            String name = selected_project();
            if (name != null) {
                getPreferences(Context.MODE_PRIVATE).edit().putBoolean("androidx." + name, on).apply();
            }
        });
        root.addView(use_androidx);

        project_picker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                show_androidx_setting();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        log_view = new TextView(this);
        log_view.setTextIsSelectable(true);
        log_view.setTypeface(android.graphics.Typeface.MONOSPACE);
        log_view.setTextSize(11);
        scroll = new ScrollView(this);
        scroll.addView(log_view);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);

        // After a rotation: reconnect to the build that is running or has finished.
        String latest = Builder.latest_project();
        if (latest != null) {
            builder = new Builder(this, latest).setListener(this);
            cancel_button.setEnabled(builder.is_running());
        }
    }

    private void start_build() {
        if (Builder.is_busy()) {
            on_build_refused();
            return;
        }
        String project_name = selected_project();
        if (project_name == null) {
            log("No project found.");
            return;
        }
        if (builder != null) builder.setListener(null);
        log_view.setText("");
        install_button.setEnabled(false);
        cancel_button.setEnabled(true);
        builder = new Builder(this, project_name).build(use_androidx.isChecked());
        builder.setListener(this);
    }

    // ---- Builder.Listener (main thread) ----

    @Override
    public void on_update(String message) {
        log(message);
    }

    @Override
    public void on_build_complete(File apk) {
        built_apk = apk;
        install_button.setEnabled(true);
        cancel_button.setEnabled(false);
    }

    @Override
    public void on_build_cancel() {
        log("\nBUILD CANCELLED");
        cancel_button.setEnabled(false);
    }

    @Override
    public void on_build_failed(String reason, Throwable error) {
        Log.e(TAG, "Build failed", error);
        log("\nBUILD FAILED: " + reason);
        if (!(error instanceof pro.pixelx.pipeline.BuildException)) {
            log(Log.getStackTraceString(error));
        }
        cancel_button.setEnabled(false);
    }

    @Override
    public void on_build_refused() {
        log("Can't start: a build is already running.");
    }

    @Override
    protected void onDestroy() {
        if (builder != null) builder.setListener(null);
        super.onDestroy();
    }

    private String selected_project() {
        int position = project_picker.getSelectedItemPosition();
        return position >= 0 && position < projects.size() ? projects.get(position) : null;
    }

    private void show_androidx_setting() {
        String name = selected_project();
        if (name == null) return;
        use_androidx.setChecked(getPreferences(Context.MODE_PRIVATE)
                .getBoolean("androidx." + name, name.equals("sample_androidx")));
    }

    /** Picks up projects added, renamed or deleted with a file manager. */
    @Override
    protected void onResume() {
        super.onResume();
        String selected = selected_project();
        File dir = new File(getFilesDir(), "projects");
        try {
            for (String sample : SAMPLES) {
                File target = new File(dir, sample);
                if (target.exists()) continue;
                File tmp = new File(getFilesDir(), "sample_tmp");
                delete_recursively(tmp);
                copy_asset_dir(getAssets(), sample, tmp);
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("mkdirs " + dir);
                if (!tmp.renameTo(target)) throw new IOException("Could not create " + target);
            }
        } catch (IOException e) {
            log("Could not copy the samples: " + e.getMessage());
        }
        projects.clear();
        File[] folders = dir.listFiles(File::isDirectory);
        if (folders != null) for (File f : folders) projects.add(f.getName());
        Collections.sort(projects);
        project_list.notifyDataSetChanged();
        if (projects.contains(selected)) project_picker.setSelection(projects.indexOf(selected));
        show_androidx_setting();
    }

    private void install() {
        if (built_apk == null) return;
        if (!getPackageManager().canRequestPackageInstalls()) {
            log("\nAllow \"install unknown apps\" for PixelX, then tap Install again.");
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        Uri uri = FileProvider.getUriForFile(this, "pro.pixelx.files", built_apk);
        Intent intent = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
    }

    private void log(String line) {
        Log.d(TAG, line);
        ui.post(() -> {
            log_view.append(line + "\n");
            scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    // ---- asset helpers ----

    private static void copy_asset_dir(AssetManager am, String asset_path, File dest) throws IOException {
        String[] children = am.list(asset_path);
        if (children == null || children.length == 0) {
            Builder.copy_asset(am, asset_path, dest);       // it is a file
            return;
        }
        if (!dest.isDirectory() && !dest.mkdirs()) throw new IOException("mkdirs " + dest);
        for (String child : children) {
            copy_asset_dir(am, asset_path + "/" + child, new File(dest, child));
        }
    }

    private static void delete_recursively(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) delete_recursively(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
