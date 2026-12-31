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

    /**
     * Mistakes people are known to make, often from habits of other languages: what to look for
     * and what to write instead. A line made this way is offered only if the checker accepts it.
     */
    private static final String[][] KNOWN = {
            {"\\bstring\\b", "String"},
            {"\\bInt\\b", "int"},
            {"\\b(?:integer|INT)\\b", "int"},
            {"\\bbool\\b", "boolean"},
            {"\\bVoid\\b(?= \\w+\\s*\\()", "void"},
            {"\\b(?:Char)\\b", "char"},
            {"\\bstr\\b(?= \\w+\\s*[=;])", "String"},
            {"\\bboolen\\b", "boolean"},
            {"\\b(?:True|TRUE)\\b", "true"},
            {"\\b(?:False|FALSE)\\b", "false"},
            {"\\b(?:Null|NULL|nil|None)\\b", "null"},
            {"\\bThis\\b", "this"},
            {"\\b(?:New)\\b(?= [A-Z])", "new"},
            {"\\b(?:Return)\\b", "return"},
            {"\\belseif\\b", "else if"},
            {"\\belif\\b", "else if"},
            {"=<", "<="},
            {"=>", ">="},
            {"=!(?=\\s)", "!="},
            {"!==", "!="},
            {"===", "=="},
            {"<>", "!="},
            {"\\band\\b", "&&"},
            {"\\bor\\b", "||"},
            {"\\bnot\\s+(?=\\w)", "!"},
            {":=", "="},
            {"(?<![=!<>+\\-*/&|^])=(?![=])(?=[^;{]*\\)\\s*\\{?\\s*$)", "=="},
            {"[\\u201c\\u201d]", "\""},
            {"[\\u2018\\u2019]", "'"},
            {"'([^'\\\\]{2,})'", "\"$1\""},
            {",\\s*$", ";"},
            {":\\s*$", ";"},
            {";;\\s*$", ";"},
            {"\\bfun (\\w+)\\(", "void $1("},
            {"\\b(?:val|var|let|const) (?=\\w+\\s*=)", "int "},
            {"\\b(?:val|var|let|const) (?=\\w+\\s*=\\s*\")", "String "},
            {"\\bSystem\\.print(?:ln)?\\(", "System.out.println("},
            {"(?<![\\w.])(?:print|println|printf|echo)\\(", "System.out.println("},
            {"\\bconsole\\.log\\(", "System.out.println("},
            {"\\bLog\\.(?:debug|log)\\(", "Log.d("},
            {"\\bLog\\.error\\(", "Log.e("},
            {"\\bLog\\.info\\(", "Log.i("},
            {"\\bLog\\.warn(?:ing)?\\(", "Log.w("},
            {"\\bToast\\.(?:make|create|show)\\(", "Toast.makeText("},
            {"\\bToast\\.LONG\\b", "Toast.LENGTH_LONG"},
            {"\\bToast\\.SHORT\\b", "Toast.LENGTH_SHORT"},
            {"\\.setVisible\\(true\\)", ".setVisibility(View.VISIBLE)"},
            {"\\.setVisible\\(false\\)", ".setVisibility(View.GONE)"},
            {"\\.hide\\(\\)", ".setVisibility(View.GONE)"},
            {"\\.setOnClick\\(", ".setOnClickListener("},
            {"\\.onClick\\((?=\\w+\\s*->)", ".setOnClickListener("},
            {"\\.setEnable\\(", ".setEnabled("},
            {"\\.setCheck\\(", ".setChecked("},
            {"\\.setImage\\(", ".setImageResource("},
            {"\\.setImage\\(", ".setImageBitmap("},
            {"\\.setColor\\(", ".setTextColor("},
            {"\\.setColor\\(", ".setBackgroundColor("},
            {"\\.setBackground\\((?=Color|0x)", ".setBackgroundColor("},
            {"\\.getString\\(\\)", ".getText().toString()"},
            {"\\.getValue\\(\\)", ".getText().toString()"},
            {"\\.value\\(\\)", ".getText().toString()"},
            {"\\.startIntent\\(", ".startActivity("},
            {"\\bstartIntent\\(", "startActivity("},
            {"\\.equalTo\\(", ".equals("},
            {"\\.isEqual\\(", ".equals("},
            {"\\.toStr\\(\\)", ".toString()"},
            {"\\.tostring\\(\\)", ".toString()"},
            {"\\.toInt\\(\\)", ".intValue()"},
            {"\\.push\\(", ".add("},
            {"\\.append\\((?=[^)]*\\)\\s*;\\s*$)", ".add("},
            {"\\.add\\((?=[^,()]+,)", ".put("},
            {"\\.put\\((?=[^,()]+\\))", ".add("},
            {"\\.length\\b(?!\\()", ".length()"},
            {"\\.length\\(\\)", ".length"},
            {"\\.length\\(\\)", ".size()"},
            {"\\.size\\(\\)", ".length()"},
            {"\\.size\\(\\)", ".length"},
            {"\\.size\\b(?!\\()", ".size()"},
            {"\\.count\\(\\)", ".size()"},
            {"\\.len(?:gth)?\\(\\)", ".size()"},
            {"\\[([^\\]]+)\\](?=\\s*[;).])", ".get($1)"},
            {"\\.get\\(([^()]+)\\)", "[$1]"},
            {"\\b(\\w+)\\.equals\\(null\\)", "$1 == null"},
            {"(\\b\\w+)\\s*==\\s*(\"[^\"]*\")", "$2.equals($1)"},
            {"(\\b\\w+)\\s*!=\\s*(\"[^\"]*\")", "!$2.equals($1)"},
            {"\\bInteger\\.parse\\(", "Integer.parseInt("},
            {"\\b(?:int|Integer)\\.parseInt\\(", "Integer.parseInt("},
            {"\\bString\\.parseInt\\(", "Integer.parseInt("},
            {"\\bInteger\\.toInt\\(", "Integer.parseInt("},
            {"\\bparseInt\\(", "Integer.parseInt("},
            {"\\bfindViewByID\\(", "findViewById("},
            {"\\bfindById\\(", "findViewById("},
            {"\\bgetElementById\\(", "findViewById("},
            {"\\bsetContentview\\(", "setContentView("},
            {"\\bR\\.ids?\\.", "R.id."},
            {"\\bR\\.layouts\\.", "R.layout."},
            {"\\bR\\.strings\\.", "R.string."},
            {"\\bextend\\b", "extends"},
            {"\\bimplement\\b", "implements"},
            {"\\bforeach\\s*\\(\\s*(\\S+)\\s+(\\w+)\\s+in\\s+", "for ($1 $2 :"},
    };

    private static List<Pattern> patterns;

    private static synchronized List<Pattern> patterns() {
        if (patterns == null) {
            patterns = new ArrayList<>();
            for (String[] known : KNOWN) patterns.add(Pattern.compile(known[0]));
        }
        return patterns;
    }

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
        List<Pattern> known = patterns();
        for (int i = 0; i < KNOWN.length; i++) {
            Matcher m = known.get(i).matcher(line);
            if (m.find()) out.add(m.replaceAll(KNOWN[i][1]));
        }
        String bare = line.trim(), indent = line.substring(0, line.indexOf(bare));
        if (message.startsWith("Unhandled exception") && bare.endsWith(";"))
            out.add(indent + "try { " + bare + " } catch (Exception e) { e.printStackTrace(); }");
        if (message.contains("out of range"))
            out.add(line.replaceAll("\\b(\\d{10,})\\b", "$1L"));
        // "this" is not always a Context: in a listener or a Fragment something else is needed.
        if (message.contains("not applicable") || message.contains("is undefined") || message.contains("static context")) {
            for (String context : new String[]{"v.getContext()", "getApplicationContext()", "requireContext()", "getActivity()"})
                if (line.matches(".*[(,]\\s*this\\s*[,)].*"))
                    out.add(line.replaceFirst("(?<=[(,])(\\s*)this(?=\\s*[,)])", "$1" + context));
        }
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
        if (from.equals("View") || from.equals("Object")) return "(" + to + ") " + value;
        if (to.equals("boolean") && from.equals("int")) return value + " != 0";
        if (to.equals("int") && from.equals("boolean")) return value + " ? 1 : 0";
        if (to.equals("char") && from.equals("String")) return value + ".charAt(0)";
        if (to.equals("float") && from.equals("double") && value.matches("-?\\d+\\.\\d+")) return value + "f";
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
