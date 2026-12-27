package pro.pixelx.pipeline;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * Downloads "group:artifact:version" dependencies and everything they need from Maven
 * repositories. When two paths ask for different versions the highest wins, as in Gradle.
 * No Android imports, so it runs on a desktop JVM too.
 */
public final class Dependencies {
    public static final class Artifact {
        public final String group, name, version;
        public final File file;

        Artifact(String group, String name, String version, File file) {
            this.group = group;
            this.name = name;
            this.version = version;
            this.file = file;
        }

        @Override
        public String toString() {
            return group + ":" + name + ":" + version;
        }
    }

    private static final String GOOGLE = "https://dl.google.com/dl/android/maven2/";
    private static final String CENTRAL = "https://repo1.maven.org/maven2/";
    /** Google's copy of Maven Central, for when Central rate-limits (HTTP 429). */
    private static final String MIRROR = "https://maven-central.storage-download.googleapis.com/maven2/";
    private static final String JITPACK = "https://jitpack.io/";
    private static final Pattern COORDINATE = Pattern.compile("[A-Za-z0-9_.\\-]+:[A-Za-z0-9_.\\-]+:[A-Za-z0-9_.\\-]+");

    private static final class Dep {
        String group, name, version, scope, type;
        boolean optional;
        final Set<String> exclusions = new HashSet<>();

        String key() {
            return group + ":" + name;
        }
    }

    private static final class Pom {
        String group, version, packaging;
        final Map<String, String> properties = new HashMap<>();
        final Map<String, Dep> managed = new HashMap<>();
        final List<Dep> dependencies = new ArrayList<>();
    }

    private final File cache;
    private final Logger log;
    private final CancelToken cancel;
    private final List<String> repositories;
    private final Map<String, Pom> poms = new HashMap<>();

    public Dependencies(File cache, Logger log, CancelToken cancel) {
        this(cache, log, cancel, null);
    }

    /** @param repositories base URLs ending in "/", or null for Google, Maven Central (and its mirror) and JitPack */
    public Dependencies(File cache, Logger log, CancelToken cancel, List<String> repositories) {
        this.cache = cache;
        this.log = log;
        this.cancel = cancel;
        this.repositories = repositories;
    }

    /** Accepts "g:a:v" or a pasted Gradle line; returns the coordinate, or null if there is none. */
    public static String parse(String text) {
        Matcher m = COORDINATE.matcher(text);
        if (!m.find()) return null;
        String found = m.group();
        // a dynamic "1.+" or a "@aar" style suffix is not supported
        String rest = text.substring(m.end());
        return rest.startsWith("+") || found.endsWith("-SNAPSHOT") ? null : found;
    }

    /**
     * The files needed for the declared dependencies. The result is remembered in {@code lock},
     * so later builds with the same list work offline.
     */
    public List<Artifact> resolve(List<String> declared, File lock) throws Exception {
        synchronized (Dependencies.class) {     // builds and downloads share the cache
            return resolve_locked(declared, lock);
        }
    }

    private List<Artifact> resolve_locked(List<String> declared, File lock) throws Exception {
        List<Artifact> known = read_lock(declared, lock);
        if (known != null) return known;

        List<Dep> roots = new ArrayList<>();
        for (String line : declared) {
            String coordinate = parse(line);
            if (coordinate == null) throw new BuildException("Not a dependency: " + line);
            String[] p = coordinate.split(":");
            Dep d = new Dep();
            d.group = p[0];
            d.name = p[1];
            d.version = p[2];
            roots.add(d);
        }

        // Walk the graph again whenever a higher version turns up, until the choice is stable.
        Map<String, String> chosen = new HashMap<>();
        Map<String, Dep> graph = new LinkedHashMap<>();
        boolean changed = true;
        for (int pass = 0; changed; pass++) {
            if (pass == 12) throw new BuildException("Dependency versions don't settle");
            changed = false;
            graph.clear();
            ArrayDeque<Dep> queue = new ArrayDeque<>(roots);
            while (!queue.isEmpty()) {
                cancel.check();
                Dep d = queue.poll();
                String best = chosen.get(d.key());
                if (best == null || compare(d.version, best) > 0) {
                    changed |= best != null;
                    chosen.put(d.key(), d.version);
                }
                if (graph.containsKey(d.key())) continue;
                d.version = chosen.get(d.key());
                graph.put(d.key(), d);
                queue.addAll(children(d));
            }
        }
        align(graph);

        List<Artifact> out = new ArrayList<>();
        for (Dep d : graph.values()) {
            cancel.check();
            File file = artifact(d);
            if (file != null) out.add(new Artifact(d.group, d.name, chosen.getOrDefault(d.key(), d.version), file));
        }
        write_lock(declared, out, lock);
        return out;
    }

