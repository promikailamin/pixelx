package pro.pixelx.ai;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The whole public face of the plugin; PixelX calls it by reflection, so keep the signatures:
 * {@code new Engine(InputStream)},
 * {@code complete(facts, prefix, maxTokens, minProbability, partial)},
 * {@code repair(facts, prefix, brokenLine, after, code, count)}, {@code cancel()}, {@code close()}.
 */
public final class Engine {
    private static final Pattern HEAL = Pattern.compile("(?:[A-Z]?[a-z]+|[A-Z]+| +)$");
    private static final Pattern ID = Pattern.compile("\\bid=(\\w+)");
    private static final Pattern LAYOUT = Pattern.compile("(?m)^// layout (\\w+):");

    private static final Pattern COMMENTS = Pattern.compile(
            "(\"(?:[^\"\\\\\n]++|\\\\.)*+\"|'(?:[^'\\\\\n]++|\\\\.)*+')|//[^\n]*+|/\\*.*?\\*/", Pattern.DOTALL);

    private static final int MAX_LINES = 12;
    /** A "{" this many lines above the cursor counts as just opened: the suggestion may close it. */
    private static final int FRESH = 4;
    /**
     * How sure (geometric mean over a line) the model must be: to show the cursor line at all, for
     * a line that an open block still needs, and for a further line that nothing asks for.
     */
    private static final double FIRST = 0.6, INSIDE = 0.2, BEYOND = 0.75;

    private final Model model;
    private final int[] fed;
    private final float[][] states;
    private int cached;
    private volatile boolean cancelled;

    public Engine(InputStream modelFile) throws IOException {
        model = new Model(modelFile);
        fed = new int[model.ctx];
        states = new float[model.ctx][];
    }

    /** Stops the running {@link #complete}, which then returns what it has. */
    public void cancel() {
        cancelled = true;
    }

    /**
     * @param facts   what the file can use, as in training: "// layout name: Type id=x, ...\n" lines,
     *                then "// class Name: Type field, Ret method(T a)\n" lines; or ""
     * @param prefix  the file up to the cursor
     * @param partial if not null, gets the suggestion each time another line of it is ready
     * @return whole lines only: the rest of the cursor line, then further lines while a block is
     *         still open (closed by hand if the model cannot) or the model is very sure; or ""
     */
    public synchronized String complete(String facts, String prefix, int maxTokens, float minProbability,
                                        Consumer<String> partial) {
        cancelled = false;
        Tokenizer tok = model.tokenizer;
        maxTokens = Math.max(1, Math.min(maxTokens, model.ctx * 3 / 8));
        prefix = asTrained(Tokenizer.clean(prefix));
        if (prefix.length() > 6000) prefix = prefix.substring(prefix.length() - 6000);
        facts = typed(facts);
        // The last word may be unfinished: take it back and make the model write it again.
        Matcher m = HEAL.matcher(prefix);
        String heal = m.find() ? m.group() : "";
        List<Integer> head = head(facts);
        List<Integer> body = tok.encode(prefix.substring(0, prefix.length() - heal.length()));
        int room = model.ctx - Math.min(maxTokens, 64) - head.size() - 1;
        if (body.size() > room) {
            // Cut at a line start that moves in big steps, so the cache survives typing.
            int start = (body.size() - room + 47) / 48 * 48;
            while (start < body.size() && body.get(start - 1) != Tokenizer.NEWLINE) start++;
            if (start >= body.size()) start = body.size() - room;
            body = body.subList(start, body.size());
        }
        int n = read(head, body);
        if (n < 0) return "";

        String typed = prefix.substring(Math.max(0, prefix.length() - 200));
        String start = prefix.substring(prefix.lastIndexOf('\n') + 1);      // what is on the cursor line
        int indent = indentation(start.trim().isEmpty() ? start + heal : start);
        String scope = scope(prefix);       // from a just opened block, or else the cursor line
        StringBuilder done = new StringBuilder();       // accepted lines
        StringBuilder line = new StringBuilder();       // the line being written
        double logs = 0;
        int tokens = 0, lines = 0;
        // Up to maxTokens normally; an unfinished line or block may use what is left of the window.
        for (int step = 0; n < model.ctx && !cancelled; step++) {
            boolean owes = depth(scope + done) > 0;
            if (step >= maxTokens && !(owes || lines == 0)) break;
            float[] logits = model.logits(states[n - 1]);
            boolean[] allowed = allowed(facts, typed + done + line, heal);
            float top = -Float.MAX_VALUE;
            int best = -1;
            for (int i = 0; i < logits.length; i++) {
                if ((allowed == null || allowed[i]) && logits[i] > top) {
                    top = logits[i];
                    best = i;
                }
            }
            if (best <= Tokenizer.BOS) break;
            double sum = 0;
            for (int i = 0; i < logits.length; i++) {
                if (allowed == null || allowed[i]) sum += Math.exp(logits[i] - top);
            }
            // The first token decides whether there is anything to say; after that the line is finished.
            if (lines == 0 && tokens == 0 && 1 / sum < minProbability / 2) break;
            logs -= Math.log(sum);
            tokens++;
            if (best == Tokenizer.NEWLINE) {
                if (!heal.isEmpty()) break;
                double sure = Math.exp(logs / tokens);
                String text = line.toString();
                if (text.trim().startsWith("//")) break;        // a marker of repair examples
                if (lines == 0) {
                    // Nothing on this line to go by means it has to be surer still.
                    if (sure < (start.trim().isEmpty() && !owes ? BEYOND : FIRST) && !text.isEmpty()) return "";
                    done.append(text);
                } else {
                    int after = depth(scope + done + "\n" + text);
                    if (text.trim().isEmpty() || after < 0 || sure < (owes ? INSIDE : BEYOND)
                            || !text.trim().startsWith("}") && indentation(text) < indent
                            || repeats(done, text)) {
                        break;
                    }
                    done.append('\n').append(text);
                }
                line.setLength(0);
                lines++;
                if (partial != null && !cancelled && done.length() > 0) partial.accept(done + closers(scope, done));
                String end = done.toString().trim();
                boolean closed = depth(scope + done) <= 0 && (end.endsWith("}") || end.endsWith("});"));
                if (closed || lines >= MAX_LINES && depth(scope + done) <= 0 || lines >= MAX_LINES * 2) break;
                logs = 0;
                tokens = 0;
                feed(best, n++);
                continue;
            }
            String text = tok.text[best];
            if (!heal.isEmpty()) {
                int used = Math.min(heal.length(), text.length());
                heal = heal.substring(used);
                text = text.substring(used);
            }
            line.append(text);
            feed(best, n++);
        }
        // Half a line is never shown.
        return lines == 0 ? "" : done + closers(scope, done);
    }

