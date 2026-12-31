package pro.pixelx.analysis;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Repairs that follow from the compiler's message, without a model. These are only proposals: the
 * editor offers one only if the checker then accepts it. No Android imports.
 */
public final class QuickFix {
    private static final Pattern UNKNOWN = Pattern.compile("^(\\w+) cannot be resolved|"
            + "^The method (\\w+)\\(.*is undefined|\\.(\\w+) cannot be resolved|^(\\w+) cannot be resolved or is not a field");
    private static final Pattern MISMATCH = Pattern.compile("cannot convert from ([\\w.<>\\[\\]]+) to ([\\w.<>\\[\\]]+)");
    private static final Pattern ARGUMENTS = Pattern.compile("^The method (\\w+)\\((.*?)\\).*not applicable for the arguments \\((.*)\\)");
    private static final Pattern VALUE = Pattern.compile("^(.*?[^=!<>]=\\s*|\\s*return\\s+)(.+?)(;\\s*)$");

    private QuickFix() {}

    /** The one-letter kind of error that PixelX AI was trained with (pxai/repair.py). */
    public static String code(String message) {
        if (message.startsWith("Syntax error") || message.contains("not properly closed")) return "s";
        if (message.contains("cannot be resolved to a type")) return "t";
        if (message.contains("cannot be resolved or is not a field")) return "f";
        if (message.contains("cannot be resolved")) return "n";
        if (message.contains("is undefined for the type")) return "m";
        if (message.contains("not applicable for the arguments") || message.matches("The constructor .* is undefined")) return "a";
        if (message.startsWith("Type mismatch")) return "c";
        return "o";
    }

    /** The name a message says it does not know, or null. */
    public static String unknown(String message) {
        Matcher m = UNKNOWN.matcher(message);
        if (!m.find()) return null;
        for (int i = 1; i <= m.groupCount(); i++) if (m.group(i) != null) return m.group(i);
        return null;
    }

    /**
     * @param names names that exist and could be what was meant
     * @return other ways to write the line, likeliest first
     */
    public static List<String> of(String line, String message, Collection<String> names) {
        Set<String> out = new LinkedHashSet<>();
        if (line.contains("setOnClickListener(this)"))
            out.add(line.replace("setOnClickListener(this)", "setOnClickListener(v -> {})"));
        if (line.contains("setOnLongClickListener(this)"))
            out.add(line.replace("setOnLongClickListener(this)", "setOnLongClickListener(v -> true)"));
        String code = code(message);
        if (code.equals("s")) syntax(line.replaceAll("\\s+$", ""), out);
        String wrong = unknown(message);
        if (wrong != null) spelling(line, wrong, names, out);
        Matcher mismatch = MISMATCH.matcher(message);
        Matcher value = VALUE.matcher(line);
        if (mismatch.find() && value.matches()) {
            String converted = convert(value.group(2), mismatch.group(1), mismatch.group(2));
            if (converted != null) out.add(value.group(1) + converted + value.group(3));
        }
        Matcher arguments = ARGUMENTS.matcher(message);
        if (arguments.find()) arguments(line, arguments.group(1), arguments.group(2), arguments.group(3), out);
        out.remove(line);
        return new ArrayList<>(out);
    }

    private static void syntax(String line, Set<String> out) {
        boolean ends = line.endsWith(";");
        String body = ends ? line.substring(0, line.length() - 1) : line;
        String end = ends ? ";" : "";
        if (!ends && !line.endsWith("{") && !line.endsWith("}")) out.add(line + ";");
        if (line.endsWith("{")) {
            String head = line.substring(0, line.length() - 1).replaceAll("\\s+$", "");
            out.add(head + ") {");
        }
        out.add(body + ")" + end);
        out.add(body + ")" + ";");
        out.add(body + "\"" + end);
        out.add(body + "\")" + ";");
        int quote = body.lastIndexOf(')');
        if (quote >= 0) {
            out.add(body.substring(0, quote) + "\"" + body.substring(quote) + end);
            out.add(body.substring(0, quote) + body.substring(quote + 1) + end);
        }
    }

    private static void spelling(String line, String wrong, Collection<String> names, Set<String> out) {
        Pattern whole = Pattern.compile("\\b" + Pattern.quote(wrong) + "\\b");
        List<String> close = new ArrayList<>();
        for (String name : names)
            if (!name.equals(wrong) && distance(name.toLowerCase(), wrong.toLowerCase()) <= (wrong.length() < 4 ? 1 : 2))
                close.add(name);
        close.sort(Comparator.<String>comparingInt(n -> distance(n, wrong)).thenComparing(n -> n));
        for (int i = 0; i < close.size() && i < 8; i++)
            out.add(whole.matcher(line).replaceFirst(Matcher.quoteReplacement(close.get(i))));
        // "Intent i = Intent(...)": the "new" is missing
        if (Character.isUpperCase(wrong.charAt(0))) {
            // No Matcher.replaceAll(Function): Android has it only from version 14.
            StringBuilder added = new StringBuilder(line);
            Matcher call = Pattern.compile("\\b" + Pattern.quote(wrong) + "(?=\\()").matcher(line);
            for (int shift = 0; call.find(); shift += 4)
                if (call.start() > 0) added.insert(call.start() + shift, "new ");
            out.add(added.toString());
        }
    }

    private static String convert(String value, String from, String to) {
        boolean number = from.matches("int|long|float|double|boolean|char|short|byte");
        if (to.equals("String")) return number ? "String.valueOf(" + value + ")" : value + ".toString()";
        if (from.equals("String") || from.equals("CharSequence") || from.equals("Editable")) {
            String text = from.equals("String") ? value : value + ".toString()";
            if (to.equals("int")) return "Integer.parseInt(" + text + ")";
            if (to.equals("long")) return "Long.parseLong(" + text + ")";
            if (to.equals("float")) return "Float.parseFloat(" + text + ")";
            if (to.equals("double")) return "Double.parseDouble(" + text + ")";
            if (to.equals("boolean")) return "Boolean.parseBoolean(" + text + ")";
        }
        if (to.matches("int|long|float") && from.matches("long|float|double")) return "(" + to + ") (" + value + ")";
        return null;
    }

    /** Converts the one argument of a call that has the wrong type. */
    private static void arguments(String line, String method, String wanted, String given, Set<String> out) {
        Matcher call = Pattern.compile("\\b" + method + "\\(([^()]*(?:\\([^()]*\\))?[^()]*)\\)").matcher(line);
        if (!call.find() || wanted.contains(",") || given.contains(",") || call.group(1).isEmpty()) return;
        String to = wanted.equals("CharSequence") ? "String" : wanted;
        String converted = convert(call.group(1), given, to);
        if (converted != null) out.add(line.substring(0, call.start(1)) + converted + line.substring(call.end(1)));
    }

    /** Letters to add, remove, change or swap to get from one word to the other. */
    public static int distance(String a, String b) {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) d[i][0] = i;
        for (int j = 0; j <= b.length(); j++) d[0][j] = j;
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int same = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j], d[i][j - 1]) + 1, d[i - 1][j - 1] + same);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1))
                    d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
            }
        }
        return d[a.length()][b.length()];
    }
}
