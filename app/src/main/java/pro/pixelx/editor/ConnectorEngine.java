package pro.pixelx.editor;

import android.content.SharedPreferences;
import java.util.List;

/** Bracket/quote/tag manager. Rules guarantee balance; the network decides whether to auto-close. */
final class ConnectorEngine {
    static final String OPEN = "([{", CLOSE = ")]}";

    /** Code with strings and comments blanked out, plus the lexical state at the end. */
    static final class Lex {
        final char[] code;
        int state;          // 0 code, 1 block comment, 2 raw string, 3 XML comment, 4 inside XML tag
        char quote;         // open quote at end of text, or 0
        boolean lineComment;

        Lex(String s, int state, int lang) {
            code = s.toCharArray();
            boolean xml = lang == Highlighter.XML;
            int i = 0, n = s.length();
            while (i < n) {
                char c = s.charAt(i);
                int from = i;
                if (state == 1 || state == 2 || state == 3) {
                    String end = state == 1 ? "*/" : state == 2 ? "\"\"\"" : "-->";
                    if (s.startsWith(end, i)) { i += end.length(); state = 0; } else i++;
                } else if (quote != 0) {
                    if (c == '\\' && !xml) i += 2;
                    else { if (c == quote) quote = 0; i++; }
                } else if (xml && s.startsWith("<!--", i)) { state = 3; i += 4; }
                else if (!xml && s.startsWith("//", i)) { lineComment = true; i = n; }
                else if (!xml && s.startsWith("/*", i)) { state = 1; i += 2; }
                else if (!xml && s.startsWith("\"\"\"", i)) { state = 2; i += 3; }
                else if (c == '"' || (c == '\'' && (!xml || state == 4))) { quote = c; i++; }
                else {
                    if (xml && c == '<') state = 4;
                    if (xml && c == '>') state = 0;
                    i++; continue;
                }
                for (int k = from; k < Math.min(i, n); k++) code[k] = ' ';
            }
            this.state = state;
        }

        boolean inText() { return lineComment || quote != 0 || (state >= 1 && state <= 3); }
    }

    static Lex at(List<String> lines, int row, int col, int lang) {
        int state = 0;
        for (int i = 0; i < row; i++) state = new Lex(lines.get(i), state, lang).state;
        return new Lex(lines.get(row).substring(0, col), state, lang);
    }

    /** Unmatched openers minus unmatched closers of one bracket kind in the whole file. */
    static int balance(List<String> lines, int lang, char open) {
        char close = CLOSE.charAt(OPEN.indexOf(open));
        int state = 0, b = 0;
        for (String s : lines) {
            Lex l = new Lex(s, state, lang);
            state = l.state;
            for (char c : l.code) b += c == open ? 1 : c == close ? -1 : 0;
        }
        return b;
    }

    /** {row, col} of the bracket matching the one at (row, col), or null. */
    static int[] partner(List<String> lines, int lang, int row, int col) {
        if (lang == Highlighter.XML || col < 0 || col >= lines.get(row).length()) return null;
        char c = lines.get(row).charAt(col);
        int open = OPEN.indexOf(c), close = CLOSE.indexOf(c);
        if (open < 0 && close < 0) return null;
        char other = open >= 0 ? CLOSE.charAt(open) : OPEN.charAt(close);
        char[][] code = new char[lines.size()][];
        int state = 0;
        for (int i = 0; i < code.length; i++) {
            Lex l = new Lex(lines.get(i), state, lang);
            code[i] = l.code;
            state = l.state;
        }
        if (code[row][col] != c) return null;   // inside a string or comment
        int step = open >= 0 ? 1 : -1, depth = 0, r = row, k = col;
        while (true) {
            if (code[r].length > 0 && k >= 0 && k < code[r].length) {
                if (code[r][k] == c) depth++;
                else if (code[r][k] == other && --depth == 0) return new int[]{r, k};
            }
            k += step;
            if (k < 0 || k >= code[r].length) {
                r += step;
                if (r < 0 || r >= code.length) return null;
                k = step > 0 ? 0 : code[r].length - 1;
            }
        }
    }

    static final class Action {
        String insert;      // null = step over the existing character
        int back;           // how far to move the cursor left afterwards
        Action(String insert, int back) { this.insert = insert; this.back = back; }
    }

    private final TinyNet net = new TinyNet(6);
    private final SharedPreferences prefs;
    private double[] features;
    private String autoLine;
    private int autoRow = -1, autoCol;

    ConnectorEngine(SharedPreferences prefs) {
        this.prefs = prefs;
        for (int e = 0; e < 400; e++)
            for (int m = 0; m < 64; m++) {
                double[] x = new double[6];
                for (int i = 0; i < 6; i++) x[i] = m >> i & 1;
                net.train(x, x[2] > 0 || x[3] > 0 ? 0 : 1, 0.3);   // don't wrap before a word or quote
            }
        String saved = prefs.getString("net", null);
        if (saved != null) net.load(saved);
    }

