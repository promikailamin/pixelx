package pro.pixelx.pipeline;

import java.io.BufferedReader;
import java.io.File;
import java.util.regex.Pattern;
import java.util.regex.Matcher;
import java.util.TreeSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Builds a project's {@code jni/} folder with the tools of the PixelX NDK plugin. With a
 * {@code jni/CMakeLists.txt}, CMake and Ninja build whatever it describes; without one, every
 * .c/.cpp file is compiled and linked into {@code libapp.so}. No Android imports, so it runs on
 * a desktop JVM too.
 */
public final class NativeBuild {
    /** The oldest Android the native library runs on. */
    public static final int MIN_SDK = 24;
    /** One Android ABI: its sysroot folder, clang's target and CMake's processor name. */
    private static final class Abi {
        final String name, triple, target, processor;

        private Abi(String name, String triple, String target, String processor) {
            this.name = name;
            this.triple = triple;
            this.target = target + MIN_SDK;
            this.processor = processor;
        }
    }

    private static final Abi[] ABIS = {
            new Abi("arm64-v8a", "aarch64-linux-android", "aarch64-linux-android", "aarch64"),
            new Abi("armeabi-v7a", "arm-linux-androideabi", "armv7a-linux-androideabi", "armv7-a"),
            new Abi("x86", "i686-linux-android", "i686-linux-android", "i686"),
            new Abi("x86_64", "x86_64-linux-android", "x86_64-linux-android", "x86_64")};

    /** The ABIs config.json asks for; arm64 alone when it says nothing. */
    private static List<Abi> abis(Toolchain tools, List<String> names) throws BuildException {
        List<Abi> out = new ArrayList<>();
        for (String name : names.isEmpty() ? Arrays.asList("arm64-v8a") : names) {
            Abi found = null;
            for (Abi abi : ABIS) if (abi.name.equals(name)) found = abi;
            if (found == null) throw new BuildException("Unknown ABI in abiFilters: " + name);
            if (!new File(tools.root, "sysroot/usr/lib/" + found.triple).isDirectory()) {
                throw new BuildException("Update the PixelX NDK plugin: it cannot build " + name);
            }
            out.add(found);
        }
        return out;
    }

    public static final class Toolchain {
        /** clang, clang++, ld.lld, llvm-strip and, with CMake, cmake, ninja, llvm-ar, llvm-ranlib. */
        final File bin;
        /** Holds sysroot/ and lib/clang/. */
        final File root;
        /** The shared libraries the tools load, or null when the system finds them itself. */
        final File libraries;

        /** CMake's Modules/ and Templates/, or null when the plugin has no CMake. */
        final File cmake;

        public Toolchain(File bin, File root, File libraries, File cmake) {
            this.cmake = cmake;
            this.bin = bin;
            this.root = root;
            this.libraries = libraries;
        }
    }

    /** What config.json says about the native build. */
    public static final class Options {
        List<String> c_flags, cpp_flags, ld_flags, cmake_args;
        String c_standard, cpp_standard, name;
        List<String> abis;
        /** "nativeLibraries": library name to its files and folders under jni/; empty for one library. */
        final Map<String, List<String>> libraries = new LinkedHashMap<>();

        public static Options of(ProjectConfig config) throws IOException {
            Options o = new Options();
            o.c_flags = config.list("cFlags");
            o.cpp_flags = config.list("cppFlags");
            o.ld_flags = config.list("ldFlags");
            o.cmake_args = config.list("cmakeArgs");
            o.c_standard = config.string("cStandard", null);
            o.cpp_standard = config.string("cppStandard", null);
            o.name = config.string("libraryName", null);
            for (Map.Entry<String, Object> e : config.object("nativeLibraries").entrySet()) {
                List<String> paths = new ArrayList<>();
                if (e.getValue() instanceof List) {
                    for (Object path : (List<?>) e.getValue()) paths.add(String.valueOf(path));
                } else {
                    paths.add(String.valueOf(e.getValue()));
                }
                o.libraries.put(e.getKey(), paths);
            }
            o.abis = config.list("abiFilters");
            return o;
        }
    }

    private NativeBuild() {}

    private static final Pattern LOAD = Pattern.compile("System\\s*\\.\\s*loadLibrary\\s*\\(\\s*\"([\\w.+-]+)\"");

