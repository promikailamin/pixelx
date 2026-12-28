package pro.pixelx.pipeline;

import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * "viewBinding": true — writes {@code <package>.databinding.XxxBinding} for every layout, the
 * same names and methods Gradle gives.
 */
final class ViewBindingWriter {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String TOOLS = "http://schemas.android.com/tools";

    /** What one layout name looks like across layout, layout-land, ... */
    private static final class Layout {
        int configurations;
        boolean merge, ignore;
        String root;
        /** id -> view type, or "@layout_name" for an include. */
        final Map<String, String> ids = new LinkedHashMap<>();
        final Map<String, Integer> seen = new LinkedHashMap<>();
    }

    private ViewBindingWriter() {}

    /**
     * @param r_package where R lives
     * @param with_interface write androidx.viewbinding.ViewBinding too: no library brought it
     */
    static File write(List<File> res_dirs, String r_package, boolean with_interface, File into) throws Exception {
        Files2.delete_recursively(into);
        Files2.mkdirs(into);
        Map<String, Layout> layouts = new TreeMap<>();
        for (File res : res_dirs) {
            File[] folders = res.listFiles(File::isDirectory);
            if (folders == null) continue;
            for (File folder : folders) {
                if (!folder.getName().equals("layout") && !folder.getName().startsWith("layout-")) continue;
                File[] files = folder.listFiles();
                if (files == null) continue;
                for (File file : files) {
                    if (!file.getName().endsWith(".xml")) continue;
                    String name = file.getName().substring(0, file.getName().length() - 4);
                    read(file, layouts.computeIfAbsent(name, k -> new Layout()));
                }
            }
        }
        if (with_interface) {
            save(into, "androidx.viewbinding", "ViewBinding", "package androidx.viewbinding;\n\n"
                    + "public interface ViewBinding {\n    android.view.View getRoot();\n}\n");
        }
        String pkg = r_package + ".databinding";
        for (Map.Entry<String, Layout> e : layouts.entrySet()) {
            if (e.getValue().ignore) continue;
            save(into, pkg, class_name(e.getKey()), source(pkg, r_package, e.getKey(), e.getValue(), layouts));
        }
        return into;
    }

