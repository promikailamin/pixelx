package pro.pixelx.preview;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsoluteLayout;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.Button;
import android.widget.CalendarView;
import android.widget.CheckBox;
import android.widget.CheckedTextView;
import android.widget.Chronometer;
import android.widget.CompoundButton;
import android.widget.DatePicker;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageSwitcher;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.MultiAutoCompleteTextView;
import android.widget.NumberPicker;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.RatingBar;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.SearchView;
import android.widget.SeekBar;
import android.widget.Space;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextClock;
import android.widget.TextSwitcher;
import android.widget.TextView;
import android.widget.TimePicker;
import android.widget.ToggleButton;
import android.widget.Toolbar;
import android.widget.ViewFlipper;
import android.widget.ViewSwitcher;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Inflates a project's layout XML into live Android views using its own resources (drawables,
 * strings, plurals, arrays, colors, dimens, styles, menus, and included layouts). Supports standard
 * Android SDK widgets plus AndroidX and Material components without bundling those libraries inside
 * PixelX. Third-party and custom views render a distinct unknown-view placeholder.
 */
final class LayoutPreviewEngine {
    private static final String NS_ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String NS_APP = "http://schemas.android.com/apk/res-auto";
    private static final String NS_TOOLS = "http://schemas.android.com/tools";
    private static final int MAX_INCLUDE_DEPTH = 10;

    private final Context context;
    private final ProjectResources res;
    private final float density;
    private final Map<String, Integer> ids = new HashMap<>();

    /** Extra tags stored on views for Outline mode and CoordinatorLayout behaviors. */
    static final int TAG_LABEL = 0x7F0A0101;
    static final int TAG_SCROLLING = 0x7F0A0102;
    static final int TAG_ANCHOR = 0x7F0A0103;
    static final int TAG_ANCHOR_GRAVITY = 0x7F0A0104;
    static final int TAG_UNKNOWN = 0x7F0A0105;

    private static final class PendingConstraint {
        final View view;
        final String name;
        final Map<String, String> attrs;
        PendingConstraint(View view, String name, Map<String, String> attrs) {
            this.view = view;
            this.name = name;
            this.attrs = attrs;
        }
    }

    LayoutPreviewEngine(Context context, File project) {
        this.context = context;
        this.res = new ProjectResources(context, project);
        this.density = context.getResources().getDisplayMetrics().density;
    }

    ProjectResources projectResources() {
        return res;
    }

    int backgroundColor() {
        return res.windowBackgroundColor();
    }

    View inflate(File layoutFile) throws PreviewException {
        String xml;
        try {
            xml = new String(Files.readAllBytes(layoutFile.toPath()), StandardCharsets.UTF_8);
        } catch (Throwable e) {
            throw new PreviewException(layoutFile, -1, -1, "Unable to read layout file: " + e.getMessage(), null, e);
        }

        // Strict pre-validation pass so broken XML shows a dedicated error page instead of a glitched UI.
        validateXml(layoutFile, xml);

        FrameLayout root = new FrameLayout(context);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        try {
            XmlPullParser p = ProjectResources.newParser(xml);
            int ev = p.getEventType();
            while (ev != XmlPullParser.START_TAG && ev != XmlPullParser.END_DOCUMENT) ev = p.next();
            if (ev != XmlPullParser.START_TAG) {
                throw new PreviewException(layoutFile, 1, 1, "Layout XML has no root element.", xml, null);
            }
            parseNode(p, root, 0, null);
        } catch (PreviewException pe) {
            throw pe;
        } catch (XmlPullParserException xe) {
            throw new PreviewException(layoutFile, xe.getLineNumber(), xe.getColumnNumber(),
                    xe.getMessage(), xml, xe);
        } catch (Throwable e) {
            throw new PreviewException(layoutFile, -1, -1,
                    e.getClass().getSimpleName() + ": " + e.getMessage(), xml, e);
        }
        return root;
    }

