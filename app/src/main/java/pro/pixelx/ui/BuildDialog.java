package pro.pixelx.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import java.io.File;

import pro.pixelx.Builder;
import pro.pixelx.R;
import pro.pixelx.Settings;
import pro.pixelx.editor.LogView;
import pro.pixelx.pipeline.BuildException;
import pro.pixelx.project.Projects;

/**
 * The build sheet and its log. While a build runs it can only be cancelled; before and after, the
 * sheet closes like any other.
 */
final class BuildDialog implements Builder.Listener {
    private final Activity activity;
    private final File project;
    private final Builder builder;
    private final LogView log;
    private final TextView title, stop, again, install;
    private final Dialog dialog;
    private boolean building;
    private File apk;

    private BuildDialog(Activity activity, File project) {
        this.activity = activity;
        this.project = project;
        builder = new Builder(activity, project.getAbsolutePath());
        Ui ui = new Ui(activity);
        View box = ui.inflate(R.layout.sheet_build);
        log = box.findViewById(R.id.log);
        stop = box.findViewById(R.id.stop);
        again = box.findViewById(R.id.again);
        install = box.findViewById(R.id.install);
        dialog = ui.tallSheet("", box);
        title = dialog.findViewById(R.id.title);
        stop.setOnClickListener(v -> {
            if (building) {
                builder.cancel();
                stop.setText("Cancelling");
            } else {
                dialog.dismiss();
            }
        });
        again.setOnClickListener(v -> start());
        install.setOnClickListener(v -> {
            if (apk != null) Installer.install(activity, apk);
        });
        box.findViewById(R.id.copy_log).setOnClickListener(v -> {
            ((ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE))
                    .setPrimaryClip(ClipData.newPlainText("build log", log.text()));
            Ui.snack(activity, "Build log copied");
        });
        dialog.setOnDismissListener(d -> builder.setListener(null));
    }

    /** Opens the sheet ready to build, or on the build of this project that is already running. */
    static void build(Activity activity, File project) {
        BuildDialog d = new BuildDialog(activity, project);
        if (d.builder.is_running()) {
            d.state("Building " + Projects.label(project), true);
            d.builder.setListener(d);
        } else {
            d.state("Build " + Projects.label(project), false);
            d.again.setText(R.string.build);
            d.log.append("Ready. Tap BUILD to start.");
        }
    }

    /** Downloads the libraries listed in the project's config.json. */
    static void sync(Activity activity, File project) {
        BuildDialog d = new BuildDialog(activity, project);
        d.again.setVisibility(View.GONE);
        d.state("Downloading libraries", true);
        if (Builder.is_busy()) d.on_build_refused();
        else d.builder.sync().setListener(d);
    }

    private void start() {
        apk = null;
        log.clear();
        state("Building " + Projects.label(project), true);
        if (Builder.is_busy() && !builder.is_running()) on_build_refused();
        else if (builder.is_running()) builder.setListener(this);
        else builder.build(Projects.usesAndroidx(project)).setListener(this);
    }

    private void state(String text, boolean running) {
        building = running;
        title.setText(text);
        Ui.lock(dialog, running);
        stop.setText(running ? R.string.cancel : R.string.close);
        again.setText("Build again");
        Ui.enable(again, !running);
        Ui.enable(install, !running && apk != null);
    }

    @Override public void on_update(String message) {
        log.append(message);
    }

    @Override public void on_build_complete(File built) {
        apk = built;                    // null after a library download
        state(built == null ? "Libraries ready" : "Build finished", false);
        if (built != null && new Settings(activity).rootRun()) run(built);
    }

    private void run(File built) {
        PackageInfo info = activity.getPackageManager().getPackageArchiveInfo(built.getAbsolutePath(), 0);
        if (info == null) {
            log.append("\nCan't read the package name of the built APK.");
            return;
        }
        log.append("\nInstalling and opening " + info.packageName + " with root…");
        RootInstaller.installAndLaunch(built, info.packageName, new RootInstaller.Callback() {
            @Override public void onSuccess() {
                log.append("\nInstalled and opened.");
            }
            @Override public void onFallback(String reason) {
                log.append("\n" + reason);
                Ui.snack(activity, "Root install failed; see the build log");
            }
        });
    }

    @Override public void on_build_cancel() {
        log.append("\nBUILD CANCELLED");
        state("Cancelled", false);
    }

    @Override public void on_build_failed(String reason, Throwable error) {
        Log.e("PixelX", "Build failed", error);
        log.append("\nBUILD FAILED: " + reason);
        if (!(error instanceof BuildException)) log.append(Log.getStackTraceString(error));
        state("Build failed", false);
    }

    @Override public void on_build_refused() {
        log.append("Can't start: another build is already running.");
        state("Busy", false);
    }
}
