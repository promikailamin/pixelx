package pro.pixelx.pipeline;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** The files inside library jars that are not classes, which code loads with getResource(). */
final class JavaResources {
    /** Build-time and signing files that do not belong in an APK. */
    private static final Pattern SKIP = Pattern.compile(
            ".*\\.class|.*\\.kotlin_module|.*\\.kotlin_builtins|META-INF/MANIFEST\\.MF|META-INF/.*\\.(SF|RSA|DSA|EC)"
                    + "|META-INF/(maven|proguard|com\\.android\\.tools|versions)/.*|module-info\\..*");

    private JavaResources() {}

    /**
     * Unpacks them below {@code into} and returns APK entry name -> file. Service lists of several
     * jars are joined; for any other name the first jar wins.
     *
     * @param excludes globs from config.json, {@code *} within one folder and {@code **} across them
     */
    static Map<String, File> extract(List<File> jars, List<String> excludes, File into) throws IOException {
        Files2.delete_recursively(into);
        List<Pattern> excluded = new ArrayList<>();
        for (String glob : excludes) excluded.add(glob(glob));
        Map<String, File> out = new LinkedHashMap<>();
        String root = into.getCanonicalPath() + File.separator;
        for (File jar : jars) {
            try (ZipFile zip = new ZipFile(jar)) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    boolean service = name.startsWith("META-INF/services/");
                    if (entry.isDirectory() || SKIP.matcher(name).matches() || matches(excluded, name)) continue;
                    if (out.containsKey(name) && !service) continue;
                    File file = new File(into, name);
                    if (!file.getCanonicalPath().startsWith(root)) throw new IOException("Bad entry in " + jar);
                    Files2.mkdirs(file.getParentFile());
                    ByteArrayOutputStream data = new ByteArrayOutputStream();
                    if (out.containsKey(name)) {
                        data.write(Files.readAllBytes(file.toPath()));
                        data.write('\n');
                    }
                    try (InputStream in = zip.getInputStream(entry)) {
                        data.write(Files2.read_all(in));
                    }
                    Files.write(file.toPath(), data.toByteArray());
                    out.put(name, file);
                }
            }
        }
        return out;
    }

    private static boolean matches(List<Pattern> patterns, String name) {
        for (Pattern p : patterns) if (p.matcher(name).matches()) return true;
        return false;
    }

    private static Pattern glob(String glob) {
        if (glob.startsWith("/")) glob = glob.substring(1);
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (glob.startsWith("**", i)) {
                regex.append(".*");
                i++;
            } else if (c == '*') {
                regex.append("[^/]*");
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(regex.toString());
    }
}
