package pro.pixelx.ai;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Byte-level BPE for code. The Python twin is pxai/tokenizer.py: keep both in step. */
final class Tokenizer {
    static final int BOS = 0;
    static final int NEWLINE = 10;
    private static final int BASE = 128;
    private static final Pattern PIECE =
            Pattern.compile("[A-Z]?[a-z]+|[A-Z]+(?![a-z])|[0-9]| +|\n|[^A-Za-z0-9 \n]");

    final String[] text;
    private final Map<Integer, Integer> rank = new HashMap<>();
    private final Map<String, int[]> cache = new HashMap<>();

    Tokenizer(int[][] merges) {
        text = new String[BASE + merges.length];
        text[0] = "";
        for (int i = 1; i < BASE; i++) text[i] = String.valueOf((char) i);
        for (int i = 0; i < merges.length; i++) {
            int a = merges[i][0], b = merges[i][1];
            text[BASE + i] = text[a] + text[b];
            if (a != 0 || b != 0) rank.put(a << 16 | b, BASE + i);
        }
    }

    static String clean(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\t') out.append("    ");
            else if (c == '\r' || c == 0) continue;
            else if (c < 128) out.append(c);
            else {
                out.append('?');
                if (Character.isHighSurrogate(c) && i + 1 < s.length()) i++;
            }
        }
        return out.toString();
    }

    private int[] piece(String word) {
        int[] known = cache.get(word);
        if (known != null) return known;
        int n = word.length();
        int[] ids = new int[n];
        for (int i = 0; i < n; i++) ids[i] = word.charAt(i);
        while (n > 1) {
            int best = Integer.MAX_VALUE, at = -1;
            for (int i = 0; i + 1 < n; i++) {
                Integer r = rank.get(ids[i] << 16 | ids[i + 1]);
                if (r != null && r < best) {
                    best = r;
                    at = i;
                }
            }
            if (at < 0) break;
            ids[at] = best;
            System.arraycopy(ids, at + 2, ids, at + 1, n - at - 2);
            n--;
        }
        int[] out = java.util.Arrays.copyOf(ids, n);
        if (cache.size() < 20000) cache.put(word, out);
        return out;
    }

    List<Integer> encode(String s) {
        List<Integer> out = new ArrayList<>();
        Matcher m = PIECE.matcher(s);
        while (m.find()) for (int id : piece(m.group())) out.add(id);
        return out;
    }
}