    /**
     * Without "libraryName": the name the code loads, leaving out libraries that come ready-made.
     * Failing that the name of the only source file, and "app" when nothing tells.
     */
    static String library_name(List<File> code_dirs, List<File> jni_libs, File jni) throws IOException {
        Set<String> loaded = new TreeSet<>();
        for (File dir : code_dirs) {
            if (!dir.isDirectory()) continue;
            for (File f : Files2.list_recursively(dir, "")) {
                if (!f.getName().endsWith(".java") && !f.getName().endsWith(".kt")) continue;
                Matcher m = LOAD.matcher(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
                while (m.find()) loaded.add(m.group(1));
            }
        }
        for (File dir : jni_libs) {
            if (!dir.isDirectory()) continue;
            for (File f : Files2.list_recursively(dir, "")) {
                String name = f.getName();
                if (name.startsWith("lib") && name.endsWith(".so")) loaded.remove(name.substring(3, name.length() - 3));
            }
        }
        if (loaded.size() == 1) return loaded.iterator().next();
        List<File> sources = sources(jni);
        if (sources.size() == 1) {
            String name = sources.get(0).getName().replaceAll("\\.\\w+$", "");
            if (!name.equals("main") && !name.equals("native-lib")) return name;
        }
        return "app";
    }

    /** Whether there is anything to build. */
    public static boolean present(File jni) throws IOException {
        return new File(jni, "CMakeLists.txt").isFile() || !sources(jni).isEmpty();
    }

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

    /**
     * Writes the libraries into {@code into/<abi>/}. {@code work} is kept between builds, so
     * CMake only recompiles what changed.
     */
    public static void build(Toolchain tools, File jni, File into, File work, Options options,
                             Logger log, CancelToken cancel) throws Exception {
        Files2.delete_recursively(into);
        boolean cmake = new File(jni, "CMakeLists.txt").isFile();
        for (Abi abi : abis(tools, options.abis)) {
            log.log("-- " + abi.name);
            File abi_work = new File(work, abi.name);
            if (cmake) cmake(tools, abi, jni, into, abi_work, options, log, cancel);
            else if (options.libraries.isEmpty()) {
                clang(tools, abi, jni, into, abi_work, options.name == null ? "app" : options.name, sources(jni),
                        options, log, cancel);
            } else {
                for (Map.Entry<String, List<String>> library : options.libraries.entrySet()) {
                    List<File> own = new ArrayList<>();
                    for (String path : library.getValue()) {
                        File file = new File(jni, path);
                        if (file.isFile()) own.add(file);
                        else if (file.isDirectory()) own.addAll(sources(file));
                        else throw new BuildException("config.json: nativeLibraries names " + path
                                    + ", which is not in " + jni.getName() + "/");
                    }
                    if (own.isEmpty()) throw new BuildException("config.json: no C/C++ for " + library.getKey());
                    clang(tools, abi, jni, into, new File(abi_work, library.getKey()), library.getKey(), own,
                            options, log, cancel);
                }
            }
        }
    }

    /** Compiler and static analyzer messages for one file, without building anything. */
    public static List<String> check(Toolchain tools, File source, File temp, List<File> includes,
                                     Options options, boolean analyze, CancelToken cancel) throws Exception {
        String name = source.getName();
        boolean c = name.endsWith(".c");
        boolean header = name.endsWith(".h") || name.endsWith(".hpp");
        List<String> command = new ArrayList<>();
        command.add(new File(tools.bin, c ? "clang" : "clang++").getPath());
        command.add("--target=" + ABIS[0].target);
        command.add("--sysroot=" + new File(tools.root, "sysroot"));
        command.add("-resource-dir");
        command.add(resource_dir(tools.root).getPath());
        String standard = c ? (options.c_standard == null ? "c17" : "c" + number(options.c_standard))
                : (options.cpp_standard == null ? "c++17" : "c++" + number(options.cpp_standard));
        command.addAll(Arrays.asList("-std=" + standard, "-Wall", "-Wextra", "-Wno-unused-parameter",
                "-fno-color-diagnostics", "-fno-caret-diagnostics"));
        for (File dir : includes) command.addAll(Arrays.asList("-I", dir.getPath()));
        command.addAll(c ? options.c_flags : options.cpp_flags);
        if (header) command.addAll(Arrays.asList("-x", "c++-header"));
        List<String> out = new ArrayList<>();
        List<String> syntax = new ArrayList<>(command);
        syntax.addAll(Arrays.asList("-fsyntax-only", source.getPath()));
        List<String> deep = new ArrayList<>(command);
        deep.addAll(Arrays.asList("--analyze", "-Xclang", "-analyzer-output=text",
                "-o", new File(temp, "analysis.out").getPath(), source.getPath()));
        for (List<String> pass : analyze ? Arrays.asList(syntax, deep) : Arrays.asList(syntax)) {
            try {
                run(tools, temp, out::add, cancel, pass);
            } catch (BuildException e) {
                // a file with errors: the messages are what we came for
            }
        }
        return out;
    }

    private static void clang(Toolchain tools, Abi abi, File jni, File into, File work, String name,
                              List<File> sources, Options options, Logger log, CancelToken cancel)
            throws Exception {
        File objects = new File(work, "objects");
        Files2.delete_recursively(objects);
        Files2.mkdirs(objects);
        File lib = new File(into, abi.name + "/lib" + name + ".so");
        Files2.mkdirs(lib.getParentFile());

        List<String> common = Arrays.asList(
                "--target=" + abi.target,
                "--sysroot=" + new File(tools.root, "sysroot"),
                "-resource-dir", resource_dir(tools.root).getPath());

        run(tools, objects, log, cancel, Arrays.asList(new File(tools.bin, "clang").getPath(), "--version"));

        List<String> built = new ArrayList<>();
        boolean cpp = false;
        for (int i = 0; i < sources.size(); i++) {
            File source = sources.get(i);
            boolean c = source.getName().endsWith(".c");
            cpp |= !c;
            File object = new File(objects, i + ".o");
            List<String> command = new ArrayList<>();
            command.add(new File(tools.bin, c ? "clang" : "clang++").getPath());
            command.addAll(common);
            String standard = c ? (options.c_standard == null ? "c17" : "c" + number(options.c_standard))
                    : (options.cpp_standard == null ? "c++17" : "c++" + number(options.cpp_standard));
            command.addAll(Arrays.asList("-std=" + standard, "-fPIC", "-O2", "-ffunction-sections",
                    "-fdata-sections", "-Wall", "-fno-color-diagnostics", "-I", jni.getPath(),
                    "-c", source.getPath(), "-o", object.getPath()));
            command.addAll(c ? options.c_flags : options.cpp_flags);    // last, so they win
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
                "-Wl,-soname," + lib.getName(), "-Wl,-z,max-page-size=16384", "-Wl,--gc-sections",
                "-Wl,--no-undefined",
                // common system libraries; --as-needed records only the ones the code really uses
                "-Wl,--as-needed", "-llog", "-landroid", "-ljnigraphics", "-lEGL", "-lGLESv2", "-lGLESv3",
                "-lOpenSLES", "-lz", "-lm"));
        if (cpp) link.add("-static-libstdc++");      // no libc++_shared.so to ship
        link.addAll(options.ld_flags);
        log.log("link " + lib.getName());
        run(tools, objects, log, cancel, link);

        run(tools, objects, log, cancel, Arrays.asList(
                new File(tools.bin, "llvm-strip").getPath(), "--strip-unneeded", lib.getPath()));
        log.log(lib.getName() + ": " + lib.length() / 1024 + " KB");
    }