    /** Old split jars that would otherwise define the same classes twice. */
    private static void align(Map<String, Dep> graph) {
        Dep stdlib = graph.get("org.jetbrains.kotlin:kotlin-stdlib");
        if (stdlib != null && compare(stdlib.version, "1.8") >= 0) {
            graph.remove("org.jetbrains.kotlin:kotlin-stdlib-jdk7");
            graph.remove("org.jetbrains.kotlin:kotlin-stdlib-jdk8");
            graph.remove("org.jetbrains.kotlin:kotlin-stdlib-common");
        }
        if (graph.containsKey("com.google.guava:guava")) graph.remove("com.google.guava:listenablefuture");
    }

    private List<Dep> children(Dep of) throws Exception {
        List<Dep> out = new ArrayList<>();
        Pom pom = pom(of.group, of.name, of.version, 0);
        for (Dep raw : pom.dependencies) {
            Dep d = filled(raw, pom);
            if (d.optional || d.scope != null && !d.scope.equals("compile") && !d.scope.equals("runtime")) continue;
            if (of.exclusions.contains(d.key()) || of.exclusions.contains(d.group + ":*")
                    || of.exclusions.contains("*:*")) continue;
            if (d.version == null) throw new BuildException("No version for " + d.key() + " needed by " + of.key());
            d.exclusions.addAll(of.exclusions);
            out.add(d);
        }
        // Kotlin multiplatform: the real Android / JVM artifact is named in the Gradle metadata.
        String target = platform_target(of);
        if (target != null) {
            Dep d = new Dep();
            d.group = of.group;
            d.name = target;
            d.version = of.version;
            d.exclusions.addAll(of.exclusions);
            out.add(d);
        }
        return out;
    }

    private final Map<String, String> targets = new HashMap<>();

    private String platform_target(Dep d) throws Exception {
        String id = d.group + ":" + d.name + ":" + d.version;
        if (targets.containsKey(id)) return targets.get(id);
        String target = null;
        File pom = local(d.group, d.name, d.version, "pom");
        if (text(pom).contains("published-with-gradle-metadata")) {
            File module = fetch(d.group, d.name, d.version, "module");
            if (module != null) {
                Matcher m = Pattern.compile("\"url\"\\s*:\\s*\"\\.\\./\\.\\./([^/\"]+)/").matcher(text(module));
                while (m.find()) {
                    String name = m.group(1);
                    if (name.equals(d.name + "-android")) target = name;
                    else if (name.equals(d.name + "-jvm") && target == null) target = name;
                }
            }
        }
        targets.put(id, target);
        return target;
    }

    private Pom pom(String group, String name, String version, int depth) throws Exception {
        String id = group + ":" + name + ":" + version;
        Pom known = poms.get(id);
        if (known != null) return known;
        if (depth > 12) throw new BuildException("POM parents or BOMs nest too deeply at " + id);
        File file = fetch(group, name, version, "pom");
        if (file == null) throw new BuildException("Not found in any repository: " + id);

        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setExpandEntityReferences(false);
        Element project;
        try (InputStream in = Files.newInputStream(file.toPath())) {
            project = factory.newDocumentBuilder().parse(in).getDocumentElement();
        }

        Pom pom = new Pom();
        Element parent = child(project, "parent");
        if (parent != null) {
            Pom up = pom(value(parent, "groupId"), value(parent, "artifactId"), value(parent, "version"), depth + 1);
            pom.group = up.group;
            pom.version = up.version;
            pom.properties.putAll(up.properties);
            pom.managed.putAll(up.managed);
            pom.dependencies.addAll(up.dependencies);
            pom.properties.put("project.parent.version", up.version);
        }
        if (value(project, "groupId") != null) pom.group = value(project, "groupId");
        if (value(project, "version") != null) pom.version = value(project, "version");
        pom.packaging = value(project, "packaging");
        Element properties = child(project, "properties");
        if (properties != null) {
            for (Node n = properties.getFirstChild(); n != null; n = n.getNextSibling()) {
                if (n instanceof Element) pom.properties.put(((Element) n).getTagName(), n.getTextContent().trim());
            }
        }
        for (String key : new String[]{"project.version", "pom.version", "version"}) pom.properties.put(key, pom.version);
        pom.properties.put("project.groupId", pom.group);
        pom.properties.put("pom.groupId", pom.group);

        Element management = child(project, "dependencyManagement");
        if (management != null) {
            for (Dep raw : dependencies(child(management, "dependencies"))) {
                Dep d = filled(raw, pom);
                if ("import".equals(d.scope)) {
                    Pom bom = pom(d.group, d.name, d.version, depth + 1);
                    for (Dep m : bom.managed.values()) pom.managed.putIfAbsent(m.key(), filled(m, bom));
                } else {
                    pom.managed.put(d.key(), d);
                }
            }
        }
        pom.dependencies.addAll(dependencies(child(project, "dependencies")));
        poms.put(id, pom);
        return pom;
    }

