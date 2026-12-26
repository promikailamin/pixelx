package pro.pixelx.editor;

import java.util.ArrayDeque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Indent manager: bracket structure gives the depth, a network learns the ambiguous cases. */
final class IdentEngine {
    private final TinyNet net = new TinyNet(4);    // operator, comma, braceless block, case label
    private double[] pending;
    private int pendingRow = -1;
    private String pendingBase = "", unit = "    ";

    IdentEngine() {
        for (int e = 0; e < 1500; e++)
            for (int k = -1; k < 4; k++) net.train(one(k), k == 0 || k >= 2 ? 1 : 0, 0.3);
    }

    private static double[] one(int k) {
        double[] x = new double[4];
        if (k >= 0) x[k] = 1;
        return x;
    }

    static String lead(String s) {
        int i = 0;
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) i++;
        return s.substring(0, i);
    }

    /** Indent unit = the most common step between a block opener and the line under it (default 4). */
    void detect(List<String> lines) {
        unit = "    ";
        int[] votes = new int[9];
        for (int i = 0; i + 1 < lines.size(); i++) {
            String head = lines.get(i).trim(), next = lines.get(i + 1);
            if (!head.matches(".*[\\[({>]$") || next.trim().isEmpty()) continue;
            int step = lead(next).length() - lead(lines.get(i)).length();
            if (step > 0 && next.startsWith("\t")) { unit = "\t"; return; }
            if (step >= 2 && step <= 8) votes[step]++;
        }
        int best = 4;
        for (int n = 2; n <= 8; n++) if (votes[n] > votes[best]) best = n;
        unit = "        ".substring(0, best);
    }

    String unit() { return unit; }

    /** Line index of the innermost unclosed bracket before (row, col) for each level, outermost first. */
    private static ArrayDeque<Integer> open(List<String> lines, int row, int col, int lang) {
        ArrayDeque<Integer> stack = new ArrayDeque<>();
        int state = 0;
        for (int i = 0; i <= row; i++) {
            String s = i == row ? lines.get(i).substring(0, col) : lines.get(i);
            ConnectorEngine.Lex l = new ConnectorEngine.Lex(s, state, lang);
            state = l.state;
            for (char c : l.code) {
                if (ConnectorEngine.OPEN.indexOf(c) >= 0) stack.push(i);
                else if (ConnectorEngine.CLOSE.indexOf(c) >= 0) stack.poll();
            }
        }
        return stack;
    }

    /** Indent for a closing bracket typed on a blank line: that of its opener's line. */
    String closer(List<String> lines, int row, int col, int lang) {
        Integer at = open(lines, row, col, lang).peek();
        return at == null ? "" : lead(lines.get(at));
    }

    /** Indent for the new line created by pressing Enter at (row, col). */
    String enter(List<String> lines, int row, int col, int lang) {
        String head = lines.get(row).substring(0, col), base = lead(head), t = head.trim();
        ConnectorEngine.Lex lex = ConnectorEngine.at(lines, row, col, lang);
        pending = null;
        if (lex.state == 1) return base + (t.startsWith("/*") ? " * " : t.startsWith("*") ? "* " : "");
        String code = new String(new ConnectorEngine.Lex(head, 0, lang).code).trim();
        if (lang == Highlighter.XML)
            return t.matches(".*<[A-Za-z_][^<>]*(?<!/)>$") || (t.startsWith("<") && !t.contains(">")) ? base + unit : base;
        if (code.matches(".*[\\[({]$")) return base + unit;
        ArrayDeque<Integer> stack = open(lines, row, col, lang);
        if (code.matches(".*[)\\]}][;,]?$")) {   // statement ended a multi-line bracket group
            int depth = 0;
            for (int i = row; i >= 0; i--) {
                char[] c = new ConnectorEngine.Lex(i == row ? head : lines.get(i), 0, lang).code;
                for (char ch : c) depth += ")]}".indexOf(ch) >= 0 ? 1 : "([{".indexOf(ch) >= 0 ? -1 : 0;
                if (depth <= 0) { base = lead(lines.get(i)); break; }
            }
        }
        int kind = -1;
        if (code.matches("(case\\b.*|default\\s*)(:|->)$")) kind = 3;
        else if (code.matches("(\\}\\s*)?(if|for|while|else\\s+if)\\s*\\(.*\\)|(\\}\\s*)?else")) kind = 2;
        else if (code.matches(".*(&&|\\|\\||[=+*/.?]|[^-+]-|->)$")) kind = 0;
        else if (code.endsWith(",") && (stack.isEmpty() || !lines.get(stack.peek()).trim().endsWith("("))) kind = 1;
        if (kind >= 0) {
            pending = one(kind);
            pendingRow = row + 1;
            pendingBase = base;
            return net.predict(pending) > 0.5 ? base + unit : base;
        }
        // leaving a braceless if/for/while body
        if (row > 0 && code.endsWith(";")) {
            String prev = lines.get(row - 1);
            if (prev.trim().matches("(if|for|while)\\s*\\(.*\\)|else")) return lead(prev);
        }
        if (code.matches("(break|continue|return\\b.*|throw\\b.*);") && row > 0
                && lines.get(row - 1).trim().matches("(case|default)\\b.*") && base.endsWith(unit))
            return base.substring(0, base.length() - unit.length());
        return base;
    }

    /** Called at the first typed character of a line: if the user changed our indent, learn from it. */
    void observe(int row, String actual) {
        if (pending != null && row == pendingRow)
            net.train(pending, actual.length() > pendingBase.length() ? 1 : 0, 0.2);
        pending = null;
    }

    /** "Class > method" around the cursor. */
    String scope(List<String> lines, int row, int lang) {
        if (lang > Highlighter.KOTLIN) return "";
        ArrayDeque<Integer> stack = open(lines, row, lines.get(row).length(), lang);
        Pattern p = Pattern.compile("\\b(?:class|interface|object|enum|record)\\s+(\\w+)|(\\w+)\\s*\\([^;]*\\)[^;=]*\\{");
        StringBuilder out = new StringBuilder();
        java.util.Iterator<Integer> it = stack.descendingIterator();
        while (it.hasNext()) {
            Matcher m = p.matcher(lines.get(it.next()));
            if (!m.find()) continue;
            String n = m.group(1) != null ? m.group(1) : m.group(2);
            if (!n.matches("if|for|while|switch|catch|synchronized|when")) out.append(out.length() > 0 ? " > " : "").append(n);
        }
        return out.toString();
    }
}
