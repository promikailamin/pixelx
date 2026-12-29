package pro.pixelx.complete;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Guesses the rest of the line being typed. Three sources, no large model: rules that know the
 * shape of Java and Android code, lines written before (renamed to fit), and what usually follows.
 * No Android imports.
 */
public final class LineCompleter {
    /** Below this nothing is shown: a wrong ghost is worse than none. */
    static final double SHOW = 0.45;
    /** From this score on the whole line is shown. */
    private static final double SURE = 0.9;
    private static final double AGREE = 0.7;

    private final Corpus project;
    private static final Corpus COMMON = new Corpus();

    static {
        COMMON.add(Common.LINES);
    }

    private final Map<String, ? extends Set<String>> resources;

    /** @param resources R type -> names, as the project's res folders define them */
    public LineCompleter(Corpus project, Map<String, ? extends Set<String>> resources) {
        this.project = project;
        this.resources = resources;
    }

    private static final class Best {
        String line;                // the whole line, without indentation
        boolean rule;               // made by a rule, which is shown whole
        double score;
        final List<String> others = new ArrayList<>();
        final List<Double> weights = new ArrayList<>();

        void offer(String candidate, double s) {
            if (candidate == null) return;
            if (s >= 0.25) {
                others.add(candidate);
                weights.add(s * s * s);
            }
            if (s > score) {
                rule = false;
                line = candidate;
                score = s;
            }
        }
    }

    /**
     * @param lines the whole file as it is on screen
     * @param head  the current line up to the cursor
     * @return what to add after the cursor, or null when there is no confident guess
     */
    public String complete(List<String> lines, int row, String head) {
        String typed = head.replaceAll("^\\s+", "");
        if (typed.startsWith("//") || typed.startsWith("*") || typed.startsWith("/*")
                || typed.startsWith("import ") || typed.startsWith("package ")) return null;
        Tokens t = new Tokens(typed);
        if (inside(typed, t)) return null;          // in a string or a comment
        Corpus file = new Corpus();
        List<String> others = new ArrayList<>(lines);
        if (row < others.size()) others.remove(row);
        file.add(others);

        Best best = new Best();
        if (typed.isEmpty()) {
            nextLine(lines, row, file, best);
        } else {
            new Rules(lines, row, resources).offer(typed, t, (line, score) -> {
                if (score > best.score) {
                    best.offer(line, score);
                    best.rule = true;
                }
            });
            similar(typed, t, lines, row, file, best);
            usual(typed, t, file, best);
        }
        if (best.line == null || best.score < SHOW || !best.line.startsWith(typed)
                || best.line.length() <= typed.length()) return null;
        String line = best.rule || typed.isEmpty() || best.score >= SURE ? best.line : agreed(best, typed.length());
        return line == null ? null : line.substring(typed.length());
    }

    /**
     * A guess that isn't certain stops where the other likely lines go a different way, so that
     * what is shown can be taken without having to delete part of it.
     */
    private static String agreed(Best best, int from) {
        Tokens t = new Tokens(best.line);
        int end = from;
        for (int i = 0; i < t.size(); i++) {
            int to = t.start.get(i) + t.text.get(i).length();
            if (to <= from) continue;
            double with = 0, all = 0;
            for (int k = 0; k < best.others.size(); k++) {
                double weight = best.weights.get(k);
                all += weight;
                if (best.others.get(k).startsWith(best.line.substring(0, to))) with += weight;
            }
            if (with < AGREE * all) break;
            end = to;
        }
        return end - from >= 2 ? best.line.substring(0, end) : null;
    }

    private static boolean inside(String typed, Tokens t) {
        if (typed.indexOf("//") >= 0 && (t.size() == 0
                || typed.indexOf("//", t.start.get(t.size() - 1) + t.text.get(t.size() - 1).length()) >= 0)) {
            return true;
        }
        if (t.size() == 0) return false;
        String last = t.text.get(t.size() - 1);
        char c = last.charAt(0);
        return (c == '"' || c == '\'') && (last.length() < 2 || last.charAt(last.length() - 1) != c);
    }

