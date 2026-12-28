package pro.pixelx.ui;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;

import pro.pixelx.Builder;
import pro.pixelx.R;
import pro.pixelx.pipeline.BuildException;
import pro.pixelx.project.Projects;

/** Starts a build and shows its log. Closing the dialog leaves the build running. */
final class BuildDialog implements Builder.Listener {
    private final Activity activity;
    private final Builder builder;
    private final TextView title, log, stop, install;
    private final ScrollView scroll;
    private final Dialog dialog;
    private boolean building = true;
    private File apk;

    private BuildDialog(Activity activity, File project) {
        this.activity = activity;
        builder = new Builder(activity, project.getAbsolutePath());
        dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View box = activity.getLayoutInflater().inflate(R.layout.dialog_build, null);
        title = box.findViewById(R.id.title);
        log = box.findViewById(R.id.log);
        scroll = box.findViewById(R.id.scroll);
        stop = box.findViewById(R.id.stop);
        install = box.findViewById(R.id.install);
        stop.setOnClickListener(v -> {
            if (building) builder.cancel();
            else dialog.dismiss();
        });
        install.setOnClickListener(v -> {
            if (apk != null) Installer.install(activity, apk);
        });
        dialog.setContentView(box);
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(d -> builder.setListener(null));
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.show();
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /** Builds the project, or shows the build of it that is already running. */
    static void build(Activity activity, File project) {
        BuildDialog d = new BuildDialog(activity, project);
        d.state("Building " + Projects.label(project), true);
        if (d.builder.is_running()) d.builder.setListener(d);
        else if (Builder.is_busy()) d.on_build_refused();
        else d.builder.build(Projects.usesAndroidx(project)).setListener(d);
    }

    /** Downloads the libraries listed in the project's config.json. */
    static void sync(Activity activity, File project) {
        BuildDialog d = new BuildDialog(activity, project);
        d.state("Downloading libraries", true);
        if (Builder.is_busy()) d.on_build_refused();
        else d.builder.sync().setListener(d);
    }

    private void state(String text, boolean running) {
        building = running;
        title.setText(text);
        stop.setText(running ? R.string.cancel : R.string.close);
        Ui.enable(install, !running && apk != null);
    }

    private void append(String line) {
        log.append(line + "\n");
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    @Override public void on_update(String message) {
        append(message);
    }

    @Override public void on_build_complete(File built) {
        apk = built;                    // null after a library download
        state(built == null ? "Libraries ready" : "Build finished", false);
    }

    @Override public void on_build_cancel() {
        append("\nBUILD CANCELLED");
        state("Cancelled", false);
    }

    @Override public void on_build_failed(String reason, Throwable error) {
        Log.e("PixelX", "Build failed", error);
        append("\nBUILD FAILED: " + reason);
        if (!(error instanceof BuildException)) append(Log.getStackTraceString(error));
        state("Build failed", false);
    }

    @Override public void on_build_refused() {
        append("Can't start: another build is already running.");
        state("Busy", false);
    }
}
