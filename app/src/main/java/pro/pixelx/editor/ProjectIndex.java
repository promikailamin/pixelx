package pro.pixelx.editor;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import pro.pixelx.complete.Corpus;

/** Lightweight regex indexer for the .java files of a work directory. Not a compiler. */
final class ProjectIndex {
    static final class Sym {
        final String name, type, owner, detail, file;
        final char kind;                      // 'c' class, 'm' method, 'v' variable
        final boolean member;
        String fqcn;                          // set on android.jar classes: accepting may add an import
        Sym(char kind, String name, String type, String owner, String detail, String file, boolean member) {
            this.kind = kind; this.name = name; this.type = type; this.owner = owner;
            this.detail = detail; this.file = file; this.member = member;
        }
    }

    private static final Pattern CLASS = Pattern.compile("\\b(?:class|interface|enum|record)\\s+(\\w+)(?:.*?\\bextends\\s+(\\w+))?");
    private static final Pattern METHOD = Pattern.compile("^\\s*(?:(?:public|private|protected|static|final|abstract|synchronized|native|default)\\s+)*(?:<[^>]*>\\s*)?([\\w.]+(?:<.*>)?(?:\\[\\])*)\\s+(\\w+)\\s*\\(([^)]*)");
    private static final Pattern VAR = Pattern.compile("\\b(int|long|boolean|double|float|char|byte|short|var|(?:[a-z]\\w*\\.)*[A-Z]\\w*(?:\\.[A-Z]\\w*)*(?:<[^()=;]*>)?)(?:\\[\\])*\\s+([a-z_A-Z]\\w*)\\s*(?=[=;,):])");

    private volatile List<Sym> project = new ArrayList<>();
    private volatile Map<String, String> parents = new HashMap<>();
    private volatile boolean androidx;
    private volatile File folder;
    private volatile Map<String, List<String>> texts = new HashMap<>();
    private Corpus corpus;
    private Object corpusOf;
    private String corpusWithout;
    private Map<String, TreeSet<String>> resources;
    private long resourcesRead;
    private java.util.List<java.io.File> resDirs = new java.util.ArrayList<>();

    /** All files the editor can open; only the .java ones are indexed. */
    static List<File> sourceFiles(File dir) {
        List<File> out = new ArrayList<>();
        walk(dir, out, 0);
        Collections.sort(out);
        return out;
    }

    private static void walk(File dir, List<File> out, int depth) {
        File[] list = dir.listFiles();
        if (list == null || depth > 12) return;
        for (File f : list) {
            if (out.size() >= 2000) return;
            if (f.isDirectory() && !f.getName().startsWith(".")) walk(f, out, depth + 1);
            else if (f.getName().matches(".*\\.(java|kt|json|xml|c|cc|cpp|cxx|h|hpp)") && f.length() < 1_000_000) out.add(f);
        }
    }

