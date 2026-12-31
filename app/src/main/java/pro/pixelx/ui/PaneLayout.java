package pro.pixelx.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ListView;

import pro.pixelx.R;

/**
 * One side of the file manager around its list. Pulling down from the top stretches a curtain and
 * reloads; swiping a row to either side selects it.
 */
public final class PaneLayout extends FrameLayout {
    interface Gestures {
        void refresh();
        void swiped(int position);
    }

    private static final int NONE = 0, PULL = 1, SWIPE = 2;

    Gestures gestures;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path curtain = new Path();
    private final float dp, slop;
    private float downX, downY, pull;
    private int mode, position;
    private View row;
    private boolean armed;
    private ValueAnimator release;

    public PaneLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        dp = getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        paint.setColor(context.getColor(R.color.bar));
    }

    private ListView list() {
        return (ListView) getChildAt(0);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downY = e.getY();
                mode = NONE;
                break;
            case MotionEvent.ACTION_MOVE:
                float dx = e.getX() - downX, dy = e.getY() - downY;
                if (dy > slop && dy > Math.abs(dx) && !list().canScrollVertically(-1)) {
                    if (release != null) release.cancel();
                    mode = PULL;
                } else if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                    position = list().pointToPosition((int) downX, (int) downY);
                    row = position < 0 ? null : list().getChildAt(position - list().getFirstVisiblePosition());
                    if (row != null) mode = SWIPE;
                }
                if (mode != NONE) {
                    armed = false;
                    return true;
                }
                break;
            default:
                break;
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float dx = e.getX() - downX, dy = e.getY() - downY;
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_MOVE && mode != NONE) {
            boolean past;
            if (mode == PULL) {
                pulled(Math.min(120 * dp, Math.max(0, dy - slop) * 0.5f));
                past = pull > 64 * dp;
            } else {
                row.setTranslationX(Math.max(-72 * dp, Math.min(72 * dp, dx * 0.6f)));
                past = Math.abs(dx) > 56 * dp;
            }
            if (past && !armed) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            armed = past;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            boolean act = armed && action == MotionEvent.ACTION_UP && gestures != null;
            if (mode == PULL) {
                release(act);
            } else if (mode == SWIPE) {
                row.animate().translationX(0).setDuration(180).setInterpolator(new DecelerateInterpolator());
                if (act) gestures.swiped(position);
            }
            mode = NONE;
        }
        return true;
    }

    private void pulled(float amount) {
        pull = amount;
        list().setTranslationY(amount);
        invalidate();
    }

    /** The curtain springs back; after a full pull the rows are then read again. */
    private void release(boolean reload) {
        release = ValueAnimator.ofFloat(pull, 0);
        release.setDuration(240);
        release.setInterpolator(new DecelerateInterpolator(1.6f));
        release.addUpdateListener(a -> pulled((float) a.getAnimatedValue()));
        release.start();
        if (reload) postDelayed(this::reload, 240);
    }

    private void reload() {
        ListView list = list();
        list.animate().alpha(0f).setDuration(90).withEndAction(() -> {
            gestures.refresh();
            list.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                @Override
                public boolean onPreDraw() {
                    list.getViewTreeObserver().removeOnPreDrawListener(this);
                    // the rows come back one after the other, from the top
                    for (int i = 0; i < list.getChildCount(); i++) {
                        View child = list.getChildAt(i);
                        child.setAlpha(0f);
                        child.animate().alpha(1f).setStartDelay(i * 30L).setDuration(180)
                                .withEndAction(() -> child.animate().setStartDelay(0));
                    }
                    list.setAlpha(1f);
                    return true;
                }
            });
            list.invalidate();
        });
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (pull <= 0) return;
        curtain.reset();
        curtain.moveTo(0, 0);
        curtain.quadTo(getWidth() / 2f, pull * 2, getWidth(), 0);
        curtain.close();
        canvas.drawPath(curtain, paint);
    }
}
