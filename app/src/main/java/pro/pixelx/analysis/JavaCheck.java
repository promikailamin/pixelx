package pro.pixelx.analysis;

import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jdt.internal.compiler.batch.Main;

/** Java: the Eclipse compiler with its bug warnings on (null, leaks, dead code, ...), no output. */
final class JavaCheck {
    private static final String WARNINGS = "-warn:+null,resource,deadCode,unusedLocal,unusedPrivate,"
            + "unusedImport,conditionAssign,compareIdentical,noEffectAssign,fallthrough,finally,"
            + "semicolon,hashCode,fieldHiding,localHiding,charConcat,indirectStatic";
    private static final Pattern HEAD = Pattern.compile("\\d+\\. (ERROR|WARNING|INFO) in (.+) \\(at line (\\d+)\\)");

    private JavaCheck() {}

    static List<Problem> run(File file, String text, Analyzer.Context context) throws Exception {
        File dir = new File(context.temp, "java");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new java.io.IOException("Could not create " + dir);
        File copy = new File(dir, file.getName());       // the text on screen, saved or not
        Files.write(copy.toPath(), text.getBytes(StandardCharsets.UTF_8));

        List<String> args = new ArrayList<>();
        args.add("-" + context.java_version);
        args.add("-proceedOnError");
        args.add("-encoding");
        args.add("UTF-8");
        args.add("-proc:none");
        args.add(WARNINGS);
        args.add("-d");
        args.add("none");
        if (!context.classpath.isEmpty()) {
            args.add("-cp");
            args.add(join(context.classpath));
        }
        List<File> sources = new ArrayList<>();
        for (File f : context.source_dirs) if (f.isDirectory()) sources.add(f);
        if (!sources.isEmpty()) {
            args.add("-sourcepath");
            args.add(join(sources));
        }
        args.add(copy.getAbsolutePath());

        StringWriter output = new StringWriter();
        PrintWriter writer = new PrintWriter(output);
        new Main(writer, writer, false, null, null).compile(args.toArray(new String[0]));
        writer.flush();
        return parse(output.toString(), copy.getName(), context.generated);
    }

    private static String join(List<File> files) {
        StringBuilder out = new StringBuilder();
        for (File f : files) {
            if (out.length() > 0) out.append(File.pathSeparatorChar);
            out.append(f.getAbsolutePath());
        }
        return out.toString();
    }

    /** Reads ECJ's report: a head line, the source line, carets under the spot, then the message. */
    private static List<Problem> parse(String output, String name, boolean generated) {
        List<Problem> out = new ArrayList<>();
        for (String block : output.split("(?m)^----------\\s*$")) {
            String[] lines = block.trim().split("\n");
            Matcher head = HEAD.matcher(lines[0].trim());
            if (lines.length < 2 || !head.matches() || !head.group(2).endsWith(name)) continue;
            int carets = -1;
            for (int i = 1; i < lines.length; i++) if (lines[i].trim().matches("\\^+")) carets = i;
            StringBuilder message = new StringBuilder();
            for (int i = (carets < 0 ? 1 : carets + 1); i < lines.length; i++) {
                message.append(message.length() > 0 ? " " : "").append(lines[i].trim());
            }
            int column = 0;                             // ECJ prints the source line after one tab
            if (carets > 1) {
                String source = lines[carets - 1], mark = lines[carets];
                int lead = source.length() - source.replaceAll("^\\s+", "").length();
                int at = mark.indexOf('^') - (mark.length() - mark.replaceAll("^\\s+", "").length());
                column = Math.max(0, lead + at);
            }
            String m = message.toString();
            // R and BuildConfig only exist after a first build.
            if (!generated && m.matches(".*\\b(R|BuildConfig)(\\.\\w+)* cannot be resolved.*")) continue;
            out.add(new Problem(head.group(1).equals("ERROR"), Integer.parseInt(head.group(3)), 0, m));
        }
        return out;
    }
}
