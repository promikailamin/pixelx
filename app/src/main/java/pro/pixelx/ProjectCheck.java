package pro.pixelx;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import pro.pixelx.analysis.Analyzer;
import pro.pixelx.analysis.Problem;
import pro.pixelx.pipeline.CancelToken;
import pro.pixelx.pipeline.NativeBuild;
import pro.pixelx.pipeline.ProjectConfig;

/** Finds problems in a project's files before it is built. Call off the main thread. */
public final class ProjectCheck {
    private static final long MAX_FILE = 500_000;

    private ProjectCheck() {}

    public static List<Problem> check(Context context, File project, File file, String text) throws Exception {
        return filter(context, Analyzer.check(file, text, prepare(context, project)));
    }

    /** Every source, resource and config file; files without problems are left out. */
    public static Map<File, List<Problem>> check_all(Context context, File project) throws Exception {
        Analyzer.Context prepared = prepare(context, project);
        List<File> files = new ArrayList<>();
        collect(project, files);
        Map<File, List<Problem>> out = new LinkedHashMap<>();
        for (File file : files) {
            String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            List<Problem> found = filter(context, Analyzer.check(file, text, prepared));
            if (!found.isEmpty()) out.put(file, found);
        }
        return out;
    }

    private static List<Problem> filter(Context context, List<Problem> found) {
        if (!new Settings(context).warnings()) found.removeIf(p -> !p.error);
        return found;
    }

    private static void collect(File dir, List<File> out) {
        File[] all = dir.listFiles();
        if (all == null) return;
        Arrays.sort(all);
        for (File f : all) {
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (f.isDirectory()) {
                if (!n.equals("build")) collect(f, out);
            } else if (Analyzer.handles(f) && f.length() <= MAX_FILE) {
                out.add(f);
            }
        }
    }

    private static Analyzer.Context prepare(Context context, File project) throws Exception {
        Analyzer.Context c = new Analyzer.Context();
        c.temp = new File(context.getCacheDir(), "check");
        c.config_keys = ProjectConfig.keys();
        ProjectConfig config;
        try {
            config = ProjectConfig.load(project);
        } catch (IOException | RuntimeException e) {
            config = null;          // a broken config.json is one of the things being looked for
        }
        List<File> source_dirs = new ArrayList<>(), res_dirs = new ArrayList<>(), includes = new ArrayList<>();
        if (config != null) {
            source_dirs.addAll(config.files(project, "sourceDirs", "java", "kotlin"));
            res_dirs.addAll(config.files(project, "resDirs", "res"));
        } else {
            source_dirs.add(new File(project, "java"));
            res_dirs.add(new File(project, "res"));
        }
        c.source_dirs.addAll(source_dirs);

        // What the last build generated: AIDL stubs, bindings, BuildConfig and R.java.
        File work = new File(context.getFilesDir(), "work/" + project.getName());
        for (String name : new String[]{"aidl", "binding", "buildconfig"}) {
            c.source_dirs.add(new File(work, name));
        }
        File gen = null;
        File[] links = new File(work, "cache/link").listFiles(File::isDirectory);
        if (links != null) {
            for (File link : links) {
                File candidate = new File(link, "gen");
                if (candidate.isDirectory() && (gen == null || link.lastModified() > gen.getParentFile().lastModified())) {
                    gen = candidate;
                }
            }
        }
        if (gen != null) c.source_dirs.add(gen);
        c.generated = gen != null;

        // The same compile classpath and language level as the build, or the editor reports errors
        // the build does not have: lambdas need the stubs, which android.jar leaves out.
        if (config != null) c.java_version = config.string("javaVersion", c.java_version);
        String own_jar = config == null ? null : config.string("androidJar", null);
        c.classpath.add(own_jar != null ? ProjectConfig.resolve(project, own_jar)
                : Builder.android_jar(context, line -> Log.i("PixelX", line)));
        c.classpath.add(Builder.lambda_stubs(context));
        List<File> libraries = Builder.dependency_jars(context, project);
        c.classpath.addAll(libraries);
        boolean androidx = config != null && (Boolean.TRUE.equals(config.flag("androidx"))
                || Boolean.TRUE.equals(config.flag("isUsingAndroidX")));
        if (androidx) c.classpath.addAll(Builder.androidx_jars(context));
        // Libraries bring resources of their own, so a missing one can only be told without them.
        if (!androidx && libraries.isEmpty()) c.resources = Analyzer.resources(res_dirs);

        File jni = config == null ? new File(project, "jni")
                : ProjectConfig.resolve(project, config.string("jniDir", "jni"));
        if (NdkPlugin.problem(context) == null) {
            NativeBuild.Options options = NativeBuild.Options.of(
                    config != null ? config : ProjectConfig.load(context.getCacheDir()));
            includes.add(jni);
            c.clang = (original, copy) -> {
                includes.add(0, original.getParentFile());
                try {
                    return NativeBuild.check(NdkPlugin.toolchain(context, line -> Log.i("PixelX", line)),
                            copy, copy.getParentFile(), includes, options,
                            new Settings(context).deepCheck(), new CancelToken());
                } finally {
                    includes.remove(0);
                }
            };
        }
        return c;
    }
}