    /** Lines that begin the same way, with their names changed to the ones typed here. */
    private void similar(String typed, Tokens t, List<String> lines, int row, Corpus file, Best best) {
        if (t.size() == 0) return;
        // The last word may be half typed.
        boolean partial = Tokens.word(t.text.get(t.size() - 1)) && Character.isJavaIdentifierPart(
                typed.charAt(typed.length() - 1));
        int whole = partial ? t.size() - 1 : t.size();
        for (int which = 0; which < 3; which++) {
            Corpus corpus = which == 0 ? file : which == 1 ? project : COMMON;
            double weight = which == 0 ? 1.0 : which == 1 ? 0.92 : 0.8;
            for (Map.Entry<String, List<Tokens>> group : groups(corpus, t, whole)) {
                for (Tokens old : group.getValue()) {
                    if (old.size() <= whole) continue;
                    Renames renames = new Renames();
                    int same = 0, renamed = 0;
                    boolean fits = true;
                    for (int i = 0; i < whole && fits; i++) {
                        String a = old.text.get(i), b = t.text.get(i);
                        if (a.equals(b)) same++;
                        else if (Tokens.word(a) && Tokens.word(b) && renames.learn(a, b)) renamed++;
                        else if (Tokens.literal(a) && Tokens.literal(b)) renamed++;
                        else fits = false;
                    }
                    if (!fits) continue;
                    double half = 0;
                    if (partial) {
                        String want = t.text.get(whole), got = renames.apply(old.text.get(whole));
                        if (!got.startsWith(want)) continue;
                        half = Math.min(1, want.length() / 3.0);
                    }
                    String line = rebuild(typed, t, whole, partial, old, renames);
                    if (line == null) continue;
                    double evidence = same + half + renamed * 0.35;
                    double score = weight * evidence / (evidence + 1.1) - 0.04 * renamed
                            - penalty(line.substring(typed.length()), lines, file);
                    if (same + half == 0) continue;
                    // Of two equally good lines, the nearer one in this file wins.
                    if (which == 0) score += 0.02 * nearness(lines, row, old.line);
                    best.offer(line, score);
                }
            }
        }
    }

    private static Iterable<Map.Entry<String, List<Tokens>>> groups(Corpus corpus, Tokens t, int whole) {
        String first = t.text.get(0);
        // A type or keyword at the start must match; a variable name may be a different one.
        if (whole > 0 && (!Tokens.word(first) || Character.isUpperCase(first.charAt(0)))) {
            List<Tokens> list = corpus.starts.get(first);
            if (list != null) {
                return java.util.Collections.singletonList(new java.util.AbstractMap.SimpleEntry<>(first, list));
            }
            if (!Tokens.word(first)) return java.util.Collections.emptyList();
        }
        return corpus.starts.entrySet();
    }

    private static double nearness(List<String> lines, int row, String line) {
        for (int d = 1; d <= 40; d++) {
            if (row - d >= 0 && lines.get(row - d).trim().equals(line)) return 1.0 / d;
        }
        return 0;
    }

    /** The typed text followed by the old line's ending, spaced as the old line was. */
    private String rebuild(String typed, Tokens t, int whole, boolean partial, Tokens old, Renames renames) {
        StringBuilder out = new StringBuilder(typed);
        int from = whole;
        if (partial) {
            String want = t.text.get(whole);
            out.append(renames.apply(old.text.get(whole)).substring(want.length()));
            from++;
        }
        for (int i = from; i < old.size(); i++) {
            String token = renames.apply(old.text.get(i));
            if (i >= 2 && old.text.get(i - 1).equals(".") && i >= 4 && old.text.get(i - 3).equals(".")
                    && old.text.get(i - 4).equals("R")) {
                token = resource(old.text.get(i - 2), token);
                if (token == null) return null;
            }
            int previousEnd = old.start.get(i - 1) + old.text.get(i - 1).length();
            boolean space = old.start.get(i) > previousEnd;
            boolean typedSpace = out.length() > 0 && out.charAt(out.length() - 1) == ' ';
            if (space && !typedSpace) out.append(' ');
            out.append(token);
        }
        return out.toString();
    }

