package pro.pixelx.pipeline;

import com.android.tools.r8.CompilationFailedException;
import com.android.tools.r8.CompilationMode;
import com.android.tools.r8.OutputMode;
import com.android.tools.r8.R8;
import com.android.tools.r8.R8Command;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** "minify": true — R8 removes unused code, shortens names and writes the dex files. */
final class Shrinker {
    /** What every Android app needs kept, as in the SDK's proguard-android-optimize.txt. */
    private static final List<String> DEFAULT_RULES = Arrays.asList(
            "-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod",
            "-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }",
            "-keepclassmembers enum * { public static **[] values(); public static ** valueOf(java.lang.String); }",
            "-keepclassmembers class * implements android.os.Parcelable { public static final ** CREATOR; }",
            "-keepclassmembers public class * extends android.view.View { void set*(***); *** get*(); }",
            "-keepclassmembers class * extends android.app.Activity { public void *(android.view.View); }",
            "-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }",
            "-keepclassmembers class **.R$* { public static <fields>; }");

    private Shrinker() {}

    /** The rule files that libraries bring along, unpacked into {@code into}. */
    static List<File> library_rules(List<File> aar_dirs, List<File> jars, File into) throws IOException {
        Files2.delete_recursively(into);
        Files2.mkdirs(into);
        List<File> out = new ArrayList<>();
        List<String> services = new ArrayList<>();
        for (File dir : aar_dirs) {
            File rules = new File(dir, "proguard.txt");
            if (rules.isFile()) out.add(rules);
        }
        for (File jar : jars) {
            try (ZipFile zip = new ZipFile(jar)) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry e = entries.nextElement();
                    if (e.isDirectory()) continue;
                    if (e.getName().startsWith("META-INF/services/")) {
                        try (java.io.InputStream in = zip.getInputStream(e)) {
                            String service = e.getName().substring("META-INF/services/".length());
                            keep_service(services, service, new String(Files2.read_all(in), StandardCharsets.UTF_8));
                        }
                    }
                    if (!e.getName().startsWith("META-INF/proguard/")) continue;
                    File file = new File(into, out.size() + ".pro");
                    try (java.io.InputStream in = zip.getInputStream(e)) {
                        Files.write(file.toPath(), Files2.read_all(in));
                    }
                    out.add(file);
                }
            }
        }
        if (!services.isEmpty()) {
            File file = new File(into, "services.pro");
            Files.write(file.toPath(), services, StandardCharsets.UTF_8);
            out.add(file);
        }
        return out;
    }

    /** ServiceLoader finds these by name, which R8 cannot see in files packaged beside the dex. */
    private static void keep_service(List<String> rules, String service, String implementations) {
        rules.add("-keepnames class " + service);
        for (String line : implementations.split("\n")) {
            String name = line.replaceAll("#.*", "").trim();
            if (!name.isEmpty()) rules.add("-keep class " + name + " { <init>(); }");
        }
    }

    static void run(List<File> program, List<File> compile_only, File android_jar, List<File> rules,
                    File out_dir, File mapping, int min_sdk, Logger log) throws Exception {
        // PixelX leaves out R8's table of Android API levels; this stops R8 from looking for it.
        System.setProperty("com.android.tools.r8.disableApiModeling", "1");
        File defaults = new File(out_dir.getParentFile(), "default-rules.pro");
        Files.write(defaults.toPath(), DEFAULT_RULES, StandardCharsets.UTF_8);

        List<Path> config = new ArrayList<>();
        config.add(defaults.toPath());
        for (File f : rules) config.add(f.toPath());
        List<Path> libraries = new ArrayList<>();
        libraries.add(android_jar.toPath());
        for (File f : compile_only) libraries.add(f.toPath());
        List<Path> inputs = new ArrayList<>();
        for (File f : program) inputs.add(f.toPath());
        Files2.mkdirs(out_dir);
        try {
            R8.run(R8Command.builder()
                    .setMode(CompilationMode.RELEASE)
                    .setMinApiLevel(min_sdk)
                    .addLibraryFiles(libraries)
                    .addProgramFiles(inputs)
                    .addProguardConfigurationFiles(config)
                    .setProguardMapOutputPath(mapping.toPath())
                    .setOutput(out_dir.toPath(), OutputMode.DexIndexed)
                    .build());
        } catch (CompilationFailedException e) {
            Throwable cause = e.getCause();
            log.log("R8 failed. A \"Missing class\" from an optional library part needs a -dontwarn rule.");
            throw new BuildException("R8 failed: " + (cause == null ? e : cause).getMessage(), e);
        }
        if (Dexer.dex_files(out_dir).isEmpty()) throw new BuildException("R8 produced no .dex files");
    }
}
