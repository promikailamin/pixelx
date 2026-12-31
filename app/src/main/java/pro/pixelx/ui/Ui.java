package pro.pixelx.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.Animation;
import android.view.animation.AnimationUtils;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import pro.pixelx.R;

/** What the layouts can't do by themselves: inflating them and showing bottom sheets. */
final class Ui {
    final Activity context;

    Ui(Activity context) {
        this.context = context;
        Snack.watch(context);
    }

    int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    int color(int id) {
        return context.getColor(id);
    }

    /** A new view from a layout, not yet attached to anything. */
    View inflate(int layout) {
        return context.getLayoutInflater().inflate(layout, null);
    }

    /** Inflates a layout as the next child of {@code parent}, keeping its layout_ attributes. */
    View add(ViewGroup parent, int layout) {
        View v = context.getLayoutInflater().inflate(layout, parent, false);
        parent.addView(v);
        return v;
    }

    static void enable(View v, boolean on) {
        v.setEnabled(on);
        v.setAlpha(on ? 1f : 0.4f);
    }

    private SheetDialog current;

    /** A Material bottom sheet with a fading scrim; see res/layout/sheet.xml and res/anim. */
    Dialog sheet(String title, View content) {
        return panel(R.layout.sheet, title, content, R.anim.sheet_in, R.anim.sheet_out);
    }