    /** Scans in the background so typing never waits. */
    void scan(String path) {
        // The work folder is <project>/java; the switch lives in the project's config.json.
        folder = new File(path).getParentFile();
        resourcesRead = 0;
        File folder = this.folder;
        androidx = folder != null && pro.pixelx.project.Projects.usesAndroidx(folder);
        new Thread(() -> {
            List<Sym> all = new ArrayList<>();
            Map<String, String> up = new HashMap<>();
            Map<String, List<String>> read = new HashMap<>();
            for (File f : sourceFiles(new File(path))) {
                if (!f.getName().endsWith(".java")) continue;
                try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                    List<String> lines = new ArrayList<>();
                    for (String s; (s = in.readLine()) != null; ) lines.add(s);
                    parse(lines, f.getAbsolutePath(), all, up);
                    read.put(f.getAbsolutePath(), lines);
                } catch (IOException ignored) { }    // unreadable file: leave it out
            }
            parents = up;
            texts = read;
            project = all;
        }).start();
    }

    /** The other files' lines, for line completion; built again only when they change. */
    Corpus corpus(String without) {
        Map<String, List<String>> all = texts;
        if (corpus == null || corpusOf != all || !java.util.Objects.equals(corpusWithout, without)) {
            corpus = new Corpus();
            for (Map.Entry<String, List<String>> e : all.entrySet())
                if (!e.getKey().equals(without)) corpus.add(e.getValue());
            corpusOf = all;
            corpusWithout = without;
        }
        return corpus;
    }

    static void parse(List<String> lines, String file, List<Sym> out, Map<String, String> up) {
        Deque<String> owners = new ArrayDeque<>();
        Deque<Integer> depths = new ArrayDeque<>();
        String pending = null;
        int depth = 0, state = 0;
        for (String raw : lines) {
            ConnectorEngine.Lex lex = new ConnectorEngine.Lex(raw, state, Highlighter.JAVA);
            state = lex.state;
            String s = new String(lex.code);
            String owner = owners.isEmpty() ? "" : owners.peek();
            boolean member = !depths.isEmpty() && depth == depths.peek();
            Matcher m = CLASS.matcher(s);
            if (m.find()) {
                pending = m.group(1);
                out.add(new Sym('c', pending, pending, owner, "class " + pending, file, true));
                if (m.group(2) != null) up.put(pending, m.group(2));
            }
            m = METHOD.matcher(s);
            if (m.find() && !m.group(1).matches("new|return|else|throw|public|private|protected")) {
                String args = m.group(3).trim();
                out.add(new Sym('m', m.group(2), m.group(1), owner, m.group(1) + " " + m.group(2) + "(" + args + ")", file, true));
            }
            m = VAR.matcher(s);
            while (m.find())
                out.add(new Sym('v', m.group(2), m.group(1).replaceAll("<.*", ""), owner, m.group(1) + " " + m.group(2), file, member));
            for (char c : lex.code) {
                if (c == '{') {
                    depth++;
                    if (pending != null) { owners.push(pending); depths.push(depth); pending = null; }
                } else if (c == '}') {
                    if (!depths.isEmpty() && depth == depths.peek()) { owners.pop(); depths.pop(); }
                    depth--;
                }
            }
        }
    }

    private static final Pattern IMPORT = Pattern.compile("^\\s*import\\s+(?:static\\s+)?([\\w.]+?)(\\.\\*)?\\s*;");
    private static final Pattern IMPORTING = Pattern.compile("^\\s*import\\s+(?:static\\s+)?((?:\\w+\\.)*)(\\w*)$");
    private static final Pattern WORD = Pattern.compile("[A-Za-z_]\\w*$");
    private static final int LIMIT = 50;

    /** What the current file and project know, for resolving names. */
    private final class Context {
        final List<Sym> all = new ArrayList<>();
        final Map<String, String> up = new HashMap<>(parents);
        final Map<String, String> imports = new HashMap<>();
        final List<String> wildcards = new ArrayList<>();
        String enclosing;

        Context(List<String> lines, String file) {
            parse(lines, "", all, up);           // live buffer first, so it ranks first
            for (Sym s : all) if (s.kind == 'c') { enclosing = s.name; break; }
            for (Sym s : project) if (!s.file.equals(file)) all.add(s);
            for (String line : lines) {
                Matcher m = IMPORT.matcher(line);
                if (!m.find()) continue;
                if (m.group(2) != null) wildcards.add(m.group(1));
                else imports.put(m.group(1).substring(m.group(1).lastIndexOf('.') + 1), m.group(1));
            }
        }

        boolean isProjectClass(String name) {
            for (Sym s : all) if (s.kind == 'c' && s.name.equals(name)) return true;
            return false;
        }

        /** Project superclasses of a type, then the android.jar class the chain ends in (or null). */
        String androidBase(String type, List<String> projectClasses) {
            for (int i = 0; type != null && i < 8 && isProjectClass(type); i++, type = up.get(type))
                projectClasses.add(type);
            AndroidIndex android = AndroidIndex.get();
            if (type == null || android == null) return null;
            return android.resolve(type, imports, wildcards, androidx);
        }
    }

    /** Members of a type whose names pass the filter: project ones first, then android.jar ones. */
    private List<Sym> members(Context c, String type, java.util.function.Predicate<String> name, Boolean isStatic) {
        List<Sym> found = new ArrayList<>();
        List<String> own = new ArrayList<>();
        String base = c.androidBase(type, own);
        for (String owner : own)
            for (Sym s : c.all)
                if (s.member && s.owner.equals(owner) && name.test(s.name)) found.add(s);
        if (base == null) return found;
        for (AndroidIndex.Member m : AndroidIndex.get().members(base)) {
            if (!name.test(m.name) || isStatic != null && isStatic != m.isStatic) continue;
            String result = AndroidIndex.shortName(m.type);
            String detail = result + " " + m.name + (m.params == null ? "" : "(" + m.params + ")");
            found.add(new Sym(m.params == null ? 'v' : 'm', m.name, m.type, base, detail, "android", true));
        }
        return found;
    }

    private static final java.util.Set<String> EVERY_CLASS = new HashSet<>(java.util.Arrays.asList(
            "equals", "hashCode", "toString", "getClass", "wait", "notify", "notifyAll", "clone",
            "values", "valueOf", "name", "ordinal", "compareTo"));

    /** True only when the whole type of "receiver" is known and it has no method of this name. */
    boolean lacksMethod(List<String> lines, String file, String receiver, String method) {
        if (EVERY_CLASS.contains(method)) return false;
        Context c = new Context(lines, file);
        String type = typeOf(c, Collections.singletonList(receiver), new boolean[1]);
        if (type == null) return false;
        List<String> own = new ArrayList<>();
        String base = c.androidBase(type, own);
        // a parent that is not indexed (a library, Kotlin) could have it
        if (base == null && (own.isEmpty() || c.up.get(own.get(own.size() - 1)) != null)) return false;
        return members(c, type, method::equals, null).isEmpty();
    }

    /** The type of a chain like {@code a.b().c}; statics[0] is set when it names a class. */
    private String typeOf(Context c, List<String> chain, boolean[] statics) {
        String first = chain.get(0), type = null;
        int next = 1;
        statics[0] = false;
        // "new com." is still a name being typed, not an instance
        if (first.startsWith("new ") && !first.endsWith("()")) first = first.substring(4);
        if (first.equals("this") || first.equals("super")) {
            type = first.equals("this") ? c.enclosing : c.up.get(c.enclosing);
        } else if (first.startsWith("new ")) {
            type = first.substring(4).replace("()", "");
        } else if (first.endsWith("()")) {
            String method = first.substring(0, first.length() - 2);
            for (Sym s : members(c, c.enclosing, method::equals, null)) if (s.kind == 'm') { type = s.type; break; }
        } else {
            for (Sym s : c.all) if (s.kind == 'v' && s.name.equals(first)) { type = s.type; break; }
            if (type == null) {
                for (Sym s : members(c, c.enclosing, first::equals, null)) if (s.kind == 'v') { type = s.type; break; }
            }
            if (type == null && Character.isUpperCase(first.charAt(0))) {
                type = first;
                statics[0] = true;
            }
            // a full class name typed in code, as in com.google.gson.Gson.
            AndroidIndex android = AndroidIndex.get();
            if (type == null && android != null) {
                StringBuilder name = new StringBuilder(first);
                for (int k = 1; k < chain.size() && !chain.get(k).endsWith("()"); k++) {
                    name.append('.').append(chain.get(k));
                    if (name.toString().equals(android.resolve(name.toString(), c.imports, c.wildcards, androidx))) {
                        type = name.toString();
                        statics[0] = true;
                        next = k + 1;
                        break;
                    }
                }
            }
        }
        for (; type != null && next < chain.size(); next++) {
            String part = chain.get(next);
            boolean call = part.endsWith("()");
            String member = call ? part.substring(0, part.length() - 2) : part;
            String found = null;
            for (Sym s : members(c, type, member::equals, null))
                if (s.kind == (call ? 'm' : 'v')) { found = s.type; break; }
            // a nested class, as in AlertDialog.Builder
            if (found == null && !call && statics[0]) found = type + "." + member;
            else statics[0] = false;
            type = found;
        }
        return type == null ? null : type.replaceAll("<.*", "");
    }

    /** Splits the expression ending at text's end into its dot parts; calls are written "name()". */
    static List<String> chain(String text) {
        LinkedList<String> parts = new LinkedList<>();
        int i = text.length();
        while (true) {
            while (i > 0 && text.charAt(i - 1) == ' ') i--;
            boolean call = i > 0 && text.charAt(i - 1) == ')';
            if (call) {
                int depth = 0;
                do {
                    char ch = text.charAt(--i);
                    if (ch == ')') depth++;
                    else if (ch == '(') depth--;
                } while (depth > 0 && i > 0);
                if (depth != 0) return Collections.emptyList();
            }
            int end = i;
            while (i > 0 && Character.isJavaIdentifierPart(text.charAt(i - 1))) i--;
            if (i == end) return Collections.emptyList();
            parts.addFirst(text.substring(i, end) + (call ? "()" : ""));
            int before = i;
            while (before > 0 && text.charAt(before - 1) == ' ') before--;
            if (before > 0 && text.charAt(before - 1) == '.') {
                i = before - 1;
                continue;
            }
            if (text.substring(0, before).matches("(?s).*\\bnew")) {
                // "new a.B()": the whole class name up to the call is one part
                int k = 0;
                while (k < parts.size() - 1 && !parts.get(k).endsWith("()")) k++;
                String joined = "new " + String.join(".", parts.subList(0, k + 1));
                parts.subList(0, k + 1).clear();
                parts.addFirst(joined);
            }
            return parts;
        }
    }

    /** The class of android.jar or a library that a simple name most likely means, or null. */
    String importFor(String name) {
        AndroidIndex android = AndroidIndex.get();
        String full = android == null ? null
                : android.resolve(name, Collections.emptyMap(), Collections.emptyList(), androidx);
        return full == null || full.indexOf('.') < 0 ? null : full;
    }

    private static final Pattern NAMES = Pattern.compile("[A-Za-z_]\\w*");

    /**
     * Names that could have been meant where a line has an unknown one: the file's own, the members
     * of what stands before the dot, the project's classes and similar classes of android.jar.
     */
    Set<String> similar(List<String> lines, int row, String wrong, String file) {
        Set<String> out = new LinkedHashSet<>();
        for (String line : lines) for (Matcher m = NAMES.matcher(line); m.find(); ) out.add(m.group());
        Context c = new Context(lines, file);
        String line = lines.get(row);
        int at = line.indexOf(wrong);
        String type = c.enclosing;
        if (at > 0 && line.charAt(at - 1) == '.') {
            List<String> before = chain(line.substring(0, at - 1));
            type = before.isEmpty() ? null : typeOf(c, before, new boolean[1]);
        }
        java.util.function.Predicate<String> near = n -> Math.abs(n.length() - wrong.length()) <= 2
                && pro.pixelx.analysis.QuickFix.distance(n.toLowerCase(Locale.ROOT), wrong.toLowerCase(Locale.ROOT)) <= 2;
        if (type != null) for (Sym s : members(c, type, near, null)) out.add(s.name);
        for (Sym s : c.all) if (s.kind == 'c') out.add(s.name);
        AndroidIndex android = AndroidIndex.get();
        if (android != null && Character.isUpperCase(wrong.charAt(0)))
            for (String full : android.classesStarting(wrong.substring(0, 1), Integer.MAX_VALUE, androidx)) {
                String name = full.substring(full.lastIndexOf('.') + 1);
                if (near.test(name)) out.add(name);
            }
        return out;
    }

    private Map<String, List<String>> classes;
    private Object classesOf;
    private String classesWithout;

    /** What PixelX AI is told about a file: the ids of its layouts, then the classes it names. */
    String aiFacts(List<String> lines, String file) {
        resources();                        // refreshes resDirs
        Map<String, List<String>> all = texts;
        if (classes == null || classesOf != all || !java.util.Objects.equals(classesWithout, file)) {
            classes = new HashMap<>();
            for (String path : new TreeSet<>(all.keySet()))
                if (!path.equals(file)) ProjectFacts.members(all.get(path), classes);
            classesOf = all;
            classesWithout = file;
        }
        return LayoutFacts.of(String.join("\n", lines), resDirs) + ProjectFacts.of(lines, classes);
    }

    Map<String, TreeSet<String>> resources() {
        long now = System.currentTimeMillis();
        if (resources == null || now - resourcesRead > 3000) {
            List<File> dirs = new ArrayList<>();
            try {
                if (folder != null) dirs = pro.pixelx.pipeline.ProjectConfig.load(folder).files(folder, "resDirs", "res");
            } catch (IOException e) {                       // config.json is being edited
                dirs.add(new File(folder, "res"));
            }
            resDirs = new java.util.ArrayList<>(dirs);
            resources = ResourceIndex.scan(dirs);
            resourcesRead = now;
        }
        return resources;
    }

    /** Completion after "R." and "R.layout."; null when the chain is not the project's R. */
    private List<Sym> resourceNames(Context c, List<String> parts, String prefix) {
        if (parts.isEmpty() || !parts.get(0).equals("R") || parts.size() > 2 || c.isProjectClass("R")) return null;
        String imported = c.imports.get("R");
        if (imported != null && imported.startsWith("android.")) return null;
        Map<String, TreeSet<String>> all = resources();
        List<Sym> found = new ArrayList<>();
        if (parts.size() == 1) {
            for (String type : all.keySet())
                if (type.startsWith(prefix) && !type.equals(prefix))
                    found.add(new Sym('c', type, type, "R", "R." + type, "res", true));
            return found;
        }
        TreeSet<String> names = all.get(parts.get(1));
        if (names == null) return found;
        for (String name : names)
            if (name.startsWith(prefix) && !name.equals(prefix))
                found.add(new Sym('v', name, "int", "R." + parts.get(1), "R." + parts.get(1) + "." + name, "res", true));
        return limit(found);
    }

    /** Suggestions for the text left of the cursor. */
    List<Sym> complete(List<String> lines, int row, String head, String file) {
        List<Sym> found = new ArrayList<>();
        AndroidIndex android = AndroidIndex.get();
        Matcher m = IMPORTING.matcher(head);
        if (m.find()) {
            if (android != null && !(m.group(1) + m.group(2)).isEmpty())
                for (String n : android.below(m.group(1), m.group(2), LIMIT + 1, androidx))
                    if (!n.equals(m.group(2))) found.add(new Sym('c', n, n, "", n, "android", false));
            return limit(found);
        }
        m = WORD.matcher(head);
        String prefix = m.find() ? m.group() : "";
        String before = head.substring(0, head.length() - prefix.length());
        boolean dotted = before.trim().endsWith(".");
        if (!dotted && prefix.isEmpty()) return found;
        Context c = new Context(lines, file);
        Set<String> seen = new HashSet<>();
        java.util.function.Predicate<String> matches = n -> n.startsWith(prefix) && !n.equals(prefix);
        if (dotted) {
            String target = before.trim();
            List<String> parts = chain(target.substring(0, target.length() - 1));
            if (parts.isEmpty()) return found;
            List<Sym> resources = resourceNames(c, parts, prefix);
            if (resources != null) return resources;
            boolean[] statics = new boolean[1];
            String type = typeOf(c, parts, statics);
            if (type == null) {                        // a package typed in code, as in com.google.
                String path = String.join(".", parts);
                if (path.startsWith("new ")) path = path.substring(4);
                if (android != null && path.indexOf('(') < 0)
                    for (String n : android.below(path + ".", prefix, LIMIT + 1, androidx))
                        if (!n.equals(prefix)) found.add(new Sym('c', n, n, "", n, "android", false));
                return limit(found);
            }
            for (Sym s : members(c, type, matches, statics[0] ? Boolean.TRUE : null))
                if (seen.add(s.name)) found.add(s);
            if (statics[0] && android != null) {       // nested classes, as in AlertDialog.Builder
                String full = android.resolve(type, c.imports, c.wildcards, androidx);
                if (full != null)
                    for (String n : android.below(full + ".", prefix, LIMIT, androidx))
                        if (seen.add(n)) found.add(new Sym('c', n, n, type, n, "android", true));
            }
            if (found.size() > 1) found.sort(Comparator.comparingInt(s -> s.name.length()));
        } else {
            for (Sym s : c.all)
                if (matches.test(s.name) && (s.file.isEmpty() || s.kind == 'c') && seen.add(s.name)) found.add(s);
            if (Character.isUpperCase(prefix.charAt(0))) {
                if (android != null && prefix.length() >= 2)
                    for (String full : android.classesStarting(prefix, LIMIT, androidx)) {
                        String n = full.substring(full.lastIndexOf('.') + 1);
                        // an exact name stays listed, so tapping it can add the import
                        if (seen.add(n)) {
                            Sym s = new Sym('c', n, n, "", n + "  " + full.substring(0, full.lastIndexOf('.')), "android", false);
                            s.fqcn = full;
                            found.add(s);
                        }
                    }
            } else if (prefix.length() >= 2) {
                // the start of a full name, as in "co" for com.google.gson.Gson
                if (android != null)
                    for (String n : android.below("", prefix, 2, androidx))
                        if (!n.equals(prefix) && seen.add(n)) found.add(new Sym('c', n, n, "", n, "android", false));
                // inherited calls such as setContentView or findViewById
                if (c.enclosing != null)
                    for (Sym s : members(c, c.enclosing, matches, null)) if (seen.add(s.name)) found.add(s);
            }
        }
        return limit(found);
    }

    private static List<Sym> limit(List<Sym> found) {
        return found.size() > LIMIT ? new ArrayList<>(found.subList(0, LIMIT)) : found;
    }

    /** Signature of the method whose argument list the cursor is in, or null. */
    String signature(List<String> lines, String head, String file) {
        int depth = 0;
        for (int i = head.length() - 1; i >= 0; i--) {
            char ch = head.charAt(i);
            if (ch == ')') depth++;
            else if (ch == '(' && depth-- == 0) {
                List<String> parts = chain(head.substring(0, i));
                if (parts.isEmpty() || parts.get(parts.size() - 1).endsWith("()")) return null;
                String name = parts.get(parts.size() - 1);
                if (name.startsWith("new ") || name.matches("if|for|while|switch|catch")) return null;
                Context c = new Context(lines, file);
                if (parts.size() == 1)
                    for (Sym s : c.all) if (s.kind == 'm' && s.name.equals(name)) return s.detail;
                String type = parts.size() == 1 ? c.enclosing
                        : typeOf(c, parts.subList(0, parts.size() - 1), new boolean[1]);
                if (type == null) return null;
                List<String> overloads = new ArrayList<>();
                for (Sym s : members(c, type, name::equals, null))
                    if (s.kind == 'm' && !overloads.contains(s.detail)) overloads.add(s.detail);
                overloads.sort(Comparator.comparingInt(String::length));
                if (overloads.isEmpty()) return null;
                // shortest first; the rest are only counted so the hint stays on screen
                return overloads.get(0) + (overloads.size() > 1 ? "  (+" + (overloads.size() - 1) + " more)" : "");
            }
        }
        return null;
    }
}