    private void validateXml(File file, String xml) throws PreviewException {
        if (xml.trim().isEmpty()) {
            throw new PreviewException(file, 1, 1, "Layout XML file is empty.", xml, null);
        }
        try {
            XmlPullParser p = ProjectResources.newParser(xml);
            boolean sawRoot = false;
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) sawRoot = true;
                ev = p.next();
            }
            if (!sawRoot) {
                throw new PreviewException(file, 1, 1, "Layout XML contains no root tag.", xml, null);
            }
        } catch (PreviewException pe) {
            throw pe;
        } catch (XmlPullParserException xe) {
            throw new PreviewException(file, xe.getLineNumber(), xe.getColumnNumber(),
                    xe.getMessage(), xml, xe);
        } catch (Throwable e) {
            throw new PreviewException(file, -1, -1, e.getMessage(), xml, e);
        }
    }

    private int viewId(String raw) {
        if (raw == null || raw.isEmpty()) return View.NO_ID;
        String name = raw;
        if (name.startsWith("@+id/")) name = name.substring(5);
        else if (name.startsWith("@id/")) name = name.substring(4);
        else if (name.startsWith("@android:id/")) {
            int id = context.getResources().getIdentifier(name.substring(12), "id", "android");
            if (id != 0) return id;
        }
        Integer existing = ids.get(name);
        if (existing != null) return existing;
        int created = View.generateViewId();
        ids.put(name, created);
        return created;
    }

    private Map<String, String> collectAttrs(XmlPullParser p) {
        Map<String, String> raw = new HashMap<>();
        for (int i = 0; i < p.getAttributeCount(); i++) {
            String ns = p.getAttributeNamespace(i);
            String name = p.getAttributeName(i);
            String val = p.getAttributeValue(i);
            if (NS_ANDROID.equals(ns)) raw.put("android:" + name, val);
            else if (NS_APP.equals(ns)) raw.put("app:" + name, val);
            else if (NS_TOOLS.equals(ns)) raw.put("tools:" + name, val);
            else raw.put(name, val);
        }
        String styleRef = raw.get("style");
        if (styleRef != null && styleRef.startsWith("@style/")) {
            Map<String, String> out = new HashMap<>();
            mergeStyleChain(out, styleRef, 0);
            out.putAll(raw);
            return out;
        }
        return raw;
    }

    private void mergeStyleChain(Map<String, String> target, String styleRef, int depth) {
        if (styleRef == null || depth > 12) return;
        String name = styleRef.startsWith("@style/") ? styleRef.substring(7) : styleRef;
        ProjectResources.StyleDef def = res.styles.get(name);
        if (def == null) return;
        if (def.parent != null) mergeStyleChain(target, def.parent, depth + 1);
        for (Map.Entry<String, String> e : def.items.entrySet()) {
            target.put(e.getKey(), e.getValue());
        }
    }

    private void parseNode(XmlPullParser p, ViewGroup parent, int depth, List<PendingConstraint> constraints)
            throws Exception {
        String tag = p.getName();
        Map<String, String> attrs = collectAttrs(p);

        if ("merge".equals(tag)) {
            int startDepth = p.getDepth();
            int ev = p.next();
            while (!(ev == XmlPullParser.END_TAG && p.getDepth() == startDepth) && ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) parseNode(p, parent, depth, constraints);
                ev = p.next();
            }
            return;
        }

        if ("requestFocus".equals(tag) || "tag".equals(tag)) {
            skipToEnd(p);
            return;
        }

        if ("include".equals(tag)) {
            File target = res.layoutFile(attrs.get("layout"));
            skipToEnd(p);
            if (target != null && depth < MAX_INCLUDE_DEPTH) {
                try (FileInputStream in = new FileInputStream(target)) {
                    XmlPullParser cp = ProjectResources.newParser(in);
                    int ev = cp.getEventType();
                    while (ev != XmlPullParser.START_TAG && ev != XmlPullParser.END_DOCUMENT) ev = cp.next();
                    if (ev == XmlPullParser.START_TAG) {
                        int before = parent.getChildCount();
                        parseNode(cp, parent, depth + 1, constraints);
                        if (parent.getChildCount() > before) {
                            View included = parent.getChildAt(before);
                            String id = attrs.get("android:id");
                            if (id != null) included.setId(viewId(id));
                            applyLayoutOverrides(included, parent, attrs);
                            if (constraints != null && hasConstraintAttrs(attrs)) {
                                constraints.add(new PendingConstraint(included, "include", attrs));
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            } else {
                // Missing included layout: show subtle placeholder.
                View missing = createUnknownPlaceholder("include", attrs.get("layout"), "Missing layout");
                missing.setLayoutParams(makeLayoutParams(parent, attrs));
                parent.addView(missing);
            }
            return;
        }

        // Handle TabItem inside TabLayout directly so tabs show real titles & icons.
        if (isTabItem(tag) && parent.getTag(TAG_LABEL) != null && "TabLayout".equals(parent.getTag(TAG_LABEL))) {
            skipToEnd(p);
            addTabItem(parent, attrs);
            return;
        }

        View view = createView(tag, attrs);
        view.setTag(TAG_LABEL, shortLabel(tag));
        String id = attrs.get("android:id");
        if (id != null) view.setId(viewId(id));

        ViewGroup.LayoutParams lp = makeLayoutParams(parent, attrs);
        applyViewAttributes(view, tag, attrs);
        view.setLayoutParams(lp);
        if (constraints != null) constraints.add(new PendingConstraint(view, tag, attrs));

        String behavior = attrs.get("app:layout_behavior");
        if (behavior != null && behavior.contains("scrolling")) {
            view.setTag(TAG_SCROLLING, Boolean.TRUE);
        }
        String anchor = attrs.get("app:layout_anchor");
        if (anchor != null) {
            view.setTag(TAG_ANCHOR, viewId(anchor));
            view.setTag(TAG_ANCHOR_GRAVITY, parseGravity(attrs.get("app:layout_anchorGravity")));
        }

        boolean isConstraint = isConstraintLayout(tag);
        boolean isCoordinator = isCoordinatorLayout(tag);
        boolean isDrawer = isDrawerLayout(tag);
        boolean isTextInputLayout = isTextInputLayout(tag);
        List<PendingConstraint> childConstraints = isConstraint ? new ArrayList<>() : null;

        int startDepth = p.getDepth();
        int ev = p.next();
        while (!(ev == XmlPullParser.END_TAG && p.getDepth() == startDepth) && ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                if (view instanceof ViewGroup) {
                    if (isDrawer && hasDrawerGravity(p)) {
                        skipToEnd(p); // keep drawer closed in preview so main content is visible
                    } else {
                        parseNode(p, (ViewGroup) view, depth + 1, childConstraints);
                    }
                } else {
                    skipToEnd(p);
                }
            }
            ev = p.next();
        }

        if (isConstraint && view instanceof RelativeLayout && childConstraints != null) {
            applyConstraints((RelativeLayout) view, childConstraints);
        }
        if (isCoordinator && view instanceof FrameLayout) {
            applyCoordinatorBehavior((FrameLayout) view);
        }
        if (isTextInputLayout && view instanceof LinearLayout) {
            decorateTextInputLayout((LinearLayout) view, attrs);
        }
        if (isRecyclerView(tag) && view instanceof LinearLayout) {
            populateRecyclerPreview((LinearLayout) view, attrs, depth);
        }
        if (isTabLayout(tag) && view instanceof LinearLayout && ((LinearLayout) view).getChildCount() == 0) {
            // Default sample tabs when no TabItem children are declared.
            addTabCell((LinearLayout) view, "Tab 1", null, true);
            addTabCell((LinearLayout) view, "Tab 2", null, false);
            addTabCell((LinearLayout) view, "Tab 3", null, false);
        }

        if (parent instanceof ScrollView && parent.getChildCount() >= 1) return;
        if (parent instanceof HorizontalScrollView && parent.getChildCount() >= 1) return;
        parent.addView(view);
    }

    private static boolean hasConstraintAttrs(Map<String, String> a) {
        for (String k : a.keySet()) {
            if (k.startsWith("app:layout_constraint")) return true;
        }
        return false;
    }

    private boolean hasDrawerGravity(XmlPullParser p) {
        String g = p.getAttributeValue(NS_ANDROID, "layout_gravity");
        return g != null && (g.contains("start") || g.contains("end") || g.contains("left") || g.contains("right"));
    }

    private void addTabItem(ViewGroup tabBar, Map<String, String> attrs) {
        String text = res.resolveString(attrs.get("android:text"));
        Drawable icon = res.resolveDrawable(attrs.get("android:icon"));
        addTabCell((LinearLayout) tabBar, text != null && !text.isEmpty() ? text : "Tab",
                icon, tabBar.getChildCount() == 0);
    }

    private void addTabCell(LinearLayout tabBar, String title, Drawable icon, boolean active) {
        LinearLayout cell = new LinearLayout(context);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        cell.setMinimumHeight(dp(48));
        cell.setPadding(dp(12), dp(6), dp(12), dp(6));
        int fg = active ? res.onPrimaryColor() : applyAlpha(res.onPrimaryColor(), 0.72f);
        if (icon != null) {
            ImageView iv = new ImageView(context);
            icon.setTint(fg);
            iv.setImageDrawable(icon);
            cell.addView(iv, new LinearLayout.LayoutParams(dp(20), dp(20)));
        }
        TextView tv = new TextView(context);
        tv.setText(title);
        tv.setTextSize(12);
        tv.setAllCaps(true);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(fg);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        cell.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (active) {
            View indicator = new View(context);
            indicator.setBackgroundColor(res.onPrimaryColor());
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(2));
            ilp.topMargin = dp(4);
            cell.addView(indicator, ilp);
        }
        tabBar.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
    }

    private void decorateTextInputLayout(LinearLayout til, Map<String, String> attrs) {
        String hint = res.resolveString(attrs.get("android:hint"));
        String helper = res.resolveString(attrs.get("app:helperText"));
        String error = res.resolveString(attrs.get("app:error"));
        if (til.getChildCount() > 0 && til.getChildAt(0) instanceof EditText && hint != null) {
            EditText et = (EditText) til.getChildAt(0);
            if (et.getHint() == null || et.getHint().length() == 0) et.setHint(hint);
        }
        if (error != null && !error.isEmpty()) {
            TextView ev = new TextView(context);
            ev.setText(error);
            ev.setTextColor(res.errorColor());
            ev.setTextSize(11);
            ev.setPadding(dp(12), dp(2), dp(12), 0);
            til.addView(ev);
        } else if (helper != null && !helper.isEmpty()) {
            TextView hv = new TextView(context);
            hv.setText(helper);
            hv.setTextColor(res.textSecondaryColor());
            hv.setTextSize(11);
            hv.setPadding(dp(12), dp(2), dp(12), 0);
            til.addView(hv);
        }
        if (til.getBackground() == null) {
            GradientDrawable stroke = new GradientDrawable();
            stroke.setCornerRadius(dp(6));
            stroke.setStroke(dp(1), res.darkTheme ? 0xFF666666 : 0xFFB0B0B0);
            stroke.setColor(0x00000000);
            til.setBackground(stroke);
            til.setPadding(dp(8), dp(4), dp(8), dp(4));
        }
    }

    private void populateRecyclerPreview(LinearLayout list, Map<String, String> attrs, int depth) {
        String lm = attrs.get("app:layoutManager");
        if (lm != null && lm.contains("GridLayoutManager")) {
            list.setOrientation(LinearLayout.VERTICAL);
        }
        String itemRef = attrs.get("tools:listitem");
        File itemFile = res.layoutFile(itemRef);
        int count = 3;
        String countAttr = attrs.get("tools:itemCount");
        if (countAttr != null) {
            try { count = Math.max(1, Math.min(8, Integer.parseInt(countAttr.trim()))); } catch (NumberFormatException ignored) {}
        }
        if (itemFile != null && depth < MAX_INCLUDE_DEPTH) {
            for (int i = 0; i < count; i++) {
                try (FileInputStream in = new FileInputStream(itemFile)) {
                    XmlPullParser cp = ProjectResources.newParser(in);
                    int ev = cp.getEventType();
                    while (ev != XmlPullParser.START_TAG && ev != XmlPullParser.END_DOCUMENT) ev = cp.next();
                    if (ev == XmlPullParser.START_TAG) parseNode(cp, list, depth + 1, null);
                } catch (Throwable ignored) {}
            }
        } else if (list.getChildCount() == 0) {
            // Subtle placeholder rows when no tools:listitem is provided.
            for (int i = 0; i < count; i++) {
                LinearLayout row = new LinearLayout(context);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(12), dp(10), dp(12), dp(10));
                TextView tv = new TextView(context);
                tv.setText("Item " + i);
                tv.setTextColor(res.textSecondaryColor());
                tv.setTextSize(13);
                row.addView(tv);
                list.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        }
    }

    private void applyCoordinatorBehavior(FrameLayout coordinator) {
        int appBarHeight = 0;
        for (int i = 0; i < coordinator.getChildCount(); i++) {
            View c = coordinator.getChildAt(i);
            Object lbl = c.getTag(TAG_LABEL);
            if ("AppBarLayout".equals(lbl) || "Toolbar".equals(lbl) || "MaterialToolbar".equals(lbl)) {
                c.measure(
                        View.MeasureSpec.makeMeasureSpec(context.getResources().getDisplayMetrics().widthPixels, View.MeasureSpec.AT_MOST),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                appBarHeight = Math.max(appBarHeight, c.getMeasuredHeight());
                if (appBarHeight == 0) appBarHeight = dp(56);
            }
        }
        if (appBarHeight > 0) {
            for (int i = 0; i < coordinator.getChildCount(); i++) {
                View c = coordinator.getChildAt(i);
                if (Boolean.TRUE.equals(c.getTag(TAG_SCROLLING))
                        && c.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) c.getLayoutParams();
                    lp.topMargin += appBarHeight;
                    c.setLayoutParams(lp);
                }
            }
        }
    }

    private void applyConstraints(RelativeLayout parent, List<PendingConstraint> items) {
        for (PendingConstraint pc : items) {
            View v = pc.view;
            if (!(v.getLayoutParams() instanceof RelativeLayout.LayoutParams)) continue;
            RelativeLayout.LayoutParams lp = (RelativeLayout.LayoutParams) v.getLayoutParams();
            Map<String, String> a = pc.attrs;

            String topToTop = a.get("app:layout_constraintTop_toTopOf");
            String topToBottom = a.get("app:layout_constraintTop_toBottomOf");
            String bottomToBottom = a.get("app:layout_constraintBottom_toBottomOf");
            String bottomToTop = a.get("app:layout_constraintBottom_toTopOf");

            String startToStart = firstNonNull(a.get("app:layout_constraintStart_toStartOf"), a.get("app:layout_constraintLeft_toLeftOf"));
            String startToEnd = firstNonNull(a.get("app:layout_constraintStart_toEndOf"), a.get("app:layout_constraintLeft_toRightOf"));
            String endToEnd = firstNonNull(a.get("app:layout_constraintEnd_toEndOf"), a.get("app:layout_constraintRight_toRightOf"));
            String endToStart = firstNonNull(a.get("app:layout_constraintEnd_toStartOf"), a.get("app:layout_constraintRight_toLeftOf"));

            boolean bothH = "parent".equals(startToStart) && "parent".equals(endToEnd);
            boolean bothV = "parent".equals(topToTop) && "parent".equals(bottomToBottom);

            if (bothH && bothV) {
                lp.addRule(RelativeLayout.CENTER_IN_PARENT);
            } else {
                if (bothH) lp.addRule(RelativeLayout.CENTER_HORIZONTAL);
                else {
                    if ("parent".equals(startToStart)) lp.addRule(RelativeLayout.ALIGN_PARENT_START);
                    else if (startToStart != null) lp.addRule(RelativeLayout.ALIGN_START, viewId(startToStart));
                    if ("parent".equals(endToEnd)) lp.addRule(RelativeLayout.ALIGN_PARENT_END);
                    else if (endToEnd != null) lp.addRule(RelativeLayout.ALIGN_END, viewId(endToEnd));
                    if (startToEnd != null && !"parent".equals(startToEnd)) lp.addRule(RelativeLayout.END_OF, viewId(startToEnd));
                    if (endToStart != null && !"parent".equals(endToStart)) lp.addRule(RelativeLayout.START_OF, viewId(endToStart));
                }
                if (bothV) lp.addRule(RelativeLayout.CENTER_VERTICAL);
                else {
                    if ("parent".equals(topToTop)) lp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
                    else if (topToTop != null) lp.addRule(RelativeLayout.ALIGN_TOP, viewId(topToTop));
                    if ("parent".equals(bottomToBottom)) lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
                    else if (bottomToBottom != null) lp.addRule(RelativeLayout.ALIGN_BOTTOM, viewId(bottomToBottom));
                    if (topToBottom != null && !"parent".equals(topToBottom)) lp.addRule(RelativeLayout.BELOW, viewId(topToBottom));
                    if (bottomToTop != null && !"parent".equals(bottomToTop)) lp.addRule(RelativeLayout.ABOVE, viewId(bottomToTop));
                }
            }
            if ("0dp".equals(a.get("android:layout_width")) && (bothH || (startToStart != null && endToEnd != null))) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            }
            if ("0dp".equals(a.get("android:layout_height")) && (bothV || (topToTop != null && bottomToBottom != null))) {
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            }

            // Apply horizontal/vertical bias when constrained to both sides.
            Float hBias = parseFloat(a.get("app:layout_constraintHorizontal_bias"));
            Float vBias = parseFloat(a.get("app:layout_constraintVertical_bias"));
            if (bothH && hBias != null && Math.abs(hBias - 0.5f) > 0.01f) {
                if (hBias <= 0.15f) {
                    lp.removeRule(RelativeLayout.CENTER_HORIZONTAL);
                    lp.addRule(RelativeLayout.ALIGN_PARENT_START);
                } else if (hBias >= 0.85f) {
                    lp.removeRule(RelativeLayout.CENTER_HORIZONTAL);
                    lp.addRule(RelativeLayout.ALIGN_PARENT_END);
                }
            }
            if (bothV && vBias != null && Math.abs(vBias - 0.5f) > 0.01f) {
                if (vBias <= 0.15f) {
                    lp.removeRule(RelativeLayout.CENTER_VERTICAL);
                    lp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
                } else if (vBias >= 0.85f) {
                    lp.removeRule(RelativeLayout.CENTER_VERTICAL);
                    lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
                }
            }
            v.setLayoutParams(lp);
        }
    }

    private View createView(String tag, Map<String, String> attrs) {
        String simple = shortLabel(tag);

        // AndroidX & Material components mapped to native SDK equivalents.
        if (isFab(tag)) return createFab(tag, attrs);
        if (isToolbar(tag)) return createToolbar(attrs);
        if (isBottomAppBar(tag)) return createBottomAppBar(attrs);
        if (tag.equals("com.google.android.material.appbar.AppBarLayout") || simple.equals("AppBarLayout")) {
            LinearLayout bar = new LinearLayout(context);
            bar.setOrientation(LinearLayout.VERTICAL);
            bar.setBackgroundColor(res.primaryColor());
            bar.setElevation(dp(4));
            return bar;
        }
        if (isCardView(tag)) return createCardView(attrs);
        if (isBottomNav(tag)) return createBottomNav(attrs);
        if (isNavigationRail(tag)) return createNavigationRail(attrs);
        if (isNavigationView(tag)) return createNavigationView(attrs);
        if (isTabLayout(tag)) return createTabLayout(attrs);
        if (isChipGroup(tag)) {
            LinearLayout g = new LinearLayout(context);
            g.setOrientation(LinearLayout.HORIZONTAL);
            return g;
        }
        if (isChip(tag)) return createChip(attrs);
        if (isToggleGroup(tag)) {
            LinearLayout g = new LinearLayout(context);
            g.setOrientation(LinearLayout.HORIZONTAL);
            g.setGravity(Gravity.CENTER_VERTICAL);
            return g;
        }
        if (isTextInputLayout(tag)) {
            LinearLayout til = new LinearLayout(context);
            til.setOrientation(LinearLayout.VERTICAL);
            return til;
        }
        if (isConstraintHelper(tag)) {
            View helper = new Space(context);
            helper.setVisibility(View.INVISIBLE);
            return helper;
        }
        if (isConstraintLayout(tag) || tag.equals("androidx.constraintlayout.motion.widget.MotionLayout")) {
            return new RelativeLayout(context);
        }
        if (isCoordinatorLayout(tag) || isCollapsingToolbar(tag) || isSwipeRefresh(tag)
                || isDrawerLayout(tag) || isViewPager(tag) || isSlidingPane(tag)
                || tag.equals("androidx.navigation.fragment.NavHostFragment")) {
            return new FrameLayout(context);
        }
        if (isNestedScrollView(tag)) return new ScrollView(context);
        if (isRecyclerView(tag)) {
            LinearLayout rv = new LinearLayout(context);
            rv.setOrientation("horizontal".equals(attrs.get("android:orientation"))
                    ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            return rv;
        }
        if (isFragment(tag)) {
            FrameLayout fc = new FrameLayout(context);
            GradientDrawable border = new GradientDrawable();
            border.setColor(res.darkTheme ? 0x164C8DFF : 0x104C8DFF);
            border.setStroke(dp(1), 0x664C8DFF, dp(4), dp(3));
            border.setCornerRadius(dp(6));
            fc.setBackground(border);
            TextView label = new TextView(context);
            String name = firstNonNull(attrs.get("android:name"), attrs.get("class"));
            label.setText(name != null ? "Fragment: " + shortLabel(name) : "Fragment");
            label.setTextColor(res.textSecondaryColor());
            label.setTextSize(12);
            label.setGravity(Gravity.CENTER);
            fc.addView(label, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            return fc;
        }
        if (isMaterialDivider(tag)) {
            View div = new View(context);
            Integer c = res.resolveColor(attrs.get("app:dividerColor"));
            div.setBackgroundColor(c != null ? c : (res.darkTheme ? 0xFF3A3A3A : 0xFFE0E0E0));
            div.setMinimumHeight(dp(1));
            return div;
        }
        if (isCircularProgressIndicator(tag)) {
            ProgressBar pb = new ProgressBar(context);
            Integer ic = res.resolveColor(attrs.get("app:indicatorColor"));
            if (ic != null) pb.setIndeterminateTintList(ColorStateList.valueOf(ic));
            return pb;
        }
        if (isLinearProgressIndicator(tag)) {
            ProgressBar pb = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
            pb.setProgress(55);
            Integer ic = res.resolveColor(attrs.get("app:indicatorColor"));
            if (ic != null) pb.setProgressTintList(ColorStateList.valueOf(ic));
            return pb;
        }
        if (isSlider(tag)) {
            SeekBar sb = new SeekBar(context);
            sb.setMax(100);
            sb.setProgress(50);
            Integer tc = res.resolveColor(attrs.get("app:thumbColor"));
            if (tc != null) sb.setThumbTintList(ColorStateList.valueOf(tc));
            Integer ac = res.resolveColor(attrs.get("app:trackColorActive"));
            if (ac != null) sb.setProgressTintList(ColorStateList.valueOf(ac));
            return sb;
        }
        if (isSearchBar(tag)) return createSearchBar(attrs);
        if (isMaterialButton(tag) || isAppCompatButton(tag)) return createMaterialButton(attrs);
        if (isAppCompatEditText(tag)) return new EditText(context);
        if (isAppCompatTextView(tag)) return new TextView(context);
        if (isAppCompatImageButton(tag)) return new ImageButton(context);
        if (isAppCompatImageView(tag) || isShapeableImageView(tag)) return new ImageView(context);
        if (isSwitchCompat(tag)) return new Switch(context);
        if (isAppCompatCheckBox(tag)) return new CheckBox(context);
        if (isAppCompatRadioButton(tag)) return new RadioButton(context);
        if (isAppCompatSpinner(tag)) return createSpinner(attrs);
        if (isAppCompatRatingBar(tag)) return new RatingBar(context);
        if (isAppCompatSeekBar(tag)) return new SeekBar(context);
        if (isAppCompatSearchView(tag)) return new SearchView(context);
        if (isAppCompatAutoComplete(tag)) return new AutoCompleteTextView(context);
        if (isAppCompatMultiAutoComplete(tag)) return new MultiAutoCompleteTextView(context);
        if (isAndroidXGridLayout(tag)) return new GridLayout(context);

        // Standard Android SDK views.
        switch (simple) {
            case "LinearLayout": return new LinearLayout(context);
            case "FrameLayout": return new FrameLayout(context);
            case "RelativeLayout": return new RelativeLayout(context);
            case "ScrollView": return new ScrollView(context);
            case "HorizontalScrollView": return new HorizontalScrollView(context);
            case "TableLayout": return new TableLayout(context);
            case "TableRow": return new TableRow(context);
            case "GridLayout": return new GridLayout(context);
            case "AbsoluteLayout": return new AbsoluteLayout(context);
            case "ViewFlipper": return new ViewFlipper(context);
            case "ViewSwitcher": return new ViewSwitcher(context);
            case "ImageSwitcher": return new ImageSwitcher(context);
            case "TextSwitcher": return new TextSwitcher(context);
            case "RadioGroup": return new RadioGroup(context);
            case "TextView": return new TextView(context);
            case "CheckedTextView": {
                CheckedTextView ctv = new CheckedTextView(context);
                ctv.setChecked(Boolean.TRUE.equals(res.resolveBool(attrs.get("android:checked"))));
                return ctv;
            }
            case "TextClock": return new TextClock(context);
            case "Chronometer": return new Chronometer(context);
            case "AnalogClock":
            case "DigitalClock":
                return createMediaPlaceholder(simple, "Clock Widget");
            case "Button": return new Button(context);
            case "ImageButton": return new ImageButton(context);
            case "ImageView": return new ImageView(context);
            case "EditText": return new EditText(context);
            case "AutoCompleteTextView": return new AutoCompleteTextView(context);
            case "MultiAutoCompleteTextView": return new MultiAutoCompleteTextView(context);
            case "CheckBox": return new CheckBox(context);
            case "RadioButton": return new RadioButton(context);
            case "Switch": return new Switch(context);
            case "ToggleButton": return new ToggleButton(context);
            case "ProgressBar": return createProgressBar(attrs);
            case "SeekBar": return new SeekBar(context);
            case "RatingBar": return new RatingBar(context);
            case "SearchView": return new SearchView(context);
            case "Spinner": return createSpinner(attrs);
            case "ListView":
            case "GridView":
            case "ExpandableListView":
                return createListPlaceholder(simple);
            case "NumberPicker": return new NumberPicker(context);
            case "DatePicker": return new DatePicker(context);
            case "TimePicker": return new TimePicker(context);
            case "CalendarView": return new CalendarView(context);
            case "WebView": return createMediaPlaceholder("WebView", "Web Content Viewport");
            case "SurfaceView": return createMediaPlaceholder("SurfaceView", "Surface Canvas");
            case "TextureView": return createMediaPlaceholder("TextureView", "Texture Viewport");
            case "VideoView": return createMediaPlaceholder("VideoView", "Video Player Viewport");
            case "ViewStub": {
                String layoutRef = attrs.get("android:layout");
                return createUnknownPlaceholder("ViewStub", layoutRef != null ? layoutRef : "Deferred layout", "ViewStub");
            }
            case "Space": return new Space(context);
            case "View": return new View(context);
            default:
                // Unknown custom view or third-party library widget.
                return createUnknownPlaceholder(tag, tag.contains(".") ? tag : null, "Custom / third-party view");
        }
    }

    private View createUnknownPlaceholder(String tag, String subtitle, String badge) {
        String simple = shortLabel(tag);
        LinearLayout box = new LinearLayout(context);
        box.setTag(TAG_UNKNOWN, Boolean.TRUE);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(12), dp(10), dp(12), dp(10));
        box.setMinimumHeight(dp(44));
        box.setMinimumWidth(dp(80));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(res.darkTheme ? 0x22FFB74D : 0x1AE65100);
        bg.setCornerRadius(dp(8));
        bg.setStroke(dp(1), res.darkTheme ? 0xAAFFB74D : 0xAAE65100, dp(5), dp(3));
        box.setBackground(bg);

        TextView badgeTv = new TextView(context);
        badgeTv.setText(badge.toUpperCase(Locale.ROOT));
        badgeTv.setTextSize(9);
        badgeTv.setTypeface(Typeface.DEFAULT_BOLD);
        badgeTv.setTextColor(res.darkTheme ? 0xFFFFCC80 : 0xFFBF360C);
        badgeTv.setLetterSpacing(0.06f);
        badgeTv.setGravity(Gravity.CENTER);
        box.addView(badgeTv);

        TextView titleTv = new TextView(context);
        titleTv.setText(simple);
        titleTv.setTextSize(12.5f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setTextColor(res.darkTheme ? 0xFFFFE0B2 : 0xFF3E2723);
        titleTv.setGravity(Gravity.CENTER);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        box.addView(titleTv);

        if (subtitle != null && !subtitle.equals(simple)) {
            TextView subTv = new TextView(context);
            subTv.setText(subtitle);
            subTv.setTextSize(10);
            subTv.setTextColor(res.textSecondaryColor());
            subTv.setGravity(Gravity.CENTER);
            subTv.setSingleLine(true);
            subTv.setEllipsize(TextUtils.TruncateAt.START);
            box.addView(subTv);
        }
        return box;
    }

    private View createMediaPlaceholder(String title, String subtitle) {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setMinimumHeight(dp(96));
        box.setPadding(dp(14), dp(14), dp(14), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(res.darkTheme ? 0xFF20222A : 0xFFEAECEF);
        bg.setCornerRadius(dp(8));
        bg.setStroke(dp(1), res.darkTheme ? 0xFF3A3F4D : 0xFFCFD4DC);
        box.setBackground(bg);

        TextView t = new TextView(context);
        t.setText(title);
        t.setTextSize(14);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(res.textPrimaryColor());
        t.setGravity(Gravity.CENTER);
        box.addView(t);

        TextView s = new TextView(context);
        s.setText(subtitle);
        s.setTextSize(11);
        s.setTextColor(res.textSecondaryColor());
        s.setGravity(Gravity.CENTER);
        box.addView(s);
        return box;
    }

    private View createListPlaceholder(String title) {
        LinearLayout list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < 4; i++) {
            TextView row = new TextView(context);
            row.setText(title + " item " + (i + 1));
            row.setTextSize(13);
            row.setTextColor(res.textSecondaryColor());
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            list.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            View div = new View(context);
            div.setBackgroundColor(res.darkTheme ? 0x22FFFFFF : 0x1A000000);
            list.addView(div, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        }
        return list;
    }

    private View createSpinner(Map<String, String> attrs) {
        Spinner sp = new Spinner(context);
        List<String> entries = res.resolveStringArray(attrs.get("android:entries"));
        if (entries != null && !entries.isEmpty()) {
            sp.setAdapter(new ArrayAdapter<>(context, android.R.layout.simple_spinner_item, entries));
        }
        return sp;
    }

    private View createCardView(Map<String, String> attrs) {
        FrameLayout card = new FrameLayout(context);
        GradientDrawable bg = new GradientDrawable();
        Integer cardBg = res.resolveColor(attrs.get("app:cardBackgroundColor"));
        bg.setColor(cardBg != null ? cardBg : res.surfaceColor());
        Float radius = res.resolveDimenPx(attrs.get("app:cardCornerRadius"));
        bg.setCornerRadius(radius != null ? radius : dp(8));
        Float strokeW = res.resolveDimenPx(attrs.get("app:strokeWidth"));
        Integer strokeC = res.resolveColor(attrs.get("app:strokeColor"));
        if (strokeW != null && strokeC != null) bg.setStroke(Math.round(strokeW), strokeC);
        card.setBackground(bg);
        Float elev = res.resolveDimenPx(attrs.get("app:cardElevation"));
        card.setElevation(elev != null ? elev : dp(2));
        Float cp = res.resolveDimenPx(attrs.get("app:contentPadding"));
        if (cp != null) {
            int p = Math.round(cp);
            card.setPadding(p, p, p, p);
        }
        return card;
    }

    private View createTabLayout(Map<String, String> attrs) {
        LinearLayout tabs = new LinearLayout(context);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setMinimumHeight(dp(48));
        Integer bg = res.resolveColor(firstNonNull(attrs.get("app:tabBackground"), attrs.get("android:background")));
        tabs.setBackgroundColor(bg != null ? bg : res.primaryColor());
        tabs.setGravity(Gravity.CENTER_VERTICAL);
        return tabs;
    }

    private View createChip(Map<String, String> attrs) {
        TextView chip = new TextView(context);
        GradientDrawable bg = new GradientDrawable();
        Integer tint = res.resolveColor(attrs.get("app:chipBackgroundColor"));
        bg.setColor(tint != null ? tint : (res.darkTheme ? 0xFF3A3A3A : 0xFFE8E8E8));
        Float cr = res.resolveDimenPx(attrs.get("app:chipCornerRadius"));
        bg.setCornerRadius(cr != null ? cr : dp(16));
        Float sw = res.resolveDimenPx(attrs.get("app:chipStrokeWidth"));
        Integer sc = res.resolveColor(attrs.get("app:chipStrokeColor"));
        if (sw != null && sc != null) bg.setStroke(Math.round(sw), sc);
        chip.setBackground(bg);
        chip.setPadding(dp(12), dp(6), dp(12), dp(6));
        chip.setGravity(Gravity.CENTER);
        Drawable icon = res.resolveDrawable(attrs.get("app:chipIcon"));
        if (icon != null) {
            chip.setCompoundDrawablesWithIntrinsicBounds(icon, null, null, null);
            chip.setCompoundDrawablePadding(dp(6));
        }
        return chip;
    }

    private View createSearchBar(Map<String, String> attrs) {
        LinearLayout bar = new LinearLayout(context);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setMinimumHeight(dp(48));
        bar.setPadding(dp(16), dp(8), dp(16), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(res.darkTheme ? 0xFF2B2B30 : 0xFFECEEF1);
        bg.setCornerRadius(dp(24));
        bar.setBackground(bg);
        TextView tv = new TextView(context);
        String hint = res.resolveString(firstNonNull(attrs.get("android:hint"), attrs.get("android:text")));
        tv.setText(hint != null && !hint.isEmpty() ? hint : "Search…");
        tv.setTextColor(res.textSecondaryColor());
        tv.setTextSize(14);
        bar.addView(tv);
        return bar;
    }

    private View createToolbar(Map<String, String> attrs) {
        Toolbar tb = new Toolbar(context);
        tb.setMinimumHeight(dp(56));
        Integer bg = res.resolveColor(attrs.get("android:background"));
        tb.setBackgroundColor(bg != null ? bg : res.primaryColor());
        String title = res.resolveString(firstNonNull(attrs.get("app:title"), attrs.get("android:title")));
        if (title != null && !title.isEmpty()) tb.setTitle(title);
        String subtitle = res.resolveString(firstNonNull(attrs.get("app:subtitle"), attrs.get("android:subtitle")));
        if (subtitle != null && !subtitle.isEmpty()) tb.setSubtitle(subtitle);
        Integer tc = res.resolveColor(firstNonNull(attrs.get("app:titleTextColor"), attrs.get("android:titleTextColor")));
        tb.setTitleTextColor(tc != null ? tc : res.onPrimaryColor());
        Integer sc = res.resolveColor(firstNonNull(attrs.get("app:subtitleTextColor"), attrs.get("android:subtitleTextColor")));
        if (sc != null) tb.setSubtitleTextColor(sc);
        Drawable nav = res.resolveDrawable(firstNonNull(attrs.get("app:navigationIcon"), attrs.get("android:navigationIcon")));
        if (nav != null) tb.setNavigationIcon(nav);
        String menuRef = attrs.get("app:menu");
        if (menuRef != null) {
            Menu menu = tb.getMenu();
            for (ProjectResources.MenuItemDef def : res.parseMenu(menuRef)) {
                MenuItem mi = menu.add(def.title != null ? def.title : "");
                Drawable icon = res.resolveDrawable(def.icon);
                if (icon != null) mi.setIcon(icon);
                mi.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
            }
        }
        return tb;
    }

    private View createBottomAppBar(Map<String, String> attrs) {
        View bar = createToolbar(attrs);
        bar.setElevation(dp(8));
        return bar;
    }

    private View createFab(String tag, Map<String, String> attrs) {
        boolean extended = tag.contains("ExtendedFloatingActionButton");
        Integer tint = res.resolveColor(firstNonNull(attrs.get("app:backgroundTint"), attrs.get("android:backgroundTint")));
        int bgColor = tint != null ? tint : res.accentColor();
        Integer iconTint = res.resolveColor(firstNonNull(attrs.get("app:tint"), attrs.get("android:tint")));
        Drawable src = res.resolveDrawable(firstNonNull(attrs.get("app:srcCompat"),
                firstNonNull(attrs.get("android:src"), attrs.get("app:icon"))));

        if (extended) {
            Button btn = new Button(context);
            btn.setAllCaps(false);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(bgColor);
            bg.setCornerRadius(dp(28));
            btn.setBackground(bg);
            btn.setElevation(dp(6));
            btn.setPadding(dp(18), dp(10), dp(18), dp(10));
            String text = res.resolveString(attrs.get("android:text"));
            btn.setText(text != null ? text : "");
            btn.setTextColor(ProjectResources.isLightColor(bgColor) ? 0xFF000000 : 0xFFFFFFFF);
            if (src != null) {
                if (iconTint != null) src.setTint(iconTint);
                btn.setCompoundDrawablesWithIntrinsicBounds(src, null, null, null);
                btn.setCompoundDrawablePadding(dp(8));
            }
            return btn;
        }

        ImageButton fab = new ImageButton(context);
        int size = "mini".equals(attrs.get("app:fabSize")) ? dp(40) : dp(56);
        fab.setMinimumWidth(size);
        fab.setMinimumHeight(size);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(bgColor);
        fab.setBackground(circle);
        fab.setElevation(dp(6));
        fab.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        fab.setPadding(dp(16), dp(16), dp(16), dp(16));
        if (src != null) {
            fab.setImageDrawable(src);
            if (iconTint != null) fab.setImageTintList(ColorStateList.valueOf(iconTint));
        }
        return fab;
    }

    private View createMaterialButton(Map<String, String> attrs) {
        Button btn = new Button(context);
        GradientDrawable bg = new GradientDrawable();
        Integer tint = res.resolveColor(firstNonNull(attrs.get("app:backgroundTint"), attrs.get("android:backgroundTint")));
        int bgCol = tint != null ? tint : res.primaryColor();
        bg.setColor(bgCol);
        Float cr = res.resolveDimenPx(attrs.get("app:cornerRadius"));
        bg.setCornerRadius(cr != null ? cr : dp(4));
        Float sw = res.resolveDimenPx(attrs.get("app:strokeWidth"));
        Integer sc = res.resolveColor(attrs.get("app:strokeColor"));
        if (sw != null && sc != null) bg.setStroke(Math.round(sw), sc);
        btn.setBackground(bg);
        btn.setTextColor(ProjectResources.isLightColor(bgCol) ? 0xFF000000 : 0xFFFFFFFF);
        btn.setPadding(dp(16), dp(8), dp(16), dp(8));
        Drawable icon = res.resolveDrawable(attrs.get("app:icon"));
        if (icon != null) {
            Integer it = res.resolveColor(attrs.get("app:iconTint"));
            if (it != null) icon.setTint(it);
            btn.setCompoundDrawablesWithIntrinsicBounds(icon, null, null, null);
            btn.setCompoundDrawablePadding(dp(8));
        }
        return btn;
    }

    private View createBottomNav(Map<String, String> attrs) {
        LinearLayout bar = new LinearLayout(context);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setMinimumHeight(dp(56));
        bar.setGravity(Gravity.CENTER_VERTICAL);
        Integer bg = res.resolveColor(attrs.get("android:background"));
        bar.setBackgroundColor(bg != null ? bg : res.surfaceColor());
        bar.setElevation(dp(8));
        List<ProjectResources.MenuItemDef> items = res.parseMenu(attrs.get("app:menu"));
        for (int i = 0; i < items.size(); i++) {
            ProjectResources.MenuItemDef def = items.get(i);
            LinearLayout cell = new LinearLayout(context);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER);
            int tint = i == 0 ? res.primaryColor() : res.textSecondaryColor();
            Drawable icon = res.resolveDrawable(def.icon);
            if (icon != null) {
                ImageView iv = new ImageView(context);
                icon.setTint(tint);
                iv.setImageDrawable(icon);
                cell.addView(iv, new LinearLayout.LayoutParams(dp(22), dp(22)));
            }
            if (def.title != null && !def.title.isEmpty()) {
                TextView tv = new TextView(context);
                tv.setText(def.title);
                tv.setTextSize(11);
                tv.setTextColor(tint);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                cell.addView(tv, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            bar.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }
        return bar;
    }

    private View createNavigationRail(Map<String, String> attrs) {
        LinearLayout rail = new LinearLayout(context);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setMinimumWidth(dp(72));
        rail.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        rail.setPadding(0, dp(12), 0, dp(12));
        Integer bg = res.resolveColor(attrs.get("android:background"));
        rail.setBackgroundColor(bg != null ? bg : res.surfaceColor());
        List<ProjectResources.MenuItemDef> items = res.parseMenu(attrs.get("app:menu"));
        for (int i = 0; i < items.size(); i++) {
            ProjectResources.MenuItemDef def = items.get(i);
            LinearLayout cell = new LinearLayout(context);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER);
            cell.setPadding(dp(4), dp(10), dp(4), dp(10));
            int tint = i == 0 ? res.primaryColor() : res.textSecondaryColor();
            Drawable icon = res.resolveDrawable(def.icon);
            if (icon != null) {
                ImageView iv = new ImageView(context);
                icon.setTint(tint);
                iv.setImageDrawable(icon);
                cell.addView(iv, new LinearLayout.LayoutParams(dp(22), dp(22)));
            }
            if (def.title != null && !def.title.isEmpty()) {
                TextView tv = new TextView(context);
                tv.setText(def.title);
                tv.setTextSize(10);
                tv.setTextColor(tint);
                tv.setSingleLine(true);
                cell.addView(tv);
            }
            rail.addView(cell, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return rail;
    }

    private View createNavigationView(Map<String, String> attrs) {
        LinearLayout nav = new LinearLayout(context);
        nav.setOrientation(LinearLayout.VERTICAL);
        nav.setBackgroundColor(res.surfaceColor());
        nav.setPadding(dp(12), dp(16), dp(12), dp(16));
        String headerRef = attrs.get("app:headerLayout");
        if (headerRef != null) {
            File hf = res.layoutFile(headerRef);
            if (hf != null && hf.isFile()) {
                try (FileInputStream in = new FileInputStream(hf)) {
                    XmlPullParser cp = ProjectResources.newParser(in);
                    int ev = cp.getEventType();
                    while (ev != XmlPullParser.START_TAG && ev != XmlPullParser.END_DOCUMENT) ev = cp.next();
                    if (ev == XmlPullParser.START_TAG) parseNode(cp, nav, 1, null);
                } catch (Throwable ignored) {}
            }
        }
        for (ProjectResources.MenuItemDef def : res.parseMenu(attrs.get("app:menu"))) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(8), dp(10), dp(8), dp(10));
            Drawable icon = res.resolveDrawable(def.icon);
            if (icon != null) {
                ImageView iv = new ImageView(context);
                icon.setTint(res.textSecondaryColor());
                iv.setImageDrawable(icon);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(20), dp(20));
                ilp.rightMargin = dp(16);
                row.addView(iv, ilp);
            }
            TextView tv = new TextView(context);
            tv.setText(def.title != null ? def.title : "");
            tv.setTextColor(res.textPrimaryColor());
            tv.setTextSize(14);
            row.addView(tv);
            nav.addView(row);
        }
        return nav;
    }

    private ProgressBar createProgressBar(Map<String, String> attrs) {
        String style = attrs.get("style");
        if (style != null && style.toLowerCase(Locale.ROOT).contains("horizontal")) {
            return new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        }
        return new ProgressBar(context);
    }

    private void applyViewAttributes(View v, String tag, Map<String, String> a) {
        String vis = firstNonNull(a.get("tools:visibility"), a.get("android:visibility"));
        if ("gone".equals(vis)) v.setVisibility(View.GONE);
        else if ("invisible".equals(vis)) v.setVisibility(View.INVISIBLE);

        String bgAttr = a.get("android:background");
        if (bgAttr != null) {
            Drawable bg = res.resolveDrawable(bgAttr);
            if (bg != null) v.setBackground(bg);
        }
        String bgTint = a.get("android:backgroundTint");
        if (bgTint != null) {
            ColorStateList csl = res.resolveColorStateList(bgTint);
            if (csl != null) v.setBackgroundTintList(csl);
        }

        int pl = v.getPaddingLeft(), pt = v.getPaddingTop(), pr = v.getPaddingRight(), pb = v.getPaddingBottom();
        Float pAll = res.resolveDimenPx(a.get("android:padding"));
        if (pAll != null) pl = pt = pr = pb = Math.round(pAll);
        Float pH = res.resolveDimenPx(a.get("android:paddingHorizontal"));
        if (pH != null) pl = pr = Math.round(pH);
        Float pV = res.resolveDimenPx(a.get("android:paddingVertical"));
        if (pV != null) pt = pb = Math.round(pV);
        Float pL = res.resolveDimenPx(firstNonNull(a.get("android:paddingStart"), a.get("android:paddingLeft")));
        if (pL != null) pl = Math.round(pL);
        Float pR = res.resolveDimenPx(firstNonNull(a.get("android:paddingEnd"), a.get("android:paddingRight")));
        if (pR != null) pr = Math.round(pR);
        Float pT = res.resolveDimenPx(a.get("android:paddingTop"));
        if (pT != null) pt = Math.round(pT);
        Float pB = res.resolveDimenPx(a.get("android:paddingBottom"));
        if (pB != null) pb = Math.round(pB);
        v.setPadding(pl, pt, pr, pb);

        Float alpha = parseFloat(a.get("android:alpha"));
        if (alpha != null) v.setAlpha(alpha);
        Float elev = res.resolveDimenPx(a.get("android:elevation"));
        if (elev != null) v.setElevation(elev);
        Float rot = parseFloat(a.get("android:rotation"));
        if (rot != null) v.setRotation(rot);
        Float sx = parseFloat(a.get("android:scaleX"));
        if (sx != null) v.setScaleX(sx);
        Float sy = parseFloat(a.get("android:scaleY"));
        if (sy != null) v.setScaleY(sy);
        Float minW = res.resolveDimenPx(a.get("android:minWidth"));
        if (minW != null) v.setMinimumWidth(Math.round(minW));
        Float minH = res.resolveDimenPx(a.get("android:minHeight"));
        if (minH != null) v.setMinimumHeight(Math.round(minH));

        if (v instanceof LinearLayout && !Boolean.TRUE.equals(v.getTag(TAG_UNKNOWN))) {
            LinearLayout ll = (LinearLayout) v;
            if (!isBottomNav(tag) && !isTabLayout(tag) && !isNavigationRail(tag)
                    && !isNavigationView(tag) && !isTextInputLayout(tag) && !isSearchBar(tag)) {
                ll.setOrientation("vertical".equals(a.get("android:orientation"))
                        ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            }
            Integer grav = parseGravity(a.get("android:gravity"));
            if (grav != null) ll.setGravity(grav);
            Float ws = parseFloat(a.get("android:weightSum"));
            if (ws != null) ll.setWeightSum(ws);
        } else if (v instanceof RelativeLayout) {
            Integer grav = parseGravity(a.get("android:gravity"));
            if (grav != null) ((RelativeLayout) v).setGravity(grav);
        } else if (v instanceof GridLayout) {
            Integer cols = res.resolveInt(firstNonNull(a.get("app:columnCount"), a.get("android:columnCount")));
            if (cols != null && cols > 0) ((GridLayout) v).setColumnCount(cols);
            Integer rows = res.resolveInt(firstNonNull(a.get("app:rowCount"), a.get("android:rowCount")));
            if (rows != null && rows > 0) ((GridLayout) v).setRowCount(rows);
        } else if (v instanceof ScrollView) {
            Boolean fill = res.resolveBool(a.get("android:fillViewport"));
            if (fill != null) ((ScrollView) v).setFillViewport(fill);
        } else if (v instanceof HorizontalScrollView) {
            Boolean fill = res.resolveBool(a.get("android:fillViewport"));
            if (fill != null) ((HorizontalScrollView) v).setFillViewport(fill);
        }

        if (v instanceof TextView) applyTextAttributes((TextView) v, a);
        if (v instanceof ImageView && !isFab(tag)) applyImageAttributes((ImageView) v, a);
        if (v instanceof CompoundButton) {
            Boolean checked = res.resolveBool(a.get("android:checked"));
            if (checked != null) ((CompoundButton) v).setChecked(checked);
        }
        if (v instanceof ProgressBar) {
            Integer max = res.resolveInt(a.get("android:max"));
            if (max != null) ((ProgressBar) v).setMax(max);
            Integer prog = res.resolveInt(a.get("android:progress"));
            if (prog != null) ((ProgressBar) v).setProgress(prog);
            Integer ptint = res.resolveColor(a.get("android:progressTint"));
            if (ptint != null) ((ProgressBar) v).setProgressTintList(ColorStateList.valueOf(ptint));
        }
        if (v instanceof SeekBar) {
            Integer max = res.resolveInt(a.get("android:max"));
            if (max != null) ((SeekBar) v).setMax(max);
            Integer prog = res.resolveInt(a.get("android:progress"));
            if (prog != null) ((SeekBar) v).setProgress(prog);
        }
        if (v instanceof RatingBar) {
            Integer stars = res.resolveInt(a.get("android:numStars"));
            if (stars != null && stars > 0) ((RatingBar) v).setNumStars(stars);
            Float rating = parseFloat(a.get("android:rating"));
            if (rating != null) ((RatingBar) v).setRating(rating);
            Float step = parseFloat(a.get("android:stepSize"));
            if (step != null && step > 0) ((RatingBar) v).setStepSize(step);
        }
    }

    private void applyTextAttributes(TextView tv, Map<String, String> a) {
        String text = firstNonNull(a.get("tools:text"), a.get("android:text"));
        if (text != null) tv.setText(res.resolveString(text));
        String hint = a.get("android:hint");
        if (hint != null) tv.setHint(res.resolveString(hint));
        ColorStateList tc = res.resolveColorStateList(a.get("android:textColor"));
        if (tc != null) tv.setTextColor(tc);
        else if (!(tv instanceof Button)) tv.setTextColor(res.textPrimaryColor());
        Integer hc = res.resolveColor(a.get("android:textColorHint"));
        if (hc != null) tv.setHintTextColor(hc);
        else tv.setHintTextColor(res.textSecondaryColor());
        Float sp = res.resolveTextSizeSp(a.get("android:textSize"));
        if (sp != null) tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        Integer grav = parseGravity(a.get("android:gravity"));
        if (grav != null) tv.setGravity(grav);
        Boolean caps = res.resolveBool(a.get("android:textAllCaps"));
        if (caps != null) tv.setAllCaps(caps);
        Boolean single = res.resolveBool(a.get("android:singleLine"));
        if (single != null) tv.setSingleLine(single);
        Integer maxLines = res.resolveInt(a.get("android:maxLines"));
        if (maxLines != null) tv.setMaxLines(maxLines);
        Integer minLines = res.resolveInt(a.get("android:minLines"));
        if (minLines != null) tv.setMinLines(minLines);
        String style = a.get("android:textStyle");
        String family = a.get("android:fontFamily");
        int tfStyle = Typeface.NORMAL;
        if (style != null) {
            if (style.contains("bold")) tfStyle |= Typeface.BOLD;
            if (style.contains("italic")) tfStyle |= Typeface.ITALIC;
        }
        if (family != null || tfStyle != Typeface.NORMAL) {
            Typeface base = family != null ? Typeface.create(family, tfStyle) : Typeface.defaultFromStyle(tfStyle);
            tv.setTypeface(base, tfStyle);
        }
        String ellip = a.get("android:ellipsize");
        if ("end".equals(ellip)) tv.setEllipsize(TextUtils.TruncateAt.END);
        else if ("start".equals(ellip)) tv.setEllipsize(TextUtils.TruncateAt.START);
        else if ("middle".equals(ellip)) tv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        Float ls = parseFloat(a.get("android:letterSpacing"));
        if (ls != null) tv.setLetterSpacing(ls);
        Float lse = res.resolveDimenPx(a.get("android:lineSpacingExtra"));
        Float lsm = parseFloat(a.get("android:lineSpacingMultiplier"));
        if (lse != null || lsm != null) tv.setLineSpacing(lse != null ? lse : 0f, lsm != null ? lsm : 1f);

        Drawable dl = res.resolveDrawable(firstNonNull(a.get("android:drawableStart"), a.get("android:drawableLeft")));
        Drawable dr = res.resolveDrawable(firstNonNull(a.get("android:drawableEnd"), a.get("android:drawableRight")));
        Drawable dt = res.resolveDrawable(a.get("android:drawableTop"));
        Drawable db = res.resolveDrawable(a.get("android:drawableBottom"));
        if (dl != null || dr != null || dt != null || db != null) {
            Integer dtint = res.resolveColor(firstNonNull(a.get("app:drawableTint"), a.get("android:drawableTint")));
            if (dtint != null) {
                if (dl != null) dl.setTint(dtint);
                if (dr != null) dr.setTint(dtint);
                if (dt != null) dt.setTint(dtint);
                if (db != null) db.setTint(dtint);
            }
            tv.setCompoundDrawablesRelativeWithIntrinsicBounds(dl, dt, dr, db);
            Float dpPad = res.resolveDimenPx(a.get("android:drawablePadding"));
            if (dpPad != null) tv.setCompoundDrawablePadding(Math.round(dpPad));
        }
    }

    private void applyImageAttributes(ImageView iv, Map<String, String> a) {
        String srcRef = firstNonNull(a.get("tools:src"),
                firstNonNull(a.get("app:srcCompat"), a.get("android:src")));
        Drawable d = res.resolveDrawable(srcRef);
        if (d != null) iv.setImageDrawable(d);
        ColorStateList tint = res.resolveColorStateList(firstNonNull(a.get("app:tint"), a.get("android:tint")));
        if (tint != null) iv.setImageTintList(tint);
        String st = a.get("android:scaleType");
        if (st != null) {
            switch (st) {
                case "centerCrop": iv.setScaleType(ImageView.ScaleType.CENTER_CROP); break;
                case "centerInside": iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE); break;
                case "fitCenter": iv.setScaleType(ImageView.ScaleType.FIT_CENTER); break;
                case "fitXY": iv.setScaleType(ImageView.ScaleType.FIT_XY); break;
                case "fitStart": iv.setScaleType(ImageView.ScaleType.FIT_START); break;
                case "fitEnd": iv.setScaleType(ImageView.ScaleType.FIT_END); break;
                case "center": iv.setScaleType(ImageView.ScaleType.CENTER); break;
                case "matrix": iv.setScaleType(ImageView.ScaleType.MATRIX); break;
            }
        }
        Boolean avb = res.resolveBool(a.get("android:adjustViewBounds"));
        if (avb != null) iv.setAdjustViewBounds(avb);
    }

    private void applyLayoutOverrides(View v, ViewGroup parent, Map<String, String> attrs) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp == null) lp = makeLayoutParams(parent, attrs);
        String w = attrs.get("android:layout_width");
        String h = attrs.get("android:layout_height");
        if (w != null) lp.width = parseSize(w);
        if (h != null) lp.height = parseSize(h);
        if (lp instanceof ViewGroup.MarginLayoutParams) applyMargins((ViewGroup.MarginLayoutParams) lp, attrs);
        v.setLayoutParams(lp);
    }

    private ViewGroup.LayoutParams makeLayoutParams(ViewGroup parent, Map<String, String> a) {
        int w = parseSize(a.get("android:layout_width"));
        int h = parseSize(a.get("android:layout_height"));
        ViewGroup.LayoutParams lp;
        if (parent instanceof LinearLayout) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
            Float weight = parseFloat(a.get("android:layout_weight"));
            if (weight != null) p.weight = weight;
            Integer g = parseGravity(a.get("android:layout_gravity"));
            if (g != null) p.gravity = g;
            lp = p;
        } else if (parent instanceof RelativeLayout) {
            RelativeLayout.LayoutParams p = new RelativeLayout.LayoutParams(w, h);
            applyRelativeRules(p, a);
            lp = p;
        } else if (parent instanceof FrameLayout) {
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h);
            Integer g = parseGravity(a.get("android:layout_gravity"));
            if (g != null) p.gravity = g;
            lp = p;
        } else if (parent instanceof GridLayout) {
            lp = new GridLayout.LayoutParams();
            lp.width = w;
            lp.height = h;
        } else {
            lp = new ViewGroup.MarginLayoutParams(w, h);
        }
        if (lp instanceof ViewGroup.MarginLayoutParams) applyMargins((ViewGroup.MarginLayoutParams) lp, a);
        return lp;
    }

    private void applyMargins(ViewGroup.MarginLayoutParams p, Map<String, String> a) {
        Float all = res.resolveDimenPx(a.get("android:layout_margin"));
        if (all != null) {
            int m = Math.round(all);
            p.setMargins(m, m, m, m);
        }
        Float mh = res.resolveDimenPx(a.get("android:layout_marginHorizontal"));
        if (mh != null) p.leftMargin = p.rightMargin = Math.round(mh);
        Float mv = res.resolveDimenPx(a.get("android:layout_marginVertical"));
        if (mv != null) p.topMargin = p.bottomMargin = Math.round(mv);
        Float ml = res.resolveDimenPx(firstNonNull(a.get("android:layout_marginStart"), a.get("android:layout_marginLeft")));
        if (ml != null) p.leftMargin = Math.round(ml);
        Float mr = res.resolveDimenPx(firstNonNull(a.get("android:layout_marginEnd"), a.get("android:layout_marginRight")));
        if (mr != null) p.rightMargin = Math.round(mr);
        Float mt = res.resolveDimenPx(a.get("android:layout_marginTop"));
        if (mt != null) p.topMargin = Math.round(mt);
        Float mb = res.resolveDimenPx(a.get("android:layout_marginBottom"));
        if (mb != null) p.bottomMargin = Math.round(mb);
    }

    private void applyRelativeRules(RelativeLayout.LayoutParams p, Map<String, String> a) {
        if ("true".equals(a.get("android:layout_centerInParent"))) p.addRule(RelativeLayout.CENTER_IN_PARENT);
        if ("true".equals(a.get("android:layout_centerHorizontal"))) p.addRule(RelativeLayout.CENTER_HORIZONTAL);
        if ("true".equals(a.get("android:layout_centerVertical"))) p.addRule(RelativeLayout.CENTER_VERTICAL);
        if ("true".equals(a.get("android:layout_alignParentTop"))) p.addRule(RelativeLayout.ALIGN_PARENT_TOP);
        if ("true".equals(a.get("android:layout_alignParentBottom"))) p.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        if ("true".equals(a.get("android:layout_alignParentLeft"))) p.addRule(RelativeLayout.ALIGN_PARENT_LEFT);
        if ("true".equals(a.get("android:layout_alignParentRight"))) p.addRule(RelativeLayout.ALIGN_PARENT_RIGHT);
        if ("true".equals(a.get("android:layout_alignParentStart"))) p.addRule(RelativeLayout.ALIGN_PARENT_START);
        if ("true".equals(a.get("android:layout_alignParentEnd"))) p.addRule(RelativeLayout.ALIGN_PARENT_END);
        ruleId(p, RelativeLayout.ABOVE, a.get("android:layout_above"));
        ruleId(p, RelativeLayout.BELOW, a.get("android:layout_below"));
        ruleId(p, RelativeLayout.LEFT_OF, a.get("android:layout_toLeftOf"));
        ruleId(p, RelativeLayout.RIGHT_OF, a.get("android:layout_toRightOf"));
        ruleId(p, RelativeLayout.START_OF, a.get("android:layout_toStartOf"));
        ruleId(p, RelativeLayout.END_OF, a.get("android:layout_toEndOf"));
        ruleId(p, RelativeLayout.ALIGN_TOP, a.get("android:layout_alignTop"));
        ruleId(p, RelativeLayout.ALIGN_BOTTOM, a.get("android:layout_alignBottom"));
        ruleId(p, RelativeLayout.ALIGN_LEFT, a.get("android:layout_alignLeft"));
        ruleId(p, RelativeLayout.ALIGN_RIGHT, a.get("android:layout_alignRight"));
        ruleId(p, RelativeLayout.ALIGN_START, a.get("android:layout_alignStart"));
        ruleId(p, RelativeLayout.ALIGN_END, a.get("android:layout_alignEnd"));
    }

    private void ruleId(RelativeLayout.LayoutParams p, int verb, String ref) {
        if (ref != null) p.addRule(verb, viewId(ref));
    }

    private int parseSize(String val) {
        if (val == null || val.isEmpty() || "wrap_content".equals(val)) return ViewGroup.LayoutParams.WRAP_CONTENT;
        if ("match_parent".equals(val) || "fill_parent".equals(val)) return ViewGroup.LayoutParams.MATCH_PARENT;
        Float px = res.resolveDimenPx(val);
        return px != null ? Math.round(px) : ViewGroup.LayoutParams.WRAP_CONTENT;
    }

    private static Integer parseGravity(String val) {
        if (val == null || val.isEmpty()) return null;
        int g = Gravity.NO_GRAVITY;
        for (String part : val.split("\\|")) {
            switch (part.trim()) {
                case "center": g |= Gravity.CENTER; break;
                case "center_horizontal": g |= Gravity.CENTER_HORIZONTAL; break;
                case "center_vertical": g |= Gravity.CENTER_VERTICAL; break;
                case "top": g |= Gravity.TOP; break;
                case "bottom": g |= Gravity.BOTTOM; break;
                case "left": g |= Gravity.LEFT; break;
                case "right": g |= Gravity.RIGHT; break;
                case "start": g |= Gravity.START; break;
                case "end": g |= Gravity.END; break;
                case "fill": g |= Gravity.FILL; break;
                case "fill_horizontal": g |= Gravity.FILL_HORIZONTAL; break;
                case "fill_vertical": g |= Gravity.FILL_VERTICAL; break;
            }
        }
        return g == Gravity.NO_GRAVITY ? null : g;
    }

    private static Float parseFloat(String val) {
        if (val == null || val.isEmpty()) return null;
        try { return Float.parseFloat(val.trim()); } catch (NumberFormatException e) { return null; }
    }

    private static int applyAlpha(int color, float alpha) {
        int a = Math.max(0, Math.min(255, Math.round(Color.alpha(color) * alpha)));
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
    }

    private static String firstNonNull(String a, String b) {
        return a != null ? a : b;
    }

    private static String shortLabel(String tag) {
        int dot = tag.lastIndexOf('.');
        return dot >= 0 ? tag.substring(dot + 1) : tag;
    }

    // Known AndroidX / Material type checks (strictly excluding third-party packages).
    private static boolean isAndroidXOrMaterial(String tag, String... exactNames) {
        for (String n : exactNames) {
            if (tag.equals(n)) return true;
        }
        return false;
    }

    private static boolean isConstraintLayout(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.constraintlayout.widget.ConstraintLayout",
                "android.support.constraint.ConstraintLayout");
    }

    private static boolean isConstraintHelper(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.constraintlayout.widget.Guideline",
                "androidx.constraintlayout.widget.Barrier",
                "androidx.constraintlayout.widget.Group",
                "androidx.constraintlayout.helper.widget.Flow",
                "androidx.constraintlayout.helper.widget.Layer",
                "androidx.constraintlayout.widget.Placeholder");
    }

    private static boolean isCoordinatorLayout(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.coordinatorlayout.widget.CoordinatorLayout",
                "android.support.design.widget.CoordinatorLayout");
    }

    private static boolean isCollapsingToolbar(String tag) {
        return isAndroidXOrMaterial(tag,
                "com.google.android.material.appbar.CollapsingToolbarLayout",
                "android.support.design.widget.CollapsingToolbarLayout");
    }

    private static boolean isDrawerLayout(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.drawerlayout.widget.DrawerLayout",
                "android.support.v4.widget.DrawerLayout");
    }

    private static boolean isSlidingPane(String tag) {
        return isAndroidXOrMaterial(tag, "androidx.slidingpanelayout.widget.SlidingPaneLayout");
    }

    private static boolean isSwipeRefresh(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.swiperefreshlayout.widget.SwipeRefreshLayout",
                "android.support.v4.widget.SwipeRefreshLayout");
    }

    private static boolean isViewPager(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.viewpager.widget.ViewPager",
                "androidx.viewpager2.widget.ViewPager2",
                "android.support.v4.view.ViewPager");
    }

    private static boolean isNestedScrollView(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.core.widget.NestedScrollView",
                "android.support.v4.widget.NestedScrollView");
    }

    private static boolean isRecyclerView(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.recyclerview.widget.RecyclerView",
                "android.support.v7.widget.RecyclerView");
    }

    private static boolean isCardView(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.cardview.widget.CardView",
                "com.google.android.material.card.MaterialCardView",
                "android.support.v7.widget.CardView");
    }

    private static boolean isToolbar(String tag) {
        return isAndroidXOrMaterial(tag,
                "Toolbar",
                "android.widget.Toolbar",
                "androidx.appcompat.widget.Toolbar",
                "com.google.android.material.appbar.MaterialToolbar",
                "android.support.v7.widget.Toolbar");
    }

    private static boolean isBottomAppBar(String tag) {
        return isAndroidXOrMaterial(tag, "com.google.android.material.bottomappbar.BottomAppBar");
    }

    private static boolean isFab(String tag) {
        return isAndroidXOrMaterial(tag,
                "com.google.android.material.floatingactionbutton.FloatingActionButton",
                "com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton",
                "android.support.design.widget.FloatingActionButton");
    }

    private static boolean isBottomNav(String tag) {
        return isAndroidXOrMaterial(tag,
                "com.google.android.material.bottomnavigation.BottomNavigationView",
                "com.google.android.material.navigation.NavigationBarView",
                "android.support.design.widget.BottomNavigationView");
    }

    private static boolean isNavigationRail(String tag) {
        return isAndroidXOrMaterial(tag, "com.google.android.material.navigationrail.NavigationRailView");
    }

    private static boolean isNavigationView(String tag) {
        return isAndroidXOrMaterial(tag,
                "com.google.android.material.navigation.NavigationView",
                "android.support.design.widget.NavigationView");
    }

    private static boolean isTabLayout(String tag) {
        return isAndroidXOrMaterial(tag,
                "com.google.android.material.tabs.TabLayout",
                "android.support.design.widget.TabLayout");
    }

    private static boolean isTabItem(String tag) {
        return isAndroidXOrMaterial(tag,
                "com.google.android.material.tabs.TabItem",
                "android.support.design.widget.TabItem");
    }

    private static boolean isChipGroup(String tag) {
        return isAndroidXOrMaterial(tag, "com.google.android.material.chip.ChipGroup");
    }

    private static boolean isChip(String tag) {
        return isAndroidXOrMaterial(tag, "com.google.android.material.chip.Chip");
    }

    private static boolean isToggleGroup(String tag) {
        return isAndroidXOrMaterial(tag, "com.google.android.material.button.MaterialButtonToggleGroup");
    }

    private static boolean isTextInputLayout(String tag) {
        return isAndroidXOrMaterial(tag,
                "com.google.android.material.textfield.TextInputLayout",
                "android.support.design.widget.TextInputLayout");
    }

    private static boolean isFragment(String tag) {
        return isAndroidXOrMaterial(tag,
                "fragment",
                "androidx.fragment.app.FragmentContainerView");
    }

    private static boolean isMaterialDivider(String tag) {
        return isAndroidXOrMaterial(tag, "com.google.android.material.divider.MaterialDivider");
    }

    private static boolean isCircularProgressIndicator(String tag) {
        return isAndroidXOrMaterial(tag, "com.google.android.material.progressindicator.CircularProgressIndicator");
    }

    private static boolean isLinearProgressIndicator(String tag) {
        return isAndroidXOrMaterial(tag, "com.google.android.material.progressindicator.LinearProgressIndicator");
    }

    private static boolean isSlider(String tag) {
        return isAndroidXOrMaterial(tag,
                "com.google.android.material.slider.Slider",
                "com.google.android.material.slider.RangeSlider");
    }

    private static boolean isSearchBar(String tag) {
        return isAndroidXOrMaterial(tag, "com.google.android.material.search.SearchBar");
    }

    private static boolean isMaterialButton(String tag) {
        return isAndroidXOrMaterial(tag, "com.google.android.material.button.MaterialButton");
    }

    private static boolean isAppCompatButton(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.appcompat.widget.AppCompatButton",
                "android.support.v7.widget.AppCompatButton");
    }

    private static boolean isAppCompatEditText(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.appcompat.widget.AppCompatEditText",
                "com.google.android.material.textfield.TextInputEditText",
                "android.support.v7.widget.AppCompatEditText");
    }

    private static boolean isAppCompatTextView(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.appcompat.widget.AppCompatTextView",
                "com.google.android.material.textview.MaterialTextView",
                "android.support.v7.widget.AppCompatTextView");
    }

    private static boolean isAppCompatImageButton(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.appcompat.widget.AppCompatImageButton",
                "android.support.v7.widget.AppCompatImageButton");
    }

    private static boolean isAppCompatImageView(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.appcompat.widget.AppCompatImageView",
                "android.support.v7.widget.AppCompatImageView");
    }

    private static boolean isShapeableImageView(String tag) {
        return isAndroidXOrMaterial(tag, "com.google.android.material.imageview.ShapeableImageView");
    }

    private static boolean isSwitchCompat(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.appcompat.widget.SwitchCompat",
                "com.google.android.material.materialswitch.MaterialSwitch",
                "com.google.android.material.switchmaterial.SwitchMaterial",
                "android.support.v7.widget.SwitchCompat");
    }

    private static boolean isAppCompatCheckBox(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.appcompat.widget.AppCompatCheckBox",
                "com.google.android.material.checkbox.MaterialCheckBox",
                "android.support.v7.widget.AppCompatCheckBox");
    }

    private static boolean isAppCompatRadioButton(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.appcompat.widget.AppCompatRadioButton",
                "com.google.android.material.radiobutton.MaterialRadioButton",
                "android.support.v7.widget.AppCompatRadioButton");
    }

    private static boolean isAppCompatSpinner(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.appcompat.widget.AppCompatSpinner",
                "android.support.v7.widget.AppCompatSpinner");
    }

    private static boolean isAppCompatRatingBar(String tag) {
        return isAndroidXOrMaterial(tag, "androidx.appcompat.widget.AppCompatRatingBar");
    }

    private static boolean isAppCompatSeekBar(String tag) {
        return isAndroidXOrMaterial(tag, "androidx.appcompat.widget.AppCompatSeekBar");
    }

    private static boolean isAppCompatSearchView(String tag) {
        return isAndroidXOrMaterial(tag, "androidx.appcompat.widget.SearchView");
    }

    private static boolean isAppCompatAutoComplete(String tag) {
        return isAndroidXOrMaterial(tag,
                "androidx.appcompat.widget.AppCompatAutoCompleteTextView",
                "com.google.android.material.textfield.MaterialAutoCompleteTextView");
    }

    private static boolean isAppCompatMultiAutoComplete(String tag) {
        return isAndroidXOrMaterial(tag, "androidx.appcompat.widget.AppCompatMultiAutoCompleteTextView");
    }

    private static boolean isAndroidXGridLayout(String tag) {
        return isAndroidXOrMaterial(tag, "androidx.gridlayout.widget.GridLayout");
    }

    private int dp(int v) {
        return Math.round(v * density);
    }

    private static void skipToEnd(XmlPullParser p) throws Exception {
        int depth = p.getDepth();
        int ev = p.next();
        while (!(ev == XmlPullParser.END_TAG && p.getDepth() == depth) && ev != XmlPullParser.END_DOCUMENT) {
            ev = p.next();
        }
    }
}