    /**
     * Writes a broken line again. The checker of the editor decides which candidate, if any, is
     * right: the model is only asked for likely ones.
     *
     * @param prefix the file up to the broken line, ending in a newline
     * @param broken the line the editor marks, without its newline
     * @param after  the lines below it, or ""
     * @param code   what kind of error it is, one letter of "snmtfaco" (pxai/repair.py)
     * @return up to count different lines, the likeliest first; none of them equals the broken one
     */
    public synchronized String[] repair(String facts, String prefix, String broken, String after,
                                        String code, int count) {
        cancelled = false;
        Tokenizer tok = model.tokenizer;
        prefix = asTrained(Tokenizer.clean(prefix));
        if (prefix.length() > 1800) prefix = prefix.substring(prefix.length() - 1800);
        broken = Tokenizer.clean(broken);
        StringBuilder below = new StringBuilder();
        int lines = 0;
        for (String line : asTrained(Tokenizer.clean(after) + "\n").split("\n")) {
            if (line.trim().isEmpty()) continue;
            below.append("//+").append(line).append('\n');
            if (++lines == 4) break;
        }
        List<Integer> head = head(typed(facts));
        List<Integer> body = tok.encode(prefix + below + "//?" + code + " " + broken + "\n");
        int room = model.ctx - 72 - head.size() - 1;
        if (body.size() > room) body = body.subList(body.size() - room, body.size());
        int start = read(head, body);
        Set<String> found = new LinkedHashSet<>();
        if (start < 0) return new String[0];

        // Greedy first; then again, taking the second choice where the model was least sure.
        List<double[]> doubts = new ArrayList<>();          // {margin, step, token}
        for (int attempt = 0; found.size() < count && attempt <= count * 2 && !cancelled; attempt++) {
            double[] other = null;
            if (attempt > 0) {
                if (attempt > doubts.size()) break;
                other = doubts.get(attempt - 1);
            }
            StringBuilder line = new StringBuilder();
            int n = start;
            boolean whole = false;
            for (int step = 0; step < 64 && n < model.ctx && !cancelled; step++) {
                float[] logits = model.logits(states[n - 1]);
                int best = 1, next = -1;
                for (int i = 2; i < logits.length; i++) {
                    if (logits[i] > logits[best]) {
                        next = best;
                        best = i;
                    } else if (next < 0 || logits[i] > logits[next]) {
                        next = i;
                    }
                }
                if (attempt == 0) doubts.add(new double[]{logits[best] - logits[next], step, next});
                if (other != null && other[1] == step) best = (int) other[2];
                if (best == Tokenizer.NEWLINE) {
                    whole = true;
                    break;
                }
                line.append(tok.text[best]);
                feed(best, n++);
            }
            if (attempt == 0) doubts.sort((a, b) -> Double.compare(a[0], b[0]));
            String text = line.toString();
            if (whole && !text.trim().isEmpty() && !text.equals(broken)) found.add(text);
        }
        return found.toArray(new String[0]);
    }

