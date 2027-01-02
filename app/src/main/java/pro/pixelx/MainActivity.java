package pro.pixelx;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

import java.io.File;

import pro.pixelx.ui.HomeScreen;
import pro.pixelx.ui.ProjectActivity;
import pro.pixelx.ui.Suggestions;

/** The list of projects. */
public class MainActivity extends Activity {
    private HomeScreen home;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        CrashLog.show(this);
        Suggestions.load(this);
        AiPlugin.preload(this);
        File root = new File(getFilesDir(), "projects");
        //noinspection ResultOfMethodCallIgnored
        root.mkdirs();
        home = new HomeScreen(this, root, dir -> startActivity(
                new Intent(this, ProjectActivity.class).putExtra(ProjectActivity.EXTRA_PROJECT, dir.getName())));
        setContentView(home.view);
    }

    @Override
    protected void onResume() {
        super.onResume();
        home.refresh();
    }
}
