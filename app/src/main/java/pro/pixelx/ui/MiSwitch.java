package pro.pixelx.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.animation.OvershootInterpolator;
import android.widget.CompoundButton;

import pro.pixelx.R;

/**
 * A Miuix-style switch: the label on the left, a pill with a round white knob on the right.
 * The knob grows while held, springs across on a tap and can be dragged.
 */
public final class MiSwitch extends CompoundButton {
    private static final int TRACK_W = 50, TRACK_H = 28, KNOB = 20;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private final int off, on, slop;
    private ValueAnimator slide, grow;
    private float position;           // knob: 0 off, 1 on
    private float held;               // 0 resting, 1 pressed
    private float downX, downPosition;
    private boolean dragging;

    public MiSwitch(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = context.getResources().getDisplayMetrics().density;
        off = context.getColor(R.color.switch_off);
        on = context.getColor(R.color.accent);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        setButtonDrawable(null);
        setClickable(true);       // a bare CompoundButton has no style to say so
        setFocusable(true);
        setGravity(Gravity.CENTER_VERTICAL);
        setMinimumHeight(px(48));
        setMinHeight(px(48));
        // the padding from the layout, now with room for the track
        setPadding(getPaddingLeft(), getPaddingTop(), getPaddingRight(), getPaddingBottom());
    }

    private int px(float dp) {
        return Math.round(dp * density);
    }

    /** Keeps the label clear of the track, whatever padding the caller asks for. */
    @Override
    public void setPadding(int left, int top, int right, int bottom) {
        super.setPadding(left, top, right + px(TRACK_W + 12), bottom);
    }

    @Override
    public CharSequence getAccessibilityClassName() {
        return "android.widget.Switch";
    }

    @Override
    public void setChecked(boolean checked) {
        boolean changed = checked != isChecked();
        super.setChecked(checked);
        // no animation before the switch is on screen: it just shows its state
        if (changed && isLaidOut()) slideTo(checked ? 1f : 0f);
        else if (changed) position = checked ? 1f : 0f;
    }

    private void slideTo(float target) {
        if (slide != null) slide.cancel();
        slide = ValueAnimator.ofFloat(position, target);
        slide.setDuration(300);
        slide.setInterpolator(new OvershootInterpolator(1.4f));
        slide.addUpdateListener(a -> {
            position = (float) a.getAnimatedValue();
            invalidate();
        });
        slide.start();
    }

    @Override
    protected void drawableStateChanged() {
        super.drawableStateChanged();
        float target = isPressed() ? 1f : 0f;
        if (paint == null || held == target && grow == null) return;
        if (grow != null) grow.cancel();
        grow = ValueAnimator.ofFloat(held, target);
        grow.setDuration(150);
        grow.addUpdateListener(a -> {
            held = (float) a.getAnimatedValue();
            invalidate();
        });
        grow.start();
    }

    private float trackLeft() {
        return getWidth() - getPaddingRight() + px(12);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downPosition = position;
                dragging = false;
                break;
            case MotionEvent.ACTION_MOVE:
                if (!dragging && downX >= trackLeft() - px(12) && Math.abs(e.getX() - downX) > slop) {
                    dragging = true;
                    if (slide != null) slide.cancel();
                    getParent().requestDisallowInterceptTouchEvent(true);
                    // from here it is a drag, not a press: drop any pending tap
                    MotionEvent cancel = MotionEvent.obtain(e);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.onTouchEvent(cancel);
                    cancel.recycle();
                    setPressed(true);          // the knob stays grown while dragged
                }
                if (dragging) {
                    float moved = (e.getX() - downX) / px(TRACK_W - TRACK_H);
                    position = Math.max(0f, Math.min(1f, downPosition + moved));
                    invalidate();
                    return true;
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) {
                    dragging = false;
                    setPressed(false);
                    boolean target = e.getActionMasked() == MotionEvent.ACTION_UP ? position > 0.5f : isChecked();
                    if (target != isChecked()) toggleByUser();
                    else slideTo(target ? 1f : 0f);
                    return true;
                }
                break;
        }
        return super.onTouchEvent(e);
    }

    @Override
    public boolean performClick() {
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        return super.performClick();       // toggles
    }

    private void toggleByUser() {
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        toggle();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);              // the label
        float left = trackLeft() + getScrollX();
        float top = (getHeight() - px(TRACK_H)) / 2f + getScrollY();
        float radius = px(TRACK_H) / 2f;
        int alpha = isEnabled() ? 255 : 100;

        paint.setColor(mix(off, on, Math.max(0f, Math.min(1f, position))));
        paint.setAlpha(alpha);
        canvas.drawRoundRect(left, top, left + px(TRACK_W), top + px(TRACK_H), radius, radius, paint);

        float travel = px(TRACK_W) - 2 * radius;
        paint.setColor(0xFFFFFFFF);
        paint.setAlpha(alpha);
        canvas.drawCircle(left + radius + travel * position, top + radius,
                px(KNOB) / 2f + px(1.5f) * held, paint);
    }

    private static int mix(int from, int to, float t) {
        int out = 0;
        for (int shift = 0; shift <= 24; shift += 8) {
            int a = from >>> shift & 0xFF, b = to >>> shift & 0xFF;
            out |= Math.round(a + (b - a) * t) << shift;
        }
        return out;
    }
}
