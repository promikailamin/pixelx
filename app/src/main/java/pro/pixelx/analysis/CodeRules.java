package pro.pixelx.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Common mistakes in Java and Kotlin that a compiler accepts, found without compiling. */
final class CodeRules {
    private CodeRules() {}

    static List<Problem> run(String text, boolean kotlin) {
        List<Problem> out = new ArrayList<>();
        String code = blank(text);
        if (kotlin) {
            brackets(code, out);
            find(code, "!!(?!=)", "!! crashes with NullPointerException when the value is null", out);
        } else {
            // Strings compared by identity: a literal is "" in the blanked code.
            find(code, "(\"[^\"\\n]*\"\\s*[=!]=(?!=))|([=!]=\\s*\"[^\"\\n]*\")",
                    "== compares objects, not text: use equals()", out);
            find(code, "(?m)^\\s*\\w+(\\.\\w+)*\\.(trim|replace|replaceAll|toLowerCase|toUpperCase|substring|concat)"
                    + "\\([^;{}]*\\)\\s*;", "The result is thrown away: Strings don't change in place", out);
        }
        find(code, "catch\\s*\\([^)]*\\)\\s*\\{\\s*\\}", "Empty catch hides the error", text, out);
        find(code, "Toast\\.makeText\\s*\\((?:[^()]|\\((?:[^()]|\\([^()]*\\))*\\))*\\)\\s*(;|\\n\\s*(?!\\.))",
                "This Toast is never shown: call .show()", out);
        find(code, "Thread\\.sleep\\s*\\(", "sleep() freezes the app if this runs on the main thread", out);
        find(code, "/\\s*0(?![\\d.xXbBfFdD_])", "Division by zero", out);
        return out;
    }

    private static void find(String code, String regex, String message, List<Problem> out) {
        Matcher m = Pattern.compile(regex).matcher(code);
        while (m.find()) add(code, m.start(), false, message, out);
    }

    /** Like find, but a comment inside the match (an explained empty catch) silences it. */
    private static void find(String code, String regex, String message, String original, List<Problem> out) {
        Matcher m = Pattern.compile(regex).matcher(code);
        while (m.find()) {
            String raw = original.substring(m.start(), m.end());
            if (!raw.contains("//") && !raw.contains("/*")) add(code, m.start(), false, message, out);
        }
    }

    private static void add(String code, int at, boolean error, String message, List<Problem> out) {
        while (at < code.length() - 1 && Character.isWhitespace(code.charAt(at))) at++;
        int line = 1, start = 0;
        for (int i = 0; i < at; i++) {
            if (code.charAt(i) == '\n') {
                line++;
                start = i + 1;
            }
        }
        out.add(new Problem(error, line, at - start + 1, message));
    }

    /** The text with comments and the insides of literals replaced by spaces; positions are kept. */
    static String blank(String text) {
        char[] c = text.toCharArray();
        int n = c.length;
        for (int i = 0; i < n; i++) {
            if (c[i] == '/' && i + 1 < n && c[i + 1] == '/') {
                while (i < n && c[i] != '\n') c[i++] = ' ';
            } else if (c[i] == '/' && i + 1 < n && c[i + 1] == '*') {
                int end = text.indexOf("*/", i + 2);
                end = end < 0 ? n : end + 2;
                for (; i < end; i++) if (c[i] != '\n') c[i] = ' ';
                i--;
            } else if (text.startsWith("\"\"\"", i)) {
                int end = text.indexOf("\"\"\"", i + 3);
                end = end < 0 ? n : end;
                for (int k = i + 3; k < end; k++) if (c[k] != '\n') c[k] = '_';
                i = end + 2;
            } else if (c[i] == '"' || c[i] == '\'') {
                char quote = c[i];
                for (i++; i < n && c[i] != quote && c[i] != '\n'; i++) {
                    if (c[i] == '\\' && i + 1 < n) c[i++] = '_';
                    c[i] = '_';
                }
            }
        }
        return new String(c);
    }

    private static void brackets(String code, List<Problem> out) {
        ArrayDeque<int[]> open = new ArrayDeque<>();
        for (int i = 0; i < code.length(); i++) {
            char ch = code.charAt(i);
            if ("([{".indexOf(ch) >= 0) open.push(new int[]{ch, i});
            int kind = ")]}".indexOf(ch);
            if (kind < 0) continue;
            if (open.isEmpty() || open.peek()[0] != "([{".charAt(kind)) {
                add(code, i, true, "Unmatched " + ch, out);
                return;
            }
            open.pop();
        }
        if (!open.isEmpty()) add(code, open.peek()[1], true, "Unclosed " + (char) open.peek()[0], out);
    }
}
