package codeformatter;

/**
 * Pretty-printer for JSON. Pure Java, no dependencies, safe for Android.
 *
 * Defaults to 4-space indentation. Never throws and preserves every non-whitespace
 * character verbatim (even on malformed or incomplete input), so cursor mapping and
 * repeated formatting remain safe and idempotent.
 */
public final class JsonFormatter {

    private int indentSize = 4;

    public JsonFormatter() {
    }

    public JsonFormatter(int indentSize) {
        setIndentSize(indentSize);
    }

    public int getIndentSize() {
        return indentSize;
    }

    public JsonFormatter setIndentSize(int indentSize) {
        this.indentSize = Math.max(1, indentSize);
        return this;
    }

    public String format(String source) {
        if (source == null || source.isEmpty()) {
            return "";
        }
        String src = source.replace("\r\n", "\n").replace("\r", "\n");
        StringBuilder out = new StringBuilder(src.length() + 64);
        int n = src.length();
        int i = 0;

        if (i < n && src.charAt(i) == '\uFEFF') {
            out.append('\uFEFF');
            i++;
        }

        int depth = 0;
        boolean needIndent = false;
        boolean hadToken = false;

        while (i < n) {
            char c = src.charAt(i);
            if (isWs(c)) {
                i++;
                continue;
            }

            if (c == '{' || c == '[') {
                if (needIndent) {
                    appendNewlineIndent(out, depth);
                    needIndent = false;
                }
                char close = c == '{' ? '}' : ']';
                int next = skipWs(src, i + 1);
                if (next < n && src.charAt(next) == close) {
                    out.append(c).append(close);
                    i = next + 1;
                    hadToken = true;
                    continue;
                }
                out.append(c);
                depth++;
                needIndent = true;
                i++;
                hadToken = true;
                continue;
            }

            if (c == '}' || c == ']') {
                depth = Math.max(0, depth - 1);
                if (hadToken) {
                    appendNewlineIndent(out, depth);
                }
                needIndent = false;
                out.append(c);
                i++;
                hadToken = true;
                continue;
            }

            if (c == ',') {
                out.append(',');
                needIndent = true;
                i++;
                hadToken = true;
                continue;
            }

            if (c == ':') {
                out.append(": ");
                needIndent = false;
                i++;
                hadToken = true;
                continue;
            }

            if (needIndent) {
                appendNewlineIndent(out, depth);
                needIndent = false;
            }

            if (c == '"') {
                int end = readString(src, i);
                out.append(src, i, end);
                i = end;
                hadToken = true;
                continue;
            }

            int end = readAtom(src, i);
            out.append(src, i, end);
            i = end;
            hadToken = true;
        }

        if (!hadToken) {
            return out.toString();
        }
        if (out.length() > 0 && out.charAt(out.length() - 1) != '\n') {
            out.append('\n');
        }
        return out.toString();
    }

    private static boolean isWs(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    private static int skipWs(String s, int i) {
        int n = s.length();
        while (i < n && isWs(s.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int readString(String s, int start) {
        int n = s.length();
        int i = start + 1;
        while (i < n) {
            char c = s.charAt(i++);
            if (c == '\\') {
                if (i < n) {
                    i++;
                }
            } else if (c == '"') {
                return i;
            }
        }
        return n;
    }

    private static int readAtom(String s, int start) {
        int n = s.length();
        int i = start;
        while (i < n) {
            char c = s.charAt(i);
            if (isWs(c) || c == '{' || c == '}' || c == '[' || c == ']' || c == ',' || c == ':' || c == '"') {
                break;
            }
            i++;
        }
        return i == start ? start + 1 : i;
    }

    private void appendNewlineIndent(StringBuilder out, int depth) {
        out.append('\n');
        int spaces = depth * indentSize;
        for (int s = 0; s < spaces; s++) {
            out.append(' ');
        }
    }
}
