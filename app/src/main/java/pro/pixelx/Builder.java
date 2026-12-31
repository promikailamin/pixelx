package pro.pixelx;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import pro.pixelx.pipeline.KotlinCompiler;
import pro.pixelx.pipeline.BuildManager;
import pro.pixelx.pipeline.CancelToken;
import pro.pixelx.pipeline.Dependencies;
import pro.pixelx.pipeline.NativeBuild;
import pro.pixelx.pipeline.Logger;
import pro.pixelx.pipeline.Pipeline;
import pro.pixelx.pipeline.ProjectConfig;

/**
 * Builds one project into a signed APK, from any Activity or Service.
 *
 * <pre>
 *   Builder b = new Builder(context, "My App").build(true);   // true = with androidx
 *   b.setListener(new Builder.Listener() {
 *       &#64;Override public void on_build_complete(File apk) { ... }
 *   });
 *   b.cancel();
 * </pre>
 *
 * Only one build runs at a time in the app. Listener methods are called on the main thread.
 */
public final class Builder {
    /** Override only what you need. */
    public interface Listener {
        default void on_update(String message) {}
        default void on_build_complete(File apk) {}
        default void on_build_cancel() {}
        default void on_build_failed(String reason, Throwable error) {}
        /** build() was ignored because a build is already running. */
        default void on_build_refused() {}
    }

    private final Context context;
    private final File project_dir;
    private final BuildManager manager = BuildManager.get();
    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile Listener listener;
    /** Raised by each build, so events still queued from an earlier build are dropped. */
    private volatile int generation;

    private final BuildManager.Listener relay = new BuildManager.Listener() {
        @Override
        public void on_update(String message) {
            post(l -> l.on_update(message));
        }

        @Override
        public void on_build_complete(File apk) {
            post(l -> l.on_build_complete(apk));
        }

        @Override
        public void on_build_cancel() {
            post(Listener::on_build_cancel);
        }

        @Override
        public void on_build_failed(String reason, Throwable error) {
            post(l -> l.on_build_failed(reason, error));
        }
    };

    private interface Event {
        void send(Listener l);
    }

    /** @param project_dir an absolute path, or a folder name inside files/projects/ */
    public Builder(Context context, String project_dir) {
        this.context = context.getApplicationContext();
        File dir = new File(project_dir);
        this.project_dir = dir.isAbsolute() ? dir
                : new File(context.getFilesDir(), "projects/" + project_dir);
    }

    /** Starts building in the background and returns at once. */
    public Builder build(boolean androidx) {
        generation++;
        boolean started = manager.start(id(),
                (log, cancel) -> felt(cancel, () -> run(androidx, log, cancel)), relay);
        if (!started) post(Listener::on_build_refused);
        return this;
    }

    /** Downloads the project's dependencies without building; on_build_complete gets null. */
    public Builder sync() {
        generation++;
        boolean started = manager.start(id(), (log, cancel) -> felt(cancel, () -> {
            List<String> declared = ProjectConfig.dependencies(project_dir);
            List<Dependencies.Artifact> found = resolve(context, project_dir, declared, log, cancel);
            log.log(declared.isEmpty() ? "No dependencies." : found.size() + " libraries ready.");
            return null;
        }), relay);
        if (!started) post(Listener::on_build_refused);
        return this;
    }

    /** Runs a job and vibrates to say how it went; a cancelled one stays quiet. */
    private <T> T felt(CancelToken cancel, java.util.concurrent.Callable<T> job) throws Exception {
        try {
            T result = job.call();
            Haptics.success(context);
            return result;
        } catch (Exception e) {
            if (!cancel.is_cancelled()) Haptics.failure(context);
            throw e;
        }
    }

    private static List<Dependencies.Artifact> resolve(Context context, File project, List<String> declared,
                                                       Logger log, CancelToken cancel) throws Exception {
        if (declared.isEmpty()) return new ArrayList<>();
        return new Dependencies(new File(context.getFilesDir(), "maven"), log, cancel)
                .resolve(declared, lock_file(context, project));
    }

    private static File lock_file(Context context, File project) {
        return new File(context.getFilesDir(), "work/" + project.getName() + "/dependencies.lock");
    }

    /** The downloaded classes of a project's dependencies, for code completion. */
    public static List<File> dependency_jars(Context context, File project) throws IOException {
        return Dependencies.class_jars(ProjectConfig.dependencies(project), lock_file(context, project));
    }

    private static boolean has_kotlin(File project) throws IOException {
        for (File dir : ProjectConfig.load(project).files(project, "sourceDirs", "java", "kotlin")) {
            if (KotlinCompiler.present(dir)) return true;
        }
        return false;
    }

