package pro.pixelx.analysis;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Strict JSON syntax, repeated keys, and unknown keys in a project's config.json. */
final class JsonCheck {
    private static final class Bad extends RuntimeException {
        Bad(String message) { super(message); }
    }

    private final String s;
    private final Set<String> known;
    private final List<Problem> out = new ArrayList<>();
    private int i, depth;

    private JsonCheck(String s, Set<String> known) {
        this.s = s;
        this.known = known;
    }

    /** @param known the allowed top-level keys, or null for any */
    static List<Problem> run(String text, Set<String> known) {
        JsonCheck c = new JsonCheck(text, known);
        try {
            c.space();
            c.value();
            c.space();
            if (c.i < text.length()) throw new Bad("Extra text after the JSON value");
        } catch (Bad e) {
            c.report(true, c.i, e.getMessage());
        }
        return c.out;
    }

    private void report(boolean error, int at, String message) {
        int line = 1, column = 1;
        for (int k = 0; k < at && k < s.length(); k++) {
            if (s.charAt(k) == '\n') {
                line++;
                column = 1;
            } else column++;
        }
        out.add(new Problem(error, line, column, message));
    }

    private void space() {
        while (i < s.length() && " \t\r\n".indexOf(s.charAt(i)) >= 0) i++;
    }

    private char peek() {
        if (i >= s.length()) throw new Bad("The file ends too early");
        return s.charAt(i);
    }

    private void value() {
        if (++depth > 200) throw new Bad("Nested too deeply");
        char c = peek();
        if (c == '{') object();
        else if (c == '[') array();
        else if (c == '"') string();
        else if (s.startsWith("true", i) || s.startsWith("null", i)) i += 4;
        else if (s.startsWith("false", i)) i += 5;
        else {
            int start = i;
            while (i < s.length() && "+-.eE0123456789".indexOf(s.charAt(i)) >= 0) i++;
            if (!s.substring(start, i).matches("-?(0|[1-9]\\d*)(\\.\\d+)?([eE][+-]?\\d+)?")) {
                i = start;
                throw new Bad("Expected a value");
            }
        }
        depth--;
    }

    private void object() {
        boolean top = depth == 1;
        Set<String> seen = new HashSet<>();
        i++;
        space();
        if (peek() == '}') { i++; return; }
        for (;;) {
            if (peek() != '"') throw new Bad("Expected a \"key\" (no trailing commas or comments in JSON)");
            int at = i;
            String key = string();
            if (!seen.add(key)) report(false, at, "\"" + key + "\" is repeated; the last one wins");
            if (top && known != null && !known.contains(key)) {
                report(false, at, "PixelX does not read \"" + key + "\"");
            }
            space();
            if (peek() != ':') throw new Bad("Expected ':'");
            i++;
            space();
            value();
            space();
            if (peek() == ',') { i++; space(); continue; }
            if (peek() != '}') throw new Bad("Expected ',' or '}'");
            i++;
            return;
        }
    }

    private void array() {
        i++;
        space();
        if (peek() == ']') { i++; return; }
        for (;;) {
            value();
            space();
            if (peek() == ',') { i++; space(); continue; }
            if (peek() != ']') throw new Bad("Expected ',' or ']'");
            i++;
            return;
        }
    }

    private String string() {
        int start = ++i;
        while (peek() != '"') {
            if (peek() == '\n') throw new Bad("Unclosed string");
            if (peek() == '\\') i++;
            i++;
        }
        return s.substring(start, i++);
    }
}
