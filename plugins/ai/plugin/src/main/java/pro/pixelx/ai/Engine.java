package pro.pixelx.ai;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The whole public face of the plugin; PixelX calls it by reflection, so keep the signatures:
 * {@code new Engine(InputStream)},
 * {@code complete(facts, prefix, maxTokens, minProbability, partial)},
 * {@code fill(facts, prefix, suffix, maxTokens, minProbability, partial)},
 * {@code repair(facts, prefix, brokenLine, after, code, count)}, {@code cancel()}, {@code close()}.
 *
 * <p>The model is a base model: it is given code only, never instructions, and continues it.
 */
public final class Engine {
    private static final int CONTEXT = 2048, MAX_NEW = 96, MAX_LINES = 8;
    /**
     * How sure (geometric mean over a line) the model must be: for the cursor line, for the cursor
     * line when it is still empty, for a line an open block needs, and for any other further line.
     */
    private static final double FIRST = 0.5, EMPTY = 0.7, INSIDE = 0.35, BEYOND = 0.8;

    private long runner;
    private final Object lock = new Object();      // cancel() comes from another thread than close()

    /** PixelX hands over a file of the APK's assets; the model itself is among the libraries. */
    public Engine(InputStream unused) throws IOException {
        this(modelFile(unused));
    }

    Engine(String model) throws IOException {
        runner = Native.open(model, CONTEXT, threads());
        if (runner == 0) throw new IOException("Could not load the model " + model);
    }

    private static String modelFile(InputStream unused) throws IOException {
        if (unused != null) unused.close();
        if ("aarch64".equals(System.getProperty("os.arch")) && !processorIsNewEnough()) {
            throw new IOException("This phone's processor is too old for PixelX AI");
        }
        try {
            ClassLoader loader = Engine.class.getClassLoader();
            Object path = loader.getClass().getMethod("findLibrary", String.class).invoke(loader, "qwen_model");
            if (path != null) return (String) path;
        } catch (ReflectiveOperationException e) {
            throw new IOException("Could not look for the model", e);
        }
        throw new IOException("The model is not in this installation");
    }

    /** The library is built for the dot product instructions; without them it would crash. */
    private static boolean processorIsNewEnough() {
        try (BufferedReader info = new BufferedReader(new FileReader("/proc/cpuinfo"))) {
            for (String line; (line = info.readLine()) != null; ) {
                if (line.startsWith("Features")) return line.contains("asimddp") && line.contains("asimdhp");
            }
        } catch (IOException e) {
            return false;
        }
        return false;
    }

    /** The fast cores only: the slow ones hold the others back. */
    private static int threads() {
        int cores = Runtime.getRuntime().availableProcessors();
        return cores >= 8 ? 4 : Math.max(1, cores / 2);
    }

    /** Stops what is running, which then returns what it has. */
    public void cancel() {
        synchronized (lock) {
            if (runner != 0) Native.cancel(runner, true);
        }
    }

    public synchronized void close() {
        synchronized (lock) {
            if (runner != 0) Native.free(runner);
            runner = 0;
        }
    }

    public String complete(String facts, String prefix, int maxTokens, float minProbability,
                           Consumer<String> partial) {
        return fill(facts, prefix, "", maxTokens, minProbability, partial);
    }

    /**
     * @param facts   what the file can use, as comment lines, or ""
     * @param prefix  the file up to the cursor
     * @param suffix  the file below the cursor's line, starting with "\n", or ""
     * @param partial if not null, gets the suggestion each time another line of it is ready
     * @return whole lines only: the rest of the cursor line, then further lines while a block is
     *         still open or the model is very sure; or ""
     */
    public synchronized String fill(String facts, String prefix, String suffix, int maxTokens,
                                    float minProbability, Consumer<String> partial) {
        if (runner == 0) return "";
        Native.cancel(runner, false);
        if (!read(facts, prefix, suffix) || minProbability > 1) return "";     // above 1: only warm up

        String start = prefix.substring(prefix.lastIndexOf('\n') + 1);         // on the cursor line
        String scope = Text.scope(prefix);
        String next = Text.next(suffix);
        int indent = Text.indentation(start);
        StringBuilder done = new StringBuilder();
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        float[] info = new float[2];
        double logs = 0;
        int tokens = 0, lines = 0;
        boolean stop = false;
        for (int step = 0; step < Math.min(maxTokens, MAX_NEW) && !stop; step++) {
            int token = Native.pick(runner, 0, info);
            boolean end = Native.end(runner, token);
            if (step == 0 && info[0] < minProbability / 2) break;
            logs += Math.log(Math.max(info[0], 1e-6f));
            tokens++;
            byte[] piece = end ? new byte[]{'\n'} : Native.piece(runner, token);
            // A token may hold the end of one line, blank lines and the indentation of the next.
            for (byte b : piece) {
                if (b != '\n') {
                    line.write(b);
                    continue;
                }
                String text = new String(line.toByteArray(), StandardCharsets.UTF_8);
                String trimmed = text.trim();
                double sure = Math.exp(logs / tokens);
                // the bracket of a block the suggestion opened itself may look like the next line
                boolean own = trimmed.startsWith("}") && Text.depth(start + done) > 0;
                if (Text.comment(trimmed) || !trimmed.isEmpty() && !own && trimmed.equals(next)) {
                    stop = true;        // no prose, and nothing the file already has next
                } else if (lines == 0) {
                    // an empty rest of the line is fine after code: the block goes on below
                    stop = trimmed.isEmpty() ? start.trim().isEmpty()
                            : sure < (start.trim().isEmpty() ? EMPTY : FIRST);
                } else {
                    boolean open = open(scope, done, prefix, suffix);
                    stop = trimmed.isEmpty() || Text.depth(scope + done + "\n" + text) < 0
                            || sure < (open ? INSIDE : BEYOND)
                            || !trimmed.startsWith("}") && Text.indentation(text) < indent
                            || Text.repeats(done, text);
                }
                if (stop) break;
                if (lines > 0) done.append('\n');
                done.append(text);
                lines++;
                line.reset();
                logs = 0;
                tokens = 0;
                if (partial != null && done.length() > 0) partial.accept(closed(scope, done, prefix, suffix));
                String so_far = done.toString().trim();
                // a finished statement or block is enough: what would follow is guesswork
                stop = lines >= MAX_LINES || !open(scope, done, prefix, suffix)
                        && (so_far.endsWith(";") || so_far.endsWith("}") || so_far.endsWith("});"));
                if (stop) break;
            }
            if (end || !stop && !Native.accept(runner, token)) break;
        }
        return lines == 0 || done.length() == 0 ? "" : closed(scope, done, prefix, suffix);
    }

