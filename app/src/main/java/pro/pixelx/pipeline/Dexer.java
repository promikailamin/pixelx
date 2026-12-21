package pro.pixelx.pipeline;

import com.android.tools.r8.CompilationFailedException;
import com.android.tools.r8.CompilationMode;
import com.android.tools.r8.D8;
import com.android.tools.r8.D8Command;
import com.android.tools.r8.OutputMode;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * STEP 3 - .class -> classes.dex
 *
 * D8 (part of the R8 jar) converts JVM bytecode into Dalvik bytecode and desugars Java 8 features
 * (lambdas, default methods...) down to the project's minSdk. android.jar is passed as a
 * "library": it is only used to resolve references, it is not copied into the output.
 */
final class Dexer {
    private Dexer() {
    }

    static List<File> run(List<File> program, List<File> classpath, File android_jar,
                                  File out_dir, int min_sdk) throws BuildException {
        List<Path> program_files = new ArrayList<>();
        for (File f : program) program_files.add(f.toPath());
        List<Path> classpath_files = new ArrayList<>();
        for (File f : classpath) classpath_files.add(f.toPath());
        try {
            D8.run(D8Command.builder()
                    .setMode(CompilationMode.RELEASE)
                    .setMinApiLevel(min_sdk)
                    .addLibraryFiles(Collections.singletonList(android_jar.toPath()))
                    .addClasspathFiles(classpath_files)
                    .addProgramFiles(program_files)
                    .setOutput(out_dir.toPath(), OutputMode.DexIndexed)
                    .build());
        } catch (CompilationFailedException e) {
            throw new BuildException("D8 failed: " + e.getMessage(), e);
        }
        List<File> out = dex_files(out_dir);
        if (out.isEmpty()) throw new BuildException("D8 produced no .dex files");
        return out;
    }

    /** classes.dex, classes2.dex, ... in that order. */
    static List<File> dex_files(File dir) {
        List<File> out = Files2.list_recursively(dir, ".dex");
        out.sort((a, b) -> Integer.compare(dex_number(a.getName()), dex_number(b.getName())));
        return out;
    }

    private static int dex_number(String name) {
        if (name.equals("classes.dex")) return 1;
        try {
            return Integer.parseInt(name.substring("classes".length(), name.length() - ".dex".length()));
        } catch (RuntimeException e) {
            return Integer.MAX_VALUE;
        }
    }
}
