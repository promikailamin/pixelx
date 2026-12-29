package pro.pixelx.complete;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** A line of Java cut into words, literals and operators, keeping where each one starts. */
final class Tokens {
    private static final Set<String> KEYWORDS = new HashSet<>(Arrays.asList(("abstract assert boolean break byte "
            + "case catch char class const continue default do double else enum extends final finally float for "
            + "goto if implements import instanceof int interface long native new package private protected "
            + "public return short static strictfp super switch synchronized this throw throws transient try "
            + "void volatile while var true false null").split(" ")));
    private static final String[] LONG = {">>>=", "<<=", ">>=", ">>>", "...", "->", "::", "++", "--", "&&",
            "||", "==", "!=", "<=", ">=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<", ">>"};

    final String line;
    final List<String> text = new ArrayList<>();
    final List<Integer> start = new ArrayList<>();

    Tokens(String line) {
        this.line = line;
        int n = line.length();
        for (int i = 0; i < n; ) {
            char c = line.charAt(i);
            if (Character.isWhitespace(c)) { i++; continue; }
            if (line.startsWith("//", i) || line.startsWith("/*", i) || (c == '*' && text.isEmpty())) break;
            int end = i + 1;
            if (Character.isJavaIdentifierPart(c)) {
                while (end < n && Character.isJavaIdentifierPart(line.charAt(end))) end++;
            } else if (c == '"' || c == '\'') {
                while (end < n && line.charAt(end) != c) end += line.charAt(end) == '\\' ? 2 : 1;
                end = Math.min(n, end + 1);
            } else {
                for (String op : LONG) {
                    if (line.startsWith(op, i)) { end = i + op.length(); break; }
                }
            }
            text.add(line.substring(i, end));
            start.add(i);
            i = end;
        }
    }

    int size() { return text.size(); }

    static boolean word(String t) {
        return !t.isEmpty() && Character.isJavaIdentifierStart(t.charAt(0)) && !KEYWORDS.contains(t);
    }

    static boolean literal(String t) {
        char c = t.charAt(0);
        return c == '"' || c == '\'' || Character.isDigit(c);
    }

    static boolean keyword(String t) { return KEYWORDS.contains(t); }

    /** The parts of a name: saveButton -> save, Button; btn_save -> btn, _, save. */
    static List<String> parts(String name) {
        List<String> out = new ArrayList<>();
        int from = 0;
        for (int i = 1; i <= name.length(); i++) {
            boolean cut = i == name.length() || name.charAt(i) == '_' || name.charAt(i - 1) == '_'
                    || Character.isUpperCase(name.charAt(i)) && !Character.isUpperCase(name.charAt(i - 1))
                    || i + 1 < name.length() && Character.isUpperCase(name.charAt(i))
                    && Character.isLowerCase(name.charAt(i + 1));
            if (cut) {
                out.add(name.substring(from, i));
                from = i;
            }
        }
        return out;
    }
}
