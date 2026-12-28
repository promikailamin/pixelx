package pro.pixelx.pipeline;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The whole "project folder -> installable APK" pipeline in one place.
 *
 *   project/AndroidManifest.xml ─┐
 *   project/res/               ├─ 1. aapt2 compile + link ─► res.apk + gen/R.java
 *   project/java/              │   (plus res/ and classes.jar from any .aar libs)
 *                                └─ 2. ECJ  (java + R.java)  ─► classes/*.class
 *                                   3. D8   (classes)        ─► dex/classes.dex
 *                                   4. zip  (res.apk + dex), aligned  ─► app-unsigned.apk
 *                                   5. apksig                ─► app-signed.apk   (install this)
 *
 * No Android or desktop specific code in here, only java.io + the tool libraries, so the same
 * class works inside the app and on a plain JVM.
 */
public final class Pipeline {

    public static final class Config {
        /** Contains AndroidManifest.xml, res/ and java/. */
        public File project_dir;
        /** Scratch + output directory; wiped on every build (only the "out" subfolder). */
        public File work_dir;
        /** Executable aapt2 for this device's ABI. */
        public File aapt2;
        /** A real SDK android.jar. */
        public File android_jar;
        /** .aar / .jar libraries that are compiled against AND packaged into the APK. */
        public List<File> libraries = new ArrayList<>();
        /**
         * Extra compile-time-only jars. Needs core-lambda-stubs.jar: android.jar has no
         * java.lang.invoke.LambdaMetafactory, which ECJ requires to compile any lambda.
         */
        public List<File> extra_libs = new ArrayList<>();
        /** PKCS#8 (DER) private key and X.509 (PEM) certificate used for signing. */
        public File signing_key;
        public File signing_cert;
        /** Needed only when the project has C/C++ in jni/. */
        public NativeBuild.Toolchain ndk;
        public int min_sdk = 21;
        public int target_sdk = 34;
        /** ECJ compliance flag, without the dash. */
        public String java_version = "14";
        public CancelToken cancel = new CancelToken();
    }

    private final Config c;
    private final Logger log;

    /** Filled by prepare_libs(). */
    private final List<File> lib_jars = new ArrayList<>();
    private final List<File> lib_dirs = new ArrayList<>();
    private final List<File> lib_res = new ArrayList<>();
    private final List<String> lib_packages = new ArrayList<>();

    public Pipeline(Config config, Logger logger) {
        this.c = config;
        this.log = logger;
    }

    /** @return the signed, installable APK */
    public File build() throws Exception {
        long t0 = System.currentTimeMillis();
        File out = new File(c.work_dir, "out");
        Files2.delete_recursively(out);
        Files2.mkdirs(out);
        BuildCache cache = new BuildCache(new File(c.work_dir, "cache"), log, c.cancel);

        File manifest = new File(c.project_dir, "AndroidManifest.xml");
        if (!manifest.isFile()) throw new BuildException("Missing " + manifest);
        File res_dir = new File(c.project_dir, "res");
        File java_dir = new File(c.project_dir, "java");

        // The APK's package / versionCode / versionName live in the project's config json
        // (config.json / build.json / pixelx.json), not in AndroidManifest.xml. Apply them
        // onto a patched copy of the manifest so aapt2 links the values the project asks for.
        File manifest_to_link;
        ProjectConfig config = ProjectConfig.load(c.project_dir);
        if (config != null && !config.is_empty()) {
            manifest_to_link = config.patch_manifest(manifest,
                    new File(new File(c.work_dir, "manifest"), "AndroidManifest.xml"));
        } else {
            manifest_to_link = manifest;
        }

        prepare_libs();

        // 1. resources
        step("1/5  AAPT2: compile + link resources");
        List<File> res_dirs = new ArrayList<>(lib_res);
        if (res_dir.isDirectory()) res_dirs.add(res_dir);     // last, so the project wins
        List<File> compiled = new ArrayList<>();
        for (File dir : res_dirs) {
            File result = cache.get("res", BuildCache.key(c.aapt2.length(), dir), 80,
                    tmp -> Aapt2.compile(c.aapt2, dir, new File(tmp, "res.zip"), log, c.cancel));
            compiled.add(new File(result, "res.zip"));
        }
        String link_key = BuildCache.key(c.aapt2.length(), c.android_jar.length(), c.min_sdk,
                c.target_sdk, lib_packages, manifest_to_link, compiled);
        File linked = cache.get("link", link_key, 4, tmp -> Aapt2.link(c.aapt2, c.android_jar, manifest_to_link,
                compiled, lib_packages, new File(tmp, "gen"), new File(tmp, "res.apk"),
                c.min_sdk, c.target_sdk, log, c.cancel));
        File gen = new File(linked, "gen");

        // 2 + 3. the project's own code: skipped when neither sources, R.java nor libraries changed
        String libs_key = BuildCache.key(c.android_jar.length(), c.min_sdk, lib_jars);
        String code_key = BuildCache.key(c.java_version, libs_key, c.extra_libs, java_dir, gen);
        File code = cache.get("project_dex", code_key, 4, tmp -> {
            step("2/5  ECJ: compile Java");
            File classes = new File(tmp, "classes");
            Files2.mkdirs(classes);
            List<File> sources = new ArrayList<>();
            sources.add(java_dir);
            sources.add(gen);
            JavaCompiler.compile(sources, classpath(), classes, c.java_version, log);

            step("3/5  D8: dex the project");
            List<File> class_files = Files2.list_recursively(classes, ".class");
            if (class_files.isEmpty()) throw new BuildException("No .class files were produced");
            File dex = new File(tmp, "dex");
            Files2.mkdirs(dex);
            Dexer.run(class_files, lib_jars, c.android_jar, dex, c.min_sdk);
        });
        List<File> dex_files = new ArrayList<>(Dexer.dex_files(new File(code, "dex")));

        if (!lib_jars.isEmpty()) {
            step("D8: libraries");
            File libs = cache.get("lib_dex", libs_key, 3, tmp ->
                    Dexer.run(lib_jars, new ArrayList<>(), c.android_jar, tmp, c.min_sdk));
            dex_files.addAll(Dexer.dex_files(libs));
        }

        File native_libs = new File(out, "native");
        File jni = new File(c.project_dir, "jni");
        if (NativeBuild.present(jni)) {
            step("NDK: build C/C++");
            if (c.ndk == null) throw new BuildException("This project has C/C++ in jni/: PixelX NDK is needed.");
            NativeBuild.build(c.ndk, jni, native_libs, new File(c.work_dir, "cmake"), log, c.cancel);
        }

        // 4. package + align
        step("4/5  Package + align APK");
        // Entry name -> file. The project is added last, so it replaces a library's file.
        Map<String, File> extras = new LinkedHashMap<>();
        for (File dir : lib_dirs) {
            add_files(extras, "assets/", new File(dir, "assets"));
            add_files(extras, "lib/", new File(dir, "jni"));
        }
        add_files(extras, "assets/", new File(c.project_dir, "assets"));
        add_files(extras, "lib/", new File(c.project_dir, "jniLibs"));
        add_files(extras, "lib/", native_libs);
        File unsigned = new File(out, "app-unsigned.apk");
        ApkAssembler.assemble(new File(linked, "res.apk"), dex_files, extras, unsigned);

        // 5. sign (always: the signature covers the whole APK)
        step("5/5  Sign APK (v1+v2+v3)");
        File signed = new File(out, "app-signed.apk");
        Signer.sign(unsigned, signed, c.signing_key, c.signing_cert);
        //noinspection ResultOfMethodCallIgnored
        unsigned.delete();
        c.cancel.check();

        log.log("Done in " + (System.currentTimeMillis() - t0) + " ms: " + signed + " (" + signed.length() + " bytes)");
        return signed;
    }