    /** A copy with ${properties} replaced and missing values taken from dependencyManagement. */
    private static Dep filled(Dep raw, Pom pom) {
        Dep d = new Dep();
        d.group = replace(raw.group, pom);
        d.name = replace(raw.name, pom);
        d.version = replace(raw.version, pom);
        d.scope = raw.scope;
        d.type = raw.type;
        d.optional = raw.optional;
        d.exclusions.addAll(raw.exclusions);
        Dep m = pom.managed.get(d.key());
        if (m != null && m != raw) {
            if (d.version == null) d.version = replace(m.version, pom);
            if (d.scope == null) d.scope = m.scope;
            d.exclusions.addAll(m.exclusions);
        }
        // "[1.2]" or "[1.2,2.0)": take the lower bound
        if (d.version != null && (d.version.startsWith("[") || d.version.startsWith("("))) {
            d.version = d.version.substring(1).split("[,\\])]", 2)[0].trim();
            if (d.version.isEmpty()) d.version = null;
        }
        return d;
    }

    private static String replace(String value, Pom pom) {
        for (int i = 0; value != null && i < 8; i++) {
            int a = value.indexOf("${"), b = value.indexOf('}', a + 2);
            if (a < 0 || b < 0) break;
            String found = pom.properties.get(value.substring(a + 2, b));
            if (found == null) break;
            value = value.substring(0, a) + found + value.substring(b + 1);
        }
        return value;
    }

