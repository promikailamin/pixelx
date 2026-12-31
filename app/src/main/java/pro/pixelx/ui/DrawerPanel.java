package pro.pixelx.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;

/** The body of a drawer on the right edge: dragging it to the right closes it. */
public final class DrawerPanel extends LinearLayout {
    Runnable onClose;
    private float downX, downY;
    private boolean dragging;

    public DrawerPanel(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            downX = e.getRawX();
            downY = e.getRawY();
            dragging = false;
        } else if (e.getActionMasked() == MotionEvent.ACTION_MOVE) {
            float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
            dragging = dx > ViewConfiguration.get(getContext()).getScaledTouchSlop() && dx > Math.abs(dy) * 1.5f;
        }
        return dragging;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float dx = Math.max(0, e.getRawX() - downX);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                setTranslationX(dx);
                break;
            case MotionEvent.ACTION_UP:
                if (dx > getWidth() / 4f && onClose != null) onClose.run();
                else animate().translationX(0).setDuration(160);
                break;
            case MotionEvent.ACTION_CANCEL:
                animate().translationX(0).setDuration(160);
                break;
            default:
                break;
        }
        return true;
    }
}