    private static void read(File file, Layout layout) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Element root = factory.newDocumentBuilder().parse(file).getDocumentElement();
        layout.configurations++;
        layout.ignore |= "true".equals(root.getAttributeNS(TOOLS, "viewBindingIgnore"));
        String tag = root.getTagName();
        layout.merge = tag.equals("merge");
        String type = layout.merge ? "android.view.View" : type_of(root);
        if (type == null) type = "android.view.View";
        // different roots in different configurations only share View
        layout.root = layout.root == null || layout.root.equals(type) ? type : "android.view.View";
        List<String> found = new ArrayList<>();
        walk(root, layout, found, true);
        for (String id : found) layout.seen.merge(id, 1, Integer::sum);
    }

    private static void walk(Element e, Layout layout, List<String> found, boolean is_root) {
        String id = e.getAttributeNS(ANDROID, "id");
        if (id.startsWith("@+id/") || id.startsWith("@id/")) {
            id = id.substring(id.indexOf('/') + 1);
            String type = e.getTagName().equals("include")
                    ? "@" + e.getAttribute("layout").replaceAll(".*/", "")
                    : type_of(e);
            if (type != null && !found.contains(id)) {
                found.add(id);
                String before = layout.ids.put(id, type);
                if (before != null && !before.equals(type)) layout.ids.put(id, "android.view.View");
            }
        }
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element) walk((Element) n, layout, found, false);
        }
    }

    /** The Java type of a layout tag; null for tags that are not views. */
    private static String type_of(Element e) {
        String tag = e.getTagName();
        if (tag.equals("view")) tag = e.getAttribute("class");
        switch (tag) {
            case "merge": case "include": case "fragment": case "requestFocus": case "tag": case "data": case "":
                return null;
            case "View": case "ViewGroup": case "ViewStub": case "SurfaceView": case "TextureView":
                return "android.view." + tag;
            case "WebView":
                return "android.webkit.WebView";
            default:
                return tag.indexOf('.') < 0 ? "android.widget." + tag : tag.replace('$', '.');
        }
    }

    private static String source(String pkg, String r_package, String name, Layout layout,
                                 Map<String, Layout> layouts) throws IOException {
        String cls = class_name(name);
        StringBuilder fields = new StringBuilder(), params = new StringBuilder(), assign = new StringBuilder();
        StringBuilder find = new StringBuilder(), args = new StringBuilder("root");
        for (Map.Entry<String, String> id : layout.ids.entrySet()) {
            String field = camel(id.getKey(), false), type = id.getValue();
            boolean optional = layout.seen.getOrDefault(id.getKey(), 0) < layout.configurations;
            String included = null;
            if (type.startsWith("@")) {
                Layout other = layouts.get(type.substring(1));
                if (other == null || other.ignore) type = "android.view.View";
                else type = included = class_name(type.substring(1));
            }
            String key = id.getKey().replace('.', '_');
            fields.append("    public final ").append(type).append(' ').append(field).append(";\n");
            params.append(", ").append(type).append(' ').append(field);
            assign.append("        this.").append(field).append(" = ").append(field).append(";\n");
            args.append(", ").append(field);
            String view = included != null ? field + "View" : field;
            String declared = included != null ? "android.view.View" : type;
            find.append("        ").append(declared).append(' ').append(view).append(" = ")
                    .append(declared.equals("android.view.View") ? "" : "(" + declared + ") ")
                    .append("root.findViewById(").append(r_package).append(".R.id.").append(key).append(");\n");
            if (!optional) {
                find.append("        if (").append(view).append(" == null) throw new NullPointerException(\"Missing view ")
                        .append(key).append("\");\n");
            }
            if (included != null) {
                find.append("        ").append(included).append(' ').append(field).append(" = ").append(view)
                        .append(" == null ? null : ").append(included).append(".bind(").append(view).append(");\n");
            }
        }
        StringBuilder out = new StringBuilder("package " + pkg + ";\n\npublic final class " + cls
                + " implements androidx.viewbinding.ViewBinding {\n");
        out.append("    private final ").append(layout.root).append(" rootView;\n").append(fields);
        out.append("\n    private ").append(cls).append('(').append(layout.root).append(" rootView")
                .append(params).append(") {\n        this.rootView = rootView;\n").append(assign).append("    }\n");
        out.append("\n    @Override\n    public ").append(layout.root).append(" getRoot() {\n        return rootView;\n    }\n");
        String resource = r_package + ".R.layout." + name;
        if (layout.merge) {
            out.append("\n    public static ").append(cls).append(" inflate(android.view.LayoutInflater inflater, ")
                    .append("android.view.ViewGroup parent) {\n        inflater.inflate(").append(resource)
                    .append(", parent);\n        return bind(parent);\n    }\n");
        } else {
            out.append("\n    public static ").append(cls).append(" inflate(android.view.LayoutInflater inflater) {\n")
                    .append("        return inflate(inflater, null, false);\n    }\n")
                    .append("\n    public static ").append(cls).append(" inflate(android.view.LayoutInflater inflater, ")
                    .append("android.view.ViewGroup parent, boolean attachToParent) {\n")
                    .append("        android.view.View root = inflater.inflate(").append(resource)
                    .append(", parent, false);\n        if (attachToParent) parent.addView(root);\n")
                    .append("        return bind(root);\n    }\n");
        }
        out.append("\n    public static ").append(cls).append(" bind(android.view.View root) {\n").append(find)
                .append("        return new ").append(cls).append('(')
                .append(layout.root.equals("android.view.View") ? "" : "(" + layout.root + ") ")
                .append(args).append(");\n    }\n}\n");
        return out.toString();
    }

    static String class_name(String layout) {
        return camel(layout, true) + "Binding";
    }

    private static String camel(String name, boolean upper) {
        StringBuilder out = new StringBuilder();
        for (char c : name.toCharArray()) {
            if (c == '_' || c == '.') {
                upper = true;
            } else {
                out.append(upper ? Character.toUpperCase(c) : c);
                upper = false;
            }
        }
        return out.toString();
    }

    private static void save(File into, String pkg, String cls, String source) throws IOException {
        File file = new File(into, pkg.replace('.', '/') + "/" + cls + ".java");
        Files2.mkdirs(file.getParentFile());
        Files.write(file.toPath(), source.getBytes(StandardCharsets.UTF_8));
    }
}
