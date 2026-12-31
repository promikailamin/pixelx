package pro.pixelx.project;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Creates and describes project folders. No Android imports, so it runs on a desktop JVM too. */
public final class Projects {
    private Projects() {}

    private static final Set<String> RESERVED = new HashSet<>(Arrays.asList((
            "abstract assert boolean break byte case catch char class const continue default do double "
            + "else enum extends final finally float for goto if implements import instanceof int interface "
            + "long native new package private protected public return short static strictfp super switch "
            + "synchronized this throw throws transient try void volatile while true false null").split(" ")));

    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z][A-Za-z0-9_]*");
    private static final Pattern APP_NAME =
            Pattern.compile("<string\\s+name=\"app_name\"\\s*>(.*?)</string>", Pattern.DOTALL);
    private static final Pattern PACKAGE = Pattern.compile("\"package\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern ANDROIDX = Pattern.compile("\"(androidx|isUsingAndroidX)\"\\s*:\\s*(true|false)");

    /** @return why the package name is unusable, or null when it is fine */
    public static String packageError(String name) {
        String[] parts = name.split("\\.", -1);
        if (parts.length < 2) return "Use at least two parts, like com.example.app";
        for (String part : parts) {
            if (!SEGMENT.matcher(part).matches()) return "Each part starts with a letter; only letters, digits, _";
            if (RESERVED.contains(part)) return "\"" + part + "\" is a Java keyword";
        }
        return null;
    }

    /** A project that also calls into C++ built from jni/. */
    public static File createNative(File root, String label, String pkg, boolean androidx) throws IOException {
        File dir = create(root, label, pkg, androidx);
        pkg = pkg.trim();
        File activity = new File(dir, "java/" + pkg.replace('.', '/') + "/MainActivity.java");
        String java = read(activity)
                .replace("import android.os.Bundle;\n", "import android.os.Bundle;\nimport android.widget.TextView;\n")
                .replace("    @Override\n", "    static {\n        System.loadLibrary(\"app\");\n    }\n\n"
                        + "    private native String stringFromJNI();\n\n    @Override\n")
                .replace("setContentView(R.layout.activity_main);\n", "setContentView(R.layout.activity_main);\n"
                        + "        TextView message = findViewById(R.id.message);\n"
                        + "        message.setText(stringFromJNI());\n");
        write(activity, java);
        File layout = new File(dir, "res/layout/activity_main.xml");
        write(layout, read(layout).replace("    <TextView\n", "    <TextView\n        android:id=\"@+id/message\"\n"));
        String symbol = "Java_" + pkg.replace("_", "_1").replace('.', '_') + "_MainActivity_stringFromJNI";
        write(new File(dir, "jni/app.cpp"), "#include <jni.h>\n#include <string>\n\n"
                + "extern \"C\" JNIEXPORT jstring JNICALL\n" + symbol + "(JNIEnv *env, jobject) {\n"
                + "    std::string text = \"Hello from C++\";\n"
                + "    return env->NewStringUTF(text.c_str());\n}\n");
        return dir;
    }

    /** Creates a ready-to-build project below {@code root} and returns its folder. */
    public static File create(File root, String label, String pkg, boolean androidx) throws IOException {
        label = label.trim();
        pkg = pkg.trim();
        if (label.isEmpty()) throw new IOException("Enter an app name");
        String error = packageError(pkg);
        if (error != null) throw new IOException(error);

        String base = label.replaceAll("[^\\p{L}\\p{N} _-]", "").trim();
        if (base.isEmpty()) base = "Project";
        if (base.length() > 40) base = base.substring(0, 40).trim();
        File dir = new File(root, base);
        for (int i = 2; dir.exists(); i++) dir = new File(root, base + " " + i);
        if (!dir.mkdirs()) throw new IOException("Could not create " + dir);

        write(new File(dir, "config.json"), "{\n    \"package\": \"" + pkg + "\",\n"
                + "    \"versionCode\": 1,\n    \"versionName\": \"1.0\",\n"
                + "    \"minSdk\": 23,\n    \"targetSdk\": 34,\n    \"androidx\": " + androidx + "\n}\n");

        String theme = androidx ? "@style/Theme.AppCompat.DayNight" : "@android:style/Theme.DeviceDefault";
        write(new File(dir, "AndroidManifest.xml"),
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    package=\"" + pkg + "\">\n\n"
                + "    <application\n"
                + "        android:label=\"@string/app_name\"\n"
                + "        android:theme=\"" + theme + "\">\n"
                + "        <activity\n"
                + "            android:name=\".MainActivity\"\n"
                + "            android:exported=\"true\">\n"
                + "            <intent-filter>\n"
                + "                <action android:name=\"android.intent.action.MAIN\" />\n"
                + "                <category android:name=\"android.intent.category.LAUNCHER\" />\n"
                + "            </intent-filter>\n"
                + "        </activity>\n"
                + "    </application>\n"
                + "</manifest>\n");

        String superClass = androidx ? "AppCompatActivity" : "Activity";
        String superImport = androidx ? "androidx.appcompat.app.AppCompatActivity" : "android.app.Activity";
        write(new File(dir, "java/" + pkg.replace('.', '/') + "/MainActivity.java"),
                "package " + pkg + ";\n\n"
                + "import " + superImport + ";\n"
                + "import android.os.Bundle;\n\n"
                + "public class MainActivity extends " + superClass + " {\n"
                + "    @Override\n"
                + "    protected void onCreate(Bundle savedInstanceState) {\n"
                + "        super.onCreate(savedInstanceState);\n"
                + "        setContentView(R.layout.activity_main);\n"
                + "    }\n"
                + "}\n");

        write(new File(dir, "res/layout/activity_main.xml"),
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<LinearLayout xmlns:android=\"http://schemas.android.com/apk/res/android\"\n"
                + "    android:layout_width=\"match_parent\"\n"
                + "    android:layout_height=\"match_parent\"\n"
                + "    android:gravity=\"center\"\n"
                + "    android:orientation=\"vertical\">\n\n"
                + "    <TextView\n"
                + "        android:layout_width=\"wrap_content\"\n"
                + "        android:layout_height=\"wrap_content\"\n"
                + "        android:text=\"@string/hello\"\n"
                + "        android:textSize=\"22sp\" />\n"
                + "</LinearLayout>\n");

        write(new File(dir, "res/values/strings.xml"),
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<resources>\n"
                + "    <string name=\"app_name\">" + escape(label) + "</string>\n"
                + "    <string name=\"hello\">Hello, world!</string>\n"
                + "</resources>\n");
        return dir;
    }

    /** The app label from res/values/strings.xml, else the folder name. */
    public static String label(File project) {
        String xml = read(new File(project, "res/values/strings.xml"));
        Matcher m = APP_NAME.matcher(xml);
        return m.find() ? unescape(m.group(1)) : project.getName();
    }

    public static String packageName(File project) {
        Matcher m = PACKAGE.matcher(read(new File(project, "config.json")));
        return m.find() ? m.group(1) : "";
    }

    public static boolean usesAndroidx(File project) {
        Matcher m = ANDROIDX.matcher(read(new File(project, "config.json")));
        return m.find() && m.group(2).equals("true");
    }

    public static void setUsesAndroidx(File project, boolean on) throws IOException {
        File file = new File(project, "config.json");
        String json = read(file).trim();
        Matcher m = ANDROIDX.matcher(json);
        if (m.find()) {
            json = m.replaceFirst("\"$1\": " + on);
        } else if (json.startsWith("{")) {
            String rest = json.substring(1).trim();
            json = "{\n    \"androidx\": " + on + (rest.equals("}") ? "\n" : ",\n    ") + rest;
        } else {
            json = "{\n    \"androidx\": " + on + "\n}";
        }
        write(file, json + "\n");
    }

    /** Deletes a file or folder. A symbolic link is removed, never followed. */
    public static void delete(File f) throws IOException {
        File[] children = Files.isSymbolicLink(f.toPath()) ? null : f.listFiles();
        if (children != null) for (File c : children) delete(c);
        Files.deleteIfExists(f.toPath());
    }

    /** A plain file name that stays inside its parent folder. */
    public static boolean validFileName(String name) {
        return !name.isEmpty() && !name.equals(".") && !name.equals("..")
                && name.indexOf('/') < 0 && name.indexOf('\0') < 0;
    }

    /** Starting content for a new file, based on its name and folder. */
    public static String template(File project, File file) {
        String name = file.getName();
        if (name.endsWith(".java")) {
            String javaRoot = new File(project, "java").getPath() + "/";
            String parent = file.getParent() + "/";
            String pkg = parent.startsWith(javaRoot) && parent.length() > javaRoot.length()
                    ? parent.substring(javaRoot.length(), parent.length() - 1).replace('/', '.') : "";
            return (pkg.isEmpty() ? "" : "package " + pkg + ";\n\n")
                    + "public class " + name.substring(0, name.length() - 5) + " {\n}\n";
        }
        if (name.toLowerCase(Locale.ROOT).endsWith(".xml")) {
            String head = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n";
            return file.getParentFile().getName().startsWith("values") ? head + "<resources>\n</resources>\n" : head;
        }
        return "";
    }

    private static String escape(String s) {
        s = s.replace("\\", "\\\\").replace("'", "\\'").replace("\"", "\\\"")
                .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        return s.startsWith("@") || s.startsWith("?") ? "\\" + s : s;
    }

    private static String unescape(String s) {
        s = s.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
        return s.replaceAll("\\\\(.)", "$1");
    }

    private static String read(File f) {
        try {
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static void write(File f, String text) throws IOException {
        File parent = f.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Could not create " + parent);
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }
}
