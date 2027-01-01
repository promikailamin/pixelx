package pro.pixelx.editor;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Knows the whole project and tells a completion model the part of it that matters for one file.
 *
 * <p>{@link #refresh} reads every source, layout, values file and the manifest once; later calls
 * read only what changed. {@link #summary} picks from that, by how close it is to the code being
 * written, as much as fits a budget of characters, and writes it as comment lines. The lines come
 * in an order that does not depend on the ranking, so a model that keeps what it has read does not
 * have to read them again for every keystroke. Plain Java, see tools/test.
 */
public final class ContextSummaryEngine {
    private static final int MAX_FILES = 3000, MAX_BYTES = 1_000_000, MAX_LINE = 600;
    /** As much of the code before the cursor as PixelX AI reads; what is above may be cut off. */
    private static final int SEEN = 3000;

    static final class Type {
        String name, parent;
        final List<String> members = new ArrayList<>();      // visible to other classes
        final List<String> hidden = new ArrayList<>();       // private ones, for the file itself
    }

    private static final class Entry {
        long stamp, length;
        String pack = "";
        final List<Type> types = new ArrayList<>();
        final List<String> widgets = new ArrayList<>();      // of a layout: "TextView id=title"
        final Map<String, List<String>> values = new HashMap<>();
        final List<String> components = new ArrayList<>();   // of the manifest
    }

    private volatile Map<String, Entry> entries = new TreeMap<>();

    /** Reads what is new or changed below the folder. Safe to call from a background thread. */
    public synchronized void refresh(File folder) {
        Map<String, Entry> old = entries, now = new TreeMap<>();
        Deque<File> dirs = new ArrayDeque<>();
        dirs.add(folder);
        while (!dirs.isEmpty() && now.size() < MAX_FILES) {
            File[] files = dirs.pop().listFiles();
            if (files == null) continue;
            for (File file : files) {
                String name = file.getName();
                if (name.startsWith(".")) continue;
                if (file.isDirectory()) {
                    if (!name.equals("build") && !name.equals("out") && !name.equals("bin")) dirs.add(file);
                    continue;
                }
                String kind = kind(file);
                if (kind == null || file.length() > MAX_BYTES || now.size() >= MAX_FILES) continue;
                String path = file.getAbsolutePath();
                Entry entry = old.get(path);
                if (entry == null || entry.stamp != file.lastModified() || entry.length != file.length()) {
                    entry = read(file, kind);
                    if (entry == null) continue;
                }
                now.put(path, entry);
            }
        }
        entries = now;
    }

    private static String kind(File file) {
        String name = file.getName();
        if (name.endsWith(".java")) return "java";
        if (name.endsWith(".kt")) return "kotlin";
        if (name.equals("AndroidManifest.xml")) return "manifest";
        File dir = file.getParentFile();
        String type = dir.getName().split("-", 2)[0];
        File res = dir.getParentFile();
        if (res == null || !res.getName().equals("res")) return null;
        if (type.equals("layout") && name.endsWith(".xml")) return dir.getName().equals("layout") ? "layout" : null;
        if (type.equals("values") && name.endsWith(".xml")) return dir.getName().equals("values") ? "values" : null;
        return type.equals("drawable") || type.equals("mipmap") || type.equals("menu") || type.equals("raw")
                || type.equals("anim") || type.equals("xml") ? "res:" + type : null;
    }

    private static Entry read(File file, String kind) {
        Entry entry = new Entry();
        entry.stamp = file.lastModified();
        entry.length = file.length();
        if (kind.startsWith("res:")) {
            String name = file.getName();
            int dot = name.indexOf('.');
            entry.values.put(kind.substring(4), java.util.Collections.singletonList(dot < 0 ? name : name.substring(0, dot)));
            return entry;
        }
        String text;
        try {
            text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
        if (kind.equals("java") || kind.equals("kotlin")) {
            List<String> code = strip(java.util.Arrays.asList(text.split("\r?\n")));
            for (String line : code) {
                Matcher m = PACKAGE.matcher(line);
                if (m.find()) {
                    entry.pack = m.group(1);
                    break;
                }
            }
            entry.types.addAll(kind.equals("java") ? java(code) : kotlin(code));
            return entry;
        }
        text = XML_COMMENT.matcher(text).replaceAll("");
        if (kind.equals("layout")) {
            String name = file.getName().substring(0, file.getName().length() - 4);
            entry.values.put("layout", java.util.Collections.singletonList(name));
            for (Matcher m = WIDGET.matcher(text); m.find() && entry.widgets.size() < 40; ) {
                String tag = m.group(1);
                entry.widgets.add(tag.substring(tag.lastIndexOf('.') + 1) + " id=" + m.group(2));
            }
        } else if (kind.equals("values")) {
            for (Matcher m = VALUE.matcher(text); m.find(); ) {
                String type = m.group(1).endsWith("array") ? "array" : m.group(1);
                entry.values.computeIfAbsent(type, k -> new ArrayList<>()).add(m.group(2).replace('.', '_'));
            }
        } else {
            Matcher p = MANIFEST_PACKAGE.matcher(text);
            if (p.find()) entry.pack = p.group(1);
            for (Matcher m = COMPONENT.matcher(text); m.find() && entry.components.size() < 12; )
                entry.components.add(m.group(1) + " " + m.group(2).substring(m.group(2).lastIndexOf('.') + 1));
        }
        return entry;
    }

    // ---- reading code ----

    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)");
    private static final Pattern XML_COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);
    private static final Pattern WIDGET =
            Pattern.compile("<([\\w.]+)\\b[^<>]*?\\bandroid:id\\s*=\\s*\"@\\+id/(\\w+)\"");
    private static final Pattern VALUE = Pattern.compile(
            "<(string|color|dimen|style|bool|integer|string-array|integer-array|array)\\s[^>]*?\\bname\\s*=\\s*\"([\\w.]+)\"");
    private static final Pattern MANIFEST_PACKAGE = Pattern.compile("<manifest\\b[^>]*?\\bpackage\\s*=\\s*\"([\\w.]+)\"");
    private static final Pattern COMPONENT = Pattern.compile(
            "<(activity|service|receiver|provider)\\b[^>]*?\\bandroid:name\\s*=\\s*\"([\\w.$]+)\"");

    private static final Pattern TYPE = Pattern.compile("\\b(class|interface|enum|record|object)\\s+(\\w+)");
    private static final Pattern PARENT = Pattern.compile("\\bextends\\s+(?:\\w+\\.)*(\\w+)");
    private static final Pattern METHOD = Pattern.compile("^\\s*(?:@\\w+\\s+)*(?:(?:public|private|protected|static|final|abstract|synchronized|native|default)\\s+)*(?:<[^()]*>\\s+)?([\\w.]+(?:<.*>)?(?:\\[\\])*)\\s+(\\w+)\\s*\\(([^)]*)");
    private static final Pattern FIELD = Pattern.compile("^\\s*(?:@\\w+\\s+)*((?:(?:public|private|protected|static|final|volatile|transient)\\s+)*)([\\w.]+(?:<[^()=;]*>)?(?:\\[\\])*)\\s+([a-zA-Z_]\\w*)\\s*(?=[=;,])");
    private static final Pattern CONSTANTS = Pattern.compile("^\\s*([A-Z][A-Z0-9_]*(?:\\s*,\\s*[A-Z][A-Z0-9_]*)*)\\s*(?=[,;({]|$)");
    private static final Pattern KT_FUN = Pattern.compile("\\bfun\\s+(?:<[^>]*>\\s*)?(?:[\\w.]+\\.)?(\\w+)\\s*\\(([^)]*)\\)?(?:\\s*:\\s*([\\w.<>?, ]+))?");
    private static final Pattern KT_VAL = Pattern.compile("\\b(val|var)\\s+(\\w+)\\s*(?::\\s*([\\w.<>?, ]+?))?\\s*(?=[=,)]|\\bby\\b|$)");
    private static final Pattern KT_PARENT = Pattern.compile("^[^:{(]*:\\s*(?:\\w+\\.)*([A-Z]\\w*)");
    private static final Pattern NOT_A_TYPE = Pattern.compile("new|return|else|throw|public|private|protected|package|import");

    /** The lines without comments, and with the insides of strings left out. */
    private static List<String> strip(List<String> lines) {
        List<String> out = new ArrayList<>(lines.size());
        boolean comment = false;
        for (String line : lines) {
            StringBuilder b = new StringBuilder();
            char quote = 0;
            for (int i = 0; i < line.length() && b.length() < MAX_LINE; i++) {
                char c = line.charAt(i), next = i + 1 < line.length() ? line.charAt(i + 1) : 0;
                if (comment) {
                    if (c == '*' && next == '/') {
                        comment = false;
                        i++;
                    }
                } else if (quote != 0) {
                    if (c == '\\') {
                        i++;
                    } else if (c == quote) {
                        b.append(c);
                        quote = 0;
                    }
                } else if (c == '/' && next == '/') {
                    break;
                } else if (c == '/' && next == '*') {
                    comment = true;
                    i++;
                } else {
                    if (c == '"' || c == '\'') quote = c;
                    b.append(c);
                }
            }
            out.add(b.toString());
        }
        return out;
    }

    private static List<Type> java(List<String> code) {
        List<Type> all = new ArrayList<>();
        Deque<Type> owners = new ArrayDeque<>();
        Deque<Integer> depths = new ArrayDeque<>();
        Set<Type> enums = new HashSet<>();
        Type pending = null;
        int depth = 0;
        for (String line : code) {
            boolean member = !depths.isEmpty() && depth == depths.peek();
            Matcher t = TYPE.matcher(line);
            boolean declares = t.find() && !t.group(1).equals("object");
            if (declares) {
                pending = new Type();
                pending.name = t.group(2);
                Matcher p = PARENT.matcher(line);
                if (p.find() && t.group(1).equals("class")) pending.parent = p.group(1);
                if (t.group(1).equals("enum")) enums.add(pending);
                all.add(pending);
            } else if (member) {
                Type owner = owners.peek();
                Matcher m = METHOD.matcher(line);
                if (m.find() && !NOT_A_TYPE.matcher(m.group(1)).matches()) {
                    (line.matches("\\s*(?:@\\w+\\s+)*private\\b.*") ? owner.hidden : owner.members)
                            .add(m.group(1) + " " + m.group(2) + "(" + m.group(3).trim() + ")");
                } else if ((m = FIELD.matcher(line)).find() && !NOT_A_TYPE.matcher(m.group(2)).matches()) {
                    (m.group(1).contains("private") ? owner.hidden : owner.members).add(m.group(2) + " " + m.group(3));
                } else if (enums.contains(owner) && (m = CONSTANTS.matcher(line)).find()) {
                    for (String constant : m.group(1).split(",")) owner.members.add(constant.trim());
                }
            }
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c == '{') {
                    depth++;
                    if (pending != null) {
                        owners.push(pending);
                        depths.push(depth);
                        pending = null;
                    }
                } else if (c == '}') {
                    if (!depths.isEmpty() && depth == depths.peek()) {
                        owners.pop();
                        depths.pop();
                    }
                    depth--;
                }
            }
        }
        return all;
    }

    private static List<Type> kotlin(List<String> code) {
        List<Type> all = new ArrayList<>();
        Deque<Type> owners = new ArrayDeque<>();
        Deque<Integer> depths = new ArrayDeque<>();
        Type pending = null;
        int depth = 0, parens = 0;
        for (String line : code) {
            boolean member = !depths.isEmpty() && depth == depths.peek();
            Matcher t = TYPE.matcher(line);
            if (t.find() && !line.contains("::class")) {
                pending = new Type();
                pending.name = t.group(2);
                // without the constructor's arguments, what follows ":" is the parent
                String rest = line.substring(t.end());
                for (String less = ""; !less.equals(rest); ) {
                    less = rest;
                    rest = rest.replaceAll("\\([^()]*\\)", "");
                }
                Matcher p = KT_PARENT.matcher(rest);
                if (p.find()) pending.parent = p.group(1);
                all.add(pending);
                parens = 0;
            }
            // properties declared in the class or in its constructor
            if (pending != null || member && parens == 0) {
                Type owner = pending != null ? pending : owners.peek();
                List<String> into = line.contains("private ") ? owner.hidden : owner.members;
                Matcher f = KT_FUN.matcher(line);
                if (f.find()) {
                    String result = f.group(3) == null ? "" : ": " + f.group(3).trim();
                    into.add("fun " + f.group(1) + "(" + f.group(2).trim() + ")" + result);
                } else {
                    for (Matcher v = KT_VAL.matcher(line); v.find(); )
                        into.add(v.group(1) + " " + v.group(2) + (v.group(3) == null ? "" : ": " + v.group(3).trim()));
                }
            }
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c == '(') parens++;
                else if (c == ')') parens--;
                else if (c == '{') {
                    depth++;
                    if (pending != null) {
                        owners.push(pending);
                        depths.push(depth);
                        pending = null;
                    }
                } else if (c == '}') {
                    if (!depths.isEmpty() && depth == depths.peek()) {
                        owners.pop();
                        depths.pop();
                    }
                    depth--;
                }
            }
            if (pending != null && parens <= 0 && !line.trim().endsWith(",") && !line.trim().endsWith("(")
                    && !line.trim().endsWith(":")) pending = null;    // a class without a body
        }
        return all;
    }

    // ---- the summary ----

    private static final Pattern WORD = Pattern.compile("\\b[A-Za-z_]\\w*\\b");
    private static final Pattern RESOURCE = Pattern.compile("\\bR\\.(\\w+)\\b");

    private static final class Fact {
        final String line;
        final int group, rank;           // group: where it stands in the text; rank: what goes first
        Fact(int group, int rank, String line) {
            this.group = group;
            this.rank = rank;
            this.line = line;
        }
    }

    /**
     * What to tell the model before it continues the code at a line of a file.
     *
     * @param lines  the file as it is in the editor
     * @param file   its path, so that the saved copy is not counted twice
     * @param row    the line of the cursor
     * @param budget the most characters to write
     * @return comment lines ending in newlines, or ""
     */
    public String summary(List<String> lines, String file, int row, int budget) {
        Map<String, Entry> all = entries;
        List<String> code = strip(lines);
        String current = row >= 0 && row < code.size() ? code.get(row) : "";
        boolean kotlin = file != null && file.endsWith(".kt");

        Map<String, Type> types = new TreeMap<>();
        Map<String, List<String>> widgets = new HashMap<>();
        Map<String, Set<String>> values = new TreeMap<>();
        List<String> components = new ArrayList<>();
        String pack = "";
        for (Map.Entry<String, Entry> e : all.entrySet()) {
            Entry entry = e.getValue();
            if (!e.getKey().equals(file)) for (Type t : entry.types) types.putIfAbsent(t.name, t);
            if (!entry.widgets.isEmpty()) widgets.putIfAbsent(entry.values.get("layout").get(0), entry.widgets);
            for (Map.Entry<String, List<String>> v : entry.values.entrySet())
                values.computeIfAbsent(v.getKey(), k -> new LinkedHashSet<>()).addAll(v.getValue());
            if (e.getKey().endsWith("AndroidManifest.xml") && components.isEmpty()) {
                components.addAll(entry.components);
                if (!entry.pack.isEmpty()) pack = entry.pack;
            }
        }
        List<Type> own = kotlin ? kotlin(code) : java(code);
        Set<String> ownNames = new HashSet<>();
        for (Type t : own) ownNames.add(t.name);

        Set<String> named = new LinkedHashSet<>(), near = new HashSet<>();
        for (String line : code) for (Matcher m = WORD.matcher(line); m.find(); ) named.add(m.group());
        for (Matcher m = WORD.matcher(current); m.find(); ) {
            String word = m.group();
            near.add(word);
            // "store." needs the class of store: look where it was declared
            Pattern declared = Pattern.compile("\\b([A-Z]\\w*)(?:<[^=;()]*>)?(?:\\[\\])*\\s+" + word + "\\b|\\b"
                    + word + "\\s*(?::\\s*|=\\s*(?:new\\s+)?)([A-Z]\\w*)");
            for (String line : code) {
                Matcher d = declared.matcher(line);
                if (d.find()) near.add(d.group(1) != null ? d.group(1) : d.group(2));
            }
        }

        // how close each class of the project is: 0 at the cursor ... 3 one step from the file
        Map<String, Integer> close = new HashMap<>();
        for (String name : types.keySet()) {
            if (ownNames.contains(name)) continue;
            if (near.contains(name)) close.put(name, 0);
            else if (named.contains(name)) close.put(name, 2);
        }
        // what is inherited, by this file's classes and by the ones it uses
        Map<String, Integer> inherited = new HashMap<>();
        for (Type t : own) parents(t, 1, types, inherited);
        for (Map.Entry<String, Integer> e : close.entrySet())
            parents(types.get(e.getKey()), e.getValue() == 0 ? 1 : 5, types, inherited);
        for (Map.Entry<String, Integer> e : inherited.entrySet())
            if (!ownNames.contains(e.getKey())) close.merge(e.getKey(), e.getValue(), Math::min);
        for (String name : new ArrayList<>(close.keySet()))
            for (String member : types.get(name).members)
                for (Matcher m = WORD.matcher(member); m.find(); )
                    if (types.containsKey(m.group()) && !ownNames.contains(m.group())) close.putIfAbsent(m.group(), 3);

        List<Fact> facts = new ArrayList<>();
        if (!pack.isEmpty()) facts.add(new Fact(0, 5, "// package " + pack));

        Set<String> usedTypes = new LinkedHashSet<>(), usedLayouts = new LinkedHashSet<>();
        for (String line : code)
            for (Matcher m = RESOURCE.matcher(line); m.find(); ) usedTypes.add(m.group(1));
        for (String line : code) {
            Matcher m = Pattern.compile("\\bR\\.layout\\.(\\w+)").matcher(line);
            while (m.find()) usedLayouts.add(m.group(1));
        }
        for (String name : usedLayouts) {
            List<String> ids = widgets.get(name);
            if (ids != null) facts.add(new Fact(1, 1, "// layout " + name + ": " + join(ids, 24)));
        }
        for (String type : values.keySet()) {
            boolean atCursor = current.contains("R." + type + ".")
                    || type.equals("string") && current.contains("getString(")
                    || type.equals("layout") && current.contains("setContentView(");
            if (!atCursor && (!usedTypes.contains(type) || type.equals("layout"))) continue;
            List<String> names = new ArrayList<>(values.get(type));
            facts.add(new Fact(2, atCursor ? 0 : 6, "// " + type + ": " + join(names, atCursor ? 40 : 16)));
        }
        for (Map.Entry<String, Integer> e : close.entrySet()) {
            Type t = types.get(e.getKey());
            if (t.members.isEmpty()) continue;
            int rank = e.getValue() == 0 ? 2 : e.getValue() == 1 ? 3 : e.getValue() == 2 ? 4 : e.getValue() == 5 ? 7 : 8;
            facts.add(new Fact(3, rank, "// class " + t.name + (t.parent == null ? "" : " extends " + t.parent)
                    + ": " + join(t.members, e.getValue() == 0 ? 28 : 16)));
        }
        if (!components.isEmpty() && (current.contains("Intent") || current.contains(".class")))
            facts.add(new Fact(0, 5, "// manifest: " + join(components, 12)));
        List<String> others = new ArrayList<>();
        for (String name : types.keySet())
            if (!close.containsKey(name) && !ownNames.contains(name)) others.add(name);
        if (!others.isEmpty()) facts.add(new Fact(1, 9, "// other classes: " + join(others, 40)));

        // what the model no longer sees of a long file: its own fields and methods
        int before = 0;
        for (int i = 0; i < row && i < lines.size(); i++) before += lines.get(i).length() + 1;
        if (before > SEEN) {
            for (Type t : own) {
                List<String> members = new ArrayList<>(t.hidden);
                members.addAll(t.members);
                if (!members.isEmpty())
                    facts.add(new Fact(4, 2, "// this class " + t.name + ": " + join(members, 30)));
            }
        }
        return fit(facts, budget);
    }

    private static void parents(Type of, int distance, Map<String, Type> types, Map<String, Integer> into) {
        String parent = of.parent;
        for (int i = 0; i < 6 && parent != null && types.containsKey(parent); i++) {
            into.merge(parent, distance, Math::min);
            parent = types.get(parent).parent;
        }
    }

    /** The most important facts that fit, written in their standing order. */
    private static String fit(List<Fact> facts, int budget) {
        Map<Fact, String> chosen = new LinkedHashMap<>();
        List<Fact> ranked = new ArrayList<>(facts);
        ranked.sort((a, b) -> Integer.compare(a.rank, b.rank));
        int used = 0;
        for (Fact fact : ranked) {
            String line = fact.line;
            int room = budget - used - 1;
            if (line.length() > room) {
                int cut = line.lastIndexOf(", ", room);
                if (cut < 0 || room < 60) continue;
                line = line.substring(0, cut);
            }
            chosen.put(fact, line);
            used += line.length() + 1;
        }
        StringBuilder out = new StringBuilder();
        for (int group = 0; group <= 4; group++)
            for (Fact fact : facts)
                if (fact.group == group && chosen.containsKey(fact)) out.append(chosen.get(fact)).append('\n');
        return out.toString();
    }

    private static String join(List<String> parts, int most) {
        return String.join(", ", parts.subList(0, Math.min(most, parts.size())));
    }
}
