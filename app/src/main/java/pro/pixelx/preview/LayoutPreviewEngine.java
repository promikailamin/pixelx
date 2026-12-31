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
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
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
import android.widget.TextView;
import android.widget.ToggleButton;
import android.widget.Toolbar;
import android.widget.ViewFlipper;
import android.widget.ViewSwitcher;

import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Inflates a project's layout XML into live Android views using its own resources (drawables,
 * strings, colors, dimens, styles, menus, and included layouts). Supports standard widgets plus
 * AppCompat and Material components without bundling those libraries inside PixelX.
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

    int backgroundColor() {
        return res.windowBackgroundColor();
    }

    View inflate(File layoutFile) throws Exception {
        FrameLayout root = new FrameLayout(context);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        try (FileInputStream in = new FileInputStream(layoutFile)) {
            XmlPullParser p = ProjectResources.newParser(in);
            int ev = p.getEventType();
            while (ev != XmlPullParser.START_TAG && ev != XmlPullParser.END_DOCUMENT) ev = p.next();
            if (ev != XmlPullParser.START_TAG) throw new IllegalArgumentException("Empty layout XML");
            parseNode(p, root, 0, null);
        }
        return root;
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
        // Merge style="@style/..." items as defaults (explicit attributes win).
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
                            if (constraints != null && attrs.containsKey("app:layout_constraintTop_toTopOf")
                                    || attrs.containsKey("app:layout_constraintBottom_toBottomOf")
                                    || attrs.containsKey("app:layout_constraintStart_toStartOf")
                                    || attrs.containsKey("app:layout_constraintEnd_toEndOf")) {
                                constraints.add(new PendingConstraint(included, "include", attrs));
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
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
        List<PendingConstraint> childConstraints = isConstraint ? new ArrayList<>() : null;

        int startDepth = p.getDepth();
        int ev = p.next();
        while (!(ev == XmlPullParser.END_TAG && p.getDepth() == startDepth) && ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                if (view instanceof ViewGroup) {
                    if (isDrawer && hasDrawerGravity(p)) {
                        skipToEnd(p); // keep drawer pane closed in preview so main content shows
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
        if (isRecyclerView(tag) && view instanceof LinearLayout) {
            populateRecyclerPreview((LinearLayout) view, attrs, depth);
        }

        // Prevent horizontal/vertical clipping artifacts inside ScrollView/CardView when adding.
        if (parent instanceof ScrollView && parent.getChildCount() >= 1) return;
        if (parent instanceof HorizontalScrollView && parent.getChildCount() >= 1) return;
        parent.addView(view);
    }

    private boolean hasDrawerGravity(XmlPullParser p) {
        String g = p.getAttributeValue(NS_ANDROID, "layout_gravity");
        return g != null && (g.contains("start") || g.contains("end") || g.contains("left") || g.contains("right"));
    }

    private void populateRecyclerPreview(LinearLayout list, Map<String, String> attrs, int depth) {
        String itemRef = attrs.get("tools:listitem");
        File itemFile = res.layoutFile(itemRef);
        if (itemFile == null || depth >= MAX_INCLUDE_DEPTH) return;
        int count = 3;
        String countAttr = attrs.get("tools:itemCount");
        if (countAttr != null) {
            try { count = Math.max(1, Math.min(8, Integer.parseInt(countAttr.trim()))); } catch (NumberFormatException ignored) {}
        }
        for (int i = 0; i < count; i++) {
            try (FileInputStream in = new FileInputStream(itemFile)) {
                XmlPullParser cp = ProjectResources.newParser(in);
                int ev = cp.getEventType();
                while (ev != XmlPullParser.START_TAG && ev != XmlPullParser.END_DOCUMENT) ev = cp.next();
                if (ev == XmlPullParser.START_TAG) parseNode(cp, list, depth + 1, null);
            } catch (Throwable ignored) {}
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
            v.setLayoutParams(lp);
        }
    }

    private View createView(String tag, Map<String, String> attrs) {
        String simple = shortLabel(tag);
        // Material & AndroidX widgets mapped to native SDK views.
        if (tag.contains("FloatingActionButton")) return createFab(tag, attrs);
        if (tag.contains("Toolbar")) return createToolbar(attrs);
        if (tag.contains("AppBarLayout")) {
            LinearLayout bar = new LinearLayout(context);
            bar.setOrientation(LinearLayout.VERTICAL);
            bar.setBackgroundColor(res.primaryColor());
            bar.setElevation(dp(4));
            return bar;
        }
        if (tag.contains("CardView")) {
            FrameLayout card = new FrameLayout(context);
            GradientDrawable bg = new GradientDrawable();
            Integer cardBg = res.resolveColor(attrs.get("app:cardBackgroundColor"));
            bg.setColor(cardBg != null ? cardBg : (res.darkTheme ? 0xFF262626 : 0xFFFFFFFF));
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
        if (tag.contains("BottomNavigationView") || tag.contains("NavigationBarView")) {
            return createBottomNav(attrs);
        }
        if (tag.contains("TabLayout")) {
            LinearLayout tabs = new LinearLayout(context);
            tabs.setOrientation(LinearLayout.HORIZONTAL);
            tabs.setMinimumHeight(dp(48));
            tabs.setBackgroundColor(res.primaryColor());
            tabs.setGravity(Gravity.CENTER_VERTICAL);
            return tabs;
        }
        if (tag.contains("ChipGroup")) {
            LinearLayout g = new LinearLayout(context);
            g.setOrientation(LinearLayout.HORIZONTAL);
            return g;
        }
        if (simple.equals("Chip")) {
            TextView chip = new TextView(context);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(res.darkTheme ? 0xFF3A3A3A : 0xFFE8E8E8);
            bg.setCornerRadius(dp(16));
            chip.setBackground(bg);
            chip.setPadding(dp(12), dp(6), dp(12), dp(6));
            chip.setGravity(Gravity.CENTER);
            return chip;
        }
        if (tag.contains("TextInputLayout")) {
            LinearLayout til = new LinearLayout(context);
            til.setOrientation(LinearLayout.VERTICAL);
            return til;
        }
        if (tag.contains("NestedScrollView")) return new ScrollView(context);
        if (tag.contains("ConstraintLayout")) return new RelativeLayout(context);
        if (tag.contains("CoordinatorLayout") || tag.contains("CollapsingToolbarLayout")
                || tag.contains("SwipeRefreshLayout") || tag.contains("DrawerLayout")
                || tag.contains("ViewPager") || tag.contains("NavHostFragment")) {
            return new FrameLayout(context);
        }
        if (tag.contains("RecyclerView")) {
            LinearLayout rv = new LinearLayout(context);
            rv.setOrientation(LinearLayout.VERTICAL);
            return rv;
        }
        if (tag.contains("FragmentContainerView") || simple.equals("fragment")) {
            FrameLayout fc = new FrameLayout(context);
            TextView label = new TextView(context);
            String name = firstNonNull(attrs.get("android:name"), attrs.get("class"));
            label.setText(name != null ? shortLabel(name) : "Fragment");
            label.setTextColor(res.textSecondaryColor());
            label.setTextSize(13);
            label.setGravity(Gravity.CENTER);
            fc.addView(label, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            return fc;
        }

        if (tag.contains("MaterialButton") || tag.contains("AppCompatButton")) return createMaterialButton(attrs);
        if (tag.contains("AppCompatEditText") || tag.contains("TextInputEditText")) return new EditText(context);
        if (tag.contains("AppCompatTextView") || tag.contains("MaterialTextView")) return new TextView(context);
        if (tag.contains("AppCompatImageButton")) return new ImageButton(context);
        if (tag.contains("AppCompatImageView")) return new ImageView(context);
        if (tag.contains("SwitchCompat") || tag.contains("MaterialSwitch")) return new Switch(context);
        if (tag.contains("AppCompatCheckBox") || tag.contains("MaterialCheckBox")) return new CheckBox(context);
        if (tag.contains("AppCompatRadioButton") || tag.contains("MaterialRadioButton")) return new RadioButton(context);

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
            case "RadioGroup": return new RadioGroup(context);
            case "TextView": return new TextView(context);
            case "Button": return new Button(context);
            case "ImageButton": return new ImageButton(context);
            case "ImageView": return new ImageView(context);
            case "EditText": return new EditText(context);
            case "CheckBox": return new CheckBox(context);
            case "RadioButton": return new RadioButton(context);
            case "Switch": return new Switch(context);
            case "ToggleButton": return new ToggleButton(context);
            case "ProgressBar": return createProgressBar(attrs);
            case "SeekBar": return new SeekBar(context);
            case "RatingBar": return new RatingBar(context);
            case "SearchView": return new SearchView(context);
            case "Spinner": return new Spinner(context);
            case "ListView": return new ListView(context);
            case "Space": return new Space(context);
            case "View": return new View(context);
            default: {
                // Unknown custom view: render a safe placeholder container instead of crashing.
                FrameLayout placeholder = new FrameLayout(context);
                GradientDrawable border = new GradientDrawable();
                border.setColor(0x18888888);
                border.setStroke(dp(1), 0x55888888);
                placeholder.setBackground(border);
                TextView tv = new TextView(context);
                tv.setText(simple);
                tv.setTextColor(res.textSecondaryColor());
                tv.setTextSize(11);
                tv.setGravity(Gravity.CENTER);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                placeholder.addView(tv, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
                return placeholder;
            }
        }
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
        tb.setTitleTextColor(tc != null ? tc : Color.WHITE);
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
            btn.setTextColor(Color.WHITE);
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
        bg.setColor(tint != null ? tint : res.primaryColor());
        Float cr = res.resolveDimenPx(attrs.get("app:cornerRadius"));
        bg.setCornerRadius(cr != null ? cr : dp(4));
        Float sw = res.resolveDimenPx(attrs.get("app:strokeWidth"));
        Integer sc = res.resolveColor(attrs.get("app:strokeColor"));
        if (sw != null && sc != null) bg.setStroke(Math.round(sw), sc);
        btn.setBackground(bg);
        btn.setTextColor(Color.WHITE);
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
        bar.setBackgroundColor(bg != null ? bg : (res.darkTheme ? 0xFF1F1F1F : 0xFFFFFFFF));
        bar.setElevation(dp(8));
        List<ProjectResources.MenuItemDef> items = res.parseMenu(attrs.get("app:menu"));
        int fg = res.textPrimaryColor();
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
                tv.setTextColor(tint != 0 ? tint : fg);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                cell.addView(tv, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            bar.addView(cell, lp);
        }
        return bar;
    }

    private ProgressBar createProgressBar(Map<String, String> attrs) {
        String style = attrs.get("style");
        if (style != null && style.toLowerCase(Locale.ROOT).contains("horizontal")) {
            return new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        }
        return new ProgressBar(context);
    }

    private void applyViewAttributes(View v, String tag, Map<String, String> a) {
        // Visibility (tools:visibility overrides in preview).
        String vis = firstNonNull(a.get("tools:visibility"), a.get("android:visibility"));
        if ("gone".equals(vis)) v.setVisibility(View.GONE);
        else if ("invisible".equals(vis)) v.setVisibility(View.INVISIBLE);

        // Background & tint (avoid clobbering Toolbar/FAB/CardView/MaterialButton defaults unless explicit).
        String bgAttr = a.get("android:background");
        if (bgAttr != null) {
            Drawable bg = res.resolveDrawable(bgAttr);
            if (bg != null) v.setBackground(bg);
        }
        String bgTint = a.get("android:backgroundTint");
        if (bgTint != null) {
            Integer c = res.resolveColor(bgTint);
            if (c != null) v.setBackgroundTintList(ColorStateList.valueOf(c));
        }

        // Padding.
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

        if (v instanceof LinearLayout) {
            LinearLayout ll = (LinearLayout) v;
            if (!tag.contains("BottomNavigationView") && !tag.contains("TabLayout")) {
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
        } else if (v instanceof ScrollView) {
            Boolean fill = res.resolveBool(a.get("android:fillViewport"));
            if (fill != null) ((ScrollView) v).setFillViewport(fill);
        } else if (v instanceof HorizontalScrollView) {
            Boolean fill = res.resolveBool(a.get("android:fillViewport"));
            if (fill != null) ((HorizontalScrollView) v).setFillViewport(fill);
        }

        if (v instanceof TextView) applyTextAttributes((TextView) v, a);
        if (v instanceof ImageView && !tag.contains("FloatingActionButton")) applyImageAttributes((ImageView) v, a);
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
    }

    private void applyTextAttributes(TextView tv, Map<String, String> a) {
        String text = firstNonNull(a.get("tools:text"), a.get("android:text"));
        if (text != null) tv.setText(res.resolveString(text));
        String hint = a.get("android:hint");
        if (hint != null) tv.setHint(res.resolveString(hint));
        Integer tc = res.resolveColor(a.get("android:textColor"));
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
        Integer tint = res.resolveColor(firstNonNull(a.get("app:tint"), a.get("android:tint")));
        if (tint != null) iv.setImageTintList(ColorStateList.valueOf(tint));
        String st = a.get("android:scaleType");
        if (st != null) {
            try {
                iv.setScaleType(ImageView.ScaleType.valueOf(st.toUpperCase(Locale.ROOT)
                        .replace("CENTER_CROP", "CENTER_CROP")
                        .replace("FIT_XY", "FIT_XY")));
            } catch (IllegalArgumentException ignored) {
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

    private static String firstNonNull(String a, String b) {
        return a != null ? a : b;
    }

    private static String shortLabel(String tag) {
        int dot = tag.lastIndexOf('.');
        return dot >= 0 ? tag.substring(dot + 1) : tag;
    }

    private static boolean isConstraintLayout(String tag) { return tag.contains("ConstraintLayout"); }
    private static boolean isCoordinatorLayout(String tag) { return tag.contains("CoordinatorLayout"); }
    private static boolean isDrawerLayout(String tag) { return tag.contains("DrawerLayout"); }
    private static boolean isRecyclerView(String tag) { return tag.contains("RecyclerView"); }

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
