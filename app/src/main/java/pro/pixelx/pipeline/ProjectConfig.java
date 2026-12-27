package pro.pixelx.pipeline;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A project's {@code config.json} (also {@code build.json} / {@code pixelx.json}) holds the
 * values that end up in the APK but are kept out of AndroidManifest.xml:
 * <pre>{@code
 * {
 *   "package": "com.example.myapp",
 *   "versionCode": 3,
 *   "versionName": "1.2.0"
 * }
 * }</pre>
 * <p>
 * The builder applies {@code package}, {@code versionCode} and {@code versionName} from the
 * JSON file onto a copy of AndroidManifest.xml before aapt2 links it, so the produced APK
 * uses those values. Every field is optional; missing ones leave the manifest untouched.
 * <p>
 * Dependency-free: runs on the desktop JVM too.
 */
public final class ProjectConfig {
    public final File config_file;
    public final String package_name;
    public final Integer version_code;
    public final String version_name;

    private ProjectConfig(File config_file, String package_name, Integer version_code, String version_name) {
        this.config_file = config_file;
        this.package_name = package_name;
        this.version_code = version_code;
        this.version_name = version_name;
    }

    /** True when the config file exists but sets none of package / versionCode / versionName. */
    public boolean is_empty() {
        return package_name == null && version_code == null && version_name == null;
    }

    /**
     * Load the first existing config file in the project dir, or null when there is none.
     * @throws IOException if the config file cannot be read or parsed.
     */
    public static ProjectConfig load(File project_dir) throws IOException {
        File[] candidates = {
                new File(project_dir, "config.json"),
                new File(project_dir, "build.json"),
                new File(project_dir, "pixelx.json"),
        };
        File config = null;
        for (File c : candidates) if (c.isFile()) { config = c; break; }
        if (config == null) return null;
        String text = new String(Files2.read_all(new FileInputStream(config)), StandardCharsets.UTF_8);
        Map<String, Object> o = Json.parse_object(text);
        String pkg = as_string(o.get("package"));
        Integer vc = as_int(o.get("versionCode"));
        String vn = as_string(o.get("versionName"));
        return new ProjectConfig(config, pkg, vc, vn);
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
            array.append(i == 0 ? "\n    \"" : ",\n    \"").append(list.get(i)).append('"');
        }
        array.append(list.isEmpty() ? "]" : "\n  ]");
        Matcher m = Pattern.compile("\"dependencies\"\\s*:\\s*\\[[^\\]]*\\]").matcher(json);
        if (m.find()) {
            json = json.substring(0, m.start()) + array + json.substring(m.end());
        } else if (json.startsWith("{")) {
            String rest = json.substring(1).trim();
            json = "{\n  " + array + (rest.equals("}") ? "\n" : ",\n  ") + rest;
        } else {
            throw new IOException("config.json is not a JSON object");
        }
        try (OutputStream os = new java.io.FileOutputStream(config)) {
            os.write((json + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Copy {@code manifest} to {@code out}, overriding package / versionCode / versionName from this config. */
    public File patch_manifest(File manifest, File out) throws IOException {
        String xml = new String(Files2.read_all(new FileInputStream(manifest)), StandardCharsets.UTF_8);
        String patched = apply_overrides(xml);
        Files2.mkdirs(out.getParentFile());
        try (OutputStream os = new java.io.FileOutputStream(out)) {
            os.write(patched.getBytes(StandardCharsets.UTF_8));
        }
        return out;
    }

    private String apply_overrides(String xml) {
        int start = xml.indexOf("<manifest");
        if (start < 0) return xml;
        int gt = close_of_tag(xml, start);
        if (gt < 0) return xml;
        String head = xml.substring(0, start);
        String inner = xml.substring(start, gt);   // <manifest ...   (no trailing '>')
        String tail = xml.substring(gt);             // >...
        if (package_name != null) inner = set_attr(inner, "package", package_name);
        if (version_code != null) inner = set_attr(inner, "android:versionCode", String.valueOf(version_code));
        if (version_name != null) inner = set_attr(inner, "android:versionName", version_name);
        return head + inner + tail;
    }

    private static String set_attr(String tag, String attr, String value) {
        Pattern p = Pattern.compile(Pattern.quote(attr) + "\\s*=\\s*\"[^\"]*\"");
        Matcher m = p.matcher(tag);
        String replacement = attr + "=\"" + xml_escape(value) + "\"";
        if (m.find()) return m.replaceAll(Matcher.quoteReplacement(replacement));
        return tag + " " + attr + "=\"" + xml_escape(value) + "\"";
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

    private static String as_string(Object v) { return v == null ? null : String.valueOf(v); }

    private static Integer as_int(Object v) {
        if (v == null) return null;
        if (v instanceof Number) return ((Number) v).intValue();
        try { return Integer.parseInt(String.valueOf(v).trim()); } catch (NumberFormatException e) { return null; }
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
            if (ch == '{') return object();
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