    private static void add_files(Map<String, File> into, String prefix, File dir) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (f.isDirectory()) add_files(into, prefix + f.getName() + "/", f);
            else into.put(prefix + f.getName(), f);
        }
    }

    /** Unpack each .aar and remember its jars, resources and R package. */
    private void prepare_libs() throws Exception {
        lib_jars.clear();
        lib_dirs.clear();
        lib_res.clear();
        lib_packages.clear();
        File aar_dir = new File(c.work_dir, "aars");
        Files2.delete_recursively(aar_dir);
        Files2.mkdirs(aar_dir);

        List<File> sorted = new ArrayList<>(c.libraries);
        Collections.sort(sorted);
        Pattern package_attr = Pattern.compile("package\\s*=\\s*\"([^\"]+)\"");

        for (File lib : sorted) {
            c.cancel.check();
            if (lib.getName().endsWith(".jar")) {
                lib_jars.add(lib);
                continue;
            }
            log.log("extracting aar: " + lib.getName());
            File dir = new File(aar_dir, lib.getName().replace(".aar", ""));
            Files2.extract_zip(lib, dir);
            lib_dirs.add(dir);

            File classes_jar = new File(dir, "classes.jar");
            if (classes_jar.isFile()) lib_jars.add(classes_jar);
            lib_jars.addAll(Files2.list_recursively(new File(dir, "libs"), ".jar"));

            File res = new File(dir, "res");
            if (!Files2.list_recursively(res, "").isEmpty()) lib_res.add(res);

            // A non-empty R.txt means the library code may use its own R class at run time.
            File r_txt = new File(dir, "R.txt");
            if (r_txt.length() > 0) {
                try (InputStream in = new FileInputStream(new File(dir, "AndroidManifest.xml"))) {
                    Matcher m = package_attr.matcher(new String(Files2.read_all(in), StandardCharsets.UTF_8));
                    if (m.find()) lib_packages.add(m.group(1));
                }
            }
        }
    }

    /** android.jar first, then compile-only jars, then the libraries. */
    private List<File> classpath() {
        List<File> cp = new ArrayList<>();
        cp.add(c.android_jar);
        cp.addAll(c.extra_libs);
        cp.addAll(lib_jars);
        return cp;
    }

    private long step_started;

    private void step(String name) {
        c.cancel.check();
        long now = System.currentTimeMillis();
        if (step_started != 0) log.log("(" + (now - step_started) + " ms since the previous step began)");
        step_started = now;
        log.log("\n== " + name);
    }
}
