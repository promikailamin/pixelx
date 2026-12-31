package pro.pixelx.preview;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * Wraps the inflated preview layout. In outline-only mode it suppresses normal view fills and draws
 * only crisp wireframe bounds, dashed padding guides, and widget type labels at exact laid-out
 * positions. Unknown/custom views are highlighted with an amber dashed outline.
 */
final class OutlineContainer extends FrameLayout {
    private final boolean outlineOnly;
    private final Paint box = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint padPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final DashPathEffect dashEffect;
    private final float density;

    OutlineContainer(Context context, boolean outlineOnly) {
        super(context);
        this.outlineOnly = outlineOnly;
        this.density = context.getResources().getDisplayMetrics().density;
        this.dashEffect = new DashPathEffect(new float[]{5 * density, 3 * density}, 0);

        box.setStyle(Paint.Style.STROKE);
        box.setStrokeWidth(Math.max(1f, density));
        box.setColor(0xFF4C8DFF);

        padPaint.setStyle(Paint.Style.STROKE);
        padPaint.setStrokeWidth(Math.max(1f, 0.75f * density));
        padPaint.setColor(0x554C8DFF);
        padPaint.setPathEffect(new DashPathEffect(new float[]{4 * density, 3 * density}, 0));

        labelBg.setStyle(Paint.Style.FILL);
        labelBg.setColor(0xCC121824);

        labelText.setColor(0xFFDCE8FF);
        labelText.setTextSize(9.5f * density);
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        if (!outlineOnly) {
            super.dispatchDraw(canvas);
            return;
        }
        canvas.drawColor(0xFF121212);
        for (int i = 0; i < getChildCount(); i++) {
            drawNode(canvas, getChildAt(i), 0, 0, 0);
        }
    }

    private void drawNode(Canvas canvas, View v, int offsetX, int offsetY, int depth) {
        if (v.getVisibility() == View.GONE) return;
        int left = offsetX + v.getLeft();
        int top = offsetY + v.getTop();
        int right = left + v.getWidth();
        int bottom = top + v.getHeight();

        boolean unknown = Boolean.TRUE.equals(v.getTag(LayoutPreviewEngine.TAG_UNKNOWN));

        if (right > left && bottom > top && depth > 0) {
            boolean container = v instanceof ViewGroup && !unknown;
            if (unknown) {
                box.setColor(0xFFFFB74D);
                box.setStrokeWidth(1.4f * density);
                box.setPathEffect(dashEffect);
            } else {
                box.setColor(container ? 0xAA4C8DFF : 0xFFE0E0E0);
                box.setStrokeWidth((container ? 1.0f : 1.2f) * density);
                box.setPathEffect(null);
            }
            canvas.drawRect(left, top, right, bottom, box);

            if (!unknown && (v.getPaddingLeft() > 0 || v.getPaddingTop() > 0
                    || v.getPaddingRight() > 0 || v.getPaddingBottom() > 0)) {
                int il = left + v.getPaddingLeft();
                int it = top + v.getPaddingTop();
                int ir = right - v.getPaddingRight();
                int ib = bottom - v.getPaddingBottom();
                if (ir > il && ib > it) canvas.drawRect(il, it, ir, ib, padPaint);
            }

            Object tag = v.getTag(LayoutPreviewEngine.TAG_LABEL);
            if (tag instanceof String) {
                String label = unknown ? ("? " + tag) : (String) tag;
                float textW = labelText.measureText(label);
                float boxW = right - left;
                float boxH = bottom - top;
                if (boxW >= 24 * density && boxH >= 16 * density) {
                    float pad = 3 * density;
                    float lh = 13 * density;
                    float lx = left + density;
                    float ly = top + density;
                    float drawnW = Math.min(textW + pad * 2, boxW - 2 * density);
                    labelBg.setColor(unknown ? 0xCC332200 : 0xCC121824);
                    labelText.setColor(unknown ? 0xFFFFCC80 : 0xFFDCE8FF);
                    canvas.drawRect(lx, ly, lx + drawnW, ly + Math.min(lh, boxH - 2 * density), labelBg);
                    canvas.save();
                    canvas.clipRect(lx, ly, lx + drawnW, ly + Math.min(lh, boxH - 2 * density));
                    canvas.drawText(label, lx + pad, ly + lh - 3.5f * density, labelText);
                    canvas.restore();
                }
            }
        }

        // Don't draw internal children of unknown placeholder cards in outline mode.
        if (unknown) return;

        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            int childOffsetX = left - v.getScrollX();
            int childOffsetY = top - v.getScrollY();
            for (int i = 0; i < vg.getChildCount(); i++) {
                drawNode(canvas, vg.getChildAt(i), childOffsetX, childOffsetY, depth + 1);
            }
        }
    }
}
