package pro.pixelx.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.os.Build;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.view.ViewTreeObserver;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The whole look of the app: colours and a few small view builders. No UI library. */
final class Ui {
    static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    final Activity context;
    final boolean dark;
    final int background, surface, field, text, subtle, accent, danger;

    Ui(Activity context) {
        this.context = context;
        dark = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        background = dark ? 0xFF000000 : 0xFFF5F5F7;
        surface = dark ? 0xFF1C1C1E : 0xFFFFFFFF;
        field = dark ? 0xFF2C2C2E : 0xFFEDEDF0;
        text = dark ? 0xFFF2F2F2 : 0xFF111111;
        subtle = dark ? 0xFF98989F : 0xFF77777F;
        accent = 0xFF3482FF;
        danger = 0xFFE5484D;
    }

    int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    MiSwitch toggle() {
        MiSwitch s = new MiSwitch(context, dark, accent);
        s.setTextColor(text);
        s.setTextSize(15);
        s.setPadding(0, 0, 0, 0);
        return s;
    }

    GradientDrawable round(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    /** A rounded background with a touch ripple. Pass 0 as color for a transparent one. */
    Drawable touch(int color, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(dark ? 0x33FFFFFF : 0x22000000),
                color == 0 ? null : round(color, radius), round(Color.WHITE, radius));
    }

