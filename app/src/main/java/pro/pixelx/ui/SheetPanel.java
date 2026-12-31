package pro.pixelx.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;

/**
 * The body of a bottom sheet: dragging it down dismisses it, dragging up gives a gentle
 * rubber-band stretch. When locked (non-cancelable), any active drag is cancelled and the
 * sheet returns to its resting position until unlocked.
 */
public final class SheetPanel extends LinearLayout {
    Runnable onClose;
    View scrim;
    private boolean locked;
    private boolean dragging;
    private float downX, downY, startY;
    private final float slop, dp;
    private VelocityTracker velocity;

    public SheetPanel(Context context, AttributeSet attrs) {
        super(context, attrs);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        dp = getResources().getDisplayMetrics().density;
    }

    void setLocked(boolean locked) {
        this.locked = locked;
        if (locked && (dragging || getTranslationY() != 0f)) {
            dragging = false;
            recycleVelocity();
            settle();
        }
    }

    private void recycleVelocity() {
        if (velocity != null) {
            velocity.recycle();
            velocity = null;
        }
    }

    private void settle() {
        animate().cancel();
        animate().translationY(0f).setDuration(180).setInterpolator(new DecelerateInterpolator()).start();
        if (scrim != null) {
            scrim.animate().cancel();
            scrim.animate().alpha(1f).setDuration(180).start();
        }
    }

    /** True if any descendant under the pointer can scroll in the given vertical direction. */
    private static boolean canChildScroll(View view, int direction, float rawX, float rawY) {
        if (view.canScrollVertically(direction)) return true;
        if (!(view instanceof ViewGroup)) return false;
        ViewGroup group = (ViewGroup) view;
        int[] loc = new int[2];
        for (int i = group.getChildCount() - 1; i >= 0; i--) {
            View child = group.getChildAt(i);
            if (child.getVisibility() != VISIBLE) continue;
            child.getLocationOnScreen(loc);
            if (rawX >= loc[0] && rawX <= loc[0] + child.getWidth()
                    && rawY >= loc[1] && rawY <= loc[1] + child.getHeight()) {
                if (canChildScroll(child, direction, rawX, rawY)) return true;
            }
        }
        return false;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        if (locked) {
            dragging = false;
            return false;
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                animate().cancel();
                if (scrim != null) scrim.animate().cancel();
                downX = e.getRawX();
                downY = e.getRawY();
                startY = getTranslationY();
                dragging = false;
                recycleVelocity();
                velocity = VelocityTracker.obtain();
                velocity.addMovement(e);
                break;
            case MotionEvent.ACTION_MOVE: {
                if (velocity != null) velocity.addMovement(e);
                float dx = e.getRawX() - downX;
                float dy = e.getRawY() - downY;
                if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx) * 1.3f) {
                    int scrollDir = dy > 0 ? -1 : 1;
                    if (!canChildScroll(this, scrollDir, e.getRawX(), e.getRawY())) {
                        dragging = true;
                        downY = e.getRawY() - (startY);
                        return true;
                    }
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                recycleVelocity();
                break;
            default:
                break;
        }
        return dragging;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (locked) {
            if (dragging) {
                dragging = false;
                recycleVelocity();
                settle();
            }
            return false;
        }
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(e);

        float dy = e.getRawY() - downY;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                animate().cancel();
                if (scrim != null) scrim.animate().cancel();
                downX = e.getRawX();
                downY = e.getRawY() - getTranslationY();
                dragging = true;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (dy >= 0f) {
                    setTranslationY(dy);
                    if (scrim != null) {
                        float h = Math.max(1f, getHeight());
                        scrim.setAlpha(Math.max(0f, 1f - dy / h));
                    }
                } else {
                    float up = Math.max(-48f * dp, dy * 0.28f);
                    setTranslationY(up);
                    if (scrim != null) scrim.setAlpha(1f);
                }
                return true;
            case MotionEvent.ACTION_UP: {
                dragging = false;
                velocity.computeCurrentVelocity(1000);
                float vy = velocity.getYVelocity();
                recycleVelocity();
                float dismissDist = Math.min(getHeight() * 0.25f, 140f * dp);
                if ((dy > dismissDist || (dy > 32f * dp && vy > 900f)) && onClose != null) {
                    onClose.run();
                } else {
                    settle();
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                recycleVelocity();
                settle();
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }
}
