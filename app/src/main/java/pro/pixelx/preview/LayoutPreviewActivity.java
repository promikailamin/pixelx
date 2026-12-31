package pro.pixelx.preview;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.File;

/**
 * Fullscreen preview activity for a project's layout XML. Always launches in immersive fullscreen
 * with no floating back button; closes solely on the system back press.
 */
public final class LayoutPreviewActivity extends Activity {
    public static final String EXTRA_PROJECT = "project";
    public static final String EXTRA_LAYOUT = "layout";
    public static final String EXTRA_MODE = "mode";
    public static final int MODE_FULL = 0;
    public static final int MODE_OUTLINE = 1;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String projectPath = getIntent().getStringExtra(EXTRA_PROJECT);
        String layoutPath = getIntent().getStringExtra(EXTRA_LAYOUT);
        int mode = getIntent().getIntExtra(EXTRA_MODE, MODE_FULL);
        if (projectPath == null || layoutPath == null) {
            finish();
            return;
        }
        File project = new File(projectPath);
        File layout = new File(layoutPath);
        boolean outlineOnly = mode == MODE_OUTLINE;

        OutlineContainer host = new OutlineContainer(this, outlineOnly);
        host.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        try {
            LayoutPreviewEngine engine = new LayoutPreviewEngine(this, project);
            host.setBackgroundColor(outlineOnly ? 0xFF121212 : engine.backgroundColor());
            View inflated = engine.inflate(layout);
            host.addView(inflated, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } catch (Throwable e) {
            host.setBackgroundColor(0xFF1A1A1A);
            TextView err = new TextView(this);
            err.setText("Preview error:\n" + e.getMessage());
            err.setTextColor(0xFFFF6B6B);
            err.setTextSize(14);
            err.setGravity(Gravity.CENTER);
            int pad = Math.round(24 * getResources().getDisplayMetrics().density);
            err.setPadding(pad, pad, pad, pad);
            host.addView(err, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        setContentView(host);
        enterFullscreen();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) enterFullscreen();
    }

    @SuppressWarnings("deprecation")
    private void enterFullscreen() {
        Window w = getWindow();
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams p = w.getAttributes();
            p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(p);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
            WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            w.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }
}
