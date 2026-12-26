package pro.pixelx.editor;

import java.util.Arrays;
import java.util.HashSet;

/** Line tokenizer. State: 0 code, 1 block comment, 2 raw string, 3 XML comment, 4 inside XML tag. */
final class Highlighter {
    static final int JAVA = 0, KOTLIN = 1, JSON = 2, XML = 3;
    private static final HashSet<String> CONTROL = set("if else for while do switch case default break continue return try catch finally throw when yield");
    private static final HashSet<String> KEYS = set("abstract boolean byte char class const double enum extends final float implements import instanceof int interface long native new null package private protected public short static super synchronized this throws transient void volatile true false var val fun object companion data sealed override open internal lateinit suspend in is as by init constructor typealias inline record annotation enum abstract operator infix reified vararg out get set inner tailrec external crossinline noinline where");

    private static HashSet<String> set(String s) { return new HashSet<>(Arrays.asList(s.split(" "))); }

    private static int until(String s, int from, String end, int[] c, int start, int color) {
        int e = s.indexOf(end, from);
        int stop = e < 0 ? s.length() : e + end.length();
        Arrays.fill(c, start, stop, color);
        return e < 0 ? -1 : stop;
    }

    /** Fills c with one color per char and returns the state for the next line. */
    static int scan(String s, int lang, int state, int[] c) {
        int n = s.length(), i = 0;
        Arrays.fill(c, 0, n, Theme.TEXT);
        while (i < n) {
            if (state == 1 || state == 2 || state == 3) {
                String end = state == 1 ? "*/" : state == 2 ? "\"\"\"" : "-->";
                int e = until(s, i, end, c, i, state == 2 ? Theme.STRING : Theme.COMMENT);
                if (e < 0) return state;
                i = e; state = 0; continue;
            }
            char ch = s.charAt(i);
            if (lang == XML && s.startsWith("<!--", i)) {
                int e = until(s, i + 4, "-->", c, i, Theme.COMMENT);
                if (e < 0) return 3;
                i = e; continue;
            }
            if (lang != XML && s.startsWith("//", i)) { Arrays.fill(c, i, n, Theme.COMMENT); break; }
            if (lang != XML && s.startsWith("/*", i)) {
                int e = until(s, i + 2, "*/", c, i, Theme.COMMENT);
                if (e < 0) return 1;
                i = e; continue;
            }
            if (lang <= KOTLIN && s.startsWith("\"\"\"", i)) {
                int e = until(s, i + 3, "\"\"\"", c, i, Theme.STRING);
                if (e < 0) return 2;
                i = e; continue;
            }
            if (ch == '"' || (ch == '\'' && (lang != XML || state == 4))) {
                int j = i + 1;
                while (j < n && s.charAt(j) != ch) j += s.charAt(j) == '\\' && lang != XML ? 2 : 1;
                j = Math.min(n, j + 1);
                int k = j;
                while (k < n && s.charAt(k) == ' ') k++;
                boolean key = lang == JSON && k < n && s.charAt(k) == ':';
                Arrays.fill(c, i, j, key ? Theme.ATTR : Theme.STRING);
                i = j; continue;
            }
            if (lang == XML) {
                if (ch == '<') {
                    int j = i + 1;
                    while (j < n && "/?!".indexOf(s.charAt(j)) >= 0) j++;
                    Arrays.fill(c, i, j, Theme.PUNCT);
                    int k = j;
                    while (k < n && " />?".indexOf(s.charAt(k)) < 0) k++;
                    Arrays.fill(c, j, k, Theme.KEYWORD);
                    state = 4; i = k; continue;
                }
                if (state == 4) {
                    if (ch == '>') { c[i] = Theme.PUNCT; state = 0; }
                    else if ("/?=".indexOf(ch) >= 0) c[i] = Theme.PUNCT;
                    else c[i] = Theme.ATTR;
                }
                i++; continue;
            }
            if (Character.isDigit(ch)) {
                int j = i + 1;
                while (j < n && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '.' || s.charAt(j) == '_')) j++;
                Arrays.fill(c, i, j, Theme.NUMBER);
                i = j; continue;
            }
            if (Character.isJavaIdentifierStart(ch) || ch == '@') {
                int j = i + 1;
                while (j < n && Character.isJavaIdentifierPart(s.charAt(j))) j++;
                String w = s.substring(i, j);
                int color = ch == '@' ? Theme.FUNC : CONTROL.contains(w) ? Theme.CONTROL
                        : KEYS.contains(w) ? Theme.KEYWORD : j < n && s.charAt(j) == '(' ? Theme.FUNC
                        : Character.isUpperCase(ch) ? Theme.TYPE : Theme.ATTR;
                Arrays.fill(c, i, j, color);
                i = j; continue;
            }
            i++;
        }
        return state;
    }
}