    /** A bottom sheet that is nine tenths of the screen high, with the content filling it. */
    Dialog tallSheet(String title, View content) {
        SheetDialog d = panel(R.layout.sheet, title, content, R.anim.sheet_in, R.anim.sheet_out);
        View sheet = d.findViewById(R.id.sheet);
        sheet.getLayoutParams().height = context.getResources().getDisplayMetrics().heightPixels * 9 / 10;
        View frame = d.findViewById(R.id.content);
        LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) frame.getLayoutParams();
        p.height = 0;
        p.weight = 1;
        content.getLayoutParams().height = ViewGroup.LayoutParams.MATCH_PARENT;
        return d;
    }

    /** A navigation drawer from the right edge; a tap beside it or a swipe to the right closes it. */
    Dialog drawer(String title, View content) {
        SheetDialog d = panel(R.layout.drawer, title, content, R.anim.drawer_in, R.anim.drawer_out);
        ((DrawerPanel) d.findViewById(R.id.sheet)).onClose = d::dismiss;
        return d;
    }

    private SheetDialog panel(int layout, String title, View content, int in, int out) {
        final SheetDialog d = new SheetDialog(context);
        d.setOwnerActivity(context);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View root = inflate(layout);
        View scrim = root.findViewById(R.id.scrim);
        View holder = root.findViewById(R.id.holder);
        ((TextView) root.findViewById(R.id.title)).setText(title);
        ((FrameLayout) root.findViewById(R.id.content)).addView(content, ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        scrim.setOnClickListener(v -> {
            if (!d.locked) d.dismiss();
        });
        if (layout == R.layout.sheet) {
            SheetPanel sheetPanel = root.findViewById(R.id.sheet);
            sheetPanel.scrim = scrim;
            sheetPanel.onClose = () -> {
                if (!d.locked) d.dismiss();
            };
        }

        d.scrim = scrim;
        d.holder = holder;
        d.out = out;
        d.setContentView(root);
        Window w = d.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        w.setDimAmount(0f);
        w.setWindowAnimations(0);
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);

        // A sheet opened from another one takes over its dimming, so the screen doesn't blink.
        SheetDialog previous = current != null && current.closing && current.isShowing() ? current : null;
        current = d;
        if (previous != null) scrim.setVisibility(View.VISIBLE);
        clearSystemBars(w, root, holder, layout == R.layout.drawer);
        d.show();
        Snack.opened(d);
        // start on the next frame: the first one is busy building the window
        holder.postOnAnimation(() -> {
            if (previous != null) previous.finishDismiss();
            if (d.closing) return;
            holder.setVisibility(View.VISIBLE);
            holder.startAnimation(AnimationUtils.loadAnimation(context, in));
            if (previous == null) {
                scrim.setVisibility(View.VISIBLE);
                scrim.startAnimation(AnimationUtils.loadAnimation(context, R.anim.scrim_in));
            }
        });
        return d;
    }

    /** Keeps a sheet open against the back button, taps beside it, and sliding, or lets it go again. */
    static void lock(Dialog d, boolean locked) {
        ((SheetDialog) d).locked = locked;
        d.setCancelable(!locked);
        View sheet = d.findViewById(R.id.sheet);
        if (sheet instanceof SheetPanel) {
            ((SheetPanel) sheet).setLocked(locked);
        }
    }

    /** Slides down before removing the dialog window; the scrim fades at the same time. */
    private static final class SheetDialog extends Dialog {
        View scrim, holder;
        int out;
        boolean closing, locked;

        SheetDialog(Activity context) {
            // a full-screen theme: a floating dialog would stop at the system bars
            super(context, android.R.style.Theme_Translucent_NoTitleBar);
        }

        @Override
        public void dismiss() {
            if (closing) return;
            if (!isShowing() || holder == null || holder.getVisibility() != View.VISIBLE) {
                closing = true;
                Snack.closed(this);
                super.dismiss();
                return;
            }
            closing = true;
            Snack.closed(this);
            // no second tap on a leaving sheet, and no keyboard resize after it has gone
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
            InputMethodManager keyboard = getContext().getSystemService(InputMethodManager.class);
            keyboard.hideSoftInputFromWindow(holder.getWindowToken(), 0);
            Animation away = AnimationUtils.loadAnimation(getContext(), out);
            away.setAnimationListener(new Animation.AnimationListener() {
                @Override public void onAnimationStart(Animation a) {}
                @Override public void onAnimationRepeat(Animation a) {}
                // not from inside the drawing pass that ends the animation
                @Override public void onAnimationEnd(Animation a) { holder.post(SheetDialog.this::finishDismiss); }
            });
            holder.startAnimation(away);
            scrim.startAnimation(AnimationUtils.loadAnimation(getContext(), R.anim.scrim_out));
        }

        private void finishDismiss() {
            if (isShowing()) super.dismiss();
        }
    }

    /**
     * The status and navigation bars stay, but see-through, so the dimming runs behind them.
     * The window then covers the whole screen, so the sheet keeps clear of the bars and the
     * keyboard through its own margins.
     */
    @SuppressWarnings("deprecation")
    private void clearSystemBars(Window w, View root, View holder, boolean drawer) {
        w.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) {
            // no system tint behind the buttons
            w.setStatusBarContrastEnforced(false);
            w.setNavigationBarContrastEnforced(false);
        }
        WindowManager.LayoutParams p = w.getAttributes();
        if (Build.VERSION.SDK_INT >= 28) {
            p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        if (Build.VERSION.SDK_INT >= 30) {
            p.setFitInsetsTypes(0);
            w.setDecorFitsSystemWindows(false);
        } else {
            w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        w.setAttributes(p);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int left, top, right, bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                left = i.left;
                top = i.top;
                right = i.right;
                bottom = i.bottom;
            } else {
                // with adjustResize the bottom inset includes the keyboard
                left = insets.getSystemWindowInsetLeft();
                top = insets.getSystemWindowInsetTop();
                right = insets.getSystemWindowInsetRight();
                bottom = insets.getSystemWindowInsetBottom();
            }
            View sheet = holder.findViewById(R.id.sheet);
            if (drawer) {
                // the drawer itself runs behind the bars, only its rows keep clear of them
                sheet.setPadding(0, top + dp(12), right, bottom);
            } else {
                holder.setPadding(left, top, right, 0);
                int inner = context.getResources().getDimensionPixelSize(R.dimen.sheet_padding);
                sheet.setPadding(inner, inner, inner, inner + bottom);
            }
            return insets;
        });
    }

    /** Wires up an included sheet_buttons row. The dialog stays open when {@code confirm} returns false. */
    void buttons(View row, Dialog[] dialog, String confirmText, java.util.function.BooleanSupplier confirm) {
        row.findViewById(R.id.cancel).setOnClickListener(v -> dialog[0].dismiss());
        TextView ok = row.findViewById(R.id.confirm);
        ok.setText(confirmText);
        ok.setOnClickListener(v -> {
            if (confirm.getAsBoolean()) dialog[0].dismiss();
        });
    }

    void confirm(String title, String summary, String action, Runnable run) {
        Dialog[] d = new Dialog[1];
        View box = inflate(R.layout.sheet_confirm);
        ((TextView) box.findViewById(R.id.summary)).setText(summary);
        buttons(box.findViewById(R.id.buttons), d, action, () -> {
            run.run();
            return true;
        });
        d[0] = sheet(title, box);
    }

    /** A short message at the bottom of the screen; it takes the place of the one before. */
    static void snack(Context c, String message) {
        Snack.show(c, message);
    }
}