    private static List<Dep> dependencies(Element list) {
        List<Dep> out = new ArrayList<>();
        if (list == null) return out;
        for (Node n = list.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element)) continue;
            Element e = (Element) n;
            Dep d = new Dep();
            d.group = value(e, "groupId");
            d.name = value(e, "artifactId");
            d.version = value(e, "version");
            d.scope = value(e, "scope");
            d.type = value(e, "type");
            d.optional = "true".equals(value(e, "optional"));
            Element exclusions = child(e, "exclusions");
            if (exclusions != null) {
                for (Node x = exclusions.getFirstChild(); x != null; x = x.getNextSibling()) {
                    if (x instanceof Element) {
                        d.exclusions.add(value((Element) x, "groupId") + ":" + value((Element) x, "artifactId"));
                    }
                }
            }
            out.add(d);
        }
        return out;
    }

    private static Element child(Element of, String tag) {
        if (of == null) return null;
        for (Node n = of.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element && ((Element) n).getTagName().equals(tag)) return (Element) n;
        }
        return null;
    }

    private static String value(Element of, String tag) {
        Element e = child(of, tag);
        return e == null ? null : e.getTextContent().trim();
    }

    private File artifact(Dep d) throws Exception {
        Pom pom = pom(d.group, d.name, d.version, 0);
        if ("pom".equals(pom.packaging)) return null;
        String first = "aar".equals(pom.packaging) || "aar".equals(d.type) ? "aar" : "jar";
        File file = fetch(d.group, d.name, d.version, first);
        if (file == null) file = fetch(d.group, d.name, d.version, first.equals("aar") ? "jar" : "aar");
        // A multiplatform root may publish no code of its own.
        if (file == null && platform_target(d) == null) throw new BuildException("No jar or aar for " + d.key() + ":" + d.version);
        return file;
    }

    private File local(String group, String name, String version, String ext) {
        // The group is part of the file name: the build unpacks each aar by file name.
        return new File(cache, group + "/" + name + "/" + version + "/" + group + "." + name + "-" + version + "." + ext);
    }

    /** @return the cached or downloaded file, or null if no repository has it */
    private File fetch(String group, String name, String version, String ext) throws Exception {
        if (!COORDINATE.matcher(group + ":" + name + ":" + version).matches()
                || group.contains("..") || name.contains("..") || version.contains("..")) {
            throw new BuildException("Bad coordinate " + group + ":" + name + ":" + version);
        }
        File file = local(group, name, version, ext);
        if (file.isFile()) return file;
        String path = group.replace('.', '/') + "/" + name + "/" + version + "/" + name + "-" + version + "." + ext;
        boolean google = group.startsWith("androidx.") || group.startsWith("com.google.android") || group.startsWith("com.android");
        List<String> order = repositories != null ? repositories : google
                ? Arrays.asList(GOOGLE, CENTRAL, MIRROR, JITPACK) : Arrays.asList(CENTRAL, MIRROR, GOOGLE, JITPACK);
        IOException problem = null;
        for (String repository : order) {
            cancel.check();
            try {
                download(repository + path, file);
                log.log("downloaded " + file.getName() + " (" + file.length() / 1024 + " KB)");
                return file;
            } catch (FileNotFoundException e) {
                // not in this repository
            } catch (IOException e) {
                problem = e;
            }
        }
        if (problem != null) throw new BuildException("Download failed for " + path + ": " + problem);
        return null;
    }

    private void download(String url, File to) throws IOException {
        URLConnection c = new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        if (c instanceof HttpURLConnection) {
            int code = ((HttpURLConnection) c).getResponseCode();
            // JitPack answers 401 for things it does not have
            if (code == 404 || code == 401 || code == 410) throw new FileNotFoundException(url);
            if (code != 200) throw new IOException("HTTP " + code + " from " + url);
        }
        Files2.mkdirs(to.getParentFile());
        File tmp = new File(to.getPath() + ".part");
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[64 * 1024];
            for (int n; (n = in.read(buf)) > 0; ) {
                cancel.check();
                out.write(buf, 0, n);
            }
        }
        if (!tmp.renameTo(to)) throw new IOException("Could not save " + to);
    }

    private static String text(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    // ---- the lock file: first line the declared list, then one artifact per line ----

    private static List<Artifact> read_lock(List<String> declared, File lock) throws IOException {
        if (!lock.isFile()) return null;
        List<String> lines = Files.readAllLines(lock.toPath(), StandardCharsets.UTF_8);
        if (lines.isEmpty() || !lines.get(0).equals(String.join(" ", declared))) return null;
        List<Artifact> out = new ArrayList<>();
        for (String line : lines.subList(1, lines.size())) {
            String[] p = line.split("\t");
            if (p.length != 4 || !new File(p[3]).isFile()) return null;
            out.add(new Artifact(p[0], p[1], p[2], new File(p[3])));
        }
        return out;
    }

    private static void write_lock(List<String> declared, List<Artifact> artifacts, File lock) throws IOException {
        StringBuilder out = new StringBuilder(String.join(" ", declared)).append('\n');
        for (Artifact a : artifacts) {
            out.append(a.group).append('\t').append(a.name).append('\t').append(a.version).append('\t')
                    .append(a.file.getAbsolutePath()).append('\n');
        }
        Files2.mkdirs(lock.getParentFile());
        Files.write(lock.toPath(), out.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** The jars code completion can read for what was last downloaded; empty before that. */
    public static List<File> class_jars(List<String> declared, File lock) throws IOException {
        List<File> out = new ArrayList<>();
        List<Artifact> artifacts = read_lock(declared, lock);
        if (artifacts == null) return out;
        for (Artifact a : artifacts) {
            if (!a.file.getName().endsWith(".aar")) {
                out.add(a.file);
                continue;
            }
            File jar = new File(a.file.getPath() + ".classes.jar");
            if (!jar.isFile()) {
                try (ZipFile aar = new ZipFile(a.file)) {
                    ZipEntry entry = aar.getEntry("classes.jar");
                    if (entry == null) continue;
                    File tmp = new File(jar.getPath() + ".part");
                    try (InputStream in = aar.getInputStream(entry)) {
                        Files.copy(in, tmp.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                    if (!tmp.renameTo(jar)) continue;
                }
            }
            out.add(jar);
        }
        return out;
    }

    /** 1.2.0 &lt; 1.10.0, and 1.0-alpha &lt; 1.0-beta &lt; 1.0-rc &lt; 1.0 */
    public static int compare(String a, String b) {
        String[] x = a.split("[.\\-]"), y = b.split("[.\\-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            String p = i < x.length ? x[i] : "", q = i < y.length ? y[i] : "";
            boolean pn = p.matches("\\d+"), qn = q.matches("\\d+");
            int c;
            if (pn && qn) c = new java.math.BigInteger(p).compareTo(new java.math.BigInteger(q));
            else if (pn) c = q.isEmpty() && p.matches("0+") ? 0 : 1;
            else if (qn) c = p.isEmpty() && q.matches("0+") ? 0 : -1;
            else c = Integer.compare(qualifier(p), qualifier(q));
            if (c == 0 && !pn && !qn) c = p.compareToIgnoreCase(q);
            if (c != 0) return Integer.signum(c);
        }
        return 0;
    }

    private static int qualifier(String q) {
        String s = q.toLowerCase(java.util.Locale.ROOT);
        if (s.startsWith("alpha")) return 0;
        if (s.startsWith("beta")) return 1;
        if (s.startsWith("rc") || s.matches("m\\d+")) return 2;
        if (s.startsWith("snapshot")) return 3;
        return s.isEmpty() || s.equals("final") || s.equals("jre") || s.equals("android") || s.equals("ga") ? 4 : 5;
    }
}
