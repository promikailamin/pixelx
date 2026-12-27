package pro.pixelx.editor;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Class names and public members read straight from android.jar. Names are listed once;
 * a class file is only parsed when its members are first needed. No Android imports.
 */
public final class AndroidIndex {
    static final class Member {
        final String name, type, params;     // params is null for a field
        final boolean isStatic;

        Member(String name, String type, String params, boolean isStatic) {
            this.name = name;
            this.type = type;
            this.params = params;
            this.isStatic = isStatic;
        }
    }

    private static final class Clazz {
        final List<String> parents = new ArrayList<>();
        final List<Member> members = new ArrayList<>();
    }

    private static final class Location {
        final ZipFile jar;
        final String entry;

        boolean dependency;                  // only listed by some project's dependencies

        Location(ZipFile jar, String entry) {
            this.jar = jar;
            this.entry = entry;
        }
    }

    /** Full dotted name (nested classes as Outer.Inner) to where its class file is. */
    private final TreeMap<String, Location> classes = new TreeMap<>();
    /** Simple name ("Builder") and nested name ("AlertDialog.Builder") to full names. */
    private final TreeMap<String, List<String>> simple = new TreeMap<>();
    private final Map<String, Clazz> parsed = new HashMap<>();

    private static volatile AndroidIndex instance;
    private static List<File> pending = new ArrayList<>();
    private final Map<String, List<String>> libraryClasses = new HashMap<>();
    private Set<String> active = new LinkedHashSet<>();

    static AndroidIndex get() {
        return instance;
    }

    /**
     * Reads the class lists. Call it off the main thread; later calls do nothing.
     * From the library jars only androidx classes are listed.
     */
    public static synchronized void load(File androidJar, List<File> libraryJars) throws IOException {
        if (instance != null) return;
        AndroidIndex index = new AndroidIndex(androidJar, libraryJars);
        index.activate(pending);
        instance = index;
    }

    /** The open project's downloaded libraries. Call it off the main thread. */
    public static synchronized void useDependencies(List<File> jars) {
        pending = jars;
        if (instance != null) instance.activate(jars);
    }

    private synchronized void activate(List<File> jars) {
        Set<String> now = new LinkedHashSet<>();
        for (File file : jars) {
            List<String> names = libraryClasses.get(file.getPath());
            if (names == null) {
                try {
                    names = list(file, "", true);
                } catch (IOException e) {
                    continue;                   // unreadable jar: no suggestions from it
                }
                libraryClasses.put(file.getPath(), names);
            }
            now.addAll(names);
        }
        active = now;
    }

    private AndroidIndex(File androidJar, List<File> libraryJars) throws IOException {
        list(androidJar, "", false);
        for (File lib : libraryJars) list(lib, "androidx/", false);
    }

    /** @return the names of the classes in the jar */
    private List<String> list(File file, String only, boolean dependency) throws IOException {
        List<String> names = new ArrayList<>();
        ZipFile jar = new ZipFile(file);
        for (Enumeration<? extends ZipEntry> e = jar.entries(); e.hasMoreElements(); ) {
            String entry = e.nextElement().getName();
            if (!entry.startsWith(only) || entry.startsWith("META-INF/") || !entry.endsWith(".class")
                    || entry.endsWith("module-info.class") || entry.matches(".*\\$\\d.*")) continue;
            String path = entry.substring(0, entry.length() - 6);
            String full = path.replace('/', '.').replace('$', '.');
            names.add(full);
            if (classes.containsKey(full)) continue;
            Location at = new Location(jar, entry);
            at.dependency = dependency;
            classes.put(full, at);
            String name = path.substring(path.lastIndexOf('/') + 1).replace('$', '.');
            add(name, full);
            int dot = name.lastIndexOf('.');
            if (dot >= 0) add(name.substring(dot + 1), full);
        }
        return names;
    }

