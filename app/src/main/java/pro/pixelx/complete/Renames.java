package pro.pixelx.complete;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** "Where that line said save, this one says load": learned from two names, applied to others. */
final class Renames {
    private final Map<String, String> whole = new HashMap<>();
    /** Lower-cased name part -> replacement, lower-cased. */
    private final Map<String, String> part = new HashMap<>();

    /** @return false when the same old name would need two different new ones */
    boolean learn(String old, String now) {
        if (old.equals(now)) return true;
        String before = whole.put(old, now);
        if (before != null && !before.equals(now)) return false;
        List<String> a = Tokens.parts(old), b = Tokens.parts(now);
        int head = 0, tail = 0;
        while (head < a.size() && head < b.size() && a.get(head).equalsIgnoreCase(b.get(head))) head++;
        while (tail < a.size() - head && tail < b.size() - head
                && a.get(a.size() - 1 - tail).equalsIgnoreCase(b.get(b.size() - 1 - tail))) tail++;
        String from = join(a, head, a.size() - tail), to = join(b, head, b.size() - tail);
        if (!from.isEmpty() && !to.isEmpty()) part.put(from, to);
        return true;
    }

    private static String join(List<String> parts, int from, int to) {
        StringBuilder out = new StringBuilder();
        for (int i = from; i < to; i++) out.append(parts.get(i).toLowerCase(Locale.ROOT));
        return out.toString();
    }

    String apply(String token) {
        String w = whole.get(token);
        if (w != null) return w;
        if (part.isEmpty()) return token;
        if (token.charAt(0) == '"') {
            String out = token;
            for (Map.Entry<String, String> e : whole.entrySet()) out = out.replace(e.getKey(), e.getValue());
            for (Map.Entry<String, String> e : part.entrySet()) {
                out = out.replace(e.getKey(), e.getValue()).replace(capital(e.getKey()), capital(e.getValue()));
            }
            return out;
        }
        if (!Tokens.word(token)) return token;
        StringBuilder out = new StringBuilder();
        for (String p : Tokens.parts(token)) {
            String to = part.get(p.toLowerCase(Locale.ROOT));
            if (to == null) out.append(p);
            else if (p.length() > 1 && p.equals(p.toUpperCase(Locale.ROOT))) out.append(to.toUpperCase(Locale.ROOT));
            else if (Character.isUpperCase(p.charAt(0))) out.append(capital(to));
            else out.append(to);
        }
        return out.toString();
    }

    static String capital(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
