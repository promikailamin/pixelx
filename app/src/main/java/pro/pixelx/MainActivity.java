package pro.pixelx;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.provider.Settings;
import android.view.View;
import android.view.Window;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.File;

import pro.pixelx.editor.AndroidIndex;
import pro.pixelx.ui.HomeScreen;
import pro.pixelx.ui.ProjectScreen;

/** Switches between the project list and one open project. */
public class MainActivity extends Activity {
    private static final String OPEN_PROJECT = "open_project";

    private File root;
    private ProjectScreen project;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        colorSystemBars();
        loadCodeSuggestions();
        root = new File(getFilesDir(), "projects");
        //noinspection ResultOfMethodCallIgnored
        root.mkdirs();
        String name = state == null ? null : state.getString(OPEN_PROJECT);
        if (name != null && new File(root, name).isDirectory()) open(new File(root, name));
        else showHome();
    }

    private void loadCodeSuggestions() {
        Context app = getApplicationContext();
        new Thread(() -> {
            try {
                AndroidIndex.load(Builder.android_jar(app, line -> {}), Builder.androidx_jars(app));
            } catch (Exception e) {
                Log.e("PixelX", "No Android code suggestions", e);
            }
        }).start();
    }

    private void showHome() {
        setContentView(new HomeScreen(this, root, this::open).view);
    }

    private void open(File dir) {
        project = new ProjectScreen(this, dir, this::closeProject, this::install);
        setContentView(project.view);
    }

    private void closeProject() {
        project.dispose();
        project = null;
        showHome();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (project == null) super.onBackPressed();
        else if (!project.back()) closeProject();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (project != null) project.resume();
    }

    @Override
    protected void onPause() {
        if (project != null) project.pause();
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (project != null) state.putString(OPEN_PROJECT, project.project().getName());
    }

    @Override
    protected void onDestroy() {
        if (project != null) project.dispose();
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    private void colorSystemBars() {
        boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        int color = dark ? 0xFF000000 : 0xFFF5F5F7;
        Window window = getWindow();
        window.setStatusBarColor(color);
        window.setNavigationBarColor(color);
        window.getDecorView().setSystemUiVisibility(dark ? 0
                : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }

    private void install(File apk) {
        if (!getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(this, "Allow \"install unknown apps\", then tap Install again.", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        Uri uri = FileProvider.getUriForFile(this, "pro.pixelx.files", apk);
        startActivity(new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK));
    }
}
