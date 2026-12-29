package pro.pixelx.complete;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The project's lines, ready to be searched: which lines start alike, what usually follows a few
 * tokens, and which names exist. Built once, off the screen's thread; bounded in size.
 */
public final class Corpus {
    private static final int MAX_LINES = 20_000, MAX_LENGTH = 160;

    /** Lines by their first token, so a lookup reads only a few of them. */
    final Map<String, List<Tokens>> starts = new HashMap<>();
    /** Two previous tokens -> next token -> times seen. */
    final Map<String, Map<String, Integer>> follows = new HashMap<>();
    final Set<String> names = new HashSet<>();
    private final Set<String> seen = new HashSet<>();
    private int count;

    public Corpus() {}

    public void add(List<String> lines) {
        for (String raw : lines) {
            if (count >= MAX_LINES) return;
            String s = raw.trim();
            if (s.isEmpty() || s.length() > MAX_LENGTH || s.startsWith("import ") || s.startsWith("package ")) continue;
            Tokens t = new Tokens(s);
            if (t.size() == 0) continue;
            count++;
            for (String token : t.text) if (Tokens.word(token)) names.add(token);
            String a = "", b = "";
            for (int i = 0; i <= t.size(); i++) {
                String next = i == t.size() ? "" : t.text.get(i);
                follows.computeIfAbsent(a + ' ' + b, k -> new HashMap<>(4)).merge(next, 1, Integer::sum);
                a = b;
                b = next;
            }
            if (t.size() > 1 && seen.add(s)) starts.computeIfAbsent(t.text.get(0), k -> new ArrayList<>()).add(t);
        }
    }

    public int size() { return count; }
}