    private static double b(boolean v) { return v ? 1 : 0; }
    private static boolean word(char c) { return Character.isLetterOrDigit(c) || c == '_'; }

    Action type(List<String> lines, int row, int col, int lang, char c) {
        String s = lines.get(row);
        char next = col < s.length() ? s.charAt(col) : 0, prev = col > 0 ? s.charAt(col - 1) : 0;
        Lex lex = at(lines, row, col, lang);
        Action plain = new Action(String.valueOf(c), 0);
        features = null;
        if (c == '"' || c == '\'') {
            if (next == c && lex.quote == c) return new Action(null, 0);
            boolean xmlText = lang == Highlighter.XML && lex.state != 4;
            if (lex.inText() || xmlText || word(prev) || prev == c || word(next)) return plain;
            return new Action("" + c + c, 1);
        }
        if (lang == Highlighter.XML) return xml(lines, row, col, lex, c, plain);
        if (lex.inText()) return plain;
        if (CLOSE.indexOf(c) >= 0) {
            if (next == c && balance(lines, lang, OPEN.charAt(CLOSE.indexOf(c))) <= 0) {
                if (row == autoRow) learn(1, 0.05);
                return new Action(null, 0);
            }
            return plain;
        }
        if (OPEN.indexOf(c) < 0 || balance(lines, lang, c) < 0) return plain;   // a spare closer exists
        features = new double[]{b(next == 0 || next == ' '), b(next != 0 && ")]},;.".indexOf(next) >= 0),
                b(word(next)), b(next == '"' || next == '\''), b(word(prev)), b(c == '{')};
        if (net.predict(features) < 0.5) return plain;
        return new Action("" + c + CLOSE.charAt(OPEN.indexOf(c)), 1);
    }

    private Action xml(List<String> lines, int row, int col, Lex lex, char c, Action plain) {
        if (lex.inText()) return plain;
        String head = lines.get(row).substring(0, col);
        String before = String.join("\n", lines.subList(0, row)) + "\n" + head;
        if (c == '/' && head.endsWith("<")) {
            java.util.ArrayDeque<String> stack = new java.util.ArrayDeque<>();
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("<!--[\\s\\S]*?-->|<(/?)([A-Za-z_][\\w.:-]*)(?:\"[^\"]*\"|'[^']*'|[^<>\"'])*?(/?)>")
                    .matcher(before.substring(0, before.length() - 1));
            while (m.find()) {
                if (m.group(2) == null || "/".equals(m.group(3))) continue;
                if (m.group(1).isEmpty()) stack.push(m.group(2)); else stack.pollFirst();
            }
            return stack.isEmpty() ? plain : new Action("/" + stack.peek() + ">", 0);
        }
        if (c != '>' || head.endsWith("/")) return plain;
        int lt = head.lastIndexOf('<');
        if (lt < 0 || head.indexOf('>', lt) >= 0) return plain;
        String tag = head.substring(lt + 1).split("[\\s]", 2)[0];
        if (!tag.matches("[A-Za-z_][\\w.:-]*")) return plain;
        String all = String.join("\n", lines), q = java.util.regex.Pattern.quote(tag);
        int opens = all.split("<" + q + "(?=[\\s>/]|$)", -1).length - 1;
        int closes = all.split("</" + q + "\\s*>", -1).length - 1;
        return closes >= opens ? plain : new Action("></" + tag + ">", tag.length() + 3);
    }

    /** Remember an auto-inserted pair so backspace can remove both halves. */
    void remember(int row, int col, String line) { autoRow = row; autoCol = col; autoLine = line; }

    /** True when the cursor is still inside the pair that was just auto-inserted, or any empty pair is surplus-free. */
    boolean removesPair(List<String> lines, int row, int col, int lang) {
        String s = lines.get(row);
        if (col < 1 || col >= s.length()) return false;
        char a = s.charAt(col - 1), z = s.charAt(col);
        boolean quotes = (a == '"' || a == '\'') && a == z;
        boolean pair = quotes || (OPEN.indexOf(a) >= 0 && OPEN.indexOf(a) == CLOSE.indexOf(z));
        if (!pair) return false;
        if (row == autoRow && col == autoCol && s.equals(autoLine)) {
            learn(0, 0.02);     // weak signal: a typo must not switch auto-close off
            autoRow = -1;
            return true;
        }
        return !quotes && balance(lines, lang, a) == 0;
    }

    private void learn(double wanted, double rate) {
        if (features == null) return;
        net.train(features, wanted, rate);
        prefs.edit().putString("net", net.save()).apply();
    }
}