    /** Frees the model's memory; the engine cannot be used afterwards. */
    public synchronized void close() {
        model.close();
    }

    /** Every file starts with its type in training; Java is assumed when the caller names none. */
    private static String typed(String facts) {
        facts = Tokenizer.clean(facts);
        return facts.startsWith("//:") ? facts : "//:java\n" + facts;
    }

    private List<Integer> head(String facts) {
        List<Integer> head = model.tokenizer.encode(facts);
        return head.size() > model.ctx / 2 ? head.subList(0, model.ctx / 2) : head;
    }

    /** Feeds what is not already in the cache; returns the number of tokens, or -1 when cancelled. */
    private int read(List<Integer> head, List<Integer> body) {
        int[] ids = new int[1 + head.size() + body.size()];
        int n = 0;
        ids[n++] = Tokenizer.BOS;
        for (int id : head) ids[n++] = id;
        for (int id : body) ids[n++] = id;
        int same = 0;
        while (same < cached && same < n && fed[same] == ids[same]) same++;
        cached = same;
        for (int p = same; p < n; p++) {
            if (cancelled) return -1;
            feed(ids[p], p);
        }
        return n;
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
    private static boolean repeats(CharSequence done, String next) {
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

    private static int indentation(String line) {
        int n = 0;
        while (n < line.length() && line.charAt(n) == ' ') n++;
        return n;
    }

    /** The training data has no comments, package lines or runs of blank lines (pxai/prepare.py). */
    static String asTrained(String code) {
        Matcher m = COMMENTS.matcher(code);
        StringBuffer plain = new StringBuffer();
        while (m.find()) {
            m.appendReplacement(plain, m.group(1) == null ? "" : Matcher.quoteReplacement(m.group(1)));
        }
        m.appendTail(plain);
        String[] lines = plain.toString().split("\n", -1);
        StringBuilder out = new StringBuilder();
        boolean blank = true;
        for (int i = 0; i < lines.length - 1; i++) {
            String line = lines[i].replaceAll("\\s+$", "");
            if (line.startsWith("package ") || line.isEmpty() && blank) continue;
            blank = line.isEmpty();
            out.append(line).append('\n');
        }
        return out.append(lines[lines.length - 1]).toString();
    }

    private void feed(int token, int pos) {
        states[pos] = model.step(token, pos);
        fed[pos] = token;
        cached = pos + 1;
    }

    /** Which tokens may come next, or null for any. */
    private boolean[] allowed(String facts, String code, String heal) {
        String[] text = model.tokenizer.text;
        if (!heal.isEmpty()) {
            boolean[] ok = new boolean[text.length];
            for (int i = 0; i < text.length; i++) {
                ok[i] = !text[i].isEmpty() && (text[i].startsWith(heal) || heal.startsWith(text[i]));
            }
            return ok;
        }
        // After "R.id." or "R.layout.", only names that exist.
        int at = code.length();
        while (at > 0 && (Character.isLetterOrDigit(code.charAt(at - 1)) || code.charAt(at - 1) == '_')) at--;
        String before = code.substring(0, at), word = code.substring(at);
        Pattern source = before.endsWith("R.id.") ? ID : before.endsWith("R.layout.") ? LAYOUT : null;
        if (source == null) return null;
        Set<String> names = new LinkedHashSet<>();
        for (Matcher m = source.matcher(facts); m.find(); ) names.add(m.group(1));
        if (names.isEmpty()) return null;
        boolean whole = names.contains(word);
        List<String> rest = new ArrayList<>();
        for (String name : names) {
            if (name.startsWith(word) && name.length() > word.length()) rest.add(name.substring(word.length()));
        }
        boolean[] ok = new boolean[text.length];
        Arrays.fill(ok, false);
        for (int i = 1; i < text.length; i++) {
            char first = text[i].isEmpty() ? 0 : text[i].charAt(0);
            boolean ends = first != '_' && !Character.isLetterOrDigit(first);
            if (whole && ends) ok[i] = true;
            for (String r : rest) if (!text[i].isEmpty() && r.startsWith(text[i])) ok[i] = true;
        }
        return ok;
    }
}
