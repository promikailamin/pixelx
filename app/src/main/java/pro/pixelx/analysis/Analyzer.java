package pro.pixelx.analysis;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.HashSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Set;

/** Checks one file, as it is on screen, without building the project. No Android imports. */
public final class Analyzer {
    /** What a check needs to know about the project. */
    public static final class Context {
        /** A folder the checks may write into. */
        public File temp;
        /** The language level the build compiles with. */
        public String java_version = "14";
        public List<File> classpath = new ArrayList<>(), source_dirs = new ArrayList<>();
        /** True when R.java from a build is among the sources. */
        public boolean generated;
        /** "type/name" of every project resource, or null when references can't be judged. */
        public Set<String> resources;
        /** The top-level keys config.json may have. */
        public Set<String> config_keys;
        /** Runs clang on a C/C++ file and returns what it printed; null without the NDK. */
        public Clang clang;
    }

    public interface Clang {
        List<String> check(File original, File copy) throws Exception;    }

    private Analyzer() {}

    private static String extension(File f) {
        String n = f.getName();
        return n.substring(n.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }

    public static boolean handles(File f) {
        switch (extension(f)) {
            case "java": case "kt": case "kts": case "xml": case "json": return true;
            case "c": case "cc": case "cpp": case "cxx": case "h": case "hpp": return true;
            default: return false;
        }
    }

    private static final Pattern CLANG =
            Pattern.compile("(.+?):(\\d+):(\\d+): (warning|error|fatal error): (.*)");

    /** clang's "file:line:col: kind: message" lines about this file, each once. */
    static List<Problem> parse_clang(List<String> lines, String name) {
        List<Problem> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String line : lines) {
            Matcher m = CLANG.matcher(line);
            if (!m.matches() || !new File(m.group(1)).getName().equals(name)) continue;
            Problem p = new Problem(!m.group(4).equals("warning"), Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)), m.group(5));
            if (seen.add(p.toString())) out.add(p);
        }
        return out;
    }

    /** "type/name" of everything the res folders define, with dots as underscores. */
    public static Set<String> resources(List<File> res_dirs) throws java.io.IOException {
        Set<String> out = new HashSet<>();
        Pattern value = Pattern.compile("<(string|color|dimen|style|drawable)\\s+[^>]*?name=\"([^\"]+)\"");
        for (File res : res_dirs) {
            File[] folders = res.listFiles(File::isDirectory);
            if (folders == null) continue;
            for (File folder : folders) {
                String type = folder.getName().split("-")[0];
                File[] files = folder.listFiles(File::isFile);
                if (files == null) continue;
                for (File f : files) {
                    String n = f.getName();
                    int dot = n.indexOf('.');
                    if (!type.equals("values")) {
                        out.add(type + "/" + (dot < 0 ? n : n.substring(0, dot)));
                    } else if (n.endsWith(".xml")) {
                        Matcher m = value.matcher(new String(java.nio.file.Files.readAllBytes(f.toPath()),
                                java.nio.charset.StandardCharsets.UTF_8));
                        while (m.find()) out.add(m.group(1) + "/" + m.group(2).replace('.', '_'));
                    }
                }
            }
        }
        return out;
    }

    public static List<Problem> check(File file, String text, Context context) throws Exception {
        List<Problem> out = new ArrayList<>();
        switch (extension(file)) {
            case "java":
                out.addAll(JavaCheck.run(file, text, context));
                out.addAll(CodeRules.run(text, false));
                break;
            case "kt": case "kts":
                out.addAll(CodeRules.run(text, true));
                break;
            case "json":
                out.addAll(JsonCheck.run(text,
                        file.getName().equals("config.json") ? context.config_keys : null));
                break;
            case "xml":
                File parent = file.getParentFile();
                boolean layout = parent != null && parent.getName().startsWith("layout");
                out.addAll(XmlCheck.run(text, layout, context.resources));
                break;
            case "c": case "cc": case "cpp": case "cxx": case "h": case "hpp":
                if (context.clang != null) {
                    File dir = new File(context.temp, "native");
                    if (!dir.isDirectory() && !dir.mkdirs()) throw new java.io.IOException("Could not create " + dir);
                    File copy = new File(dir, file.getName());
                    java.nio.file.Files.write(copy.toPath(), text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    out.addAll(parse_clang(context.clang.check(file, copy), copy.getName()));
                }
                break;
            default:
                break;
        }
        Collections.sort(out, (a, b) -> a.line != b.line ? Integer.compare(a.line, b.line)
                : Boolean.compare(b.error, a.error));
        return out;
    }
}