    /** The plugin's standard library, unless a dependency asked for a newer one. */
    private static void add_stdlib(Context context, List<File> libraries, String version) throws Exception {
        Pattern stdlib = Pattern.compile("kotlin-stdlib(-jdk7|-jdk8|-common)?-(\\d[\\w.\\-]*)\\.jar");
        for (File lib : new ArrayList<>(libraries)) {
            Matcher m = stdlib.matcher(lib.getName());
            if (!m.matches()) continue;
            if (m.group(1) == null && Dependencies.compare(m.group(2), version) > 0) return;
            libraries.remove(lib);
        }
        libraries.addAll(KotlinPlugin.libraries(context));
    }

    /** Adds downloaded libraries; where a bundled androidx one is the same library, the newer stays. */
    private static void add_dependencies(List<File> libraries, List<Dependencies.Artifact> found, Logger log) {
        Pattern bundled = Pattern.compile("(.+?)-(\\d[\\w.\\-]*)\\.(aar|jar)");
        for (Dependencies.Artifact a : found) {
            File same = null;
            String version = null;
            if (a.group.startsWith("androidx.") || a.group.startsWith("org.jetbrains")
                    || a.group.equals("com.google.guava")) {
                for (File lib : libraries) {
                    Matcher m = bundled.matcher(lib.getName());
                    if (m.matches() && m.group(1).equals(a.name)) {
                        same = lib;
                        version = m.group(2);
                    }
                }
            }
            if (same != null && Dependencies.compare(version, a.version) >= 0) {
                log.log("using bundled " + same.getName() + " for " + a);
                continue;
            }
            if (same != null) libraries.remove(same);
            libraries.add(a.file);
        }
    }

    /** @return false if this project is not being built */
    public boolean cancel() {
        return manager.cancel(id());
    }

    /** Whether THIS project is being built. */
    public boolean is_running() {
        return manager.is_running(id());
    }

    /** Whether any project is being built. */
    public static boolean is_busy() {
        return BuildManager.get().is_running();
    }

    /** The project folder of the running or latest build, or null. */
    public static String latest_project() {
        return BuildManager.get().owner();
    }

    /**
     * If this project is building, or was the latest one built, the log and result are replayed.
     * Pass null in onDestroy, so the Activity is not kept in memory.
     */
    public Builder setListener(Listener l) {
        listener = l;
        if (l == null) manager.unlisten(relay);
        else manager.listen(id(), relay);
        return this;
    }

    // ---- internals ----

    private String id() {
        return project_dir.getAbsolutePath();
    }

    private void post(Event event) {
        int posted_for = generation;
        main.post(() -> {
            Listener l = listener;
            if (l != null && posted_for == generation) event.send(l);
        });
    }

    /** Prepare the tools and libraries, then run the pipeline. Called on the build thread. */
    private File run(boolean androidx, Logger log, CancelToken cancel) throws Exception {
        File root = context.getFilesDir();
        AssetManager assets = context.getAssets();

        File android_jar = android_jar(context, log);
        File lambda_stubs = lambda_stubs(context);
        File key = new File(root, "testkey.pk8");
        File cert = new File(root, "testkey.x509.pem");
        copy_asset(assets, "key/testkey.pk8", key);
        copy_asset(assets, "key/testkey.x509.pem", cert);

        // AAPT2 was packaged as lib/<abi>/libaapt2.so, Android extracted it for us.
        File aapt2 = new File(context.getApplicationInfo().nativeLibraryDir, "libaapt2.so");
        if (!aapt2.exists()) throw new IOException("aapt2 missing for this ABI: " + aapt2);

        Pipeline.Config c = new Pipeline.Config();
        c.project_dir = project_dir;
        // One work + cache folder per project, so projects never share cached build steps.
        c.work_dir = new File(new File(root, "work"), project_dir.getName());
        c.aapt2 = aapt2;
        c.android_jar = android_jar;
        c.extra_libs.add(lambda_stubs);

        if (androidx) {
            // Fresh copy each build, so files from an older PixelX version never linger.
            File libs_dir = new File(root, "libs");
            File[] old = libs_dir.listFiles();
            if (old != null) for (File f : old) {
                if (!f.delete()) throw new IOException("Could not delete " + f);
            }
            String[] names = assets.list("libs/androidx");
            if (names != null) {
                for (String name : names) {
                    cancel.check();
                    if (!name.endsWith(".aar") && !name.endsWith(".jar")) continue;
                    File lib = new File(libs_dir, name);
                    copy_asset(assets, "libs/androidx/" + name, lib);
                    c.libraries.add(lib);
                }
            }
            if (c.libraries.isEmpty()) throw new IOException("No androidx libraries in assets");
        }
        List<String> declared = ProjectConfig.dependencies(project_dir);
        add_dependencies(c.libraries, resolve(context, project_dir, declared, log, cancel), log);
        if (has_kotlin(project_dir)) {
            c.kotlin = KotlinPlugin.compiler(context);
            add_stdlib(context, c.libraries, c.kotlin.version);
        }
        List<String> processors = new ArrayList<>();
        for (String entry : ProjectConfig.load(project_dir).list("annotationProcessors")) {
            if (!entry.endsWith(".jar")) processors.add(entry);
        }
        if (!processors.isEmpty()) {
            File lock = new File(lock_file(context, project_dir).getParentFile(), "processors.lock");
            for (Dependencies.Artifact a : new Dependencies(new File(context.getFilesDir(), "maven"), log, cancel)
                    .resolve(processors, lock)) {
                if (a.file.getName().endsWith(".jar")) c.processors.add(a.file);
            }
        }
        c.signing_key = key;
        c.signing_cert = cert;
        // Defaults only: config.json and the manifest's <uses-sdk> come first (see Pipeline).
        c.min_sdk = androidx || !declared.isEmpty() ? 23 : 21;   // recent libraries need 23
        c.target_sdk = 34;
        c.cancel = cancel;
        ProjectConfig config = ProjectConfig.load(project_dir);
        File jni = ProjectConfig.resolve(project_dir, config.string("jniDir", "jni"));
        if (!Boolean.FALSE.equals(config.ndk) && NativeBuild.present(jni)) c.ndk = NdkPlugin.toolchain(context, log);
        return new Pipeline(c, log).build();
    }

