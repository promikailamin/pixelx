package pro.pixelx.ai;

import java.util.ArrayList;
import java.util.List;

/** What the model reads, and the few rules about brackets and lines; plain Java, see tests/. */
final class Text {
    /** A "{" this many lines above the cursor counts as just opened: the suggestion may close it. */
    private static final int FRESH = 4;
    private static final int FACTS = 1200, BEFORE = 3000, STEP = 1000, AFTER = 500;

    private Text() {}

    /** PixelX's facts about the project: comment lines that go above the code. */
    static String facts(String facts) {
        StringBuilder out = new StringBuilder();
        for (String line : facts.split("\n")) {
            if (line.isEmpty() || line.startsWith("//:")) continue;        // our own model's file types
            if (out.length() + line.length() >= FACTS) break;
            out.append(line).append('\n');
        }
        return out.toString();
    }

    /**
     * The end of the code before the cursor. It starts at the same line while a good deal is
     * typed, so what the model has read of it stays usable.
     */
    static String before(String prefix) {
        if (prefix.length() <= BEFORE) return prefix;
        int from = (prefix.length() - BEFORE + STEP - 1) / STEP * STEP;
        int line = prefix.indexOf('\n', from);
        return line >= 0 ? prefix.substring(line + 1) : prefix.substring(from);
    }

    /** The first whole lines after the cursor. */
    static String after(String suffix) {
        if (suffix.length() <= AFTER) return suffix;
        int line = suffix.lastIndexOf('\n', AFTER);
        return suffix.substring(0, line > 0 ? line : AFTER);
    }

    /** The first line of the code below that is not blank, trimmed; or "". */
    static String next(String suffix) {
        for (String line : suffix.split("\n")) if (!line.trim().isEmpty()) return line.trim();
        return "";
    }

    static boolean comment(String trimmed) {
        return trimmed.startsWith("//") || trimmed.startsWith("/*") || trimmed.startsWith("*")
                || trimmed.startsWith("<!--");
    }

    /** The end of the prefix that holds the blocks the suggestion is responsible for. */
    static String scope(String prefix) {
        String[] lines = prefix.split("\n", -1);
        int last = lines.length - 1;
        StringBuilder scope = new StringBuilder(lines[last]);
        for (int i = last - 1; i >= Math.max(0, last - FRESH); i--) {
            String with = lines[i] + "\n" + scope;
            // Take a line only if it opens the block the cursor is in.
            if (lines[i].trim().endsWith("{") && depth(with) == depth(scope.toString()) + 1) return with;
            if (lines[i].trim().endsWith("}")) break;
            scope.insert(0, lines[i] + "\n");
        }
        return lines[last];
    }

    /** The lines that close what the suggestion itself opened and did not close. */
    static String closers(String scope, CharSequence done) {
        String code = scope + done;
        List<int[]> open = new ArrayList<>();       // {character, position}
        char quote = 0;
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote || c == '\n') quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '{' || c == '(') {
                open.add(new int[]{c, i});
            } else if ((c == '}' || c == ')') && !open.isEmpty()) {
                open.remove(open.size() - 1);
            }
        }
        StringBuilder out = new StringBuilder();
        for (int i = open.size() - 1; i >= 0 && open.get(i)[1] >= scope.length(); i--) {
            int at = open.get(i)[1];
            if (open.get(i)[0] == '(') {
                out.append(')');
                continue;
            }
            int lineStart = code.lastIndexOf('\n', at) + 1;
            out.append('\n').append(code, lineStart, lineStart + indentation(code.substring(lineStart))).append('}');
            // A block opened inside a call, as in "setListener(new Listener() {", ends it too.
            boolean call = false;
            while (i > 0 && open.get(i - 1)[0] == '(' && open.get(i - 1)[1] >= lineStart) {
                out.append(')');
                call = true;
                i--;
            }
            if (call) out.append(';');
        }
        return out.toString();
    }

    /** A small model can fall into writing the same statement again and again. */
    static boolean repeats(CharSequence done, String next) {
        String line = next.trim();
        if (line.length() < 4 || line.equals("});")) return false;
        for (String before : done.toString().split("\n")) if (before.trim().equals(line)) return true;
        return false;
    }

    /** Brackets opened minus brackets closed, ignoring those in strings and characters. */
    static int depth(String code) {
        int depth = 0;
        char quote = 0;
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote || c == '\n') quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '{' || c == '(') {
                depth++;
            } else if (c == '}' || c == ')') {
                depth--;
            }
        }
        return depth;
    }

    static int indentation(String line) {
        int n = 0;
        while (n < line.length() && line.charAt(n) == ' ') n++;
        return n;
    }
}