    private static void cmake(Toolchain tools, Abi abi, File jni, File into, File work, Options options,
                              Logger log, CancelToken cancel) throws Exception {
        if (tools.cmake == null) {
            throw new BuildException("This project uses CMake: update the PixelX NDK plugin.");
        }
        File build = new File(work, "build"), libs = new File(work, "libs");
        // The arguments are part of the stamp: a removed -D would otherwise stay in CMake's cache.
        String toolchain = toolchain_file(tools, abi, options) + "# " + options.cmake_args + "\n";
        // A changed toolchain (the plugin moves when updated) makes CMake's cache useless.
        File stamp = new File(work, "toolchain.cmake");
        if (!stamp.isFile() || !toolchain.equals(new String(Files.readAllBytes(stamp.toPath()), StandardCharsets.UTF_8))) {
            Files2.delete_recursively(work);
            Files2.mkdirs(work);
            Files.write(stamp.toPath(), toolchain.getBytes(StandardCharsets.UTF_8));
        }
        Files2.mkdirs(build);
        Files2.delete_recursively(libs);        // so a removed target doesn't stay in the APK

        String cmake = new File(tools.bin, "cmake").getPath();
        List<String> configure = new ArrayList<>(Arrays.asList(cmake, "-G", "Ninja",
                "-S", jni.getPath(), "-B", build.getPath(),
                "-DCMAKE_MAKE_PROGRAM=" + new File(tools.bin, "ninja"),
                "-DCMAKE_TOOLCHAIN_FILE=" + stamp,
                "-DCMAKE_BUILD_TYPE=Release",
                "-DCMAKE_LIBRARY_OUTPUT_DIRECTORY=" + libs));
        if (options.c_standard != null) configure.add("-DCMAKE_C_STANDARD=" + number(options.c_standard));
        if (options.cpp_standard != null) configure.add("-DCMAKE_CXX_STANDARD=" + number(options.cpp_standard));
        configure.addAll(options.cmake_args);
        run(tools, work, log, cancel, configure);
        run(tools, work, log, cancel, Arrays.asList(cmake, "--build", build.getPath()));

        List<File> built = new ArrayList<>();
        if (libs.isDirectory()) {
            for (File f : Files2.list_recursively(libs, "")) if (f.getName().endsWith(".so")) built.add(f);
        }
        if (built.isEmpty()) throw new BuildException("CMake made no shared library (add_library(... SHARED ...))");
        File folder = new File(into, abi.name);
        Files2.mkdirs(folder);
        for (File f : built) {
            File lib = new File(folder, f.getName());
            Files.copy(f.toPath(), lib.toPath(), StandardCopyOption.REPLACE_EXISTING);
            run(tools, work, log, cancel, Arrays.asList(
                    new File(tools.bin, "llvm-strip").getPath(), "--strip-unneeded", lib.getPath()));
            log.log(lib.getName() + ": " + lib.length() / 1024 + " KB");
        }
    }