    /** android.jar as a file, extracted from the APK on first use. Also used by code completion. */
    /** What javac needs to compile lambdas against android.jar. */
    public static synchronized File lambda_stubs(Context context) throws IOException {
        File jar = new File(context.getFilesDir(), "core-lambda-stubs.jar");
        // Not rewritten on every check: a build may be reading it.
        if (!jar.isFile()) copy_asset(context.getAssets(), "core-lambda-stubs.jar", jar);
        return jar;
    }

    public static synchronized File android_jar(Context context, Logger log) throws Exception {
        File jar = new File(context.getFilesDir(), "android.jar");
        long app_updated = context.getPackageManager()
                .getPackageInfo(context.getPackageName(), 0).lastUpdateTime;
        if (!jar.exists() || jar.lastModified() < app_updated) {
            log.log("Extracting android.jar from assets ...");
            File tmp = new File(context.getFilesDir(), "android.jar.tmp");
            try {
                copy_asset(context.getAssets(), "android.jar", tmp);
            } catch (FileNotFoundException e) {
                throw new IOException("assets/android.jar is missing. Put an SDK android.jar at "
                        + "app/src/main/assets/android.jar and rebuild PixelX.", e);
            }
            if (!tmp.renameTo(jar)) throw new IOException("Could not create " + jar);
        }
        return jar;
    }

    /** The classes of the bundled androidx libraries, as jars for code completion. */
    public static synchronized List<File> androidx_jars(Context context) throws IOException {
        AssetManager assets = context.getAssets();
        File dir = new File(context.getFilesDir(), "completion");
        long app_updated;
        try {
            app_updated = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0).lastUpdateTime;
        } catch (PackageManager.NameNotFoundException e) {
            throw new IOException(e);
        }
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("mkdirs " + dir);
        List<File> jars = new ArrayList<>();
        String[] names = assets.list("libs/androidx");
        if (names == null) return jars;
        for (String name : names) {
            if (!name.endsWith(".aar") && !name.endsWith(".jar")) continue;
            File jar = new File(dir, name + ".jar");
            if (!jar.exists() || jar.lastModified() < app_updated) {
                File tmp = new File(dir, "tmp");
                if (name.endsWith(".jar")) {
                    copy_asset(assets, "libs/androidx/" + name, tmp);
                } else if (!classes_of_aar(assets.open("libs/androidx/" + name), tmp)) {
                    continue;                   // resources only
                }
                if (!tmp.renameTo(jar)) throw new IOException("Could not create " + jar);
            }
            jars.add(jar);
        }
        return jars;
    }

    private static boolean classes_of_aar(InputStream aar, File to) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(aar)) {
            for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                if (!e.getName().equals("classes.jar")) continue;
                try (OutputStream out = new FileOutputStream(to)) {
                    byte[] buf = new byte[64 * 1024];
                    for (int n; (n = zip.read(buf)) > 0; ) out.write(buf, 0, n);
                }
                return true;
            }
        }
        return false;
    }

    static void copy_asset(AssetManager am, String asset_path, File dest) throws IOException {
        File parent = dest.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("mkdirs " + parent);
        try (InputStream in = am.open(asset_path); OutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }
}
