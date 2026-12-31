package pro.pixelx.preview;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.RotateDrawable;
import android.graphics.drawable.ScaleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves a project's own resources (strings, plurals, arrays, colors, color state lists, dimens,
 * bools, integers, styles, system bar colors, drawables, mipmaps, menus, layouts) directly from its
 * res/ directory without building the APK.
 */
final class ProjectResources {
    static final class StyleDef {
        String parent;
        final Map<String, String> items = new HashMap<>();
    }

    static final class MenuItemDef {
        String title;
        String icon;
        String id;
    }

    private final Context context;
    private final File project;
    private final File resDir;
    private final DisplayMetrics metrics;

    final Map<String, String> strings = new HashMap<>();
    final Map<String, Map<String, String>> plurals = new HashMap<>();
    final Map<String, List<String>> stringArrays = new HashMap<>();
    final Map<String, String> colors = new HashMap<>();
    final Map<String, String> dimens = new HashMap<>();
    final Map<String, String> bools = new HashMap<>();
    final Map<String, String> integers = new HashMap<>();
    final Map<String, StyleDef> styles = new HashMap<>();
    final Map<String, File> drawables = new HashMap<>();
    final Map<String, File> mipmaps = new HashMap<>();
    final Map<String, File> layouts = new HashMap<>();
    final Map<String, File> menus = new HashMap<>();
    final Map<String, File> colorLists = new HashMap<>();

    String appTheme;
    boolean darkTheme = true;

    private static final Pattern NUMBER_UNIT = Pattern.compile("^\\s*([+-]?[0-9]*\\.?[0-9]+)\\s*([a-zA-Z%]*)\\s*$");

    ProjectResources(Context context, File project) {
        this.context = context;
        this.project = project;
        this.resDir = new File(project, "res");
        this.metrics = context.getResources().getDisplayMetrics();
        scan();
        detectTheme();
    }

    private void scan() {
        if (!resDir.isDirectory()) return;
        File[] dirs = resDir.listFiles(File::isDirectory);
        if (dirs == null) return;
        Arrays.sort(dirs, (a, b) -> Integer.compare(priority(a.getName()), priority(b.getName())));
        for (File dir : dirs) {
            String name = dir.getName();
            String base = name.contains("-") ? name.substring(0, name.indexOf('-')) : name;
            File[] files = dir.listFiles(File::isFile);
            if (files == null) continue;
            Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
            if (base.equals("values")) {
                for (File f : files) {
                    if (f.getName().endsWith(".xml")) parseValues(f, name.equals("values"));
                }
            } else if (base.equals("drawable")) {
                for (File f : files) putFirst(drawables, resName(f.getName()), f);
            } else if (base.equals("mipmap")) {
                for (File f : files) putFirst(mipmaps, resName(f.getName()), f);
            } else if (base.equals("layout")) {
                for (File f : files) {
                    if (f.getName().endsWith(".xml")) putFirst(layouts, resName(f.getName()), f);
                }
            } else if (base.equals("menu")) {
                for (File f : files) {
                    if (f.getName().endsWith(".xml")) putFirst(menus, resName(f.getName()), f);
                }
            } else if (base.equals("color")) {
                for (File f : files) {
                    if (f.getName().endsWith(".xml")) putFirst(colorLists, resName(f.getName()), f);
                }
            }
        }
    }

    /** Lower number = higher priority when picking among density/qualifier variants. */
    private static int priority(String folder) {
        if (folder.equals("values")) return 0;
        if (folder.contains("xxxhdpi")) return 1;
        if (folder.contains("xxhdpi")) return 2;
        if (folder.contains("xhdpi")) return 3;
        if (folder.contains("hdpi")) return 4;
        if (folder.contains("anydpi")) return 5;
        if (folder.contains("nodpi")) return 6;
        if (folder.equals("drawable") || folder.equals("mipmap") || folder.equals("layout")
                || folder.equals("menu") || folder.equals("color")) return 7;
        if (folder.contains("mdpi")) return 8;
        if (folder.contains("ldpi")) return 9;
        if (folder.contains("night")) return 20;
        return 10;
    }

    private static void putFirst(Map<String, File> map, String key, File file) {
        if (key != null && !key.isEmpty() && !map.containsKey(key)) map.put(key, file);
    }

    static String resName(String fileName) {
        if (fileName.startsWith(".")) return null;
        int dot = fileName.indexOf('.');
        String n = dot < 0 ? fileName : fileName.substring(0, dot);
        if (n.endsWith(".9")) n = n.substring(0, n.length() - 2);
        return n.replace('.', '_');
    }