    /** The resource of this type that the name means, or null when the project has none. */
    private String resource(String type, String name) {
        Set<String> all = resources.get(type);
        if (all == null || all.isEmpty()) return resources.isEmpty() ? name : null;
        return Rules.closest(all, name, 0.99);
    }

    /** Names that exist nowhere make a guess doubtful. */
    private double penalty(String added, List<String> lines, Corpus file) {
        double out = 0;
        for (String token : new Tokens(added).text) {
            if (Tokens.word(token) && !file.names.contains(token) && !project.names.contains(token)
                    && !COMMON.names.contains(token) && !isResource(token)) out += 0.15;
        }
        return out;
    }

    private boolean isResource(String name) {
        for (Set<String> all : resources.values()) if (all.contains(name)) return true;
        return false;
    }

    /** Follows the most usual next token while it is clearly the usual one. */
    private void usual(String typed, Tokens t, Corpus file, Best best) {
        if (t.size() < 2) return;
        if (Character.isJavaIdentifierPart(typed.charAt(typed.length() - 1))
                && Tokens.word(t.text.get(t.size() - 1))) return;
        String a = t.text.get(t.size() - 2), b = t.text.get(t.size() - 1);
        StringBuilder out = new StringBuilder(typed);
        double sure = 1;
        for (int step = 0; step < 12; step++) {
            String key = a + ' ' + b, next = null;
            int top = 0, total = 0;
            for (Corpus c : new Corpus[]{file, project}) {
                Map<String, Integer> after = c.follows.get(key);
                if (after == null) continue;
                for (Map.Entry<String, Integer> e : after.entrySet()) {
                    total += e.getValue();
                    if (e.getValue() > top) {
                        top = e.getValue();
                        next = e.getKey();
                    }
                }
            }
            if (next == null || top < 2 || (double) top / total < 0.6) return;
            if (next.isEmpty()) break;                  // lines usually end here
            sure *= (double) top / (total + 1);
            if (space(b, next) && out.charAt(out.length() - 1) != ' ') out.append(' ');
            out.append(next);
            if (next.equals(";") || next.equals("{")) break;
            a = b;
            b = next;
        }
        best.offer(out.toString(), 0.3 + 0.5 * sure);
    }

    private static boolean space(String before, String next) {
        if (".(),;[]++--::".contains(next) && !next.equals("(")) return false;
        if (before.equals(".") || before.equals("(") || before.equals("!") || before.equals("::")) return false;
        if (next.equals("(")) return Tokens.keyword(before) && !before.equals("super") && !before.equals("this")
                || "=+-*/&&||".contains(before);
        return true;
    }

    private static final Pattern INDENT = Pattern.compile("^\\s*");

    private static String indent(String s) {
        Matcher m = INDENT.matcher(s);
        return m.find() ? m.group() : "";
    }

    /** On an empty line: what came after a line like the one above, elsewhere. */
    private void nextLine(List<String> lines, int row, Corpus file, Best best) {
        if (row == 0) return;
        String above = lines.get(row - 1).trim();
        if (above.length() < 4) return;
        if (above.equals("@Override")) return;
        if (above.startsWith("protected void onCreate(") || above.startsWith("public void onCreate(")) {
            best.offer("super.onCreate(" + lastName(above) + ");", 0.9);
            return;
        }
        for (int i = 0; i + 1 < lines.size(); i++) {
            if (i == row - 1 || i + 1 == row || !lines.get(i).trim().equals(above)) continue;
            String next = lines.get(i + 1).trim();
            // only a line that closes what the one above opened, or follows it at the same depth
            if (next.length() > 1 && indent(lines.get(i + 1)).length() >= indent(lines.get(i)).length()) {
                best.offer(next, 0.55);
            }
        }
    }

    private static String lastName(String signature) {
        Tokens t = new Tokens(signature);
        for (int i = t.size() - 1; i >= 0; i--) if (Tokens.word(t.text.get(i))) return t.text.get(i);
        return "savedInstanceState";
    }
}
