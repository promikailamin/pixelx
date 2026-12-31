package pro.pixelx.editor;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.OverScroller;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A build log shown like the code editor, but only to read: line numbers, colors, no wrapping,
 * panning with a finger and zooming with two. A long press copies a line.
 */
public final class LogView extends View {
    private static final int ERROR = 0xFFFF6B6B, WARNING = 0xFFFFC107, OK = 0xFF7CC36E,
            STEP = 0xFF4C8DFF, TIME = 0xFFB48EE0, PLACE = 0xFF6FB3D2;
    private static final int LIMIT = 5000, WIDEST_LINE = 4000;

    private static final Pattern FAILED = Pattern.compile(
            "(^|\\W)(ERROR|FATAL)(\\W|$)|\\berror:|^e: |Exception\\b|^\\s+at [\\w.$]+\\(|^Caused by|^BUILD (FAILED|CANCELLED)|\\bfailed\\b");
    private static final Pattern WARNED = Pattern.compile("(?i)\\bwarnings?\\b|^w: ");
    private static final Pattern GOOD = Pattern.compile("^(Done in|BUILD SUCCESS)|libraries ready\\.$");
    private static final Pattern TIMES = Pattern.compile("\\b\\d+(\\.\\d+)? ?(ms|seconds?|s|bytes|KB|MB)\\b");
    private static final Pattern PATHS = Pattern.compile("(/[\\w.\\-]+)+\\.(java|kt|kts|xml|c|cc|cpp|h|hpp|json|jar|aar|apk|so)\\b");
    private static final Pattern PLACES = Pattern.compile("\\(at line \\d+\\)|(?<=\\.\\w{1,4}):\\d+(:\\d+)?");
    private static final Pattern QUOTED = Pattern.compile("\"[^\"]*\"|'[^']*'");

    private static final class Line {
        final String text;
        final int[] colors;
        final boolean bold;

        Line(String text, int[] colors, boolean bold) {
            this.text = text;
            this.colors = colors;
            this.bold = bold;
        }
    }

    private final List<Line> lines = new ArrayList<>();
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final OverScroller scroller;
    private final GestureDetector gestures;
    private final ScaleGestureDetector zoom;
    private final float dp;
    private float size, sx, sy;
    private int longest;          // characters
    private int excerpt;          // lines of source an ECJ message is still going to quote
    private int verdict, pending; // the color of that message's text, and whether it comes next
    private boolean pinching, follow = true;

