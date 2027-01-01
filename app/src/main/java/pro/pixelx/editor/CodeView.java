package pro.pixelx.editor;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.OverScroller;
import java.util.ArrayDeque;
import java.util.ArrayList;
import pro.pixelx.Settings;
import pro.pixelx.AiPlugin;
import pro.pixelx.complete.LineCompleter;
import pro.pixelx.complete.QuickFixEngine;
import pro.pixelx.complete.SuggestionEngine;

/** Custom editor view: two-axis panning, pinch zoom, fixed gutter, no wrapping. */
public class CodeView extends View {
    public interface Listener { void onChanged(); }
    public Listener listener;
    public boolean modified;
    private String savedText = "";   // as on disk, to see when undo leads back to it
    private final ArrayList<String> lines = new ArrayList<>();
    private int[] states = new int[1];
    private int lang, row, col, composing;
    private float sx, sy, size, widest;
    private boolean dirty = true;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final OverScroller scroller;
    private final GestureDetector gestures;
    private final ScaleGestureDetector zoom;
    private final ArrayDeque<Object[]> undo = new ArrayDeque<>();
    private final ArrayDeque<Object[]> redo = new ArrayDeque<>();
    private final float dp, touchSlop;
    private final ConnectorEngine connector;
    private final IdentEngine ident = new IdentEngine();
    private final ProjectIndex index = new ProjectIndex();
    private final SuggestionEngine suggestions = new SuggestionEngine(new SuggestionEngine.Model() {
        @Override public void ask(String facts, String prefix, java.util.function.Consumer<String> answer) {
            if (AiPlugin.installed(getContext())) AiPlugin.complete(getContext(), facts, prefix, answer);
            else answer.accept(null);
        }
        @Override public void stop() { AiPlugin.stop(); }
    });
    private java.util.List<ProjectIndex.Sym> items = new ArrayList<>();
    private String hint, workDir, file;
    private final android.graphics.RectF popup = new android.graphics.RectF();
    private float popupScroll, popupDownY, popupLastY, popupRowH;
    private boolean popupDragging;
    /** The guessed line: its whole text as it would be, and the line it belongs to. */
    private String ghostLine;
    private String ghostMore = "";  // further lines of the guess, each starting with '\n'
    private int ghostRow;
    /** Optional mid-line quick fix (typo, duplicate ';', missing '()', missing ';'). */
    private QuickFixEngine.Fix pendingFix;
    private int pendingFixRow = -1;
    private boolean onGhost;
    private final android.graphics.RectF ghostArea = new android.graphics.RectF();
    private final Runnable guess = this::guess;
    private boolean typed;          // the cursor is where it is because of an edit, not a tap
    private Settings settings;
    private boolean onPopup;
    private int[] pair;            // {openRow, openCol, closeRow, closeCol}
    /** Marked lines (from 0): true for an error, false for a warning. */
    private final android.util.SparseBooleanArray marks = new android.util.SparseBooleanArray();
    private boolean dragging, moved, sel, picking, pinching;
    private int sr, sc;            // selection anchor; (row, col) is the other end
    private long lastTap;
    private ActionMode menu;
    private final Runnable hold = new Runnable() { @Override public void run() { holdCursor(); } };
    private float dragX, dragY;
    private float grabX, grabY, downX, downY;

