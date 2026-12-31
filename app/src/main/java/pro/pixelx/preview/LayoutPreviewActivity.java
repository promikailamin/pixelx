package pro.pixelx.preview;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;

import java.io.File;

/**
 * Full-screen layout preview activity for a project's layout XML. Keeps the system status bar and
 * navigation bar visible and colors them from the project's styles.xml theme. Has no floating back
 * button; closes solely on the system back press.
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
        host.setFitsSystemWindows(true);
        host.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        try {
            LayoutPreviewEngine engine = new LayoutPreviewEngine(this, project);
            ProjectResources res = engine.projectResources();
            if (outlineOnly) {
                applySystemBars(0xFF121212, 0xFF121212, false, false);
                host.setBackgroundColor(0xFF121212);
            } else {
                applySystemBars(res.statusBarColor(), res.navigationBarColor(),
                        res.lightStatusBar(), res.lightNavigationBar());
                host.setBackgroundColor(engine.backgroundColor());
            }
            View inflated = engine.inflate(layout);
            host.addView(inflated, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            setContentView(host);
        } catch (PreviewException pe) {
            showError(layout, pe);
        } catch (Throwable e) {
            showError(layout, new PreviewException(layout, -1, -1,
                    e.getClass().getSimpleName() + ": " + e.getMessage(), null, e));
        }
    }

    private void showError(File layout, PreviewException pe) {
        applySystemBars(0xFF16161A, 0xFF16161A, false, false);
        PreviewErrorView errorView = new PreviewErrorView(this, pe);
        errorView.setFitsSystemWindows(true);
        setContentView(errorView);
    }

    @SuppressWarnings("deprecation")
    private void applySystemBars(int statusColor, int navColor, boolean lightStatus, boolean lightNav) {
        Window w = getWindow();
        w.setStatusBarColor(statusColor);
        w.setNavigationBarColor(navColor);

        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(true);
            WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                int flags = (lightStatus ? WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS : 0)
                        | (lightNav ? WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS : 0);
                c.setSystemBarsAppearance(flags, mask);
            }
        } else {
            int vis = w.getDecorView().getSystemUiVisibility();
            if (lightStatus) vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            else vis &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 27) {
                if (lightNav) vis |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                else vis &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            w.getDecorView().setSystemUiVisibility(vis);
        }
    }
}
