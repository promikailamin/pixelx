package pro.pixelx.pipeline;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
        /** Set when the project has Kotlin. */
        public KotlinCompiler kotlin;
        /** Downloaded annotation processor jars. */
        public List<File> processors = new ArrayList<>();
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
        ProjectConfig config = ProjectConfig.load(c.project_dir);
        for (String key : config.unknown_keys()) log.log("warning: config.json: unknown key \"" + key + "\"");

        // config.json wins over the manifest; it is applied to a copy, never to the project's file.
        File patched_manifest = config.patch_manifest(manifest,
                new File(new File(c.work_dir, "manifest"), "AndroidManifest.xml"));
        String manifest_text = new String(Files.readAllBytes(patched_manifest.toPath()), StandardCharsets.UTF_8);
        int min_sdk = sdk(config.min_sdk, manifest_text, "android:minSdkVersion", c.min_sdk);
        int target_sdk = sdk(config.target_sdk, manifest_text, "android:targetSdkVersion", c.target_sdk);
        File jni = ProjectConfig.resolve(c.project_dir, config.string("jniDir", "jni"));
        boolean native_code = !Boolean.FALSE.equals(config.ndk) && NativeBuild.present(jni);
        if (Boolean.TRUE.equals(config.ndk) && !native_code) {
            throw new BuildException("config.json asks for the NDK, but " + jni.getName() + "/ has no C/C++");
        }
        if (native_code && min_sdk < NativeBuild.MIN_SDK) {
            log.log("minSdk raised from " + min_sdk + " to " + NativeBuild.MIN_SDK + " for the native code");
            min_sdk = NativeBuild.MIN_SDK;
        }
        String own_jar = config.string("androidJar", null);
        File android_jar = own_jar == null ? c.android_jar : ProjectConfig.resolve(c.project_dir, own_jar);
        if (!android_jar.isFile()) throw new BuildException("Missing androidJar " + android_jar);
        log.log("minSdk " + min_sdk + ", targetSdk " + target_sdk);

        for (File dir : config.files(c.project_dir, "libDirs", "libs")) {
            for (File f : Files2.list_recursively(dir, "")) {
                String name = f.getName();
                if (name.endsWith(".jar") || name.endsWith(".aar")) c.libraries.add(f);
            }
        }
        prepare_libs();
        File manifest_to_link = merge_manifests(config, patched_manifest, manifest_text);

        // 1. resources
        step("1/5  AAPT2: compile + link resources");
        List<File> res_dirs = new ArrayList<>(lib_res);
        for (File dir : config.files(c.project_dir, "resDirs", "res")) {
            if (dir.isDirectory()) res_dirs.add(dir);       // after the libraries, so the project wins
        }
        List<File> compiled = new ArrayList<>();
        for (File dir : res_dirs) {
            File result = cache.get("res", BuildCache.key(c.aapt2.length(), dir), 80,
                    tmp -> Aapt2.compile(c.aapt2, dir, new File(tmp, "res.zip"), log, c.cancel));
            compiled.add(new File(result, "res.zip"));
        }
        boolean minify = Boolean.TRUE.equals(config.flag("minify"));
        List<String> aapt2_args = config.list("aapt2Args");
        if (config.application_id != null) {
            aapt2_args.add("--rename-manifest-package");
            aapt2_args.add(config.application_id);
        }
        final int min = min_sdk, target = target_sdk;
        String link_key = BuildCache.key(c.aapt2.length(), android_jar.length(), min, target,
                lib_packages, aapt2_args, manifest_to_link, compiled, minify);
        File linked = cache.get("link", link_key, 4, tmp -> {
            List<String> args = new ArrayList<>(aapt2_args);
            if (minify) {                   // keep rules for the classes the manifest and layouts name
                args.add("--proguard");
                args.add(new File(tmp, "aapt-rules.pro").getPath());
            }
            Aapt2.link(c.aapt2, android_jar, manifest_to_link, compiled, lib_packages,
                    new File(tmp, "gen"), new File(tmp, "res.apk"), min, target, args, log, c.cancel);
        });
        File gen = new File(linked, "gen");

        // 2 + 3. the project's own code: skipped when neither sources, R.java nor libraries changed
        List<File> sources = new ArrayList<>();
        for (File dir : config.files(c.project_dir, "sourceDirs", "java", "kotlin")) if (dir.isDirectory()) sources.add(dir);
        sources.add(gen);
        File build_config = BuildConfigWriter.write(config, manifest_text, new File(c.work_dir, "buildconfig"));
        if (build_config != null) sources.add(build_config);
        List<File> aidl_dirs = config.files(c.project_dir, "aidlDirs", "aidl", "java");
        File aidl = AidlCompiler.compile(aidl_dirs, new File(c.work_dir, "aidl"));
        if (aidl != null) sources.add(aidl);
        if (Boolean.TRUE.equals(config.flag("viewBinding"))) {
            String r_package = ProjectConfig.attribute(manifest_text, "manifest", "package");
            if (r_package == null) throw new BuildException("viewBinding needs a package name");
            sources.add(ViewBindingWriter.write(config.files(c.project_dir, "resDirs", "res"), r_package,
                    !has_class("androidx/viewbinding/ViewBinding.class"), new File(c.work_dir, "binding")));
        }
        String java_version = config.string("javaVersion", c.java_version);
        List<String> ecj_args = config.list("ecjArgs");
        String libs_key = BuildCache.key(android_jar.length(), min, lib_jars);
        List<File> processor_jars = new ArrayList<>(c.processors);      // the downloaded ones
        for (String entry : config.list("annotationProcessors")) {
            if (!entry.endsWith(".jar")) continue;
            File jar = ProjectConfig.resolve(c.project_dir, entry);
            if (!jar.isFile()) throw new BuildException("Missing annotation processor " + jar);
            processor_jars.add(jar);
        }
        List<String> processor_names = config.list("processorClasses");
        List<String> processor_args = new ArrayList<>();
        Map<?, ?> options = config.object("annotationProcessorOptions");
        if (options != null) {
            for (Map.Entry<?, ?> e : options.entrySet()) {
                processor_args.add("-A" + e.getKey() + "=" + String.valueOf(e.getValue())
                        .replace("${projectDir}", c.project_dir.getAbsolutePath()));
            }
        }
        String code_key = BuildCache.key(java_version, ecj_args, libs_key, c.extra_libs, sources,
                processor_jars, processor_names, processor_args,
                c.kotlin == null ? "" : c.kotlin.version, config.list("kotlincArgs"));
        File code = cache.get("project_dex", BuildCache.key(code_key, minify), 4, tmp -> {
            step("2/5  ECJ: compile Java");
            File classes = new File(tmp, "classes");
            Files2.mkdirs(classes);
            AnnotationProcessing processing = processor_jars.isEmpty() ? null
                    : processing(cache, processor_jars, processor_names, processor_args,
                            android_jar, new File(tmp, "generated"));
            List<File> java_classpath = classpath(android_jar);
            if (KotlinCompiler.present(sources)) {      // first, so that Java can use the result
                if (c.kotlin == null) throw new BuildException("This project has Kotlin, "
                        + "but no Kotlin compiler was given.");
                c.kotlin.compile(sources, java_classpath, classes, java_version,
                        config.list("kotlincArgs"), log);
                java_classpath = new ArrayList<>(java_classpath);
                java_classpath.add(classes);
            }
            JavaCompiler.compile(sources, java_classpath, classes, java_version, ecj_args,
                    processing, log);
            if (Files2.list_recursively(classes, ".class").isEmpty()) {
                throw new BuildException("No .class files were produced");
            }
            if (minify) return;         // R8 takes the classes, together with the libraries

            step("3/5  D8: dex the project");
            File dex = new File(tmp, "dex");
            Files2.mkdirs(dex);
            Dexer.run(Files2.list_recursively(classes, ".class"), lib_jars, android_jar, dex, min);
        });
        List<File> dex_files = new ArrayList<>();
        if (minify) {
            step("3/5  R8: shrink and dex");
            List<File> rules = new ArrayList<>(config.files(c.project_dir, "proguardFiles"));
            if (rules.isEmpty()) {
                File own = new File(c.project_dir, "proguard-rules.pro");
                if (own.isFile()) rules.add(own);
            }
            for (File f : rules) if (!f.isFile()) throw new BuildException("Missing proguard file " + f);
            rules.add(new File(linked, "aapt-rules.pro"));
            rules.addAll(Shrinker.library_rules(lib_dirs, lib_jars, new File(c.work_dir, "rules")));
            String shrink_key = BuildCache.key(code_key, rules);
            File shrunk = cache.get("r8", shrink_key, 2, tmp -> {
                List<File> program = new ArrayList<>(Files2.list_recursively(new File(code, "classes"), ".class"));
                program.addAll(lib_jars);
                Shrinker.run(program, c.extra_libs, android_jar, rules,
                        new File(tmp, "dex"), new File(tmp, "mapping.txt"), min, log);
            });
            dex_files.addAll(Dexer.dex_files(new File(shrunk, "dex")));
            Files.copy(new File(shrunk, "mapping.txt").toPath(), new File(out, "mapping.txt").toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } else {
            dex_files.addAll(Dexer.dex_files(new File(code, "dex")));
            if (!lib_jars.isEmpty()) {
                step("D8: libraries");
                File libs = cache.get("lib_dex", libs_key, 3, tmp ->
                        Dexer.run(lib_jars, new ArrayList<>(), android_jar, tmp, min));
                dex_files.addAll(Dexer.dex_files(libs));
            }
        }

        File native_libs = null;
        if (native_code) {
            step("NDK: build C/C++");
            if (c.ndk == null) throw new BuildException("This project has C/C++: PixelX NDK is needed.");
            NativeBuild.Options native_options = NativeBuild.Options.of(config);
            if (native_options.name == null && native_options.libraries.isEmpty()) {
                native_options.name = NativeBuild.library_name(
                        config.files(c.project_dir, "sourceDirs", "java", "kotlin"),
                        config.files(c.project_dir, "jniLibsDirs", "jniLibs"), jni);
            }
            List<String> native_lib_entries = new ArrayList<>();
            for (Map.Entry<String, List<String>> e : native_options.libraries.entrySet()) {
                native_lib_entries.add(e.getKey() + "=" + e.getValue());
            }
            String ndk_key = BuildCache.key(
                    NativeBuild.MIN_SDK,
                    c.ndk.bin.getAbsolutePath(),
                    c.ndk.root.getAbsolutePath(),
                    c.ndk.cmake == null ? "" : c.ndk.cmake.getAbsolutePath(),
                    new File(c.ndk.bin, "clang").length(),
                    native_options.name == null ? "" : native_options.name,
                    native_options.c_flags,
                    native_options.cpp_flags,
                    native_options.ld_flags,
                    native_options.cmake_args,
                    native_options.c_standard == null ? "" : native_options.c_standard,
                    native_options.cpp_standard == null ? "" : native_options.cpp_standard,
                    native_options.abis,
                    native_lib_entries,
                    jni);
            native_libs = cache.get("ndk", ndk_key, 4, tmp ->
                    NativeBuild.build(c.ndk, jni, tmp, new File(c.work_dir, "cmake"),
                            native_options, log, c.cancel));
        }

        // 4. package + align
        step("4/5  Package + align APK");
        // Entry name -> file. The project is added last, so it replaces a library's file.
        Map<String, File> extras = new LinkedHashMap<>(JavaResources.extract(lib_jars,
                config.list("excludeResources"), new File(c.work_dir, "javares")));
        for (File dir : lib_dirs) {
            add_files(extras, "assets/", new File(dir, "assets"));
            add_files(extras, "lib/", new File(dir, "jni"));
        }
        for (File dir : config.files(c.project_dir, "assetsDirs", "assets")) add_files(extras, "assets/", dir);
        for (File dir : config.files(c.project_dir, "jniLibsDirs", "jniLibs")) add_files(extras, "lib/", dir);
        if (native_libs != null) add_files(extras, "lib/", native_libs);
        if (!processor_jars.isEmpty()) {            // files a processor wrote next to the classes
            File classes = new File(code, "classes");
            for (File f : Files2.list_recursively(classes, "")) {
                if (!f.isFile() || f.getName().endsWith(".class")) continue;
                extras.put(classes.toURI().relativize(f.toURI()).getPath(), f);
            }
        }
        List<String> abis = config.list("abiFilters");
        if (!abis.isEmpty()) {
            extras.keySet().removeIf(name -> name.startsWith("lib/") && !abis.contains(name.split("/")[1]));
        }
        File unsigned = new File(out, "app-unsigned.apk");
        ApkAssembler.assemble(new File(linked, "res.apk"), dex_files, extras, unsigned);

        // 5. sign (always: the signature covers the whole APK)
        step("5/5  Sign APK (v1+v2+v3)");
        File signed = new File(out, "app-signed.apk");
        Map<String, Object> signing = config.object("signing");
        if (signing.isEmpty()) Signer.sign(unsigned, signed, c.signing_key, c.signing_cert);
        else Signer.sign(unsigned, signed, c.project_dir, signing);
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
    private AnnotationProcessing processing(BuildCache cache, List<File> jars, List<String> names,
                                            List<String> options, File android_jar, File generated)
            throws Exception {
        Files2.mkdirs(generated);
        List<String> args = new ArrayList<>(options);
        args.add("-s");
        args.add(generated.getAbsolutePath());
        if (!AnnotationProcessing.on_android()) {
            return new AnnotationProcessing(AnnotationProcessing.desktop_loader(jars), names, args);
        }
        int api = android.os.Build.VERSION.SDK_INT;
        File dexed = cache.get("processors", BuildCache.key(api, jars), 2, tmp -> {
            log.log("D8: annotation processors (first time only)");
            AnnotationProcessing.dex_jar(jars, android_jar, api, tmp, new File(tmp, "processors.jar"));
        });
        File code_cache = new File(c.work_dir, "processor-cache");
        Files2.mkdirs(code_cache);
        return new AnnotationProcessing(AnnotationProcessing.android_loader(
                new File(dexed, "processors.jar"), code_cache), names, args);
    }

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
            File dir = new File(aar_dir, lib_dirs.size() + "-" + lib.getName().replace(".aar", ""));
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

    /** The app's manifest plus what the .aar libraries declare. */
    private File merge_manifests(ProjectConfig config, File app, String app_text) throws Exception {
        List<File> libraries = new ArrayList<>();
        for (File dir : lib_dirs) {
            File manifest = new File(dir, "AndroidManifest.xml");
            if (manifest.isFile()) libraries.add(manifest);
        }
        if (libraries.isEmpty()) return app;
        Map<String, String> placeholders = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : config.object("manifestPlaceholders").entrySet()) {
            placeholders.put(e.getKey(), String.valueOf(e.getValue()));
        }
        String id = config.application_id != null ? config.application_id
                : ProjectConfig.attribute(app_text, "manifest", "package");
        if (id != null && !placeholders.containsKey("applicationId")) placeholders.put("applicationId", id);
        File merged = new File(c.work_dir, "manifest/merged/AndroidManifest.xml");
        ManifestMerger.merge(app, libraries, placeholders, merged);
        log.log("merged " + libraries.size() + " library manifest(s)");
        return merged;
    }

    private boolean has_class(String entry) throws java.io.IOException {
        for (File jar : lib_jars) {
            try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(jar)) {
                if (zip.getEntry(entry) != null) return true;
            }
        }
        return false;
    }

    private static int sdk(Integer configured, String manifest, String attr, int fallback) throws BuildException {
        if (configured != null) return configured;
        String declared = ProjectConfig.attribute(manifest, "uses-sdk", attr);
        if (declared == null) return fallback;
        try {
            return Integer.parseInt(declared.trim());
        } catch (NumberFormatException e) {
            throw new BuildException(attr + " in AndroidManifest.xml is not a number: " + declared);
        }
    }

    /** android.jar first, then compile-only jars, then the libraries. */
    private List<File> classpath(File android_jar) {
        List<File> cp = new ArrayList<>();
        cp.add(android_jar);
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