    LinearLayout column() {
        LinearLayout l = new LinearLayout(context);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    LinearLayout row() {
        LinearLayout l = new LinearLayout(context);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    static LinearLayout.LayoutParams size(int width, int height) {
        return new LinearLayout.LayoutParams(width, height);
    }

    static LinearLayout.LayoutParams weighted(int width, int height) {
        return new LinearLayout.LayoutParams(width, height, 1f);
    }

    LinearLayout.LayoutParams margins(LinearLayout.LayoutParams p, int left, int top, int right, int bottom) {
        p.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return p;
    }

    TextView label(String value, int sp, int color) {
        TextView t = new TextView(context);
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    TextView line(String value, int sp, int color) {
        TextView t = label(value, sp, color);
        t.setSingleLine();
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    TextView button(String value, boolean primary, Runnable click) {
        TextView t = label(value, 16, primary ? Color.WHITE : text);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(48));
        t.setPadding(dp(16), dp(8), dp(16), dp(8));
        t.setBackground(touch(primary ? accent : field, 14));
        t.setOnClickListener(v -> click.run());
        return t;
    }

    static void enable(View v, boolean on) {
        v.setEnabled(on);
        v.setAlpha(on ? 1f : 0.4f);
    }

    /** A small text action for toolbars. */
    TextView key(String value, Runnable click) {
        TextView t = label(value, 14, accent);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(dp(44));
        t.setMinHeight(dp(44));
        t.setPadding(dp(12), 0, dp(12), 0);
        t.setBackground(touch(0, 10));
        t.setOnClickListener(v -> click.run());
        return t;
    }

    ImageView icon(int drawable, int color, String description) {
        ImageView i = new ImageView(context);
        i.setImageResource(drawable);
        i.setImageTintList(ColorStateList.valueOf(color));
        i.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        i.setContentDescription(description);
        return i;
    }

    ImageView iconButton(int drawable, String description, Runnable click) {
        ImageView i = icon(drawable, text, description);
        i.setPadding(dp(12), dp(12), dp(12), dp(12));
        i.setBackground(touch(0, 24));
        i.setOnClickListener(v -> click.run());
        return i;
    }

    EditText input(String hint, String value) {
        EditText e = new EditText(context);
        e.setHint(hint);
        e.setText(value);
        e.setSingleLine();
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setTextSize(16);
        e.setTextColor(text);
        e.setHintTextColor(subtle);
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        e.setBackground(round(field, 12));
        return e;
    }

    /** A bottom sheet with side margins, a fading scrim and a slide up/down animation. */
    private SheetDialog current;

    Dialog sheet(String title, View content) {
        final SheetDialog d = new SheetDialog(context);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = column();
        box.setPadding(dp(20), dp(20), dp(20), dp(20));
        box.setBackground(round(surface, 28));
        box.setClickable(true);
        TextView head = label(title, 19, text);
        head.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        head.setPadding(0, 0, 0, dp(16));
        box.addView(head);
        box.addView(content, size(MATCH, WRAP));

        FrameLayout root = new FrameLayout(context);
        View scrim = new View(context);
        scrim.setBackgroundColor(0x80000000);
        scrim.setAlpha(0f);
        scrim.setOnClickListener(v -> d.dismiss());
        root.addView(scrim, new FrameLayout.LayoutParams(MATCH, MATCH));
        FrameLayout.LayoutParams sheetParams = new FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM);
        sheetParams.setMargins(dp(16), 0, dp(16), dp(16));
        root.addView(box, sheetParams);

        d.scrim = scrim;
        d.sheet = box;
        d.setContentView(root);
        Window w = d.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        w.setDimAmount(0f);
        w.setWindowAnimations(0);
        w.setLayout(MATCH, MATCH);
        w.setGravity(Gravity.BOTTOM);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);

        // A sheet opened from another one takes over its dimming, so the screen doesn't blink.
        SheetDialog previous = current != null && current.closing && current.isShowing() ? current : null;
        current = d;
        if (previous != null) scrim.setAlpha(1f);
        clearSystemBars(w, root, box);
        box.setVisibility(View.INVISIBLE);
        box.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                box.getViewTreeObserver().removeOnPreDrawListener(this);
                box.setTranslationY(box.getHeight()
                        + ((ViewGroup.MarginLayoutParams) box.getLayoutParams()).bottomMargin);
                box.setVisibility(View.VISIBLE);
                // start on the next frame: the first one is busy building the window
                box.postOnAnimation(() -> {
                    if (previous != null) previous.finishDismiss();
                    if (d.closing) return;
                    box.animate().translationY(0f)
                            .setDuration(320)
                            .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f))
                            .withLayer()
                            .start();
                    scrim.animate().alpha(1f).setDuration(220).start();
                });
                return true;
            }
        });
        d.show();
        return d;
    }

    /** Slides down before removing the dialog window; the scrim fades at the same time. */
    private static final class SheetDialog extends Dialog {
        View scrim, sheet;
        boolean closing;

        SheetDialog(Activity context) {
            // a full-screen theme: a floating dialog would stop at the system bars
            super(context, android.R.style.Theme_Translucent_NoTitleBar);
        }

        @Override
        public void dismiss() {
            if (closing) return;
            if (!isShowing() || sheet == null || sheet.getHeight() == 0) {
                super.dismiss();
                return;
            }
            closing = true;
            // no second tap on a leaving sheet, and no keyboard resize after it has gone
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
            InputMethodManager keyboard = getContext().getSystemService(InputMethodManager.class);
            keyboard.hideSoftInputFromWindow(sheet.getWindowToken(), 0);
            int margin = ((ViewGroup.MarginLayoutParams) sheet.getLayoutParams()).bottomMargin;
            sheet.animate().translationY(sheet.getHeight() + margin)
                    .setDuration(220)
                    .setInterpolator(new PathInterpolator(0.4f, 0f, 1f, 1f))
                    .withLayer()
                    .withEndAction(this::finishDismiss)
                    .start();
            scrim.animate().alpha(0f)
                    .setDuration(200)
                    .start();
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
    private void clearSystemBars(Window w, View root, View sheet) {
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
            FrameLayout.LayoutParams margins = (FrameLayout.LayoutParams) sheet.getLayoutParams();
            margins.setMargins(dp(16) + left, top, dp(16) + right, dp(16) + bottom);
            sheet.setLayoutParams(margins);
            return insets;
        });
    }

    /** Cancel + confirm. The dialog stays open when {@code confirm} returns false. */
    View buttons(Dialog[] dialog, String confirmText, java.util.function.BooleanSupplier confirm) {
        LinearLayout row = row();
        row.addView(button("Cancel", false, () -> dialog[0].dismiss()), weighted(0, WRAP));
        row.addView(button(confirmText, true, () -> {
            if (confirm.getAsBoolean()) dialog[0].dismiss();
        }), margins(weighted(0, WRAP), 12, 0, 0, 0));
        return row;
    }

    void confirm(String title, String summary, String action, Runnable run) {
        Dialog[] d = new Dialog[1];
        LinearLayout box = column();
        TextView t = label(summary, 15, subtle);
        t.setPadding(0, 0, 0, dp(16));
        box.addView(t);
        box.addView(buttons(d, action, () -> {
            run.run();
            return true;
        }));
        d[0] = sheet(title, box);
    }

    static void toast(Context c, String message) {
        android.widget.Toast.makeText(c, message, android.widget.Toast.LENGTH_LONG).show();
    }
}