    public LogView(Context context, AttributeSet attrs) {
        super(context, attrs);
        dp = getResources().getDisplayMetrics().density;
        size = 11 * dp;
        p.setTypeface(Typeface.MONOSPACE);
        scroller = new OverScroller(context);
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) {
                scroller.forceFinished(true);
                return true;
            }

            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                sx += dx;
                sy += dy;
                clamp();
                follow = sy >= maxY() - lh();
                invalidate();
                return true;
            }

            @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                follow = false;
                scroller.fling((int) sx, (int) sy, (int) -vx, (int) -vy, 0, (int) maxX(), 0, (int) maxY());
                postInvalidateOnAnimation();
                return true;
            }

            @Override public void onLongPress(MotionEvent e) {
                int i = (int) ((e.getY() + sy) / lh());
                if (i < 0 || i >= lines.size()) return;
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                ((ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE))
                        .setPrimaryClip(ClipData.newPlainText("log line", lines.get(i).text));
            }
        });
        zoom = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            private float fx, fy;

            @Override public boolean onScaleBegin(ScaleGestureDetector d) {
                fx = d.getFocusX();
                fy = d.getFocusY();
                return true;
            }

            @Override public boolean onScale(ScaleGestureDetector d) {
                float x = sx + fx - gutter(), y = sy + fy, old = size;
                size = Math.max(7 * dp, Math.min(32 * dp, size * d.getScaleFactor()));
                float k = size / old;
                fx = d.getFocusX();
                fy = d.getFocusY();
                sx = x * k - (fx - gutter());
                sy = y * k - fy;
                clamp();
                follow = sy >= maxY() - lh();
                invalidate();
                return true;
            }
        });
        zoom.setQuickScaleEnabled(false);
    }

    public void clear() {
        lines.clear();
        longest = 0;
        excerpt = pending = 0;
        sx = sy = 0;
        follow = true;
        invalidate();
    }

    /** Adds a message, which may be several lines. */
    public void append(String message) {
        for (String text : message.split("\n", -1)) add(text.replace("\t", "    "));
        while (lines.size() > LIMIT) lines.remove(0);
        if (follow) sy = maxY();
        invalidate();
    }

    public String text() {
        StringBuilder out = new StringBuilder();
        for (Line line : lines) out.append(line.text).append('\n');
        return out.toString();
    }

    private void add(String text) {
        if (text.length() > WIDEST_LINE) text = text.substring(0, WIDEST_LINE) + " \u2026";
        int[] colors = new int[text.length()];
        boolean bold = false;
        if (excerpt > 0) {
            // the quoted source line, then the ^^^^ under it, then the message
            if (text.trim().startsWith("^")) {
                Arrays.fill(colors, verdict);
                excerpt = 0;
                pending = verdict;
            } else {
                Highlighter.scan(text, Highlighter.JAVA, 0, colors);
                excerpt--;
            }
        } else if (pending != 0 && !text.startsWith("----------")) {
            Arrays.fill(colors, pending);   // what the compiler says about the quoted line
            pending = 0;
        } else if (text.startsWith("== ")) {
            Arrays.fill(colors, STEP);
            bold = true;
        } else if (text.startsWith("----------") || text.startsWith("$ ") || text.startsWith("ecj ")
                || text.startsWith("kotlinc ")) {
            Arrays.fill(colors, Theme.COMMENT);
        } else {
            int base = Theme.TEXT;
            if (text.contains("WARNING in ")) base = WARNING;
            else if (FAILED.matcher(text).find()) base = ERROR;
            else if (WARNED.matcher(text).find()) base = WARNING;
            else if (GOOD.matcher(text).find()) base = OK;
            bold = text.startsWith("BUILD ") || text.startsWith("Done in");
            Arrays.fill(colors, base);
            paint(colors, QUOTED, text, Theme.STRING);
            paint(colors, PATHS, text, PLACE);
            paint(colors, PLACES, text, Theme.NUMBER);
            paint(colors, TIMES, text, TIME);
            if (text.contains("(at line ")) {
                excerpt = 2;
                verdict = base == WARNING ? WARNING : ERROR;
            }
        }
        lines.add(new Line(text, colors, bold));
        longest = Math.max(longest, text.length());
    }

    private static void paint(int[] colors, Pattern pattern, String text, int color) {
        for (Matcher m = pattern.matcher(text); m.find(); ) Arrays.fill(colors, m.start(), m.end(), color);
    }

    private float lh() { return size * 1.45f; }

    private float cw() {
        p.setTextSize(size);
        return p.measureText("M");
    }

    private float gutter() { return cw() * (String.valueOf(lines.size()).length() + 2); }

    private float maxX() { return Math.max(0, gutter() + longest * cw() - getWidth() * 0.75f); }

    private float maxY() { return Math.max(0, lines.size() * lh() - getHeight() + lh()); }

    private void clamp() {
        sx = Math.max(0, Math.min(sx, maxX()));
        sy = Math.max(0, Math.min(sy, maxY()));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldWidth, int oldHeight) {
        if (follow) sy = maxY();
    }

    @Override
    protected void onDraw(Canvas g) {
        g.drawColor(Theme.BG);
        float lh = lh(), cw = cw(), gw = gutter(), base = (lh - p.ascent() - p.descent()) / 2;
        int first = Math.max(0, (int) (sy / lh));
        int last = Math.min(lines.size() - 1, (int) ((sy + getHeight()) / lh));
        g.save();
        g.clipRect(gw, 0, getWidth(), getHeight());
        for (int i = first; i <= last; i++) {
            Line line = lines.get(i);
            p.setFakeBoldText(line.bold);
            float x = gw - sx, y = i * lh - sy + base;
            String s = line.text;
            for (int a = 0, b; a < s.length() && x < getWidth(); a = b) {
                b = a + 1;
                while (b < s.length() && line.colors[b] == line.colors[a]) b++;
                float width = p.measureText(s, a, b);
                if (x + width > 0) {
                    p.setColor(line.colors[a]);
                    g.drawText(s, a, b, x, y, p);
                }
                x += width;
            }
        }
        p.setFakeBoldText(false);
        g.restore();
        p.setColor(Theme.GUTTER_BG);
        g.drawRect(0, 0, gw - cw / 2, getHeight(), p);
        p.setColor(Theme.GUTTER);
        for (int i = first; i <= last; i++) {
            String number = String.valueOf(i + 1);
            g.drawText(number, gw - cw - p.measureText(number), i * lh - sy + base, p);
        }
    }

    @Override
    public void computeScroll() {
        if (!scroller.computeScrollOffset()) return;
        sx = scroller.getCurrX();
        sy = scroller.getCurrY();
        follow = sy >= maxY() - lh();
        postInvalidateOnAnimation();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        // From the second finger on it is a zoom only, until all fingers are up.
        if (action == MotionEvent.ACTION_DOWN) pinching = false;
        if (action == MotionEvent.ACTION_POINTER_DOWN && !pinching) {
            pinching = true;
            scroller.forceFinished(true);
            MotionEvent cancel = MotionEvent.obtain(e);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            gestures.onTouchEvent(cancel);
            cancel.recycle();
        }
        if (pinching) zoom.onTouchEvent(e);
        else gestures.onTouchEvent(e);
        return true;
    }
}