    public CodeView(Context ctx) {
        super(ctx);
        connector = new ConnectorEngine(ctx.getSharedPreferences("connector", Context.MODE_PRIVATE));
        dp = getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        p.setTypeface(Typeface.MONOSPACE);
        settings = new Settings(ctx);
        setSize(settings.textSize() * dp);
        setFocusable(true);
        setFocusableInTouchMode(true);
        lines.add("");
        scroller = new OverScroller(ctx);
        gestures = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { scroller.forceFinished(true); return true; }
            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                sx += dx; sy += dy; clamp(); invalidate(); if (menu != null) menu.invalidateContentRect(); return true;
            }
            @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                scroller.fling((int) sx, (int) sy, (int) -vx, (int) -vy, 0, (int) maxX(), 0, (int) maxY());
                postInvalidateOnAnimation(); return true;
            }
            @Override public boolean onSingleTapUp(MotionEvent e) { tap(e.getX(), e.getY()); return true; }
            @Override public void onLongPress(MotionEvent e) {
                requestFocus();
                buzz(HapticFeedbackConstants.LONG_PRESS);
                closeMenu();
                dragging = picking = true;
                moved = false;
                downX = e.getX(); downY = e.getY();
                grabX = grabY = 0;
                selectWord(downX, downY);
            }
        });
        zoom = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            private float fx, fy;      // where the fingers' middle was

            @Override public boolean onScaleBegin(ScaleGestureDetector d) {
                fx = d.getFocusX();
                fy = d.getFocusY();
                return true;
            }

            @Override public boolean onScale(ScaleGestureDetector d) {
                analyze();
                // The text under the fingers stays under them, also when they move. The gutter is
                // not part of the text's own coordinates: it has its own width at each size.
                float x = sx + fx - gutter(), y = sy + fy, old = size;
                size = Math.max(8 * dp, Math.min(40 * dp, size * d.getScaleFactor()));
                p.setTextSize(size);
                float k = size / old;
                widest *= k;           // no need to measure the whole file for every step
                fx = d.getFocusX();
                fy = d.getFocusY();
                sx = x * k - (fx - gutter());
                sy = y * k - fy;
                clamp(); invalidate(); return true;
            }
        });
        zoom.setQuickScaleEnabled(false);
    }

    private void setSize(float s) { size = s; p.setTextSize(s); dirty = true; }
    private float lh() { return size * 1.45f; }
    private float gutter() { return p.measureText("0") * (String.valueOf(lines.size()).length() + 2); }

    /** x offset of every char boundary; tabs jump to the next multiple of 4 columns. */
    private float[] xs(String s) {
        float cw = p.measureText("M");
        float[] x = new float[s.length() + 1];
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            float w = cw;
            if (ch == '\t') w = (((int) (x[i] / cw + 0.01f)) / 4 + 1) * 4 * cw - x[i];
            else if (Character.isHighSurrogate(ch) && i + 1 < s.length()) w = p.measureText(s, i, i + 2);
            else if (Character.isLowSurrogate(ch)) w = 0;
            else if (ch > 127) w = p.measureText(s, i, i + 1);
            x[i + 1] = x[i] + w;
        }
        return x;
    }

    private void analyze() {
        if (!dirty) return;
        states = new int[lines.size()];
        widest = 0;
        int st = 0;
        for (int i = 0; i < lines.size(); i++) {
            String s = lines.get(i);
            states[i] = st;
            st = Highlighter.scan(s, lang, st, new int[s.length()]);
            float[] x = xs(s);
            widest = Math.max(widest, x[s.length()]);
        }
        dirty = false;
    }

    private float maxX() { analyze(); return Math.max(0, gutter() + widest - getWidth() / 2f); }
    private float maxY() { return Math.max(0, lines.size() * lh() + 20 * dp - getHeight()); }
    private void clamp() { sx = Math.max(0, Math.min(sx, maxX())); sy = Math.max(0, Math.min(sy, maxY())); }

    @Override protected void onDraw(Canvas g) {
        analyze();
        g.drawColor(Theme.BG);
        float lh = lh(), gw = gutter(), cw = p.measureText("M"), base = (lh - p.ascent() - p.descent()) / 2;
        int first = (int) (sy / lh), last = Math.min(lines.size() - 1, (int) ((sy + getHeight()) / lh));
        p.setColor(Theme.LINE);
        g.drawRect(0, row * lh - sy, getWidth(), (row + 1) * lh - sy, p);
        if (hasSel()) {
            int[] q = range();
            p.setColor(Theme.SELECT);
            for (int i = Math.max(first, q[0]); i <= Math.min(last, q[2]); i++) {
                float[] x = xs(lines.get(i));
                float a = i == q[0] ? x[q[1]] : 0, b = i == q[2] ? x[q[3]] : x[x.length - 1] + cw / 2;
                g.drawRect(gw - sx + a, i * lh - sy, gw - sx + b, (i + 1) * lh - sy, p);
            }
        }
        g.save();
        g.clipRect(gw, 0, getWidth(), getHeight());
        if (pair != null) { mark(g, pair[0], pair[1], gw, lh); mark(g, pair[2], pair[3], gw, lh); }
        for (int i = first; i <= last; i++) {
            String s = lines.get(i);
            int[] c = new int[s.length()];
            Highlighter.scan(s, lang, states[i], c);
            float[] x = xs(s);
            float left = gw - sx, y = i * lh - sy;
            p.setColor(Theme.DOT);
            for (int k = 0; k < s.length() && (s.charAt(k) == ' ' || s.charAt(k) == '\t'); k++)
                if (s.charAt(k) == ' ') g.drawCircle(left + x[k] + cw / 2, y + lh / 2, size * 0.07f, p);
            for (int a = 0, b; a < s.length(); a = b) {
                b = a + 1;
                if (s.charAt(a) == '\t') continue;
                while (b < s.length() && c[b] == c[a] && s.charAt(b) != '\t' && s.charAt(b - 1) < 128 && s.charAt(b) < 128) b++;
                if (Character.isHighSurrogate(s.charAt(a)) && b < s.length()) b++;
                if (left + x[b] < 0 || left + x[a] > getWidth()) continue;
                p.setColor(c[a]);
                g.drawText(s, a, b, left + x[a], y + base, p);
            }
            if (i == row && !(dragging && moved && !picking) && !hasSel()) {
                p.setColor(Theme.CURSOR);
                g.drawRect(left + x[col], y + 2, left + x[col] + 2 * dp, y + lh - 2, p);
                p.setColor(Theme.STATUS);
                g.drawCircle(left + x[col] + dp, y + lh + 6 * dp, 7 * dp, p);
            }
        }
        if (hasSel()) {
            p.setColor(Theme.STATUS);
            int[] q = range();
            for (int i = 0; i < 4; i += 2)
                g.drawCircle(gw - sx + xs(lines.get(q[i]))[q[i + 1]], (q[i] + 1) * lh - sy + 6 * dp, 8 * dp, p);
        }
        if (dragging && moved && !picking) {
            int[] t = target(dragX, dragY);       // faint mark: where it will land
            float x = gw - sx + xs(lines.get(t[0]))[t[1]], y = t[0] * lh - sy;
            p.setColor(Theme.GHOST);
            g.drawRect(x, y + 2, x + 2 * dp, y + lh - 2, p);
            p.setColor(Theme.CURSOR);             // the cursor itself follows the finger
            g.drawRect(dragX - dp, dragY - lh / 2, dragX + dp, dragY + lh / 2, p);
            p.setColor(Theme.STATUS);
            g.drawCircle(dragX, dragY + lh / 2 + 6 * dp, 7 * dp, p);
        }
        drawHints(g, gw, lh, base);
        g.restore();
        if (pair != null && pair[2] > pair[0]) {
            float lx = gw - cw / 2, a = pair[0] * lh - sy + lh / 2, z = pair[2] * lh - sy + lh / 2;
            p.setColor(Theme.SCOPE);
            p.setStrokeWidth(1.5f * dp);
            g.drawLine(lx, a, lx, z, p);
            g.drawLine(lx, a, gw, a, p);
            g.drawLine(lx, z, gw, z, p);
        }
        p.setColor(Theme.GUTTER_BG);
        g.drawRect(0, 0, gw - cw / 2, getHeight(), p);
        for (int i = first; i <= last; i++) {
            p.setColor(marks.indexOfKey(i) >= 0 ? (marks.get(i) ? 0xFFFF6B6B : 0xFFFFC107)
                    : i == row ? Theme.GUTTER_ACTIVE : Theme.GUTTER);
            String num = String.valueOf(i + 1);
            g.drawText(num, gw - cw - p.measureText(num), i * lh - sy + base, p);
            if (marks.indexOfKey(i) >= 0)          // a short slim line at the left edge
                g.drawRect(0, i * lh - sy + lh / 2 - dp, cw * 0.8f, i * lh - sy + lh / 2 + dp, p);
        }
        drawScrollbars(g, gw);
    }

    /** Draws the vertical scrollbar on the right and the horizontal scrollbar at the bottom. */
    private void drawScrollbars(Canvas g, float gw) {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float mx = maxX(), my = maxY();
        boolean hasV = my > 0f, hasH = mx > 0f;
        if (!hasV && !hasH) return;

        float bar = 3.5f * dp, margin = 2f * dp, corner = bar / 2f;
        float reserve = bar + margin * 3f;

        if (hasV) {
            float top = margin;
            float bottom = h - (hasH ? reserve : margin);
            float trackH = Math.max(0f, bottom - top);
            float contentH = lines.size() * lh() + 20f * dp;
            float thumbH = Math.max(24f * dp, Math.min(trackH, trackH * (h / Math.max(1f, contentH))));
            float ratio = Math.max(0f, Math.min(1f, sy / my));
            float thumbTop = top + (trackH - thumbH) * ratio;
            float right = w - margin, left = right - bar;
            p.setColor(0x18FFFFFF);
            g.drawRoundRect(left, top, right, bottom, corner, corner, p);
            p.setColor(0x70FFFFFF);
            g.drawRoundRect(left, thumbTop, right, thumbTop + thumbH, corner, corner, p);
        }

        if (hasH) {
            float left = gw + margin;
            float right = w - (hasV ? reserve : margin);
            float trackW = Math.max(0f, right - left);
            float viewW = Math.max(1f, w - gw);
            float contentW = mx + viewW;
            float thumbW = Math.max(24f * dp, Math.min(trackW, trackW * (viewW / Math.max(1f, contentW))));
            float ratio = Math.max(0f, Math.min(1f, sx / mx));
            float thumbLeft = left + (trackW - thumbW) * ratio;
            float bottom = h - margin, top = bottom - bar;
            p.setColor(0x18FFFFFF);
            g.drawRoundRect(left, top, right, bottom, corner, corner, p);
            p.setColor(0x70FFFFFF);
            g.drawRoundRect(thumbLeft, top, thumbLeft + thumbW, bottom, corner, corner, p);
        }
    }

    /** @param found line numbers from 0 and whether each is an error */
    public void setMarks(android.util.SparseBooleanArray found) {
        marks.clear();
        for (int i = 0; i < found.size(); i++) marks.put(found.keyAt(i), found.valueAt(i));
        invalidate();
    }

    public int line() { return row; }

    /** True while the cursor's line is being written and is not finished yet. */
    public boolean typing() {
        String s = lines.get(row).trim();
        return typed && !s.isEmpty() && !s.endsWith(";") && !s.endsWith("{") && !s.endsWith("}");
    }

    /** Puts the cursor on a line (from 0) and scrolls to it, also before the first layout. */
    public void goTo(int line, int column) {
        if (getWidth() == 0) { post(() -> goTo(line, column)); return; }
        row = Math.max(0, Math.min(lines.size() - 1, line));
        col = Math.max(0, Math.min(lines.get(row).length(), column));
        sel = false;
        composing = 0;
        analyze();
        sy = Math.max(0, row * lh() - getHeight() / 3f);
        reveal();
        typed = false; notifyChanged();
    }

    @Override public void computeScroll() {
        if (scroller.computeScrollOffset()) { sx = scroller.getCurrX(); sy = scroller.getCurrY(); postInvalidateOnAnimation(); }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        // From the second finger until all are lifted it is a zoom and nothing else: a finger left
        // behind must not scroll, fling or tap.
        if (action == MotionEvent.ACTION_DOWN) pinching = false;
        if (action == MotionEvent.ACTION_POINTER_DOWN && !pinching) {
            pinching = true;
            scroller.forceFinished(true);
            removeCallbacks(hold);
            dragging = picking = onPopup = popupDragging = onGhost = false;
            MotionEvent cancel = MotionEvent.obtain(e);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            gestures.onTouchEvent(cancel);
            cancel.recycle();
        }
        if (pinching) {
            zoom.onTouchEvent(e);
            invalidate();
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN) {
            onPopup = !items.isEmpty() && popup.contains(e.getX(), e.getY());
            if (onPopup) {
                scroller.forceFinished(true);
                popupDragging = false;
                popupDownY = popupLastY = e.getY();
            }
        }
        if (action == MotionEvent.ACTION_DOWN) {
            onGhost = !onPopup && (ghost() != null || activeFix() != null) && ghostArea.contains(e.getX(), e.getY());
        }
        if (onGhost) {
            String added = ghost();
            QuickFixEngine.Fix fix = activeFix();
            if (action == MotionEvent.ACTION_UP && ghostArea.contains(e.getX(), e.getY())) {
                if (added != null) {
                    buzz(HapticFeedbackConstants.KEYBOARD_TAP);
                    acceptGhost(added);
                } else if (fix != null) {
                    buzz(HapticFeedbackConstants.KEYBOARD_TAP);
                    applyFix(fix);
                }
            }
            return true;
        }
        if (onPopup) {
            if (action == MotionEvent.ACTION_MOVE) {
                float dy = e.getY() - popupLastY;
                popupLastY = e.getY();
                if (!popupDragging && Math.abs(e.getY() - popupDownY) > touchSlop) {
                    popupDragging = true;
                }
                if (popupDragging && popupRowH > 0) {
                    float maxScroll = Math.max(0, items.size() * popupRowH - popup.height());
                    popupScroll = Math.max(0, Math.min(maxScroll, popupScroll - dy));
                    invalidate();
                }
            } else if (action == MotionEvent.ACTION_UP) {
                if (!popupDragging && popup.contains(e.getX(), e.getY()) && popupRowH > 0) {
                    int i = (int) ((e.getY() - popup.top + popupScroll) / popupRowH);
                    if (i >= 0 && i < items.size()) {
                        buzz(HapticFeedbackConstants.KEYBOARD_TAP);
                        accept(items.get(i));
                    }
                }
                onPopup = false;
                popupDragging = false;
            } else if (action == MotionEvent.ACTION_CANCEL) {
                onPopup = false;
                popupDragging = false;
            }
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN && (grabHandle(e.getX(), e.getY()) || !hasSel() && onCursor(e.getX(), e.getY()))) {
            scroller.forceFinished(true);
            closeMenu();
            dragging = true;
            moved = false;
            downX = e.getX(); downY = e.getY();
            grabX = gutter() - sx + xs(lines.get(row))[col] - downX;
            grabY = row * lh() - sy + lh() / 2 - downY;
            if (!picking) postDelayed(hold, ViewConfiguration.getLongPressTimeout());
            return true;
        }
        if (dragging) {
            if (action == MotionEvent.ACTION_MOVE) {
                if (!moved && Math.hypot(e.getX() - downX, e.getY() - downY) > 6 * dp) {
                    moved = true;
                    removeCallbacks(hold);
                }
                if (!moved) return true;
                float tx = e.getX() + grabX, ty = e.getY() + grabY;
                if (picking) {                      // extend the selection, scrolling at the edges
                    if (ty > getHeight() - lh()) sy += lh() / 2;
                    if (ty < lh()) sy -= lh() / 2;
                    if (tx > getWidth() - 24 * dp) sx += 12 * dp;
                    if (tx < gutter() + 24 * dp) sx -= 12 * dp;
                    clamp();
                    int[] t = target(tx, ty);
                    row = t[0]; col = t[1];
                    typed = false; notifyChanged();
                } else {
                    dragX = Math.max(gutter(), Math.min(getWidth() - 1, tx));
                    dragY = Math.max(0, Math.min(getHeight() - 1, ty));
                    invalidate();
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                removeCallbacks(hold);
                dragging = false;
                boolean up = action == MotionEvent.ACTION_UP, tapped = up && !moved && !picking;
                if (moved && !picking) {
                    int[] t = target(dragX, dragY);
                    row = t[0]; col = t[1]; composing = 0; sel = false;
                    typed = false; notifyChanged();
                }
                requestFocus();
                InputMethodManager im = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
                im.restartInput(this);
                if (tapped) {
                    im.showSoftInput(this, 0);
                    if (e.getEventTime() - lastTap < 400) selectWord(downX + grabX, downY + grabY);   // double tap
                    lastTap = e.getEventTime();
                    showMenu();
                }
                if (picking) { picking = false; if (up) showMenu(); }
                invalidate();
            }
            return true;
        }
        zoom.onTouchEvent(e);        // it has to see the first finger go down
        gestures.onTouchEvent(e);
        return true;
    }

    private void tap(float tx, float ty) {
        requestFocus();
        sel = false;
        closeMenu();
        lastTap = android.os.SystemClock.uptimeMillis();
        row = Math.max(0, Math.min(lines.size() - 1, (int) ((ty + sy) / lh())));
        String s = lines.get(row);
        float[] x = xs(s);
        float target = tx + sx - gutter();
        col = 0;
        while (col < s.length() && (x[col] + x[col + 1]) / 2 < target) col++;
        InputMethodManager im = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        composing = 0;
        im.restartInput(this);
        im.showSoftInput(this, 0);
        typed = false; notifyChanged();
    }

    private void notifyChanged() {
        items.clear();
        popupScroll = 0;
        hint = null;
        findPair();
        // A guess stays while what is typed still agrees with it; otherwise a new one is made
        // after an adaptive pause tuned to typing cadence and trigger context.
        removeCallbacks(guess);
        String head = lines.get(row).substring(0, Math.min(col, lines.get(row).length()));
        if (hasSel()) suggestions.cancel();
        else suggestions.moved(above(row), head);     // a request that may still fit keeps running
        if (pendingFixRow != row || hasSel()) {
            pendingFix = null;
            pendingFixRow = -1;
        }
        if (ghost() == null) {
            if (ghostLine != null) suggestions.dismissed();
            ghostLine = null;
            String prevLine = row > 0 ? lines.get(row - 1) : "";
            postDelayed(guess, suggestions.delay(settings.ghostDelay(), head, prevLine));
        }
        updateImeSelection();
        if (listener != null) listener.onChanged();
        invalidate();
    }

    /** Keeps IME selection state in sync so Gboard spacebar cursor scrubbing works. */
    private void updateImeSelection() {
        InputMethodManager im = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im == null || !im.isActive(this)) return;
        int selStart, selEnd;
        if (hasSel()) {
            int[] q = range();
            selStart = rowColToOffset(q[0], q[1]);
            selEnd = rowColToOffset(q[2], q[3]);
        } else {
            selStart = selEnd = cursorOffset();
        }
        int compStart = composing > 0 ? Math.max(0, selEnd - composing) : -1;
        int compEnd = composing > 0 ? selEnd : -1;
        im.updateSelection(this, selStart, selEnd, compStart, compEnd);
    }

    /** Bracket left of the cursor wins, otherwise the one on its right. */
    private void findPair() {
        pair = null;
        if (hasSel()) return;
        for (int k = col - 1; k <= col && pair == null; k++) {
            int[] m = ConnectorEngine.partner(lines, lang, row, k);
            if (m == null) continue;
            boolean forward = m[0] > row || m[0] == row && m[1] > k;
            pair = forward ? new int[]{row, k, m[0], m[1]} : new int[]{m[0], m[1], row, k};
        }
    }

    private void mark(Canvas g, int r, int c, float gw, float lh) {
        float[] x = xs(lines.get(r));
        float left = gw - sx + x[c], right = gw - sx + x[c + 1], top = r * lh - sy;
        p.setColor(Theme.MATCH);
        g.drawRect(left, top + 2, right, top + lh - 2, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp);
        p.setColor(Theme.MATCH_BORDER);
        g.drawRect(left, top + 2, right, top + lh - 2, p);
        p.setStyle(Paint.Style.FILL);
    }

    private boolean onCursor(float tx, float ty) {
        float x = gutter() - sx + xs(lines.get(row))[col], top = row * lh() - sy;
        return x >= gutter() && Math.abs(tx - x) < 22 * dp && ty > top - 6 * dp && ty < top + lh() + 28 * dp;
    }

    /** Nearest {row, col} to a screen point. */
    private int[] target(float tx, float ty) {
        float lh = lh();
        int r = Math.max(0, Math.min(lines.size() - 1, (int) ((ty + sy) / lh)));
        String s = lines.get(r);
        float[] x = xs(s);
        float target = tx + sx - gutter();
        int c = 0;
        while (c < s.length() && (x[c] + x[c + 1]) / 2 < target) c++;
        return new int[]{r, c};
    }

    private void reveal() {
        if (getWidth() == 0) return;
        float lh = lh(), x = xs(lines.get(row))[col], view = getWidth() - gutter() - 24 * dp;
        if (row * lh < sy) sy = row * lh;
        if ((row + 1) * lh > sy + getHeight()) sy = (row + 1) * lh - getHeight();
        if (x < sx) sx = x;
        if (x > sx + view) sx = x - view;
        analyze(); clamp();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { if (!dragging) reveal(); }

    private void save() {
        typed = true;
        if (undo.size() >= 100) undo.removeFirst();
        undo.addLast(new Object[]{getText(), row, col});
        redo.clear();
    }

    private void edited() { dirty = true; modified = true; reveal(); notifyChanged(); }

    /** Replaces "before" chars left of the cursor with text (may contain newlines). */
    private void replace(int before, int after, String text) {
        save();
        closeMenu();
        if (hasSel()) {
            int[] q = range();
            String tail = lines.get(q[2]).substring(q[3]);
            lines.set(q[0], lines.get(q[0]).substring(0, q[1]) + tail);
            for (int i = q[2]; i > q[0]; i--) lines.remove(i);
            row = q[0];
            col = q[1];
            before = after = 0;
        }
        sel = false;
        String s = lines.get(row);
        int start = Math.max(0, col - before);
        String tail = s.substring(col + after);
        String[] parts = (s.substring(0, start) + text).split("\n", -1);
        lines.set(row, parts[0]);
        for (int i = 1; i < parts.length; i++) lines.add(++row, parts[i]);
        col = lines.get(row).length();
        lines.set(row, lines.get(row) + tail);
        edited();
    }

    /** Indexes every .java file below this folder for completion and hints. */
    public void setWorkDir(String path) { workDir = path; rescan(); }
    public String getWorkDir() { return workDir; }
    public void rescan() { if (workDir != null) index.scan(workDir); }
    public void setFile(String path) { file = path; }

    public void insert(String t) { type(t); suggest(); }

    /** What PixelX AI is told about this file. */
    public String aiFacts() { return index.aiFacts(lines, file); }

    /** The class a simple name most likely means, or null. */
    public String importFor(String name) { return index.importFor(name); }

    /** Adds import lines, as one step that undo takes back. */
    public void addImports(java.util.Collection<String> names) {
        save();
        for (String full : names) addImport(full);
        edited();
    }

    /** Names that could have been meant where the line at "at" has an unknown one. */
    public java.util.Set<String> similarNames(int at, String wrong) { return index.similar(lines, at, wrong, file); }

    public String lineText(int at) { return at >= 0 && at < lines.size() ? lines.get(at) : ""; }

    /** Puts other text on a line, as one step that undo takes back. */
    public void replaceLine(int at, String text) {
        if (at < 0 || at >= lines.size()) return;
        suggestions.cancel();
        sel = false;
        composing = 0;
        row = at;
        col = lines.get(at).length();
        replace(col, 0, text);
        invalidate();
    }

    /** Picks up changed settings. */
    public void applySettings() {
        setSize(settings.textSize() * dp);
        ghostLine = null;
        pendingFix = null;
        pendingFixRow = -1;
        items.clear();
        popupScroll = 0;
        hint = null;
        clamp();
        invalidate();
    }

    private void buzz(int kind) {
        if (settings.vibration()) performHapticFeedback(kind);
    }

    private QuickFixEngine.Fix activeFix() {
        if (pendingFix == null || pendingFixRow != row || row >= lines.size() || hasSel()) return null;
        String s = lines.get(row);
        if (pendingFix.startCol < 0 || pendingFix.endCol > s.length()) return null;
        return pendingFix;
    }

    private void applyFix(QuickFixEngine.Fix fix) {
        if (fix == null || row >= lines.size()) return;
        String s = lines.get(row);
        int start = Math.max(0, Math.min(s.length(), fix.startCol));
        int end = Math.max(start, Math.min(s.length(), fix.endCol));
        save();
        closeMenu();
        sel = false;
        composing = 0;
        lines.set(row, s.substring(0, start) + fix.replacement + s.substring(end));
        if (col >= end) {
            col += fix.replacement.length() - (end - start);
        } else if (col >= start) {
            col = start + fix.replacement.length();
        }
        col = Math.max(0, Math.min(lines.get(row).length(), col));
        pendingFix = null;
        pendingFixRow = -1;
        ghostLine = null;
        suggestions.accepted();
        edited();
        suggest();
    }

    private void guess() {
        ghostLine = null;
        ghostMore = "";
        pendingFix = null;
        pendingFixRow = -1;
        if (!settings.ghost() || lang != Highlighter.JAVA || file == null || !file.endsWith(".java")
                || hasSel() || ConnectorEngine.at(lines, row, col, lang).inText()) return;
        String line = lines.get(row);
        try {
            // Mid-line quick fixes (typos, duplicate ';', missing '()', missing ';') work anywhere on the line.
            if (settings.rules()) {
                QuickFixEngine.Fix fix = QuickFixEngine.findFix(line, col);
                if (fix != null) {
                    pendingFix = fix;
                    pendingFixRow = row;
                }
            }
            if (!closersOnly(line.substring(col))) {
                invalidate();
                return;
            }
            String head = line.substring(0, col);
            String before = head.trim();
            // Where the cursor was only placed, there is something to finish only on an unfinished line.
            if (!typed && (before.isEmpty() || before.endsWith(";") || before.endsWith("{") || before.endsWith("}"))) {
                invalidate();
                return;
            }
            if (before.isEmpty() && outsideClasses()) {
                invalidate();
                return;
            }
            String added = null;
            if (settings.rules()) {
                added = new LineCompleter(index.corpus(file), index.resources()).complete(lines, row, head);
                if (added != null) {
                    ghostLine = head + added;
                    ghostRow = row;
                }
            }
            // The model can add to what the rules found, or find something where they have nothing.
            if (settings.ai()) askModel(head, added);
        } catch (RuntimeException e) {          // a guess is never worth a crash
            android.util.Log.e("PixelX", "Could not complete the line", e);
        }
        invalidate();
    }

    /** True when no brace is open above the cursor's line, as after a file's last class. */
    private boolean outsideClasses() {
        int depth = 0, state = 0;
        for (int i = 0; i < row; i++) {
            ConnectorEngine.Lex lex = new ConnectorEngine.Lex(lines.get(i), state, lang);
            state = lex.state;
            for (char c : lex.code) depth += c == '{' ? 1 : c == '}' ? -1 : 0;
        }
        return depth <= 0;
    }

    private void askModel(String head, String byRules) {
        boolean blank = head.trim().isEmpty() && (row == 0 || lines.get(row - 1).trim().isEmpty());
        if (blank || !AiPlugin.installed(getContext())) return;
        String next = "";
        for (int i = row + 1; i < lines.size() && next.trim().isEmpty(); i++) next = lines.get(i);
        suggestions.suggest(index.aiFacts(lines, file), above(row), head, next, byRules, names(), this::showGuess);
    }

    /** The lines above one, each ending in a newline. */
    private String above(int at) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < at && i < lines.size(); i++) out.append(lines.get(i)).append('\n');
        return out.toString();
    }

    private SuggestionEngine.Names names() {
        return new SuggestionEngine.Names() {
            @Override public boolean missingResource(String type, String name) {
                java.util.Map<String, java.util.TreeSet<String>> all = index.resources();
                if (all.isEmpty()) return false;
                java.util.TreeSet<String> of = all.get(type);
                return of == null || !of.contains(name);
            }
            @Override public boolean missingMethod(String receiver, String method) {
                return index.lacksMethod(lines, file, receiver, method);
            }
        };
    }

    private void showGuess(String head, String added) {
        int at = row;
        // typing or moving since then means the answer is for another place
        if (at >= lines.size() || col != head.length() || hasSel() || !lines.get(at).startsWith(head)
                || !closersOnly(lines.get(at).substring(col))) return;
        int cut = added.indexOf('\n');
        ghostLine = head + (cut < 0 ? added : added.substring(0, cut));
        ghostMore = cut < 0 ? "" : newLines(added.substring(cut), at);
        ghostRow = at;
        if (!ghostMore.isEmpty()) items.clear();     // the list would cover the guess
        invalidate();
    }

    /** Stops the guess before a line the file already has next, and indents it like the file. */
    private String newLines(String more, int at) {
        String next = "";
        for (int i = at + 1; i < lines.size() && next.trim().isEmpty(); i++) next = lines.get(i);
        boolean tabs = ident.unit().equals("\t");
        StringBuilder out = new StringBuilder();
        String[] parts = more.substring(1).split("\n");
        for (String part : parts) {
            if (tabs) {
                int n = 0;
                while (part.startsWith("    ", n * 4)) n++;
                part = "\t\t\t\t\t\t\t\t\t\t\t\t".substring(0, Math.min(n, 12)) + part.substring(n * 4);
            }
            if (part.replaceAll("\\s+$", "").equals(next.replaceAll("\\s+$", ""))) break;
            out.append('\n').append(part);
        }
        return out.toString();
    }

    /** What may follow the cursor: brackets that were closed automatically. */
    private static boolean closersOnly(String s) {
        for (int i = 0; i < s.length(); i++) if (")]};\"' ".indexOf(s.charAt(i)) < 0) return false;
        return true;
    }

    /** What the guess would still add at the cursor, or null when it no longer applies. */
    private String ghost() {
        if (ghostLine == null || ghostRow != row || row >= lines.size() || hasSel()) return null;
        String s = lines.get(row);
        if (col > s.length() || col > ghostLine.length() || col == ghostLine.length() && ghostMore.isEmpty()
                || !ghostLine.startsWith(s.substring(0, col)) || !closersOnly(s.substring(col))) return null;
        return ghostLine.substring(col) + ghostMore;
    }

    private void acceptGhost(String added) {
        suggestions.accepted();
        String rest = lines.get(row).substring(col);
        // closers the guess brings itself are replaced, others stay behind it
        int replaced = !rest.isEmpty() && added.contains(rest.trim()) ? rest.length() : 0;
        ghostLine = null;
        replace(0, replaced, added);
        reveal();
        notifyChanged();
        suggest();
    }

    private void suggest() {
        items.clear();
        popupScroll = 0;
        hint = null;
        if (lang == Highlighter.JAVA && !hasSel() && !ConnectorEngine.at(lines, row, col, lang).inText()) {
            String head = lines.get(row).substring(0, col);
            if (settings.suggestionList()) items = index.complete(lines, row, head, file);
            if (settings.parameterHints()) hint = index.signature(lines, head, file);
        }
        invalidate();
    }

    private String prefix() {
        String s = lines.get(row);
        int a = col;
        while (a > 0 && wordChar(s.charAt(a - 1))) a--;
        return s.substring(a, col);
    }

    private void accept(ProjectIndex.Sym s) {
        boolean call = s.kind == 'm';
        replace(prefix().length(), 0, s.name + (call ? "()" : ""));
        if (call && !s.detail.endsWith("()")) col--;
        if (s.fqcn != null) addImport(s.fqcn);
        reveal();
        notifyChanged();
        suggest();
    }

    /** Adds "import x;" after the last import or the package line, unless it is not needed. */
    private void addImport(String full) {
        String pkg = full.substring(0, full.lastIndexOf('.'));
        if (pkg.equals("java.lang") || lines.get(row).trim().startsWith("import ")) return;
        int at = -1;
        for (int i = 0; i < lines.size(); i++) {
            String s = lines.get(i).trim();
            if (s.equals("import " + full + ";") || s.equals("import " + pkg + ".*;") || s.equals("package " + pkg + ";")) return;
            // another class already imported under this name: leave it alone
            if (s.startsWith("import ") && s.endsWith(full.substring(full.lastIndexOf('.')) + ";")) return;
            if (s.startsWith("import ") || s.startsWith("package ")) at = i;
        }
        lines.add(at + 1, "import " + full + ";");
        if (at < row) row++;
        dirty = true;           // same undo step as the completion that caused it
    }

    /** Ghost text, mid-line quick fix pill, parameter hint and the suggestion list. */
    private void drawHints(Canvas g, float gw, float lh, float base) {
        popup.setEmpty();
        float cx = gw - sx + xs(lines.get(row))[col], y = row * lh - sy;
        String added = ghost();
        QuickFixEngine.Fix fix = activeFix();
        ghostArea.setEmpty();
        if (added != null) {
            String rest = lines.get(row).substring(col);
            int cut = added.indexOf('\n');
            String first = cut < 0 ? added : added.substring(0, cut);
            String shown = rest.isEmpty() || added.contains(rest.trim()) ? first : first + rest;
            float end = cx + p.measureText(shown);
            if (!rest.isEmpty()) {          // hide the closers the guess is drawn over
                p.setColor(Theme.LINE);
                g.drawRect(cx + 2 * dp, y, Math.max(end, cx + p.measureText(rest)), y + lh, p);
            }
            p.setColor(Theme.GHOST);
            g.drawText(shown, cx + 3 * dp, y + base, p);
            ghostArea.set(cx + 14 * dp, y, Math.max(end, cx + 60 * dp), y + lh);
            if (cut >= 0) {                 // further lines, drawn over the code below
                String[] more = added.substring(cut + 1).split("\n");
                float bottom = y + lh * (more.length + 1), wide = 0;
                for (String line : more) wide = Math.max(wide, p.measureText(line.replace("\t", "    ")));
                p.setColor(Theme.LINE);
                g.drawRect(gw, y + lh, getWidth(), bottom, p);
                p.setColor(Theme.GHOST);
                for (int i = 0; i < more.length; i++) {
                    g.drawText(more[i].replace("\t", "    "), gw - sx, y + lh * (i + 1) + base, p);
                }
                ghostArea.union(gw - sx, y + lh, gw - sx + wide, bottom);
            }
        } else if (fix != null && items.isEmpty()) {
            float[] lineXs = xs(lines.get(row));
            float fx = gw - sx + lineXs[Math.min(fix.startCol, lineXs.length - 1)];
            float fxEnd = gw - sx + lineXs[Math.min(fix.endCol, lineXs.length - 1)];
            p.setColor(0x55FFC107);
            g.drawRect(fx, y + lh - 2.5f * dp, Math.max(fxEnd, fx + 8 * dp), y + lh, p);
            String label = "Fix: " + fix.label;
            float w = p.measureText(label) + 16 * dp;
            float left = Math.max(gw + 4 * dp, Math.min(fx, getWidth() - w - 4 * dp));
            float top = Math.max(0, y - lh - 2 * dp);
            if (hint != null) top = y + lh + 4 * dp;
            ghostArea.set(left, top, left + w, top + lh);
            p.setColor(0xE8332B14);
            g.drawRoundRect(ghostArea, 4 * dp, 4 * dp, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp);
            p.setColor(0xFFFFC107);
            g.drawRoundRect(ghostArea, 4 * dp, 4 * dp, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFFFE082);
            g.drawText(label, left + 8 * dp, top + base, p);
        } else if (settings.ghost() && !items.isEmpty() && col == lines.get(row).length()) {
            p.setColor(Theme.GHOST);
            g.drawText(items.get(0).name.substring(prefix().length()), cx + 3 * dp, y + base, p);
        }
        if (!items.isEmpty()) {
            float marginX = 8 * dp;
            float padX = 14 * dp;
            float rowH = Math.max(lh * 1.45f, 44 * dp);
            popupRowH = rowH;
            float rowBase = (rowH - p.ascent() - p.descent()) / 2;
            float totalH = items.size() * rowH;
            float maxPopupH = Math.max(rowH * 1.5f, rowH * 3.8f);
            float availBelow = getHeight() - (y + lh + 8 * dp);
            float availAbove = y - (hint == null ? 0 : lh) - 8 * dp;
            boolean below = availBelow >= Math.min(totalH, rowH * 2.5f) || availBelow >= availAbove;
            float maxH = Math.min(maxPopupH, Math.max(rowH, below ? availBelow : availAbove));
            float h = Math.min(totalH, maxH);
            float w = Math.max(0, getWidth() - gw - marginX * 2);
            float left = gw + marginX;
            float top = below ? y + lh + 6 * dp : Math.max(0, y - h - (hint == null ? 0 : lh) - 6 * dp);
            popup.set(left, top, left + w, top + h);
            float maxScroll = Math.max(0, totalH - h);
            popupScroll = Math.max(0, Math.min(popupScroll, maxScroll));

            float radius = 2 * dp;
            p.setColor(0xE0262626);
            g.drawRoundRect(popup, radius, radius, p);

            String pref = prefix();
            int firstRow = Math.max(0, (int) (popupScroll / rowH));
            int lastRow = Math.min(items.size() - 1, (int) ((popupScroll + h) / rowH));

            g.save();
            g.clipRect(popup);
            for (int i = firstRow; i <= lastRow; i++) {
                ProjectIndex.Sym s = items.get(i);
                float ry = top + i * rowH - popupScroll;
                if (i > 0) {
                    p.setColor(0xFF424242);
                    p.setStrokeWidth(Math.max(1f, 0.75f * dp));
                    g.drawLine(left, ry, left + w, ry, p);
                }
                String text = s.detail != null && !s.detail.isEmpty() ? s.detail : s.name;
                float textX = left + padX;
                float textY = ry + rowBase;
                int hlStart = -1;
                if (!pref.isEmpty()) {
                    if (text.startsWith(pref)) {
                        hlStart = 0;
                    } else {
                        int nameAt = text.indexOf(s.name);
                        if (nameAt >= 0 && s.name.startsWith(pref)) {
                            hlStart = nameAt;
                        } else {
                            hlStart = text.indexOf(pref);
                        }
                    }
                }
                if (hlStart >= 0) {
                    int hlEnd = Math.min(text.length(), hlStart + pref.length());
                    if (hlStart > 0) {
                        p.setColor(0xFFD0D0D0);
                        g.drawText(text, 0, hlStart, textX, textY, p);
                        textX += p.measureText(text, 0, hlStart);
                    }
                    p.setColor(Theme.STATUS);
                    g.drawText(text, hlStart, hlEnd, textX, textY, p);
                    textX += p.measureText(text, hlStart, hlEnd);
                    if (hlEnd < text.length()) {
                        p.setColor(0xFFD0D0D0);
                        g.drawText(text, hlEnd, text.length(), textX, textY, p);
                    }
                } else {
                    p.setColor(0xFFD0D0D0);
                    g.drawText(text, textX, textY, p);
                }
            }
            if (maxScroll > 0) {
                float thumbH = Math.max(20 * dp, h * (h / totalH));
                float thumbY = top + (h - thumbH) * (popupScroll / maxScroll);
                p.setColor(0x66FFFFFF);
                float barW = 3 * dp;
                g.drawRoundRect(left + w - barW - 2 * dp, thumbY + 2 * dp,
                        left + w - 2 * dp, thumbY + thumbH - 2 * dp, barW / 2, barW / 2, p);
            }
            g.restore();

            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp);
            p.setColor(0xFF4A4A4A);
            g.drawRoundRect(popup, radius, radius, p);
            p.setStyle(Paint.Style.FILL);
        }
        if (hint != null) {
            float w = p.measureText(hint) + 16 * dp, left = Math.max(gw, Math.min(cx, getWidth() - w)), top = Math.max(0, y - lh);
            p.setColor(Theme.BAR);
            g.drawRect(left, top, left + w, top + lh, p);
            p.setColor(Theme.TEXT);
            g.drawText(hint, left + 8 * dp, top + base, p);
        }
    }

    private void type(String t) {
        suggestions.edited(false);
        sel = hasSel();      // drop a collapsed selection before editing
        if (hasSel() || t.length() != 1) { replace(0, 0, t); return; }
        char c = t.charAt(0);
        if (c == '\n') { newLine(); return; }
        if (!settings.autoClose()) { replace(0, 0, t); return; }
        String s = lines.get(row), head = s.substring(0, col);
        boolean blank = head.trim().isEmpty();
        if (blank && c != ' ' && c != '\t') ident.observe(row, head);
        boolean block = c == '}' && lang != Highlighter.XML || c == ']' && lang == Highlighter.JSON;
        if (block && s.trim().isEmpty() && wrapEmptyBlock(c)) return;
        if (blank && lang != Highlighter.XML && ConnectorEngine.CLOSE.indexOf(c) >= 0) {
            // jump to an existing closer on the next line instead of duplicating it
            int n = row + 1;
            while (n < lines.size() && lines.get(n).trim().isEmpty()) n++;
            if (s.trim().isEmpty() && n < lines.size() && lines.get(n).trim().startsWith(t)) {
                ConnectorEngine.Action a = connector.type(lines, n, IdentEngine.lead(lines.get(n)).length(), lang, c);
                if (a.insert == null) {
                    save();
                    int gone = n - row;
                    for (int i = 0; i < gone; i++) lines.remove(row);
                    col = IdentEngine.lead(lines.get(row)).length() + 1;
                    edited();
                    return;
                }
            }
        }
        ConnectorEngine.Action a = connector.type(lines, row, col, lang, c);
        if (a.insert == null) { col++; reveal(); notifyChanged(); return; }
        if (blank && lang != Highlighter.XML && ConnectorEngine.CLOSE.indexOf(c) >= 0) {
            replace(col, 0, ident.closer(lines, row, col, lang) + t);
            return;
        }
        replace(0, 0, a.insert);
        if (a.back > 0) {
            col -= a.back;
            connector.remember(row, col, lines.get(row));
            reveal(); notifyChanged();
        }
    }

    private void newLine() {
        String s = lines.get(row), head = s.substring(0, col), tail = s.substring(col);
        String indent = ident.enter(lines, row, col, lang);
        int eat = tail.length() - tail.replaceFirst("^[ \t]+", "").length();
        String h = head.trim(), rest = tail.trim();
        char last = h.isEmpty() ? 0 : h.charAt(h.length() - 1);
        int kind = ConnectorEngine.OPEN.indexOf(last);
        boolean split = kind >= 0 && !rest.isEmpty() && rest.charAt(0) == ConnectorEngine.CLOSE.charAt(kind)
                || lang == Highlighter.XML && last == '>' && rest.startsWith("</");
        if (!split) { replace(0, eat, "\n" + indent); return; }
        replace(0, eat, "\n" + indent + "\n" + IdentEngine.lead(head));
        row--;
        col = indent.length();
        reveal(); notifyChanged();
    }

    private void backspace() { suggestions.edited(true); erase(); suggest(); }

    private void erase() {
        sel = hasSel();      // drop a collapsed selection before editing
        if (hasSel()) { replace(0, 0, ""); return; }
        String s = lines.get(row);
        int[] m = col > 0 ? ConnectorEngine.partner(lines, lang, row, col - 1) : null;
        if (connector.removesPair(lines, row, col, lang)) replace(1, 1, "");
        else if (m != null) removeBoth(m[0], m[1]);
        else if (col > 0 && s.substring(0, col).matches(" +")) {
            int step = Math.max(1, ident.unit().length());
            replace((col - 1) % step + 1, 0, "");
        } else if (col > 0) {
            replace(col > 1 && Character.isSurrogatePair(s.charAt(col - 2), s.charAt(col - 1)) ? 2 : 1, 0, "");
        } else if (row > 0) {
            save();
            lines.remove(row--);
            col = lines.get(row).length();
            lines.set(row, lines.get(row) + s);
            edited();
        }
    }

    /** Deletes the bracket left of the cursor and its partner as one undo step. */
    private void removeBoth(int r, int c) {
        save();
        int mine = col - 1;
        if (r == row) {
            StringBuilder b = new StringBuilder(lines.get(row));
            b.deleteCharAt(Math.max(c, mine));
            b.deleteCharAt(Math.min(c, mine));
            lines.set(row, b.toString());
            col = c < mine ? mine - 1 : mine;
        } else {
            int top = Math.min(r, row), bottom = Math.max(r, row);
            String first = lines.get(top).trim(), last = lines.get(bottom).trim();
            if (first.endsWith("{") && last.startsWith("}") || first.endsWith("[") && last.startsWith("]")) {
                // move the body by its real depth, so it lines up with the block even if the unit differs
                int base = IdentEngine.lead(lines.get(bottom)).length(), step = Integer.MAX_VALUE;
                for (int i = top + 1; i < bottom; i++)
                    if (!lines.get(i).trim().isEmpty()) step = Math.min(step, IdentEngine.lead(lines.get(i)).length() - base);
                for (int i = top + 1; step > 0 && i < bottom; i++)
                    if (!lines.get(i).trim().isEmpty()) lines.set(i, lines.get(i).substring(Math.min(step, IdentEngine.lead(lines.get(i)).length())));
            }
            String s = lines.get(row);
            lines.set(row, s.substring(0, mine) + s.substring(col));
            col = mine;
            String other = new StringBuilder(lines.get(r)).deleteCharAt(c).toString();
            if (other.trim().isEmpty() || lang == Highlighter.JSON && other.trim().equals(",")) {       // don't leave an empty line behind
                lines.remove(r);
                if (r < row) row--;
            } else lines.set(r, other.replaceFirst("[ \t]+$", ""));
        }
        edited();
    }

    /** A closer typed below an empty "{}" or "[]" moves that block's closer here and indents the lines between. */
    private boolean wrapEmptyBlock(char close) {
        char open = close == '}' ? '{' : '[';
        if (ConnectorEngine.balance(lines, lang, open) != 0) return false;
        analyze();
        String empty = "" + open + close;
        int depth = 0, lastContent = -1;
        for (int r = row - 1; r >= 0; r--) {
            String line = lines.get(r);
            String code = new String(new ConnectorEngine.Lex(line, states[r], lang).code);
            int at = code.lastIndexOf(empty);
            String suffix = at < 0 ? "" : code.substring(at + 2).trim();
            if (depth == 0 && at >= 0 && (suffix.isEmpty() || suffix.equals(",") || suffix.equals(";"))) {
                if (lastContent < 0) return false;
                save();
                if (lang == Highlighter.JSON) {      // the comma belongs after the block, only if a sibling follows
                    int n = row + 1;
                    while (n < lines.size() && lines.get(n).trim().isEmpty()) n++;
                    String next = n < lines.size() ? lines.get(n).trim() : "";
                    suffix = next.isEmpty() || next.startsWith("}") || next.startsWith("]") ? "" : ",";
                    lines.set(lastContent, lines.get(lastContent).replaceFirst(",\\s*$", ""));
                }
                lines.set(r, line.substring(0, at + 1));
                for (int i = r + 1; i < row; i++)
                    if (!lines.get(i).trim().isEmpty()) lines.set(i, ident.unit() + lines.get(i));
                lines.set(row, IdentEngine.lead(line) + close + suffix);
                col = IdentEngine.lead(line).length() + 1;
                edited();
                return true;
            }
            for (int k = code.length() - 1; k >= 0; k--) {
                if (ConnectorEngine.CLOSE.indexOf(code.charAt(k)) >= 0) depth++;
                else if (ConnectorEngine.OPEN.indexOf(code.charAt(k)) >= 0 && --depth < 0) return false;
            }
            if (lastContent < 0 && !line.trim().isEmpty()) lastContent = r;
        }
        return false;
    }

    public void selectAll() {
        sel = true;
        sr = sc = composing = 0;
        row = lines.size() - 1;
        col = lines.get(row).length();
        notifyChanged();
    }

    private boolean hasSel() { return sel && (sr != row || sc != col) && sr < lines.size() && sc <= lines.get(sr).length(); }

    /** {startRow, startCol, endRow, endCol} */
    private int[] range() {
        return sr < row || sr == row && sc < col ? new int[]{sr, sc, row, col} : new int[]{row, col, sr, sc};
    }

    private String selected() {
        int[] q = range();
        if (q[0] == q[2]) return lines.get(q[0]).substring(q[1], q[3]);
        StringBuilder b = new StringBuilder(lines.get(q[0]).substring(q[1]));
        for (int i = q[0] + 1; i < q[2]; i++) b.append('\n').append(lines.get(i));
        return b.append('\n').append(lines.get(q[2]), 0, q[3]).toString();
    }

    private static boolean wordChar(char c) { return Character.isLetterOrDigit(c) || c == '_' || c == '$'; }

    private void selectWord(float tx, float ty) {
        int[] t = target(tx, ty);
        String s = lines.get(t[0]);
        int a = t[1], b = t[1];
        while (a > 0 && wordChar(s.charAt(a - 1))) a--;
        while (b < s.length() && wordChar(s.charAt(b))) b++;
        if (a == b && b < s.length()) b = s.offsetByCodePoints(b, 1);
        row = sr = t[0];
        sc = a;
        col = b;
        sel = a != b;
        composing = 0;
        notifyChanged();
    }

    private void holdCursor() {
        if (!dragging || moved) return;
        buzz(HapticFeedbackConstants.LONG_PRESS);
        picking = true;
        selectWord(downX + grabX, downY + grabY);
        grabX = grabY = 0;
    }

    /** Starts dragging a selection handle: the grabbed end becomes (row, col). */
    private boolean grabHandle(float tx, float ty) {
        if (!hasSel()) return false;
        int[] q = range();
        for (int i = 2; i >= 0; i -= 2) {
            float x = gutter() - sx + xs(lines.get(q[i]))[q[i + 1]], y = (q[i] + 1) * lh() - sy + 6 * dp;
            if (Math.hypot(tx - x, ty - y) > 24 * dp) continue;
            sr = q[2 - i]; sc = q[3 - i];
            row = q[i]; col = q[i + 1];
            picking = true;
            return true;
        }
        return false;
    }

    private void closeMenu() { if (menu != null) menu.finish(); }

    /** The stock floating Cut / Copy / Paste / Select all toolbar. */
    private void showMenu() {
        closeMenu();
        menu = startActionMode(new ActionMode.Callback2() {
            @Override public boolean onCreateActionMode(ActionMode mode, Menu m) {
                if (hasSel()) {
                    m.add(0, android.R.id.cut, 0, android.R.string.cut);
                    m.add(0, android.R.id.copy, 1, android.R.string.copy);
                }
                if (clipboard().hasPrimaryClip()) m.add(0, android.R.id.paste, 2, android.R.string.paste);
                m.add(0, android.R.id.selectAll, 3, android.R.string.selectAll);
                return true;
            }
            @Override public boolean onPrepareActionMode(ActionMode mode, Menu m) { return false; }
            @Override public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
                int id = item.getItemId();
                command(id);
                mode.finish();
                if (id == android.R.id.selectAll) post(() -> showMenu());
                return true;
            }
            @Override public void onDestroyActionMode(ActionMode mode) { if (menu == mode) menu = null; }
            @Override public void onGetContentRect(ActionMode mode, View view, Rect out) {
                int[] q = hasSel() ? range() : new int[]{row, col, row, col};
                int top = (int) Math.max(0, Math.min(getHeight(), q[0] * lh() - sy));
                int bottom = (int) Math.max(top, Math.min(getHeight(), (q[2] + 1) * lh() - sy + 20 * dp));
                int x = (int) Math.max(0, Math.min(getWidth(), gutter() - sx + xs(lines.get(q[0]))[q[1]]));
                out.set(x, top, x + 1, bottom);
            }
        }, ActionMode.TYPE_FLOATING);
    }

    private android.content.ClipboardManager clipboard() {
        return (android.content.ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
    }

    /** Copies the selection, or the current line when nothing is selected. */
    public void copy() {
        String text = hasSel() ? selected() : lines.get(row) + "\n";
        clipboard().setPrimaryClip(android.content.ClipData.newPlainText("code", text));
    }

    public void cut() {
        copy();
        composing = 0;
        if (hasSel()) { replace(0, 0, ""); return; }
        save();
        lines.remove(row);
        if (lines.isEmpty()) lines.add("");
        row = Math.min(row, lines.size() - 1);
        col = 0;
        edited();
    }

    public void paste() {
        android.content.ClipData clip = clipboard().getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return;
        composing = 0;
        replace(0, 0, clip.getItemAt(0).coerceToText(getContext()).toString().replace("\r\n", "\n"));
    }

    private boolean command(int id) {
        if (id == android.R.id.selectAll) selectAll();
        else if (id == android.R.id.copy) copy();
        else if (id == android.R.id.cut) cut();
        else if (id == android.R.id.paste) paste();
        else return false;
        return true;
    }

    public void undo() { step(undo, redo); }

    public void redo() { step(redo, undo); }

    private void step(ArrayDeque<Object[]> from, ArrayDeque<Object[]> to) {
        Object[] u = from.pollLast();
        if (u == null) return;
        to.addLast(new Object[]{getText(), row, col});
        fill((String) u[0]);
        row = (Integer) u[1]; col = (Integer) u[2];
        composing = 0;
        edited();
        if (getText().equals(savedText)) { modified = false; notifyChanged(); }
    }

    /** The text as it is now is what the file holds. */
    public void markSaved() {
        savedText = getText();
        modified = false;
    }

    private void fill(String text) {
        sel = false;
        lines.clear();
        for (String s : text.split("\n", -1)) lines.add(s);
        dirty = true;
    }

    public void load(String text, int language) {
        lang = language;
        fill(text);
        ident.detect(lines);
        file = null;
        row = col = composing = 0; sx = sy = 0;
        markSaved();
        undo.clear();
        redo.clear();
        notifyChanged();
    }

    public String getText() { return String.join("\n", lines); }

    /** Character offset into {@link #getText()} for the given (row, col). */
    private int rowColToOffset(int r, int c) {
        int clampedRow = Math.max(0, Math.min(lines.size() - 1, r));
        int offset = Math.max(0, Math.min(lines.get(clampedRow).length(), c));
        for (int i = 0; i < clampedRow; i++) offset += lines.get(i).length() + 1;
        return offset;
    }

    /** Converts a character offset in {@link #getText()} into clamped {row, col}. */
    private int[] offsetToRowCol(int offset) {
        int left = Math.max(0, offset);
        for (int i = 0; i < lines.size(); i++) {
            int len = lines.get(i).length();
            if (left <= len) return new int[]{i, left};
            left -= len + 1;
        }
        int last = lines.size() - 1;
        return new int[]{last, lines.get(last).length()};
    }

    /** Cursor position as a character offset into {@link #getText()}. */
    public int cursorOffset() {
        return rowColToOffset(row, col);
    }

    /** Replaces the whole text (used by the formatter) as one undoable edit. */
    public void replaceAll(String text, int cursor) {
        save();
        closeMenu();
        fill(text);
        composing = 0;
        int[] rc = offsetToRowCol(cursor);
        row = rc[0];
        col = rc[1];
        edited();
    }
    public String position() { return "Ln " + (row + 1) + ", Col " + (col + 1) + "  " + ident.scope(lines, row, lang); }
    /** "line:column", both from 1. */
    public String lineColumn() { return (row + 1) + ":" + (col + 1); }
    public void indent() {
        String added = ghost();
        QuickFixEngine.Fix fix = activeFix();
        if (added != null) acceptGhost(added);
        else if (fix != null) applyFix(fix);
        else if (items.isEmpty()) insert(ident.unit());
        else accept(items.get(0));
    }

    @Override public boolean onKeyDown(int key, KeyEvent e) {
        composing = 0;
        if (e.isCtrlPressed()) {
            int id = key == KeyEvent.KEYCODE_A ? android.R.id.selectAll : key == KeyEvent.KEYCODE_C ? android.R.id.copy
                    : key == KeyEvent.KEYCODE_X ? android.R.id.cut : key == KeyEvent.KEYCODE_V ? android.R.id.paste : 0;
            if (command(id)) return true;
        }
        if (key >= KeyEvent.KEYCODE_DPAD_UP && key <= KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (!e.isShiftPressed()) sel = false;          // Shift + arrows selects
            else if (!sel) { sel = true; sr = row; sc = col; }
        }
        String s = lines.get(row);
        if (key == KeyEvent.KEYCODE_DEL) backspace();
        else if (key == KeyEvent.KEYCODE_ENTER) insert("\n");
        else if (key == KeyEvent.KEYCODE_TAB) { indent(); return true; }
        else if (key == KeyEvent.KEYCODE_DPAD_LEFT) { if (col > 0) col = s.offsetByCodePoints(col, -1); }
        else if (key == KeyEvent.KEYCODE_DPAD_RIGHT) { if (col < s.length()) col = s.offsetByCodePoints(col, 1); }
        else if (key == KeyEvent.KEYCODE_DPAD_UP) { row = Math.max(0, row - 1); col = Math.min(col, lines.get(row).length()); }
        else if (key == KeyEvent.KEYCODE_DPAD_DOWN) { row = Math.min(lines.size() - 1, row + 1); col = Math.min(col, lines.get(row).length()); }
        else if (e.getUnicodeChar() != 0 && !e.isCtrlPressed()) insert(new String(Character.toChars(e.getUnicodeChar())));
        else return super.onKeyDown(key, e);
        reveal(); notifyChanged();
        if (key == KeyEvent.KEYCODE_DEL || e.getUnicodeChar() != 0 && key != KeyEvent.KEYCODE_ENTER) suggest();
        return true;
    }

    @Override public boolean onCheckIsTextEditor() { return true; }

    @Override public InputConnection onCreateInputConnection(EditorInfo out) {
        out.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD;
        out.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN;
        if (hasSel()) {
            int[] q = range();
            out.initialSelStart = rowColToOffset(q[0], q[1]);
            out.initialSelEnd = rowColToOffset(q[2], q[3]);
        } else {
            out.initialSelStart = out.initialSelEnd = cursorOffset();
        }
        return new BaseInputConnection(this, false) {
            @Override public CharSequence getTextBeforeCursor(int n, int flags) {
                if (n <= 0) return "";
                String all = getText();
                int end = hasSel() ? Math.min(rowColToOffset(sr, sc), cursorOffset()) : cursorOffset();
                end = Math.max(0, Math.min(all.length(), end));
                return all.substring(Math.max(0, end - n), end);
            }
            @Override public CharSequence getTextAfterCursor(int n, int flags) {
                if (n <= 0) return "";
                String all = getText();
                int start = hasSel() ? Math.max(rowColToOffset(sr, sc), cursorOffset()) : cursorOffset();
                start = Math.max(0, Math.min(all.length(), start));
                return all.substring(start, Math.min(all.length(), start + n));
            }
            @Override public ExtractedText getExtractedText(ExtractedTextRequest req, int flags) {
                ExtractedText et = new ExtractedText();
                et.text = getText();
                et.startOffset = 0;
                et.partialStartOffset = -1;
                et.partialEndOffset = -1;
                if (hasSel()) {
                    int[] q = range();
                    et.selectionStart = rowColToOffset(q[0], q[1]);
                    et.selectionEnd = rowColToOffset(q[2], q[3]);
                } else {
                    et.selectionStart = et.selectionEnd = cursorOffset();
                }
                return et;
            }
            @Override public boolean setSelection(int start, int end) {
                int[] a = offsetToRowCol(start);
                int[] b = offsetToRowCol(end);
                sr = a[0];
                sc = a[1];
                row = b[0];
                col = b[1];
                sel = (start != end);
                composing = 0;
                typed = false;
                closeMenu();
                reveal();
                notifyChanged();
                return true;
            }
            @Override public boolean commitText(CharSequence t, int cursor) {
                if (composing > 0) replace(composing, 0, t.toString());
                else insert(t.toString());
                composing = 0; suggest(); return true;
            }
            @Override public boolean setComposingText(CharSequence t, int cursor) {
                replace(composing, 0, t.toString());
                composing = t.length(); suggest(); return true;
            }
            @Override public boolean performContextMenuAction(int id) { return command(id); }
            @Override public CharSequence getSelectedText(int flags) { return hasSel() ? selected() : null; }
            @Override public boolean finishComposingText() { composing = 0; return true; }
            @Override public boolean deleteSurroundingText(int before, int after) {
                for (int i = 0; i < before; i++) backspace();
                return true;
            }
        };
    }
}