    private void parseValues(File file, boolean defaultBucket) {
        try (FileInputStream in = new FileInputStream(file)) {
            XmlPullParser p = newParser(in);
            int ev = p.getEventType();
            StyleDef styleDef = null;
            Map<String, String> pluralMap = null;
            List<String> arrayList = null;
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    String tag = p.getName();
                    String name = p.getAttributeValue(null, "name");
                    if ("string".equals(tag) && name != null) {
                        String val = readInnerText(p);
                        if (defaultBucket || !strings.containsKey(name)) strings.put(name, unescapeString(val));
                    } else if ("color".equals(tag) && name != null) {
                        String val = readInnerText(p).trim();
                        if (defaultBucket || !colors.containsKey(name)) colors.put(name, val);
                    } else if ("dimen".equals(tag) && name != null) {
                        String val = readInnerText(p).trim();
                        if (defaultBucket || !dimens.containsKey(name)) dimens.put(name, val);
                    } else if ("bool".equals(tag) && name != null) {
                        String val = readInnerText(p).trim();
                        if (defaultBucket || !bools.containsKey(name)) bools.put(name, val);
                    } else if ("integer".equals(tag) && name != null) {
                        String val = readInnerText(p).trim();
                        if (defaultBucket || !integers.containsKey(name)) integers.put(name, val);
                    } else if ("plurals".equals(tag) && name != null) {
                        pluralMap = plurals.computeIfAbsent(name, k -> new HashMap<>());
                    } else if ("string-array".equals(tag) && name != null) {
                        if (defaultBucket || !stringArrays.containsKey(name)) {
                            arrayList = new ArrayList<>();
                            stringArrays.put(name, arrayList);
                        } else {
                            arrayList = null;
                        }
                    } else if ("integer-array".equals(tag) && name != null) {
                        if (defaultBucket || !stringArrays.containsKey(name)) {
                            arrayList = new ArrayList<>();
                            stringArrays.put(name, arrayList);
                        } else {
                            arrayList = null;
                        }
                    } else if ("style".equals(tag) && name != null) {
                        styleDef = styles.computeIfAbsent(name, k -> new StyleDef());
                        String parent = p.getAttributeValue(null, "parent");
                        if (parent != null && !parent.isEmpty()) {
                            styleDef.parent = parent;
                        } else if (name.contains(".")) {
                            styleDef.parent = name.substring(0, name.lastIndexOf('.'));
                        }
                    } else if ("item".equals(tag)) {
                        if (styleDef != null && name != null) {
                            String val = readInnerText(p).trim();
                            if (defaultBucket || !styleDef.items.containsKey(name)) styleDef.items.put(name, val);
                        } else if (pluralMap != null) {
                            String qty = p.getAttributeValue(null, "quantity");
                            String val = unescapeString(readInnerText(p));
                            if (qty != null && (defaultBucket || !pluralMap.containsKey(qty))) {
                                pluralMap.put(qty, val);
                            }
                        } else if (arrayList != null) {
                            arrayList.add(unescapeString(readInnerText(p)));
                        } else if (name != null) {
                            String type = p.getAttributeValue(null, "type");
                            String val = readInnerText(p).trim();
                            if ("color".equals(type) && (defaultBucket || !colors.containsKey(name))) colors.put(name, val);
                            else if ("dimen".equals(type) && (defaultBucket || !dimens.containsKey(name))) dimens.put(name, val);
                            else if ("string".equals(type) && (defaultBucket || !strings.containsKey(name))) strings.put(name, unescapeString(val));
                            else if ("bool".equals(type) && (defaultBucket || !bools.containsKey(name))) bools.put(name, val);
                            else if ("integer".equals(type) && (defaultBucket || !integers.containsKey(name))) integers.put(name, val);
                        }
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    String tag = p.getName();
                    if ("style".equals(tag)) styleDef = null;
                    else if ("plurals".equals(tag)) pluralMap = null;
                    else if ("string-array".equals(tag) || "integer-array".equals(tag)) arrayList = null;
                }
                ev = p.next();
            }
        } catch (Throwable ignored) {}
    }

    private void detectTheme() {
        File manifest = new File(project, "AndroidManifest.xml");
        if (manifest.isFile()) {
            try {
                String xml = new String(Files.readAllBytes(manifest.toPath()), StandardCharsets.UTF_8);
                Matcher m = Pattern.compile("android:theme\\s*=\\s*\"([^\"]+)\"").matcher(xml);
                if (m.find()) appTheme = m.group(1);
            } catch (Throwable ignored) {}
        }
        String check = appTheme != null ? appTheme : "";
        String lower;
        if (check.startsWith("@style/")) {
            lower = styleChain(check.substring(7)).toLowerCase(Locale.ROOT);
        } else {
            lower = check.toLowerCase(Locale.ROOT);
        }
        if (lower.contains("light") || lower.contains("daynight")) darkTheme = false;
        else if (lower.contains("dark") || lower.contains("black") || lower.contains("night")) darkTheme = true;
        else if (lower.contains("material3") || lower.contains("materialcomponents") || lower.contains("appcompat")) darkTheme = false;
        else darkTheme = lower.contains("devicedefault");
    }

    private String styleChain(String name) {
        StringBuilder sb = new StringBuilder();
        String cur = name;
        for (int i = 0; i < 16 && cur != null; i++) {
            sb.append(cur).append(' ');
            StyleDef def = styles.get(stripStylePrefix(cur));
            if (def == null) break;
            cur = def.parent;
        }
        return sb.toString();
    }

    private static String stripStylePrefix(String ref) {
        if (ref == null) return null;
        if (ref.startsWith("@style/")) return ref.substring(7);
        if (ref.startsWith("@android:style/")) return ref.substring(15);
        return ref;
    }

    /** Looks up an item inside a style and its parent chain. */
    String styleItem(String styleRef, String itemName) {
        if (styleRef == null || itemName == null) return null;
        String cur = stripStylePrefix(styleRef);
        for (int i = 0; i < 16 && cur != null; i++) {
            StyleDef def = styles.get(cur);
            if (def == null) break;
            String val = def.items.get(itemName);
            if (val != null) return val;
            if (!itemName.startsWith("android:")) {
                val = def.items.get("android:" + itemName);
                if (val != null) return val;
            } else {
                val = def.items.get(itemName.substring(8));
                if (val != null) return val;
            }
            cur = def.parent != null ? stripStylePrefix(def.parent) : null;
        }
        return null;
    }

    /** Resolves a ?attr/... or ?android:attr/... reference against the project's app theme. */
    String resolveAttr(String ref) {
        if (ref == null || !ref.startsWith("?")) return ref;
        String attr = ref.substring(1);
        if (attr.startsWith("attr/")) attr = attr.substring(5);
        else if (attr.startsWith("android:attr/")) attr = "android:" + attr.substring(13);

        if (appTheme != null) {
            String v = styleItem(appTheme, attr);
            if (v != null) return v;
            if (attr.startsWith("android:")) {
                v = styleItem(appTheme, attr.substring(8));
                if (v != null) return v;
            }
        }
        switch (attr) {
            case "colorPrimary":
            case "android:colorPrimary":
                return "#FF6200EE";
            case "colorPrimaryVariant":
            case "colorPrimaryDark":
            case "android:colorPrimaryDark":
                return "#FF3700B3";
            case "colorOnPrimary":
                return "#FFFFFFFF";
            case "colorSecondary":
            case "colorAccent":
            case "android:colorAccent":
                return "#FF03DAC5";
            case "colorOnSecondary":
                return "#FF000000";
            case "colorSurface":
            case "colorSurfaceContainer":
                return darkTheme ? "#FF1E1E1E" : "#FFFFFFFF";
            case "colorSurfaceVariant":
                return darkTheme ? "#FF2B2B2B" : "#FFE7E0EC";
            case "colorOnSurface":
            case "android:textColorPrimary":
                return darkTheme ? "#FFFFFFFF" : "#FF1F1F1F";
            case "colorOnSurfaceVariant":
            case "android:textColorSecondary":
                return darkTheme ? "#FFB0B0B0" : "#FF666666";
            case "colorError":
            case "android:colorError":
                return darkTheme ? "#FFCF6679" : "#FFB00020";
            case "android:windowBackground":
            case "colorBackground":
                return darkTheme ? "#FF121212" : "#FFFAFAFA";
            case "android:statusBarColor":
                return darkTheme ? "#FF121212" : "#FF3700B3";
            case "android:navigationBarColor":
                return darkTheme ? "#FF121212" : "#FFFFFFFF";
            case "actionBarSize":
            case "android:actionBarSize":
                return "56dp";
            case "selectableItemBackground":
            case "android:selectableItemBackground":
            case "selectableItemBackgroundBorderless":
            case "android:selectableItemBackgroundBorderless":
                return "#00000000";
            default:
                return null;
        }
    }

    int windowBackgroundColor() {
        Integer c = resolveColor(resolveAttr("?android:attr/windowBackground"));
        if (c != null) return c;
        return darkTheme ? 0xFF121212 : 0xFFFAFAFA;
    }

    int primaryColor() {
        Integer c = resolveColor(resolveAttr("?attr/colorPrimary"));
        return c != null ? c : 0xFF6200EE;
    }

    int onPrimaryColor() {
        Integer c = resolveColor(resolveAttr("?attr/colorOnPrimary"));
        return c != null ? c : (isLightColor(primaryColor()) ? 0xFF000000 : 0xFFFFFFFF);
    }

    int accentColor() {
        Integer c = resolveColor(resolveAttr("?attr/colorAccent"));
        if (c != null) return c;
        c = resolveColor(resolveAttr("?attr/colorSecondary"));
        return c != null ? c : 0xFF03DAC5;
    }

    int surfaceColor() {
        Integer c = resolveColor(resolveAttr("?attr/colorSurface"));
        return c != null ? c : (darkTheme ? 0xFF1E1E1E : 0xFFFFFFFF);
    }

    int errorColor() {
        Integer c = resolveColor(resolveAttr("?attr/colorError"));
        return c != null ? c : (darkTheme ? 0xFFCF6679 : 0xFFB00020);
    }

    int textPrimaryColor() {
        Integer c = resolveColor(resolveAttr("?android:attr/textColorPrimary"));
        return c != null ? c : (darkTheme ? 0xFFEAEAEA : 0xFF1F1F1F);
    }

    int textSecondaryColor() {
        Integer c = resolveColor(resolveAttr("?android:attr/textColorSecondary"));
        return c != null ? c : (darkTheme ? 0xFFAAAAAA : 0xFF666666);
    }

    int statusBarColor() {
        if (appTheme != null) {
            Integer c = resolveColor(styleItem(appTheme, "android:statusBarColor"));
            if (c != null) return c;
            c = resolveColor(styleItem(appTheme, "colorPrimaryDark"));
            if (c != null) return c;
            c = resolveColor(styleItem(appTheme, "android:colorPrimaryDark"));
            if (c != null) return c;
            c = resolveColor(styleItem(appTheme, "colorPrimaryVariant"));
            if (c != null) return c;
            c = resolveColor(styleItem(appTheme, "colorPrimary"));
            if (c != null) return c;
        }
        return darkTheme ? 0xFF121212 : 0xFF3700B3;
    }

    int navigationBarColor() {
        if (appTheme != null) {
            Integer c = resolveColor(styleItem(appTheme, "android:navigationBarColor"));
            if (c != null) return c;
        }
        return windowBackgroundColor();
    }

    boolean lightStatusBar() {
        if (appTheme != null) {
            Boolean b = resolveBool(styleItem(appTheme, "android:windowLightStatusBar"));
            if (b != null) return b;
        }
        return isLightColor(statusBarColor());
    }

    boolean lightNavigationBar() {
        if (appTheme != null) {
            Boolean b = resolveBool(styleItem(appTheme, "android:windowLightNavigationBar"));
            if (b != null) return b;
        }
        return isLightColor(navigationBarColor());
    }

    static boolean isLightColor(int color) {
        if (Color.alpha(color) < 128) return false;
        double r = Color.red(color) / 255.0;
        double g = Color.green(color) / 255.0;
        double b = Color.blue(color) / 255.0;
        double lum = 0.2126 * r + 0.7152 * g + 0.0722 * b;
        return lum > 0.55;
    }

    String resolveString(String val) {
        return resolveString(val, 0);
    }

    private String resolveString(String val, int depth) {
        if (val == null || depth > 8) return val;
        if (val.startsWith("?")) return resolveString(resolveAttr(val), depth + 1);
        if (val.startsWith("@string/")) {
            String found = strings.get(val.substring(8));
            if (found != null) return resolveString(found, depth + 1);
        } else if (val.startsWith("@plurals/")) {
            Map<String, String> p = plurals.get(val.substring(9));
            if (p != null) {
                String v = p.get("other");
                if (v == null) v = p.get("one");
                if (v == null && !p.isEmpty()) v = p.values().iterator().next();
                if (v != null) return resolveString(v, depth + 1);
            }
        } else if (val.startsWith("@android:string/")) {
            int id = systemResId(val.substring(16), "string");
            if (id != 0) return context.getResources().getString(id);
        }
        return unescapeString(val);
    }

    List<String> resolveStringArray(String val) {
        if (val == null) return null;
        if (val.startsWith("@array/")) {
            return stringArrays.get(val.substring(7));
        }
        return null;
    }

    Integer resolveColor(String val) {
        return resolveColor(val, 0);
    }

    private Integer resolveColor(String val, int depth) {
        if (val == null || val.isEmpty() || depth > 10) return null;
        if (val.startsWith("?")) return resolveColor(resolveAttr(val), depth + 1);
        if (val.startsWith("#")) {
            try {
                if (val.length() == 4) {
                    char r = val.charAt(1), g = val.charAt(2), b = val.charAt(3);
                    return Color.parseColor("#FF" + r + r + g + g + b + b);
                } else if (val.length() == 5) {
                    char a = val.charAt(1), r = val.charAt(2), g = val.charAt(3), b = val.charAt(4);
                    return Color.parseColor("#" + a + a + r + r + g + g + b + b);
                }
                return Color.parseColor(val);
            } catch (Throwable e) {
                return null;
            }
        }
        if (val.startsWith("@color/")) {
            String key = val.substring(7);
            String found = colors.get(key);
            if (found != null) return resolveColor(found, depth + 1);
            File csl = colorLists.get(key);
            if (csl != null) {
                Integer c = parseColorStateListDefault(csl);
                if (c != null) return c;
            }
        } else if (val.startsWith("@android:color/")) {
            int id = systemResId(val.substring(15), "color");
            if (id != 0) {
                try { return context.getColor(id); } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    ColorStateList resolveColorStateList(String val) {
        if (val == null || val.isEmpty()) return null;
        if (val.startsWith("@color/")) {
            File csl = colorLists.get(val.substring(7));
            if (csl != null && csl.isFile()) {
                ColorStateList parsed = parseColorStateList(csl);
                if (parsed != null) return parsed;
            }
        }
        Integer c = resolveColor(val);
        return c != null ? ColorStateList.valueOf(c) : null;
    }

    private ColorStateList parseColorStateList(File file) {
        try (FileInputStream in = new FileInputStream(file)) {
            XmlPullParser p = newParser(in);
            int ev = p.getEventType();
            List<int[]> states = new ArrayList<>();
            List<Integer> cols = new ArrayList<>();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && "item".equals(p.getName())) {
                    Integer c = resolveColor(attr(p, "color"));
                    if (c != null) {
                        List<Integer> st = new ArrayList<>();
                        if ("true".equals(attr(p, "state_pressed"))) st.add(android.R.attr.state_pressed);
                        if ("false".equals(attr(p, "state_pressed"))) st.add(-android.R.attr.state_pressed);
                        if ("true".equals(attr(p, "state_checked"))) st.add(android.R.attr.state_checked);
                        if ("false".equals(attr(p, "state_checked"))) st.add(-android.R.attr.state_checked);
                        if ("true".equals(attr(p, "state_selected"))) st.add(android.R.attr.state_selected);
                        if ("false".equals(attr(p, "state_enabled"))) st.add(-android.R.attr.state_enabled);
                        if ("true".equals(attr(p, "state_focused"))) st.add(android.R.attr.state_focused);
                        int[] arr = new int[st.size()];
                        for (int i = 0; i < st.size(); i++) arr[i] = st.get(i);
                        states.add(arr);
                        cols.add(c);
                    }
                }
                ev = p.next();
            }
            if (cols.isEmpty()) return null;
            int[] colorArr = new int[cols.size()];
            for (int i = 0; i < cols.size(); i++) colorArr[i] = cols.get(i);
            return new ColorStateList(states.toArray(new int[0][]), colorArr);
        } catch (Throwable e) {
            return null;
        }
    }

    private Integer parseColorStateListDefault(File file) {
        try (FileInputStream in = new FileInputStream(file)) {
            XmlPullParser p = newParser(in);
            int ev = p.getEventType();
            Integer first = null;
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && "item".equals(p.getName())) {
                    String colorAttr = p.getAttributeValue("http://schemas.android.com/apk/res/android", "color");
                    if (colorAttr == null) colorAttr = p.getAttributeValue(null, "color");
                    Integer c = resolveColor(colorAttr);
                    if (c != null && first == null) first = c;
                    if (c != null && p.getAttributeCount() == 1) return c;
                }
                ev = p.next();
            }
            return first;
        } catch (Throwable e) {
            return null;
        }
    }

    Float resolveDimenPx(String val) {
        return resolveDimenPx(val, 0);
    }

    private Float resolveDimenPx(String val, int depth) {
        if (val == null || val.isEmpty() || depth > 8) return null;
        if (val.startsWith("?")) return resolveDimenPx(resolveAttr(val), depth + 1);
        if (val.startsWith("@dimen/")) {
            String found = dimens.get(val.substring(7));
            if (found != null) return resolveDimenPx(found, depth + 1);
        } else if (val.startsWith("@android:dimen/")) {
            int id = systemResId(val.substring(15), "dimen");
            if (id != 0) return context.getResources().getDimension(id);
        }
        Matcher m = NUMBER_UNIT.matcher(val);
        if (!m.matches()) return null;
        float num;
        try {
            num = Float.parseFloat(m.group(1));
        } catch (NumberFormatException e) {
            return null;
        }
        String unit = m.group(2).toLowerCase(Locale.ROOT);
        switch (unit) {
            case "dp":
            case "dip":
                return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, num, metrics);
            case "sp":
                return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, num, metrics);
            case "px":
            case "":
                return num;
            case "pt":
                return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_PT, num, metrics);
            case "in":
                return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_IN, num, metrics);
            case "mm":
                return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_MM, num, metrics);
            default:
                return num;
        }
    }

    Float resolveTextSizeSp(String val) {
        if (val == null || val.isEmpty()) return null;
        if (val.startsWith("?")) return resolveTextSizeSp(resolveAttr(val));
        if (val.startsWith("@dimen/")) {
            String found = dimens.get(val.substring(7));
            if (found != null) return resolveTextSizeSp(found);
        } else if (val.startsWith("@android:dimen/")) {
            int id = systemResId(val.substring(15), "dimen");
            if (id != 0) return context.getResources().getDimension(id) / metrics.scaledDensity;
        }
        Matcher m = NUMBER_UNIT.matcher(val);
        if (!m.matches()) return null;
        float num;
        try { num = Float.parseFloat(m.group(1)); } catch (NumberFormatException e) { return null; }
        String unit = m.group(2).toLowerCase(Locale.ROOT);
        if (unit.equals("dp") || unit.equals("dip")) return num * metrics.density / metrics.scaledDensity;
        if (unit.equals("px")) return num / metrics.scaledDensity;
        return num;
    }

    Boolean resolveBool(String val) {
        if (val == null) return null;
        if (val.startsWith("?")) return resolveBool(resolveAttr(val));
        if (val.startsWith("@bool/")) return resolveBool(bools.get(val.substring(6)));
        if (val.equalsIgnoreCase("true")) return true;
        if (val.equalsIgnoreCase("false")) return false;
        return null;
    }

    Integer resolveInt(String val) {
        if (val == null) return null;
        if (val.startsWith("?")) return resolveInt(resolveAttr(val));
        if (val.startsWith("@integer/")) return resolveInt(integers.get(val.substring(9)));
        try { return Integer.parseInt(val.trim()); } catch (NumberFormatException e) { return null; }
    }

    File layoutFile(String ref) {
        if (ref == null) return null;
        String name = ref;
        if (name.startsWith("@layout/")) name = name.substring(8);
        return layouts.get(name);
    }

    Drawable resolveDrawable(String val) {
        return resolveDrawable(val, 0);
    }

    private Drawable resolveDrawable(String val, int depth) {
        if (val == null || val.isEmpty() || val.equals("@null") || depth > 6) return null;
        if (val.startsWith("?")) return resolveDrawable(resolveAttr(val), depth + 1);
        if (val.startsWith("#")) {
            Integer c = resolveColor(val);
            return c != null ? new ColorDrawable(c) : null;
        }
        if (val.startsWith("@color/") || val.startsWith("@android:color/")) {
            Integer c = resolveColor(val);
            return c != null ? new ColorDrawable(c) : null;
        }
        if (val.startsWith("@android:drawable/")) {
            int id = systemResId(val.substring(18), "drawable");
            if (id != 0) {
                try { return context.getDrawable(id); } catch (Throwable ignored) {}
            }
            return null;
        }
        File file = null;
        if (val.startsWith("@drawable/")) file = drawables.get(val.substring(10));
        else if (val.startsWith("@mipmap/")) file = mipmaps.get(val.substring(8));
        if (file == null || !file.isFile()) return null;

        String lower = file.getName().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".xml")) {
            return parseXmlDrawable(file, depth + 1);
        }
        if (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                || lower.endsWith(".webp") || lower.endsWith(".gif")) {
            try {
                Bitmap bmp = BitmapFactory.decodeFile(file.getAbsolutePath());
                if (bmp != null) return new BitmapDrawable(context.getResources(), bmp);
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private Drawable parseXmlDrawable(File file, int depth) {
        try (FileInputStream in = new FileInputStream(file)) {
            XmlPullParser p = newParser(in);
            int ev = p.getEventType();
            while (ev != XmlPullParser.START_TAG && ev != XmlPullParser.END_DOCUMENT) ev = p.next();
            if (ev != XmlPullParser.START_TAG) return null;
            return parseShapeOrNested(p, depth);
        } catch (Throwable e) {
            return null;
        }
    }

    private Drawable parseShapeOrNested(XmlPullParser p, int depth) throws Exception {
        String tag = p.getName();
        switch (tag) {
            case "shape": return parseShape(p);
            case "vector": return parseVector(p);
            case "animated-vector": return resolveDrawable(attr(p, "drawable"), depth + 1);
            case "selector": return parseSelector(p, depth);
            case "layer-list":
            case "transition": return parseLayerList(p, depth);
            case "ripple": return parseRipple(p, depth);
            case "inset": return parseInset(p, depth);
            case "clip": return parseClip(p, depth);
            case "rotate": return parseRotate(p, depth);
            case "scale": return parseScale(p, depth);
            case "bitmap": return resolveDrawable(attr(p, "src"), depth + 1);
            case "adaptive-icon": return parseAdaptiveIcon(p, depth);
            case "color": {
                Integer c = resolveColor(attr(p, "color"));
                return c != null ? new ColorDrawable(c) : null;
            }
            default: return null;
        }
    }

    private Drawable parseAdaptiveIcon(XmlPullParser p, int depth) throws Exception {
        List<Drawable> layers = new ArrayList<>();
        int startDepth = p.getDepth();
        int ev = p.next();
        while (!(ev == XmlPullParser.END_TAG && p.getDepth() == startDepth) && ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG && ("background".equals(p.getName()) || "foreground".equals(p.getName()))) {
                Drawable child = resolveDrawable(attr(p, "drawable"), depth + 1);
                if (child == null) child = parseNestedDrawable(p, depth + 1);
                if (child != null) layers.add(child);
            }
            ev = p.next();
        }
        if (layers.isEmpty()) return null;
        return new LayerDrawable(layers.toArray(new Drawable[0]));
    }

    private Drawable parseClip(XmlPullParser p, int depth) throws Exception {
        Drawable child = resolveDrawable(attr(p, "drawable"), depth + 1);
        if (child == null) child = parseNestedDrawable(p, depth + 1);
        if (child == null) return null;
        ClipDrawable cd = new ClipDrawable(child, Gravity.START, ClipDrawable.HORIZONTAL);
        cd.setLevel(10000);
        return cd;
    }

    private Drawable parseRotate(XmlPullParser p, int depth) throws Exception {
        Drawable child = resolveDrawable(attr(p, "drawable"), depth + 1);
        float from = parseFloat(attr(p, "fromDegrees"), 0f);
        if (child == null) child = parseNestedDrawable(p, depth + 1);
        if (child == null) return null;
        RotateDrawable rd = new RotateDrawable();
        rd.setDrawable(child);
        rd.setFromDegrees(from);
        rd.setToDegrees(from);
        return rd;
    }

    private Drawable parseScale(XmlPullParser p, int depth) throws Exception {
        Drawable child = resolveDrawable(attr(p, "drawable"), depth + 1);
        if (child == null) child = parseNestedDrawable(p, depth + 1);
        if (child == null) return null;
        ScaleDrawable sd = new ScaleDrawable(child, Gravity.CENTER, 1f, 1f);
        sd.setLevel(10000);
        return sd;
    }

    private GradientDrawable parseShape(XmlPullParser p) throws Exception {
        GradientDrawable d = new GradientDrawable();
        String shape = attr(p, "shape");
        if ("oval".equals(shape)) d.setShape(GradientDrawable.OVAL);
        else if ("line".equals(shape)) d.setShape(GradientDrawable.LINE);
        else if ("ring".equals(shape)) d.setShape(GradientDrawable.RING);
        else d.setShape(GradientDrawable.RECTANGLE);

        int depth = p.getDepth();
        int ev = p.next();
        while (!(ev == XmlPullParser.END_TAG && p.getDepth() == depth) && ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                String tag = p.getName();
                if ("solid".equals(tag)) {
                    Integer c = resolveColor(attr(p, "color"));
                    if (c != null) d.setColor(c);
                } else if ("stroke".equals(tag)) {
                    Float w = resolveDimenPx(attr(p, "width"));
                    Integer c = resolveColor(attr(p, "color"));
                    Float dw = resolveDimenPx(attr(p, "dashWidth"));
                    Float dg = resolveDimenPx(attr(p, "dashGap"));
                    if (w != null && c != null) {
                        if (dw != null && dg != null && dw > 0) d.setStroke(Math.round(w), c, dw, dg);
                        else d.setStroke(Math.round(w), c);
                    }
                } else if ("corners".equals(tag)) {
                    Float all = resolveDimenPx(attr(p, "radius"));
                    Float tl = resolveDimenPx(attr(p, "topLeftRadius"));
                    Float tr = resolveDimenPx(attr(p, "topRightRadius"));
                    Float br = resolveDimenPx(attr(p, "bottomRightRadius"));
                    Float bl = resolveDimenPx(attr(p, "bottomLeftRadius"));
                    if (tl != null || tr != null || br != null || bl != null) {
                        float tlv = tl != null ? tl : (all != null ? all : 0);
                        float trv = tr != null ? tr : (all != null ? all : 0);
                        float brv = br != null ? br : (all != null ? all : 0);
                        float blv = bl != null ? bl : (all != null ? all : 0);
                        d.setCornerRadii(new float[]{tlv, tlv, trv, trv, brv, brv, blv, blv});
                    } else if (all != null) {
                        d.setCornerRadius(all);
                    }
                } else if ("gradient".equals(tag)) {
                    Integer start = resolveColor(attr(p, "startColor"));
                    Integer center = resolveColor(attr(p, "centerColor"));
                    Integer end = resolveColor(attr(p, "endColor"));
                    if (start != null && end != null) {
                        d.setColors(center != null ? new int[]{start, center, end} : new int[]{start, end});
                    }
                    String type = attr(p, "type");
                    if ("radial".equals(type)) {
                        d.setGradientType(GradientDrawable.RADIAL_GRADIENT);
                        Float rr = resolveDimenPx(attr(p, "gradientRadius"));
                        if (rr != null) d.setGradientRadius(rr);
                    } else if ("sweep".equals(type)) {
                        d.setGradientType(GradientDrawable.SWEEP_GRADIENT);
                    }
                    String angleStr = attr(p, "angle");
                    if (angleStr != null) {
                        try {
                            int angle = ((int) Float.parseFloat(angleStr) % 360 + 360) % 360;
                            GradientDrawable.Orientation o = GradientDrawable.Orientation.LEFT_RIGHT;
                            switch (angle) {
                                case 45: o = GradientDrawable.Orientation.BL_TR; break;
                                case 90: o = GradientDrawable.Orientation.BOTTOM_TOP; break;
                                case 135: o = GradientDrawable.Orientation.BR_TL; break;
                                case 180: o = GradientDrawable.Orientation.RIGHT_LEFT; break;
                                case 225: o = GradientDrawable.Orientation.TR_BL; break;
                                case 270: o = GradientDrawable.Orientation.TOP_BOTTOM; break;
                                case 315: o = GradientDrawable.Orientation.TL_BR; break;
                            }
                            d.setOrientation(o);
                        } catch (NumberFormatException ignored) {}
                    }
                } else if ("size".equals(tag)) {
                    Float w = resolveDimenPx(attr(p, "width"));
                    Float h = resolveDimenPx(attr(p, "height"));
                    if (w != null || h != null) d.setSize(w != null ? Math.round(w) : -1, h != null ? Math.round(h) : -1);
                }
            }
            ev = p.next();
        }
        return d;
    }

    private Drawable parseSelector(XmlPullParser p, int depth) throws Exception {
        StateListDrawable sld = new StateListDrawable();
        Drawable fallback = null;
        int startDepth = p.getDepth();
        int ev = p.next();
        while (!(ev == XmlPullParser.END_TAG && p.getDepth() == startDepth) && ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG && "item".equals(p.getName())) {
                String drawableRef = attr(p, "drawable");
                Drawable child = resolveDrawable(drawableRef, depth + 1);
                if (child == null) child = parseNestedDrawable(p, depth + 1);
                if (child != null) {
                    boolean pressed = "true".equals(attr(p, "state_pressed"));
                    boolean checked = "true".equals(attr(p, "state_checked"));
                    boolean enabledFalse = "false".equals(attr(p, "state_enabled"));
                    boolean selected = "true".equals(attr(p, "state_selected"));
                    if (pressed) sld.addState(new int[]{android.R.attr.state_pressed}, child);
                    else if (checked) sld.addState(new int[]{android.R.attr.state_checked}, child);
                    else if (selected) sld.addState(new int[]{android.R.attr.state_selected}, child);
                    else if (enabledFalse) sld.addState(new int[]{-android.R.attr.state_enabled}, child);
                    else fallback = child;
                }
            }
            ev = p.next();
        }
        if (fallback != null) sld.addState(new int[0], fallback);
        return fallback != null ? fallback : sld;
    }

    private Drawable parseLayerList(XmlPullParser p, int depth) throws Exception {
        List<Drawable> layers = new ArrayList<>();
        int startDepth = p.getDepth();
        int ev = p.next();
        while (!(ev == XmlPullParser.END_TAG && p.getDepth() == startDepth) && ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG && "item".equals(p.getName())) {
                Drawable child = resolveDrawable(attr(p, "drawable"), depth + 1);
                if (child == null) child = parseNestedDrawable(p, depth + 1);
                if (child != null) layers.add(child);
            }
            ev = p.next();
        }
        if (layers.isEmpty()) return null;
        return new LayerDrawable(layers.toArray(new Drawable[0]));
    }

    private Drawable parseRipple(XmlPullParser p, int depth) throws Exception {
        Integer rippleColor = resolveColor(attr(p, "color"));
        Drawable content = null;
        int startDepth = p.getDepth();
        int ev = p.next();
        while (!(ev == XmlPullParser.END_TAG && p.getDepth() == startDepth) && ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG && "item".equals(p.getName())) {
                String id = attr(p, "id");
                if (id == null || !id.contains("mask")) {
                    content = resolveDrawable(attr(p, "drawable"), depth + 1);
                    if (content == null) content = parseNestedDrawable(p, depth + 1);
                }
            }
            ev = p.next();
        }
        if (content != null && rippleColor != null) {
            return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, null);
        }
        return content;
    }

    private Drawable parseInset(XmlPullParser p, int depth) throws Exception {
        Drawable child = resolveDrawable(attr(p, "drawable"), depth + 1);
        Float inset = resolveDimenPx(attr(p, "inset"));
        Float iL = resolveDimenPx(attr(p, "insetLeft"));
        Float iT = resolveDimenPx(attr(p, "insetTop"));
        Float iR = resolveDimenPx(attr(p, "insetRight"));
        Float iB = resolveDimenPx(attr(p, "insetBottom"));
        int base = inset != null ? Math.round(inset) : 0;
        if (child == null) {
            int startDepth = p.getDepth();
            int ev = p.next();
            while (!(ev == XmlPullParser.END_TAG && p.getDepth() == startDepth) && ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    child = parseShapeOrNested(p, depth + 1);
                    if (child != null) break;
                }
                ev = p.next();
            }
        }
        if (child == null) return null;
        if (iL != null || iT != null || iR != null || iB != null) {
            return new InsetDrawable(child,
                    iL != null ? Math.round(iL) : base,
                    iT != null ? Math.round(iT) : base,
                    iR != null ? Math.round(iR) : base,
                    iB != null ? Math.round(iB) : base);
        }
        return new InsetDrawable(child, base);
    }

    private Drawable parseNestedDrawable(XmlPullParser p, int depth) throws Exception {
        int startDepth = p.getDepth();
        int ev = p.next();
        while (!(ev == XmlPullParser.END_TAG && p.getDepth() == startDepth) && ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                Drawable d = parseShapeOrNested(p, depth);
                if (d != null) return d;
            }
            ev = p.next();
        }
        return null;
    }

    private Drawable parseVector(XmlPullParser p) throws Exception {
        Float wPx = resolveDimenPx(attr(p, "width"));
        Float hPx = resolveDimenPx(attr(p, "height"));
        float vpW = parseFloat(attr(p, "viewportWidth"), 24f);
        float vpH = parseFloat(attr(p, "viewportHeight"), 24f);
        Integer tint = resolveColor(attr(p, "tint"));

        int bmpW = Math.max(1, Math.min(512, wPx != null ? Math.round(wPx) : Math.round(24 * metrics.density)));
        int bmpH = Math.max(1, Math.min(512, hPx != null ? Math.round(hPx) : Math.round(24 * metrics.density)));

        Bitmap bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        canvas.scale(bmpW / vpW, bmpH / vpH);

        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        int startDepth = p.getDepth();
        int ev = p.next();
        while (!(ev == XmlPullParser.END_TAG && p.getDepth() == startDepth) && ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                String tag = p.getName();
                if ("group".equals(tag)) {
                    canvas.save();
                    float tx = parseFloat(attr(p, "translateX"), 0f);
                    float ty = parseFloat(attr(p, "translateY"), 0f);
                    float px = parseFloat(attr(p, "pivotX"), 0f);
                    float py = parseFloat(attr(p, "pivotY"), 0f);
                    float sx = parseFloat(attr(p, "scaleX"), 1f);
                    float sy = parseFloat(attr(p, "scaleY"), 1f);
                    float rot = parseFloat(attr(p, "rotation"), 0f);
                    canvas.translate(tx + px, ty + py);
                    canvas.rotate(rot);
                    canvas.scale(sx, sy);
                    canvas.translate(-px, -py);
                } else if ("path".equals(tag)) {
                    String data = attr(p, "pathData");
                    if (data != null && !data.isEmpty()) {
                        Path path = SvgPath.parse(data);
                        String fillType = attr(p, "fillType");
                        if ("evenOdd".equals(fillType)) path.setFillType(Path.FillType.EVEN_ODD);

                        Integer fill = resolveColor(attr(p, "fillColor"));
                        float fillAlpha = parseFloat(attr(p, "fillAlpha"), 1f);
                        if (fill != null && Color.alpha(fill) > 0) {
                            paint.setStyle(Paint.Style.FILL);
                            paint.setColor(applyAlpha(fill, fillAlpha));
                            canvas.drawPath(path, paint);
                        }

                        Integer stroke = resolveColor(attr(p, "strokeColor"));
                        float strokeWidth = parseFloat(attr(p, "strokeWidth"), 0f);
                        float strokeAlpha = parseFloat(attr(p, "strokeAlpha"), 1f);
                        if (stroke != null && strokeWidth > 0 && Color.alpha(stroke) > 0) {
                            paint.setStyle(Paint.Style.STROKE);
                            paint.setColor(applyAlpha(stroke, strokeAlpha));
                            paint.setStrokeWidth(strokeWidth);
                            String cap = attr(p, "strokeLineCap");
                            paint.setStrokeCap("round".equals(cap) ? Paint.Cap.ROUND
                                    : "square".equals(cap) ? Paint.Cap.SQUARE : Paint.Cap.BUTT);
                            String join = attr(p, "strokeLineJoin");
                            paint.setStrokeJoin("round".equals(join) ? Paint.Join.ROUND
                                    : "bevel".equals(join) ? Paint.Join.BEVEL : Paint.Join.MITER);
                            canvas.drawPath(path, paint);
                        }
                    }
                }
            } else if (ev == XmlPullParser.END_TAG && "group".equals(p.getName())) {
                canvas.restore();
            }
            ev = p.next();
        }
        BitmapDrawable out = new BitmapDrawable(context.getResources(), bmp);
        if (tint != null) out.setTint(tint);
        return out;
    }

    List<MenuItemDef> parseMenu(String menuRef) {
        List<MenuItemDef> items = new ArrayList<>();
        if (menuRef == null || !menuRef.startsWith("@menu/")) return items;
        File f = menus.get(menuRef.substring(6));
        if (f == null || !f.isFile()) return items;
        try (FileInputStream in = new FileInputStream(f)) {
            XmlPullParser p = newParser(in);
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && "item".equals(p.getName())) {
                    MenuItemDef def = new MenuItemDef();
                    def.id = attr(p, "id");
                    def.title = resolveString(attr(p, "title"));
                    def.icon = attr(p, "icon");
                    items.add(def);
                }
                ev = p.next();
            }
        } catch (Throwable ignored) {}
        return items;
    }

    private static int applyAlpha(int color, float alpha) {
        int a = Math.max(0, Math.min(255, Math.round(Color.alpha(color) * alpha)));
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
    }

    private static float parseFloat(String val, float def) {
        if (val == null || val.isEmpty()) return def;
        try { return Float.parseFloat(val.trim()); } catch (NumberFormatException e) { return def; }
    }

    private static String attr(XmlPullParser p, String name) {
        String v = p.getAttributeValue("http://schemas.android.com/apk/res/android", name);
        return v != null ? v : p.getAttributeValue(null, name);
    }

    private int systemResId(String name, String type) {
        try {
            return Resources.getSystem().getIdentifier(name, type, "android");
        } catch (Throwable e) {
            return 0;
        }
    }

    static XmlPullParser newParser(FileInputStream in) throws Exception {
        XmlPullParserFactory f = XmlPullParserFactory.newInstance();
        f.setNamespaceAware(true);
        XmlPullParser p = f.newPullParser();
        p.setInput(new InputStreamReader(in, StandardCharsets.UTF_8));
        return p;
    }

    static XmlPullParser newParser(String xml) throws Exception {
        XmlPullParserFactory f = XmlPullParserFactory.newInstance();
        f.setNamespaceAware(true);
        XmlPullParser p = f.newPullParser();
        p.setInput(new java.io.StringReader(xml));
        return p;
    }

    private static String readInnerText(XmlPullParser p) throws Exception {
        StringBuilder sb = new StringBuilder();
        int depth = p.getDepth();
        int ev = p.next();
        while (!(ev == XmlPullParser.END_TAG && p.getDepth() == depth) && ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.TEXT) sb.append(p.getText());
            ev = p.next();
        }
        return sb.toString();
    }

    private static String unescapeString(String s) {
        if (s == null) return "";
        s = s.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").replace("&quot;", "\"").replace("&apos;", "'");
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                if (n == 'n') out.append('\n');
                else if (n == 't') out.append('\t');
                else out.append(n);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /** Minimal SVG/Android vector pathData parser (M/m/L/l/H/h/V/v/C/c/S/s/Q/q/T/t/A/a/Z/z). */
    private static final class SvgPath {
        private final String s;
        private int i;
        private final int n;

        private SvgPath(String s) {
            this.s = s;
            this.n = s.length();
        }

        static Path parse(String data) {
            Path path = new Path();
            SvgPath sp = new SvgPath(data);
            float cx = 0, cy = 0, sx = 0, sy = 0, lastCtrlX = 0, lastCtrlY = 0;
            char cmd = 0, prevCmd = 0;
            while (sp.skip()) {
                char ch = sp.s.charAt(sp.i);
                if (Character.isLetter(ch)) {
                    cmd = ch;
                    sp.i++;
                } else if (cmd == 0) {
                    break;
                } else if (cmd == 'M') {
                    cmd = 'L';
                } else if (cmd == 'm') {
                    cmd = 'l';
                }
                switch (cmd) {
                    case 'M':
                        cx = sp.num(); cy = sp.num();
                        path.moveTo(cx, cy); sx = cx; sy = cy; break;
                    case 'm':
                        cx += sp.num(); cy += sp.num();
                        path.moveTo(cx, cy); sx = cx; sy = cy; break;
                    case 'L':
                        cx = sp.num(); cy = sp.num();
                        path.lineTo(cx, cy); break;
                    case 'l':
                        cx += sp.num(); cy += sp.num();
                        path.lineTo(cx, cy); break;
                    case 'H':
                        cx = sp.num(); path.lineTo(cx, cy); break;
                    case 'h':
                        cx += sp.num(); path.lineTo(cx, cy); break;
                    case 'V':
                        cy = sp.num(); path.lineTo(cx, cy); break;
                    case 'v':
                        cy += sp.num(); path.lineTo(cx, cy); break;
                    case 'C': {
                        float x1 = sp.num(), y1 = sp.num(), x2 = sp.num(), y2 = sp.num();
                        float x = sp.num(), y = sp.num();
                        path.cubicTo(x1, y1, x2, y2, x, y);
                        lastCtrlX = x2; lastCtrlY = y2; cx = x; cy = y; break;
                    }
                    case 'c': {
                        float x1 = cx + sp.num(), y1 = cy + sp.num();
                        float x2 = cx + sp.num(), y2 = cy + sp.num();
                        float x = cx + sp.num(), y = cy + sp.num();
                        path.cubicTo(x1, y1, x2, y2, x, y);
                        lastCtrlX = x2; lastCtrlY = y2; cx = x; cy = y; break;
                    }
                    case 'S': {
                        float x1 = (prevCmd == 'C' || prevCmd == 'c' || prevCmd == 'S' || prevCmd == 's')
                                ? 2 * cx - lastCtrlX : cx;
                        float y1 = (prevCmd == 'C' || prevCmd == 'c' || prevCmd == 'S' || prevCmd == 's')
                                ? 2 * cy - lastCtrlY : cy;
                        float x2 = sp.num(), y2 = sp.num(), x = sp.num(), y = sp.num();
                        path.cubicTo(x1, y1, x2, y2, x, y);
                        lastCtrlX = x2; lastCtrlY = y2; cx = x; cy = y; break;
                    }
                    case 's': {
                        float x1 = (prevCmd == 'C' || prevCmd == 'c' || prevCmd == 'S' || prevCmd == 's')
                                ? 2 * cx - lastCtrlX : cx;
                        float y1 = (prevCmd == 'C' || prevCmd == 'c' || prevCmd == 'S' || prevCmd == 's')
                                ? 2 * cy - lastCtrlY : cy;
                        float x2 = cx + sp.num(), y2 = cy + sp.num();
                        float x = cx + sp.num(), y = cy + sp.num();
                        path.cubicTo(x1, y1, x2, y2, x, y);
                        lastCtrlX = x2; lastCtrlY = y2; cx = x; cy = y; break;
                    }
                    case 'Q': {
                        float x1 = sp.num(), y1 = sp.num(), x = sp.num(), y = sp.num();
                        path.quadTo(x1, y1, x, y);
                        lastCtrlX = x1; lastCtrlY = y1; cx = x; cy = y; break;
                    }
                    case 'q': {
                        float x1 = cx + sp.num(), y1 = cy + sp.num();
                        float x = cx + sp.num(), y = cy + sp.num();
                        path.quadTo(x1, y1, x, y);
                        lastCtrlX = x1; lastCtrlY = y1; cx = x; cy = y; break;
                    }
                    case 'T': {
                        float x1 = (prevCmd == 'Q' || prevCmd == 'q' || prevCmd == 'T' || prevCmd == 't')
                                ? 2 * cx - lastCtrlX : cx;
                        float y1 = (prevCmd == 'Q' || prevCmd == 'q' || prevCmd == 'T' || prevCmd == 't')
                                ? 2 * cy - lastCtrlY : cy;
                        float x = sp.num(), y = sp.num();
                        path.quadTo(x1, y1, x, y);
                        lastCtrlX = x1; lastCtrlY = y1; cx = x; cy = y; break;
                    }
                    case 't': {
                        float x1 = (prevCmd == 'Q' || prevCmd == 'q' || prevCmd == 'T' || prevCmd == 't')
                                ? 2 * cx - lastCtrlX : cx;
                        float y1 = (prevCmd == 'Q' || prevCmd == 'q' || prevCmd == 'T' || prevCmd == 't')
                                ? 2 * cy - lastCtrlY : cy;
                        float x = cx + sp.num(), y = cy + sp.num();
                        path.quadTo(x1, y1, x, y);
                        lastCtrlX = x1; lastCtrlY = y1; cx = x; cy = y; break;
                    }
                    case 'A':
                    case 'a': {
                        float rx = sp.num(), ry = sp.num(), rot = sp.num();
                        boolean large = sp.flag();
                        boolean sweep = sp.flag();
                        float x = sp.num(), y = sp.num();
                        if (cmd == 'a') { x += cx; y += cy; }
                        drawArc(path, cx, cy, x, y, rx, ry, rot, large, sweep);
                        cx = x; cy = y; break;
                    }
                    case 'Z':
                    case 'z':
                        path.close(); cx = sx; cy = sy; break;
                    default:
                        return path;
                }
                prevCmd = cmd;
            }
            return path;
        }

        private boolean skip() {
            while (i < n) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == ',') i++;
                else return true;
            }
            return false;
        }

        private boolean flag() {
            if (!skip()) return false;
            char c = s.charAt(i);
            if (c == '0' || c == '1') {
                i++;
                return c == '1';
            }
            return false;
        }

        private float num() {
            if (!skip()) return 0f;
            int start = i;
            if (i < n && (s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
            boolean dot = false;
            while (i < n) {
                char c = s.charAt(i);
                if (c >= '0' && c <= '9') i++;
                else if (c == '.' && !dot) { dot = true; i++; }
                else if ((c == 'e' || c == 'E') && i > start) {
                    i++;
                    if (i < n && (s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
                } else break;
            }
            try { return Float.parseFloat(s.substring(start, i)); } catch (NumberFormatException e) { return 0f; }
        }

        private static void drawArc(Path p, float x0, float y0, float x, float y,
                                    float rx, float ry, float theta, boolean large, boolean sweep) {
            double rad = Math.toRadians(theta);
            double cosT = Math.cos(rad), sinT = Math.sin(rad);
            double dx = (x0 - x) / 2.0, dy = (y0 - y) / 2.0;
            double x1p = cosT * dx + sinT * dy;
            double y1p = -sinT * dx + cosT * dy;
            rx = Math.abs(rx); ry = Math.abs(ry);
            if (rx == 0 || ry == 0) { p.lineTo(x, y); return; }
            double rx2 = rx * rx, ry2 = ry * ry, x1p2 = x1p * x1p, y1p2 = y1p * y1p;
            double lambda = x1p2 / rx2 + y1p2 / ry2;
            if (lambda > 1) {
                double sc = Math.sqrt(lambda);
                rx *= sc; ry *= sc;
                rx2 = rx * rx; ry2 = ry * ry;
            }
            double sign = (large == sweep) ? -1 : 1;
            double num = Math.max(0, rx2 * ry2 - rx2 * y1p2 - ry2 * x1p2);
            double den = rx2 * y1p2 + ry2 * x1p2;
            double coef = den == 0 ? 0 : sign * Math.sqrt(num / den);
            double cxp = coef * (rx * y1p / ry);
            double cyp = coef * -(ry * x1p / rx);
            double cx = cosT * cxp - sinT * cyp + (x0 + x) / 2.0;
            double cy = sinT * cxp + cosT * cyp + (y0 + y) / 2.0;
            double ux = (x1p - cxp) / rx, uy = (y1p - cyp) / ry;
            double vx = (-x1p - cxp) / rx, vy = (-y1p - cyp) / ry;
            double a1 = Math.atan2(uy, ux);
            double da = Math.atan2(ux * vy - uy * vx, ux * vx + uy * vy);
            if (!sweep && da > 0) da -= 2 * Math.PI;
            else if (sweep && da < 0) da += 2 * Math.PI;
            int segs = Math.max(1, (int) Math.ceil(Math.abs(da) / (Math.PI / 6)));
            double step = da / segs;
            for (int k = 1; k <= segs; k++) {
                double ang = a1 + step * k;
                double px = cx + rx * Math.cos(ang) * cosT - ry * Math.sin(ang) * sinT;
                double py = cy + rx * Math.cos(ang) * sinT + ry * Math.sin(ang) * cosT;
                p.lineTo((float) px, (float) py);
            }
        }
    }
}
