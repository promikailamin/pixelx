package pro.pixelx.ui;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.AnimationUtils;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

import pro.pixelx.R;

/**
 * One message bar at a time: a new one pushes the old one away at once, nothing waits in a queue.
 * It shows in the window that is in front, a sheet if one is open, else the activity.
 */
final class Snack {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<Dialog> sheets = new ArrayList<>();
    private static WeakReference<Activity> front = new WeakReference<>(null);
    private static TextView bar;
    private static boolean watching;
    private static final Runnable hide = Snack::hide;

    private Snack() {}

    /** Learns which activity is in front; called while one is being created. */
    static void watch(Activity activity) {
        front = new WeakReference<>(activity);
        if (watching) return;
        watching = true;
        activity.getApplication().registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) { front = new WeakReference<>(a); }
            @Override public void onActivityDestroyed(Activity a) {
                if (bar != null && bar.getContext() == a) remove(bar);
            }
            @Override public void onActivityCreated(Activity a, Bundle b) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
        });
    }

    static void opened(Dialog sheet) {
        sheets.add(sheet);
        // a bar already on screen would be hidden behind the new window
        if (bar != null) place(bar);
    }

    static void closed(Dialog sheet) {
        sheets.remove(sheet);
        if (bar != null) place(bar);
    }

    static void show(Context context, String message) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(() -> show(context, message));
            return;
        }
        Activity activity = front.get();
        if (activity == null || activity.isDestroyed()) {
            Toast.makeText(context, message, Toast.LENGTH_LONG).show();
            return;
        }
        if (bar != null) leave(bar);
        TextView next = (TextView) activity.getLayoutInflater().inflate(R.layout.snack, null);
        next.setText(message);
        next.setOnClickListener(v -> hide());
        bar = next;
        place(next);
        next.setAlpha(0f);
        next.setTranslationY(next.getResources().getDisplayMetrics().density * 48);
        next.setScaleX(0.94f);
        next.animate().alpha(1f).translationY(0f).scaleX(1f).setDuration(260)
                .setInterpolator(AnimationUtils.loadInterpolator(activity, R.interpolator.sheet_enter));
        MAIN.removeCallbacks(hide);
        MAIN.postDelayed(hide, Math.min(6000, 2000 + message.length() * 40L));
    }

    private static void hide() {
        MAIN.removeCallbacks(hide);
        if (bar == null) return;
        leave(bar);
        bar = null;
    }

    private static void leave(View old) {
        old.setClickable(false);
        old.animate().alpha(0f).translationY(old.getResources().getDisplayMetrics().density * 24)
                .setDuration(140).withEndAction(() -> remove(old));
    }

    private static void remove(View view) {
        if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
        if (view == bar) bar = null;
    }

    private static void place(TextView view) {
        Activity activity = front.get();
        if (activity == null) return;
        Dialog top = null;
        for (Dialog d : sheets) if (d.isShowing() && d.getOwnerActivity() == activity) top = d;
        ViewGroup host = top != null ? top.findViewById(android.R.id.content)
                : activity.findViewById(android.R.id.content);
        if (view.getParent() == host) return;
        if (view.getParent() != null) ((ViewGroup) view.getParent()).removeView(view);
        float dp = activity.getResources().getDisplayMetrics().density;
        // Above the bottom bar of a screen; a sheet's window also reaches behind the system bar.
        int bottom = Math.round(68 * dp);
        WindowInsets insets = top == null ? null : top.getWindow().getDecorView().getRootWindowInsets();
        if (top != null) {
            WindowInsets known = insets != null ? insets : activity.getWindow().getDecorView().getRootWindowInsets();
            bottom = Math.round(16 * dp) + (known == null ? 0 : known.getSystemWindowInsetBottom());
        }
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        p.setMargins(Math.round(12 * dp), 0, Math.round(12 * dp), bottom);
        host.addView(view, p);
    }
}
