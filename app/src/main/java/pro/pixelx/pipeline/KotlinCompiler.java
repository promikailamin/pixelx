package pro.pixelx.pipeline;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;

/** kotlinc, loaded from somewhere else (the PixelX Kotlin plugin) and called by reflection. */
public final class KotlinCompiler {
    private final ClassLoader loader;
    public final String version;

    public KotlinCompiler(ClassLoader loader, String version) {
        this.loader = loader;
        this.version = version;
    }

    public static boolean present(File dir) {
        return !Files2.list_recursively(dir, ".kt").isEmpty();
    }

    static boolean present(List<File> source_dirs) {
        for (File dir : source_dirs) {
            if (present(dir)) return true;
        }
        return false;
    }

    /** Compiles the .kt files; the .java files beside them are read so Kotlin can use them. */
    void compile(List<File> source_dirs, List<File> classpath, File classes_out, String java_version,
                 List<String> extra_args, Logger log) throws BuildException {
        List<String> args = new ArrayList<>();
        // Without it the compiler looks for its own jar file, which does not exist inside an APK.
        args.add("-kotlin-home");
        args.add(System.getProperty("idea.home.path"));
        args.add("-no-jdk");                        // android.jar has the java.* classes
        args.add("-no-stdlib");                     // it is on the classpath below
        args.add("-no-reflect");
        args.add("-Xuse-fast-jar-file-system=false");
        args.add("-jvm-target");
        args.add(java_version);
        args.add("-d");
        args.add(classes_out.getAbsolutePath());
        args.add("-classpath");
        StringBuilder cp = new StringBuilder();
        for (File f : classpath) {
            if (cp.length() > 0) cp.append(File.pathSeparatorChar);
            cp.append(f.getAbsolutePath());
        }
        args.add(cp.toString());
        args.addAll(extra_args);
        for (File dir : source_dirs) if (dir.isDirectory()) args.add(dir.getAbsolutePath());
        log.log("kotlinc " + version + " " + String.join(" ", args));

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Object[] result = new Object[1];
        Throwable[] failure = new Throwable[1];
        Runnable job = () -> {
            try (PrintStream out = new PrintStream(bytes, true, "UTF-8")) {
                Class<?> type = loader.loadClass("org.jetbrains.kotlin.cli.jvm.K2JVMCompiler");
                Object compiler = type.getConstructor().newInstance();
                result[0] = type.getMethod("exec", PrintStream.class, String[].class)
                        .invoke(compiler, out, (Object) args.toArray(new String[0]));
            } catch (InvocationTargetException e) {
                failure[0] = e.getCause();
            } catch (Throwable e) {
                failure[0] = e;
            }
        };
        // The compiler recurses deeply; a build thread's own stack is too small for it.
        Thread thread = new Thread(null, job, "kotlinc", 16L * 1024 * 1024);
        thread.setContextClassLoader(loader);
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BuildException("Cancelled");
        }

        String output = new String(bytes.toByteArray(), java.nio.charset.StandardCharsets.UTF_8).trim();
        if (!output.isEmpty()) log.log(output);
        if (failure[0] != null) {
            java.io.StringWriter trace = new java.io.StringWriter();
            failure[0].printStackTrace(new java.io.PrintWriter(trace));
            throw new BuildException("The Kotlin compiler crashed:\n" + trace);
        }
        if (!"OK".equals(String.valueOf(result[0]))) {
            throw new BuildException("Kotlin compilation failed:\n" + output);
        }
    }
}
