package pro.pixelx.pipeline;

import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.internal.compiler.batch.Main;

/**
 * STEP 2 - Java source -> .class
 *
 * There is no javac on Android, so the Eclipse compiler (ECJ) is used instead. It is a plain Java
 * library: feed it the same arguments you would give javac. The classpath is only android.jar,
 * so user code can see the framework API and nothing else. R.java (from AAPT2) is compiled together
 * with the user's own sources.
 */
final class JavaCompiler {
    private JavaCompiler() {
    }

    static void compile(List<File> source_dirs, List<File> classpath, File classes_out,
                        String java_version, List<String> extra_args,
                        AnnotationProcessing processing, Logger log) throws BuildException {
        List<String> args = new ArrayList<>();
        args.add("-" + java_version);       // e.g. -1.8 (lambdas are desugared later by D8)
        args.add("-nowarn");
        args.add("-encoding");
        args.add("UTF-8");
        if (processing == null) args.add("-proc:none");
        else args.addAll(processing.args);
        args.addAll(extra_args);
        args.add("-d");
        args.add(classes_out.getAbsolutePath());
        args.add("-cp");
        StringBuilder cp = new StringBuilder();
        for (File f : classpath) {
            if (cp.length() > 0) cp.append(File.pathSeparatorChar);
            cp.append(f.getAbsolutePath());
        }
        args.add(cp.toString());
        for (File dir : source_dirs) {
            if (dir.exists()) args.add(dir.getAbsolutePath());
        }
        log.log("ecj " + String.join(" ", args));

        StringWriter out_sw = new StringWriter();
        StringWriter err_sw = new StringWriter();
        PrintWriter out = new PrintWriter(out_sw);
        PrintWriter err = new PrintWriter(err_sw);

        Main main = processing != null ? processing.compiler(out, err)
                : new Main(out, err, /* systemExitWhenFinished */ false, null, null);
        boolean ok;
        try {
            ok = main.compile(args.toArray(new String[0]));
        } catch (Throwable e) {
            if (processing == null) throw e;
            throw new BuildException("Annotation processing failed: " + e);
        }
        out.flush();
        err.flush();

        if (out_sw.getBuffer().length() > 0) log.log(out_sw.toString().trim());
        if (!ok || main.globalErrorsCount > 0) {
            throw new BuildException("Java compilation failed:\n" + err_sw);
        }
    }
}