    /** Whether a block still needs closing, here and not further down in the file. */
    private static boolean open(String scope, CharSequence done, String prefix, String suffix) {
        return Text.depth(scope + done) > 0 && (suffix.isEmpty() || Text.depth(prefix + done + suffix) > 0);
    }

    /** Adds the closing brackets, unless the file below already has them. */
    private static String closed(String scope, CharSequence done, String prefix, String suffix) {
        if (!suffix.isEmpty() && Text.depth(prefix + done + suffix) <= 0) return done.toString();
        return done + Text.closers(scope, done);
    }

    /**
     * Writes a broken line again, from the code around it. The checker of the editor decides which
     * candidate, if any, is right.
     *
     * @return up to count different lines, the likeliest first; none of them equals the broken one
     */
    public synchronized String[] repair(String facts, String prefix, String broken, String after,
                                        String code, int count) {
        Set<String> found = new LinkedHashSet<>();
        if (runner == 0) return new String[0];
        Native.cancel(runner, false);
        String indent = broken.substring(0, Text.indentation(broken));
        List<double[]> doubts = new ArrayList<>();          // {margin, step}
        float[] info = new float[2];
        for (int attempt = 0; found.size() < count && attempt <= count; attempt++) {
            if (attempt > doubts.size() || !read(facts, prefix + indent, "\n" + after)) break;
            int other = attempt == 0 ? -1 : (int) doubts.get(attempt - 1)[1];
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            boolean whole = false;
            for (int step = 0; step < 64 && !whole; step++) {
                int token = Native.pick(runner, step == other ? 1 : 0, info);
                if (attempt == 0) doubts.add(new double[]{info[1], step});
                if (Native.end(runner, token)) {
                    whole = true;
                    break;
                }
                for (byte b : Native.piece(runner, token)) {
                    if (b == '\n') whole = true;
                    if (!whole) line.write(b);
                }
                if (!whole && !Native.accept(runner, token)) return found.toArray(new String[0]);
            }
            if (attempt == 0) doubts.sort((a, b) -> Double.compare(a[0], b[0]));
            String text = indent + new String(line.toByteArray(), StandardCharsets.UTF_8);
            if (whole && !text.trim().isEmpty() && !text.equals(broken)) found.add(text);
        }
        return found.toArray(new String[0]);
    }

    /** Gives the model the project's facts and the code around the cursor, in its fill-in form. */
    private boolean read(String facts, String prefix, String suffix) {
        String head = Text.facts(facts), before = Text.before(prefix), after = Text.after(suffix);
        while (true) {
            List<int[]> parts = new ArrayList<>();
            boolean fim = !after.trim().isEmpty();
            if (fim) parts.add(tokens("<|fim_prefix|>", true));
            parts.add(tokens(head + before, false));
            if (fim) {
                parts.add(tokens("<|fim_suffix|>", true));
                parts.add(tokens(after, false));
                parts.add(tokens("<|fim_middle|>", true));
            }
            int length = 0;
            for (int[] part : parts) length += part.length;
            if (length > CONTEXT - MAX_NEW - 8 && before.length() > 200) {
                before = before.substring(before.length() / 3);     // unusually dense code
                continue;
            }
            if (length == 0 || length > CONTEXT - MAX_NEW - 8) return false;
            int[] all = new int[length];
            int at = 0;
            for (int[] part : parts) {
                System.arraycopy(part, 0, all, at, part.length);
                at += part.length;
            }
            return Native.feed(runner, all);
        }
    }

    private int[] tokens(String text, boolean special) {
        return Native.tokenize(runner, text.getBytes(StandardCharsets.UTF_8), special);
    }
}