    /** androidx needs the switch or a dependency; other library classes need the dependency. */
    private boolean visible(String full, boolean androidx) {
        if (active.contains(full)) return true;
        Location at = classes.get(full);
        return at != null && !at.dependency && (androidx || !full.startsWith("androidx."));
    }

    private void add(String name, String full) {
        simple.computeIfAbsent(name, k -> new ArrayList<>(1)).add(full);
    }

    private static int rank(String full) {
        String[] common = {"java.lang.", "android.widget.", "android.app.", "android.view.", "android.os.",
                "android.content.", "java.util.", "java.io.", "android."};
        for (int i = 0; i < common.length; i++) if (full.startsWith(common[i])) return i;
        return common.length;
    }

    /** Full names of top-level classes whose simple name starts with the prefix, likeliest first. */
    synchronized List<String> classesStarting(String prefix, int limit, boolean androidx) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : simple.tailMap(prefix).entrySet()) {
            if (!e.getKey().startsWith(prefix)) break;
            if (e.getKey().indexOf('.') >= 0) continue;
            for (String full : e.getValue()) if (full.endsWith("." + e.getKey()) && visible(full, androidx)) out.add(full);
        }
        out.sort((a, b) -> {
            String x = a.substring(a.lastIndexOf('.') + 1), y = b.substring(b.lastIndexOf('.') + 1);
            int c = Boolean.compare(!x.equals(prefix), !y.equals(prefix));
            if (c == 0) c = Integer.compare(rank(a), rank(b));
            if (c == 0) c = Integer.compare(x.length(), y.length());
            return c != 0 ? c : a.compareTo(b);
        });
        return out.size() > limit ? out.subList(0, limit) : out;
    }

    /** Next package or class names below "a.b." that start with the prefix, for import lines. */
    synchronized List<String> below(String parent, String prefix, int limit, boolean androidx) {
        Set<String> out = new LinkedHashSet<>();
        String from = parent + prefix;
        for (String full : classes.tailMap(from).keySet()) {
            if (!full.startsWith(from) || out.size() >= limit) break;
            if (!visible(full, androidx)) continue;
            int dot = full.indexOf('.', parent.length());
            out.add(full.substring(parent.length(), dot < 0 ? full.length() : dot));
        }
        return new ArrayList<>(out);
    }

    /** The full name a simple name most likely means, given the file's imports. */
    synchronized String resolve(String name, Map<String, String> imports, List<String> wildcards, boolean androidx) {
        if (classes.containsKey(name)) return visible(name, androidx) ? name : null;
        int dot = name.indexOf('.');
        String head = dot < 0 ? name : name.substring(0, dot), tail = dot < 0 ? "" : name.substring(dot);
        String imported = imports.get(head);
        if (imported != null) return classes.containsKey(imported + tail) ? imported + tail : null;
        for (String pkg : wildcards) if (classes.containsKey(pkg + "." + name)) return pkg + "." + name;
        if (classes.containsKey("java.lang." + name)) return "java.lang." + name;
        List<String> found = new ArrayList<>();
        for (String full : simple.getOrDefault(name, Collections.emptyList()))
            if (visible(full, androidx)) found.add(full);
        if (found.isEmpty()) return null;
        return Collections.min(found, (a, b) -> Integer.compare(rank(a), rank(b)));
    }

    /** Public and protected members, inherited ones after the class's own. */
    synchronized List<Member> members(String full) {
        List<Member> out = new ArrayList<>();
        List<String> queue = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        queue.add(full);
        for (int i = 0; i < queue.size() && i < 40; i++) {
            if (!seen.add(queue.get(i))) continue;
            Clazz c = parse(queue.get(i));
            if (c == null) continue;
            out.addAll(c.members);
            queue.addAll(c.parents);
        }
        return out;
    }

    private synchronized Clazz parse(String full) {
        if (parsed.containsKey(full)) return parsed.get(full);
        Clazz c = null;
        Location at = classes.get(full);
        if (at != null) {
            try (InputStream in = at.jar.getInputStream(at.jar.getEntry(at.entry))) {
                c = read(new DataInputStream(new java.io.BufferedInputStream(in)));
            } catch (IOException | RuntimeException e) {
                c = null;                       // unreadable class: no suggestions for it
            }
        }
        parsed.put(full, c);
        return c;
    }

    private static Clazz read(DataInputStream in) throws IOException {
        if (in.readInt() != 0xCAFEBABE) throw new IOException("not a class");
        in.readInt();                                            // version
        int count = in.readUnsignedShort();
        String[] text = new String[count];
        int[] classNames = new int[count];
        for (int i = 1; i < count; i++) {
            int tag = in.readUnsignedByte();
            switch (tag) {
                case 1: text[i] = in.readUTF(); break;
                case 7: classNames[i] = in.readUnsignedShort(); break;
                case 8: case 16: case 19: case 20: in.readUnsignedShort(); break;
                case 15: in.readUnsignedByte(); in.readUnsignedShort(); break;
                case 5: case 6: in.readLong(); i++; break;
                default: in.readInt();
            }
        }
        Clazz c = new Clazz();
        in.readUnsignedShort();                                  // access
        in.readUnsignedShort();                                  // this
        int parent = in.readUnsignedShort();
        if (parent != 0) c.parents.add(dotted(text[classNames[parent]]));
        for (int i = in.readUnsignedShort(); i > 0; i--) {
            c.parents.add(dotted(text[classNames[in.readUnsignedShort()]]));
        }
        for (int pass = 0; pass < 2; pass++) {                   // fields, then methods
            for (int i = in.readUnsignedShort(); i > 0; i--) {
                int access = in.readUnsignedShort();
                String name = text[in.readUnsignedShort()];
                String descriptor = text[in.readUnsignedShort()];
                for (int a = in.readUnsignedShort(); a > 0; a--) {
                    in.readUnsignedShort();
                    int length = in.readInt();
                    for (int left = length; left > 0; ) {
                        int skipped = in.skipBytes(left);
                        if (skipped <= 0) throw new IOException("truncated");
                        left -= skipped;
                    }
                }
                // public or protected; skip synthetic/bridge members and constructors
                if ((access & 0x5) == 0 || (access & 0x1000) != 0 || pass == 1 && (access & 0x40) != 0
                        || name.startsWith("<")) continue;
                boolean isStatic = (access & 0x8) != 0;
                if (pass == 0) {
                    c.members.add(new Member(name, typeName(descriptor, new int[]{0}), null, isStatic));
                } else {
                    int[] at = {1};
                    StringBuilder params = new StringBuilder();
                    while (descriptor.charAt(at[0]) != ')') {
                        if (params.length() > 0) params.append(", ");
                        params.append(shortName(typeName(descriptor, at)));
                    }
                    at[0]++;
                    c.members.add(new Member(name, typeName(descriptor, at), params.toString(), isStatic));
                }
            }
        }
        return c;
    }

    private static String dotted(String internal) {
        return internal.replace('/', '.').replace('$', '.');
    }

    /** One type of a descriptor, as a dotted name; advances at[0]. */
    private static String typeName(String d, int[] at) {
        char c = d.charAt(at[0]++);
        if (c == '[') return typeName(d, at) + "[]";
        if (c == 'L') {
            int end = d.indexOf(';', at[0]);
            String name = dotted(d.substring(at[0], end));
            at[0] = end + 1;
            return name;
        }
        switch (c) {
            case 'I': return "int";
            case 'Z': return "boolean";
            case 'J': return "long";
            case 'F': return "float";
            case 'D': return "double";
            case 'B': return "byte";
            case 'C': return "char";
            case 'S': return "short";
            default: return "void";
        }
    }

    /** "android.app.AlertDialog.Builder" to "AlertDialog.Builder". */
    static String shortName(String full) {
        for (int i = 0; i < full.length(); i = full.indexOf('.', i) + 1) {
            if (Character.isUpperCase(full.charAt(i)) || full.indexOf('.', i) < 0) return full.substring(i);
        }
        return full;
    }
}
