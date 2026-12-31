package pro.pixelx.pipeline;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A project's {@code config.json} (also {@code build.json} / {@code pixelx.json}): what
 * build.gradle would hold. Every key is optional; README lists them all.
 * <p>
 * Dependency-free: runs on the desktop JVM too.
 */
public final class ProjectConfig {
    private static final Set<String> KEYS = new HashSet<>(Arrays.asList(
            "package", "applicationId", "versionCode", "versionName", "minSdk", "targetSdk", "maxSdk",
            "debuggable", "androidx", "isUsingAndroidX", "ndk", "isUsingNdk", "javaVersion",
            "sourceDirs", "resDirs", "assetsDirs", "jniLibsDirs", "libDirs", "jniDir", "androidJar",
            "abiFilters", "libraryName", "nativeLibraries", "cFlags", "cppFlags", "ldFlags", "cStandard", "cppStandard",
            "cmakeArgs", "aapt2Args", "ecjArgs", "manifestPlaceholders", "buildConfig",
            "buildConfigFields", "excludeResources", "viewBinding", "aidlDirs",
            "annotationProcessors", "processorClasses", "annotationProcessorOptions", "kotlincArgs", "minify", "proguardFiles", "signing", "dependencies"));

    private final Map<String, Object> values;

    public final String package_name;
    /** The installed package, when it differs from the package of the code. */
    public final String application_id;
    public final Integer version_code;
    public final String version_name;
    public final Integer min_sdk, target_sdk, max_sdk;
    public final Boolean debuggable;
    /** null means: build C/C++ when there is some. */
    public final Boolean ndk;

    private ProjectConfig(Map<String, Object> values) throws IOException {
        this.values = values;
        package_name = string("package", null);
        application_id = string("applicationId", null);
        version_code = number("versionCode");
        version_name = string("versionName", null);
        min_sdk = number("minSdk");
        target_sdk = number("targetSdk");
        max_sdk = number("maxSdk");
        debuggable = flag("debuggable");
        ndk = flag(values.containsKey("ndk") ? "ndk" : "isUsingNdk");
    }

    /** The first config file in the project dir; an empty config when there is none. */
    /** The keys a config file may have. */
    public static Set<String> keys() {
        return java.util.Collections.unmodifiableSet(KEYS);
    }

    public static ProjectConfig load(File project_dir) throws IOException {
        for (String name : new String[]{"config.json", "build.json", "pixelx.json"}) {
            File file = new File(project_dir, name);
            if (!file.isFile()) continue;
            String text = new String(Files2.read_all(new FileInputStream(file)), StandardCharsets.UTF_8);
            try {
                return new ProjectConfig(Json.parse_object(text));
            } catch (RuntimeException e) {
                throw new IOException(name + " is not valid JSON: " + e.getMessage(), e);
            }
        }
        return new ProjectConfig(new LinkedHashMap<>());
    }

    /** Keys PixelX does not know, most likely typing mistakes. */
    public List<String> unknown_keys() {
        List<String> out = new ArrayList<>(values.keySet());
        out.removeAll(KEYS);
        return out;
    }

    public String string(String key, String fallback) {
        Object v = values.get(key);
        return v == null ? fallback : String.valueOf(v);
    }

    /** An array of strings; a single string is taken as a list of one. */
    public List<String> list(String key, String... fallback) {
        Object v = values.get(key);
        if (v == null) return new ArrayList<>(Arrays.asList(fallback));
        List<String> out = new ArrayList<>();
        if (v instanceof List) {
            for (Object item : (List<?>) v) out.add(String.valueOf(item));
        } else {
            out.add(String.valueOf(v));
        }
        return out;
    }

    /** The paths of an array, taken from the project folder unless they are absolute. */
    public List<File> files(File project_dir, String key, String... fallback) {
        List<File> out = new ArrayList<>();
        for (String path : list(key, fallback)) out.add(resolve(project_dir, path));
        return out;
    }

    public static File resolve(File project_dir, String path) {
        File file = new File(path);
        return file.isAbsolute() ? file : new File(project_dir, path);
    }

