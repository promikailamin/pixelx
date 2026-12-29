package pro.pixelx.editor;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The names that will be in the project's R class, read from its res/ folders without building. */
final class ResourceIndex {
    private static final Pattern NEW_ID = Pattern.compile("@\\+id/([\\w.]+)");
    private static final Pattern VALUE = Pattern.compile(
            "<(string|color|dimen|style|bool|integer|plurals|string-array|integer-array|array|attr|declare-styleable|item|id)"
                    + "\\s[^>]*?\\bname\\s*=\\s*\"([\\w.:]+)\"[^>]*>", Pattern.DOTALL);
    private static final Pattern ITEM_TYPE = Pattern.compile("\\btype\\s*=\\s*\"(\\w+)\"");
    private static final Pattern COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);

    private ResourceIndex() {}

    /** Resource type -> names, both sorted. */
    static Map<String, TreeSet<String>> scan(List<File> resDirs) {
        Map<String, TreeSet<String>> out = new TreeMap<>();
        for (File res : resDirs) {
            File[] folders = res.listFiles(File::isDirectory);
            if (folders == null) continue;
            for (File folder : folders) {
                String type = folder.getName().split("-", 2)[0];
                File[] files = folder.listFiles(File::isFile);
                if (files == null) continue;
                for (File file : files) {
                    String name = file.getName();
                    if (name.startsWith(".")) continue;
                    if (!type.equals("values")) {
                        int dot = name.indexOf('.');        // also for name.9.png
                        add(out, type, dot < 0 ? name : name.substring(0, dot));
                    }
                    if (name.endsWith(".xml") && file.length() < 1_000_000) read(file, type.equals("values"), out);
                }
            }
        }
        return out;
    }

    private static void read(File file, boolean values, Map<String, TreeSet<String>> out) {
        String xml;
        try {
            xml = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return;
        }
        xml = COMMENT.matcher(xml).replaceAll("");
        Matcher m = NEW_ID.matcher(xml);
        while (m.find()) add(out, "id", m.group(1));
        if (!values) return;
        m = VALUE.matcher(xml);
        while (m.find()) {
            String type = m.group(1), name = m.group(2);
            if (name.contains(":")) continue;              // an android: attribute or style item
            if (type.equals("item")) {
                Matcher t = ITEM_TYPE.matcher(m.group());
                if (!t.find()) continue;                   // an item inside a style
                type = t.group(1);
            } else if (type.endsWith("array")) {
                type = "array";
            } else if (type.equals("declare-styleable")) {
                type = "styleable";
            }
            add(out, type, name);
        }
    }

    private static void add(Map<String, TreeSet<String>> out, String type, String name) {
        out.computeIfAbsent(type, k -> new TreeSet<>()).add(name.replace('.', '_'));
    }
}
