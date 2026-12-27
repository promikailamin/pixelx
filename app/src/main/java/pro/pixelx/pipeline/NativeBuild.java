package pro.pixelx.pipeline;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Builds a project's {@code jni/} folder into {@code libapp.so} with the clang of the PixelX NDK
 * plugin: every .c/.cpp file is compiled, then all are linked. No Android imports, so it runs on
 * a desktop JVM too.
 */
public final class NativeBuild {
    /** The oldest Android the native library runs on. */
    public static final int MIN_SDK = 24;
    private static final String TARGET = "aarch64-linux-android" + MIN_SDK;

    public static final class Toolchain {
        /** clang, clang++, ld.lld and llvm-strip. */
        final File bin;
        /** Holds sysroot/ and lib/clang/. */
        final File root;
        /** The shared libraries the tools load, or null when the system finds them itself. */
        final File libraries;

        public Toolchain(File bin, File root, File libraries) {
            this.bin = bin;
            this.root = root;
            this.libraries = libraries;
        }
    }

    private NativeBuild() {}

    /** C and C++ files under {@code jni}, in a stable order. */
    public static List<File> sources(File jni) throws IOException {
        List<File> out = new ArrayList<>();
        if (!jni.isDirectory()) return out;
        for (File f : Files2.list_recursively(jni, "")) {
            String name = f.getName();
            if (name.endsWith(".c") || name.endsWith(".cpp") || name.endsWith(".cc") || name.endsWith(".cxx")) {
                out.add(f);
            }
        }
        Collections.sort(out);
        return out;
    }

    /** Unpacks the plugin's toolchain.zip. */
    public static void unpack(File zip, File into) throws IOException {
        Files2.extract_zip(zip, into);
    }

    /** Writes {@code into/arm64-v8a/libapp.so}. */
    public static void build(Toolchain tools, File jni, File into, Logger log, CancelToken cancel) throws Exception {
        File objects = new File(into.getParentFile(), "objects");
        Files2.delete_recursively(objects);
        Files2.mkdirs(objects);
        File lib = new File(into, "arm64-v8a/libapp.so");
        Files2.mkdirs(lib.getParentFile());

        List<String> common = Arrays.asList(
                "--target=" + TARGET,
                "--sysroot=" + new File(tools.root, "sysroot"),
                "-resource-dir", resource_dir(tools.root).getPath());

        run(tools, objects, log, cancel, Arrays.asList(new File(tools.bin, "clang").getPath(), "--version"));

        List<String> built = new ArrayList<>();
        boolean cpp = false;
        List<File> sources = sources(jni);
        for (int i = 0; i < sources.size(); i++) {
            File source = sources.get(i);
            boolean c = source.getName().endsWith(".c");
            cpp |= !c;
            File object = new File(objects, i + ".o");
            List<String> command = new ArrayList<>();
            command.add(new File(tools.bin, c ? "clang" : "clang++").getPath());
            command.addAll(common);
            command.addAll(Arrays.asList(c ? "-std=c17" : "-std=c++17", "-fPIC", "-O2", "-ffunction-sections",
                    "-fdata-sections", "-Wall", "-fno-color-diagnostics", "-I", jni.getPath(),
                    "-c", source.getPath(), "-o", object.getPath()));
            log.log("compile " + source.getName());
            run(tools, objects, log, cancel, command);
            built.add(object.getPath());
        }

        List<String> link = new ArrayList<>();
        link.add(new File(tools.bin, cpp ? "clang++" : "clang").getPath());
        link.addAll(common);
        link.add("-shared");
        link.add("--rtlib=compiler-rt");       // the NDK has no libgcc
        link.add("--unwindlib=libunwind");
        link.addAll(built);
        link.addAll(Arrays.asList("-o", lib.getPath(), "--ld-path=" + new File(tools.bin, "ld.lld"),
                "-Wl,-soname,libapp.so", "-Wl,-z,max-page-size=16384", "-Wl,--gc-sections",
                "-Wl,--no-undefined", "-llog", "-landroid"));
        if (cpp) link.add("-static-libstdc++");      // no libc++_shared.so to ship
        log.log("link libapp.so");
        run(tools, objects, log, cancel, link);

        run(tools, objects, log, cancel, Arrays.asList(
                new File(tools.bin, "llvm-strip").getPath(), "--strip-unneeded", lib.getPath()));
        log.log("libapp.so: " + lib.length() / 1024 + " KB");
    }

    /** lib/clang/&lt;version&gt;: clang's own headers and runtime libraries. */
    private static File resource_dir(File root) throws BuildException {
        File[] versions = new File(root, "lib/clang").listFiles(File::isDirectory);
        if (versions == null || versions.length == 0) throw new BuildException("The NDK plugin has no lib/clang");
        return versions[0];
    }

    private static void run(Toolchain tools, File temp, Logger log, CancelToken cancel, List<String> command)
            throws Exception {
        cancel.check();
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        Map<String, String> env = builder.environment();
        env.put("TMPDIR", temp.getPath());          // Android has no /tmp
        if (tools.libraries != null) env.put("LD_LIBRARY_PATH", tools.libraries.getPath());
        Process process = builder.start();
        cancel.watch(process);
        try (BufferedReader out = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = out.readLine()) != null; ) log.log(line);
            int code = process.waitFor();
            cancel.check();
            if (code != 0) {
                throw new BuildException(new File(command.get(0)).getName() + " failed (exit " + code + ")");
            }
        } finally {
            cancel.watch(null);
            process.destroy();
        }
    }
}