    /** An object such as "manifestPlaceholders"; empty when the key is missing. */
    public Map<String, Object> object(String key) throws IOException {
        Object v = values.get(key);
        Map<String, Object> out = new LinkedHashMap<>();
        if (v == null) return out;
        if (!(v instanceof Map)) throw new IOException("config.json: \"" + key + "\" must be an object");
        for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) out.put(String.valueOf(e.getKey()), e.getValue());
        return out;
    }

    public Boolean flag(String key) throws IOException {
        Object v = values.get(key);
        if (v == null) return null;
        if (v instanceof Boolean) return (Boolean) v;
        throw new IOException("config.json: \"" + key + "\" must be true or false");
    }

    private Integer number(String key) throws IOException {
        Object v = values.get(key);
        if (v == null) return null;
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw new IOException("config.json: \"" + key + "\" must be a whole number");
        }
    }

    /** The "dependencies" array of config.json. */
    public static java.util.List<String> dependencies(File project_dir) throws IOException {
        java.util.List<String> out = new java.util.ArrayList<>();
        File config = new File(project_dir, "config.json");
        if (!config.isFile()) return out;
        String text = new String(Files2.read_all(new FileInputStream(config)), StandardCharsets.UTF_8);
        try {
            Object list = Json.parse_object(text).get("dependencies");
            if (list instanceof java.util.List) {
                for (Object item : (java.util.List<?>) list) out.add(String.valueOf(item));
            }
        } catch (RuntimeException e) {
            throw new IOException("config.json is not valid JSON: " + e.getMessage(), e);
        }
        return out;
    }

    /** Rewrites only the "dependencies" array, keeping everything else in config.json. */
    public static void set_dependencies(File project_dir, java.util.List<String> list) throws IOException {
        File config = new File(project_dir, "config.json");
        String json = config.isFile()
                ? new String(Files2.read_all(new FileInputStream(config)), StandardCharsets.UTF_8).trim() : "{}";
        StringBuilder array = new StringBuilder("\"dependencies\": [");
        for (int i = 0; i < list.size(); i++) {
            array.append(i == 0 ? "\n        \"" : ",\n        \"").append(list.get(i)).append('"');
        }
        array.append(list.isEmpty() ? "]" : "\n    ]");
        Matcher m = Pattern.compile("\"dependencies\"\\s*:\\s*\\[[^\\]]*\\]").matcher(json);
        if (m.find()) {
            json = json.substring(0, m.start()) + array + json.substring(m.end());
        } else if (json.startsWith("{")) {
            String rest = json.substring(1).trim();
            json = "{\n    " + array + (rest.equals("}") ? "\n" : ",\n    ") + rest;
        } else {
            throw new IOException("config.json is not a JSON object");
        }
        try (OutputStream os = new java.io.FileOutputStream(config)) {
            os.write((json + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * Copy {@code manifest} to {@code out} with this config applied: ${placeholders}, package,
     * version, SDK levels and debuggable.
     */
    public File patch_manifest(File manifest, File out) throws IOException {
        String xml = new String(Files2.read_all(new FileInputStream(manifest)), StandardCharsets.UTF_8);
        Map<String, Object> placeholders = object("manifestPlaceholders");
        String id = application_id != null ? application_id
                : package_name != null ? package_name : attribute(xml, "manifest", "package");
        if (id != null && !placeholders.containsKey("applicationId")) placeholders.put("applicationId", id);
        for (Map.Entry<String, Object> e : placeholders.entrySet()) {
            xml = xml.replace("${" + e.getKey() + "}", xml_escape(String.valueOf(e.getValue())));
        }

        xml = set_attr(xml, "manifest", "package", package_name);
        xml = set_attr(xml, "manifest", "android:versionCode", version_code);
        xml = set_attr(xml, "manifest", "android:versionName", version_name);
        if ((min_sdk != null || target_sdk != null || max_sdk != null) && tag_start(xml, "uses-sdk") < 0) {
            int end = close_of_tag(xml, tag_start(xml, "manifest"));
            if (end > 0) xml = xml.substring(0, end + 1) + "\n    <uses-sdk />" + xml.substring(end + 1);
        }
        xml = set_attr(xml, "uses-sdk", "android:minSdkVersion", min_sdk);
        xml = set_attr(xml, "uses-sdk", "android:targetSdkVersion", target_sdk);
        xml = set_attr(xml, "uses-sdk", "android:maxSdkVersion", max_sdk);
        xml = set_attr(xml, "application", "android:debuggable", debuggable);

        Files2.mkdirs(out.getParentFile());
        try (OutputStream os = new java.io.FileOutputStream(out)) {
            os.write(xml.getBytes(StandardCharsets.UTF_8));
        }
        return out;
    }

    /** An attribute of the first tag with this name, or null. */
    static String attribute(String xml, String tag, String attr) {
        int start = tag_start(xml, tag);
        int end = start < 0 ? -1 : close_of_tag(xml, start);
        if (end < 0) return null;
        Matcher m = Pattern.compile("\\s" + Pattern.quote(attr) + "\\s*=\\s*\"([^\"]*)\"")
                .matcher(xml.substring(start, end));
        return m.find() ? m.group(1) : null;
    }

    private static int tag_start(String xml, String tag) {
        Matcher m = Pattern.compile("<" + tag + "(?=[\\s/>])").matcher(xml);
        return m.find() ? m.start() : -1;
    }

    /** Sets an attribute of the first such tag; nothing happens for a null value or a missing tag. */
    private static String set_attr(String xml, String tag, String attr, Object value) {
        if (value == null) return xml;
        int start = tag_start(xml, tag);
        int end = start < 0 ? -1 : close_of_tag(xml, start);
        if (end < 0) return xml;
        if (xml.charAt(end - 1) == '/') end--;
        String inner = xml.substring(start, end);
        String text = attr + "=\"" + xml_escape(String.valueOf(value)) + "\"";
        Matcher m = Pattern.compile(Pattern.quote(attr) + "\\s*=\\s*\"[^\"]*\"").matcher(inner);
        inner = m.find() ? m.replaceFirst(Matcher.quoteReplacement(text)) : inner + " " + text;
        return xml.substring(0, start) + inner + xml.substring(end);
    }

    private static int close_of_tag(String xml, int start) {
        boolean dq = false, sq = false;
        for (int i = start; i < xml.length(); i++) {
            char ch = xml.charAt(i);
            if (dq) { if (ch == '"') dq = false; }
            else if (sq) { if (ch == '\'') sq = false; }
            else if (ch == '"') dq = true;
            else if (ch == '\'') sq = true;
            else if (ch == '>') return i;
        }
        return -1;
    }

    private static String xml_escape(String v) {
        return v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** Tiny JSON parser: objects at the top level, enough for build config files. */
    static final class Json {
        private final String s;
        private int i;

        private Json(String s) { this.s = s; }

        static Map<String, Object> parse_object(String text) {
            Json j = new Json(text);
            j.skip_ws();
            j.expect('{');
            return j.object();
        }

        private Map<String, Object> object() {
            Map<String, Object> m = new LinkedHashMap<>();
            skip_ws();
            if (peek('}')) { i++; return m; }
            for (;;) {
                skip_ws();
                String key = string();
                skip_ws();
                expect(':');
                skip_ws();
                m.put(key, value());
                skip_ws();
                if (peek(',')) { i++; continue; }
                expect('}');
                return m;
            }
        }

        private Object value() {
            skip_ws();
            char ch = peek_char();
            if (ch == '{') { i++; return object(); }
            if (ch == '[') return array();
            if (ch == '"') return string();
            if (ch == 't') { expect_literal("true"); return Boolean.TRUE; }
            if (ch == 'f') { expect_literal("false"); return Boolean.FALSE; }
            if (ch == 'n') { expect_literal("null"); return null; }
            return number();
        }

        @SuppressWarnings("unused")
        private java.util.List<Object> array() {
            java.util.List<Object> a = new java.util.ArrayList<>();
            expect('[');
            skip_ws();
            if (peek(']')) { i++; return a; }
            for (;;) {
                skip_ws();
                a.add(value());
                skip_ws();
                if (peek(',')) { i++; continue; }
                expect(']');
                return a;
            }
        }

        private String string() {
            expect('"');
            StringBuilder out = new StringBuilder();
            for (;;) {
                if (i >= s.length()) throw new IllegalArgumentException("Unterminated string");
                char ch = s.charAt(i++);
                if (ch == '"') return out.toString();
                if (ch == '\\') {
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"': out.append('"'); break;
                        case '\\': out.append('\\'); break;
                        case '/': out.append('/'); break;
                        case 'b': out.append('\b'); break;
                        case 'f': out.append('\f'); break;
                        case 'n': out.append('\n'); break;
                        case 'r': out.append('\r'); break;
                        case 't': out.append('\t'); break;
                        case 'u':
                            out.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                            break;
                        default: throw new IllegalArgumentException("Bad escape \\" + e);
                    }
                } else {
                    out.append(ch);
                }
            }
        }

        private Number number() {
            int start = i;
            if (peek_char() == '-') i++;
            while (i < s.length()) {
                char ch = s.charAt(i);
                if (Character.isDigit(ch) || ch == '.' || ch == 'e' || ch == 'E' || ch == '+' || ch == '-') i++;
                else break;
            }
            String num = s.substring(start, i);
            if (num.indexOf('.') >= 0 || num.indexOf('e') >= 0 || num.indexOf('E') >= 0)
                return Double.parseDouble(num);
            return Long.parseLong(num);
        }

        private char peek_char() { return s.charAt(i); }
        private boolean peek(char ch) { return i < s.length() && s.charAt(i) == ch; }
        private void expect(char ch) { skip_ws(); if (!peek(ch)) throw new IllegalArgumentException("Expected '" + ch + "'"); i++; }
        private void expect_literal(String lit) {
            for (int k = 0; k < lit.length(); k++) {
                if (i + k >= s.length() || s.charAt(i + k) != lit.charAt(k))
                    throw new IllegalArgumentException("Expected '" + lit + "'");
            }
            i += lit.length();
        }
        private void skip_ws() {
            while (i < s.length()) {
                char ch = s.charAt(i);
                if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r') i++; else break;
            }
        }
    }
}
