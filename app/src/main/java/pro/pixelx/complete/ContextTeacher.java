package pro.pixelx.complete;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Helper engine that prepares compact, high-signal context for the small AI model and validates
 * its output before showing it as ghost text.
 *
 * Preserves the exact training header format ("//:lang", "// layout ...", "// class ...") so the
 * model sees only the facts most relevant to the cursor inside its small context window.
 */
public final class ContextTeacher {
    private static final int MAX_FACT_CHARS = 1600;
    private static final int RECENT_CONTEXT_CHARS = 900;

    private ContextTeacher() {}

    /**
     * Reorders and trims {@code facts} so layout/class entries mentioning identifiers near the
     * cursor appear first and fit comfortably within the small model's context budget.
     */
    public static String prioritizeFacts(String facts, String prefix, String head) {
        if (facts == null || facts.isEmpty()) return "";
        String[] lines = facts.split("\n");
        if (lines.length <= 2) return facts;

        String recent = prefix == null ? "" :
                prefix.substring(Math.max(0, prefix.length() - RECENT_CONTEXT_CHARS));
        Set<String> hotWords = identifiers(recent + " " + (head == null ? "" : head));

        String header = null;
        List<ScoredLine> items = new ArrayList<>(lines.length);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.trim().isEmpty()) continue;
            if (i == 0 && line.startsWith("//:")) {
                header = line;
                continue;
            }
            int score = 0;
            if (line.startsWith("// layout ")) score += 4;
            for (String w : identifiers(line)) {
                if (hotWords.contains(w)) score += 3;
            }
            items.add(new ScoredLine(line, score, i));
        }

        items.sort(Comparator.<ScoredLine>comparingInt(s -> -s.score).thenComparingInt(s -> s.order));

        StringBuilder out = new StringBuilder();
        if (header != null) out.append(header).append('\n');
        for (ScoredLine s : items) {
            if (out.length() + s.line.length() + 1 > MAX_FACT_CHARS && out.length() > 0) break;
            out.append(s.line).append('\n');
        }
        return out.toString();
    }

    /**
     * Validates a raw model completion and returns a cleaned version, or {@code null} when the
     * output is low-quality, redundant, or malformed for a single-line ghost suggestion.
     */
    public static String validateOutput(String head, String prevLine, String nextLine, String added) {
        if (added == null) return null;
        String cleaned = added.replaceAll("[ \\t]+\\n", "\n");
        if (cleaned.trim().isEmpty()) return null;

        int nl = cleaned.indexOf('\n');
        String firstLine = nl < 0 ? cleaned : cleaned.substring(0, nl);
        String fullFirst = ((head == null ? "" : head) + firstLine).trim();

        // Reject exact repeats of the line above or below.
        if (prevLine != null && !fullFirst.isEmpty() && fullFirst.equals(prevLine.trim())) return null;
        if (nextLine != null && !fullFirst.isEmpty() && fullFirst.equals(nextLine.trim()) && nl < 0) {
            return null;
        }

        // Reject unbalanced quotes on a single-line guess.
        if (nl < 0 && hasUnbalancedQuote(fullFirst)) return null;

        // Avoid noisy tiny single-punctuation guesses with no real value.
        if (cleaned.trim().length() == 1 && !";})".contains(cleaned.trim())) return null;

        return cleaned;
    }

    /** Scores how well the suggested text aligns with symbols already present in the file/facts. */
    public static float relevanceScore(String facts, String prefix, String added) {
        if (added == null || added.isEmpty()) return 0f;
        Set<String> known = identifiers((facts == null ? "" : facts) + " "
                + (prefix == null ? "" : prefix.substring(Math.max(0, prefix.length() - RECENT_CONTEXT_CHARS))));
        Set<String> suggested = identifiers(added);
        if (suggested.isEmpty()) return 0.7f; // pure syntax/punctuation continuation
        int matched = 0;
        for (String w : suggested) {
            if (known.contains(w)) matched++;
        }
        return (float) matched / suggested.size();
    }

    private static boolean hasUnbalancedQuote(String line) {
        boolean inDouble = false, inSingle = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' && (inDouble || inSingle)) {
                i++;
                continue;
            }
            if (c == '"' && !inSingle) inDouble = !inDouble;
            else if (c == '\'' && !inDouble) inSingle = !inSingle;
        }
        return inDouble || inSingle;
    }

    private static Set<String> identifiers(String text) {
        Set<String> out = new HashSet<>();
        int n = text.length();
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (Character.isJavaIdentifierStart(c)) {
                int start = i++;
                while (i < n && Character.isJavaIdentifierPart(text.charAt(i))) i++;
                if (i - start >= 2) out.add(text.substring(start, i));
            } else {
                i++;
            }
        }
        return out;
    }

    private static final class ScoredLine {
        final String line;
        final int score;
        final int order;
        ScoredLine(String line, int score, int order) {
            this.line = line;
            this.score = score;
            this.order = order;
        }
    }
}