    /** "c++20", "gnu++20" or "20" -> "20". */
    private static String number(String standard) {
        return standard.replaceAll("^[A-Za-z+]*", "");
    }

    /** Tells CMake how to compile for the phone. */
    private static String toolchain_file(Toolchain tools, Abi abi, Options options) throws BuildException {
        File sysroot = new File(tools.root, "sysroot");
        String resource = "-resource-dir \"" + resource_dir(tools.root).getPath() + "\"";
        StringBuilder out = new StringBuilder();
        // "Linux", not "Android": CMake's Android mode insists on a full desktop NDK layout.
        set(out, "CMAKE_SYSTEM_NAME", "Linux");
        set(out, "CMAKE_SYSTEM_PROCESSOR", abi.processor);
        set(out, "ANDROID", "TRUE");
        set(out, "ANDROID_ABI", abi.name);
        set(out, "CMAKE_ANDROID_ARCH_ABI", abi.name);
        set(out, "ANDROID_PLATFORM", "android-" + MIN_SDK);
        set(out, "CMAKE_SYSROOT", sysroot.getPath());
        for (String language : new String[]{"C", "CXX", "ASM"}) {
            set(out, "CMAKE_" + language + "_COMPILER",
                    new File(tools.bin, language.equals("CXX") ? "clang++" : "clang").getPath());
            set(out, "CMAKE_" + language + "_COMPILER_TARGET", abi.target);
            List<String> extra = language.equals("C") ? options.c_flags
                    : language.equals("CXX") ? options.cpp_flags : new ArrayList<>();
            set(out, "CMAKE_" + language + "_FLAGS_INIT", (resource + " " + String.join(" ", extra)).trim());
        }
        set(out, "CMAKE_POSITION_INDEPENDENT_CODE", "ON");
        set(out, "CMAKE_AR", new File(tools.bin, "llvm-ar").getPath());
        set(out, "CMAKE_RANLIB", new File(tools.bin, "llvm-ranlib").getPath());
        set(out, "CMAKE_STRIP", new File(tools.bin, "llvm-strip").getPath());
        String link = resource + " --ld-path=\"" + new File(tools.bin, "ld.lld") + "\" --rtlib=compiler-rt"
                + " --unwindlib=libunwind -static-libstdc++ -Wl,-z,max-page-size=16384 "
                + String.join(" ", options.ld_flags);
        for (String kind : new String[]{"EXE", "SHARED", "MODULE"}) set(out, "CMAKE_" + kind + "_LINKER_FLAGS_INIT", link);
        // find_library(log) and friends
        set(out, "CMAKE_LIBRARY_ARCHITECTURE", abi.triple);
        set(out, "CMAKE_SYSTEM_LIBRARY_PATH", "/usr/lib/" + abi.triple + "/" + MIN_SDK);
        set(out, "CMAKE_FIND_ROOT_PATH", sysroot.getPath());
        set(out, "CMAKE_FIND_ROOT_PATH_MODE_PROGRAM", "NEVER");
        set(out, "CMAKE_FIND_ROOT_PATH_MODE_LIBRARY", "ONLY");
        set(out, "CMAKE_FIND_ROOT_PATH_MODE_INCLUDE", "ONLY");
        set(out, "CMAKE_PLATFORM_NO_VERSIONED_SONAME", "1");
        return out.toString();
    }

    private static void set(StringBuilder out, String name, String value) {
        out.append("set(").append(name).append(" \"").append(value.replace("\\", "\\\\").replace("\"", "\\\""))
                .append("\")\n");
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
        if (tools.cmake != null) env.put("CMAKE_ROOT", tools.cmake.getPath());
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
