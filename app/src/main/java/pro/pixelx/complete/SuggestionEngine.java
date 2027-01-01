package pro.pixelx.complete;

import java.util.Iterator;
import java.util.LinkedList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides what ghost text to show for the model.
 *
 * <ul><li>A request keeps running while what is typed can still agree with its answer.
 * <li>Answers are remembered, so deleting or coming back does not ask the model again.
 * <li>Nothing is shown that names a resource or calls a method that does not exist.</ul>
 *
 * Used from one thread. Plain Java, see tools/test/SuggestionCheck.java.
 */
public final class SuggestionEngine {
    /**
     * The small model that writes what comes next. Answers come on the caller's thread, longer each
     * time, and then null once when the request has ended, however it ended.
     */
    public interface Model {
        void ask(String facts, String prefix, Consumer<String> answer);
        void stop();
    }

    /** What the project knows. Both answer false when it cannot tell. */
    public interface Names {
        boolean missingResource(String type, String name);
        boolean missingMethod(String receiver, String method);
    }

    private static final int REMEMBERED = 64, KEY_CHARS = 2000;

    /** Code above the cursor's line, the line up to the cursor, and what was said to follow. */
    private static final class Answer {
        final String above, head;
        String added;               // null while nothing has come
        Answer(String above, String head) {
            this.above = above;
            this.head = head;
        }

        /** What is left of the answer after typing up to here, or null when it does not fit. */
        String rest(String above, String head) {
            if (added == null || !this.above.equals(above) || !head.startsWith(this.head)) return null;
            String all = this.head + added;
            return all.startsWith(head) && all.length() > head.length() ? all.substring(head.length()) : null;
        }
    }

    private final AdaptiveTimingEngine timing = new AdaptiveTimingEngine();
    private final LinkedList<Answer> memory = new LinkedList<>();    // newest first
    private final Model model;

    private Answer pending;
    private long askedAt;
    private String above = "", head = "", next = "", byRules;
    private Names names;
    private BiConsumer<String, String> show;
    private String facts = "", full = "";
    private boolean waiting;        // a guess was wanted while an earlier request was still running

    public SuggestionEngine(Model model) {
        this.model = model;
    }

    public void edited(boolean deleting) {
        timing.recordEdit(deleting);
    }

    public void accepted() {
        timing.recordAccepted();
    }

    public void dismissed() {
        timing.recordDismissed();
    }

    /** How long to wait after a change before asking. */
    public int delay(int base, String head, String prevLine) {
        return timing.nextDelayMs(base, head, prevLine);
    }

    /** The key for the code above the cursor: its end is enough to tell places apart. */
    private static String key(String above) {
        return above.length() <= KEY_CHARS ? above : above.substring(above.length() - KEY_CHARS);
    }

    /** Call after every change: drops the running request when its answer can no longer fit. */
    public void moved(String above, String head) {
        this.above = key(above);
        this.head = head;
        if (pending == null) return;
        boolean fits = pending.above.equals(this.above) && head.startsWith(pending.head)
                && (pending.added == null || (pending.head + pending.added).startsWith(head));
        if (!fits) cancel();
    }

    public void cancel() {
        pending = null;
        model.stop();
    }

    /**
     * Finds what may follow the cursor.
     *
     * @param above   the file above the cursor's line, ending in a newline
     * @param head    the cursor's line up to the cursor
     * @param next    the next line of the file that is not blank, or ""
     * @param byRules what is already shown; an answer may only make it longer
     * @param show    gets the line up to the cursor and what to show after it, maybe more than once
     */
    public void suggest(String facts, String above, String head, String next, String byRules,
                        Names names, BiConsumer<String, String> show) {
        moved(above, head);
        this.next = next;
        this.byRules = byRules;
        this.names = names;
        this.show = show;
        this.facts = facts;
        this.full = above;
        for (Iterator<Answer> it = memory.iterator(); it.hasNext(); ) {
            Answer old = it.next();
            if (old.rest(this.above, head) != null && offer(old)) return;
        }
        if (pending != null) {                  // still on its way
            waiting = !pending.head.equals(head);
            if (pending.added != null) offer(pending);
            return;
        }
        ask(head);
    }

    private void ask(String head) {
        waiting = false;
        Answer asked = new Answer(this.above, head);
        pending = asked;
        askedAt = System.currentTimeMillis();
        model.ask(facts, full + head, added -> {
            if (pending != asked) return;
            if (added == null) {                // it has ended
                pending = null;
                // it had nothing for what has been typed since: ask from there
                if (waiting && asked.rest(above, this.head) == null) ask(this.head);
                return;
            }
            if (asked.added == null) {
                timing.recordLatency(System.currentTimeMillis() - askedAt);
                memory.addFirst(asked);
                if (memory.size() > REMEMBERED) memory.removeLast();
            }
            asked.added = added;
            offer(asked);
        });
    }

    private boolean offer(Answer answer) {
        String rest = answer.rest(above, head);
        if (rest == null) return false;
        String prev = "";
        for (String line : above.split("\n")) if (!line.trim().isEmpty()) prev = line;
        rest = filter(head, prev, next, rest, names);
        if (rest == null || byRules != null && !rest.startsWith(byRules)) return false;
        show.accept(head, rest);
        return true;
    }

    private static final Pattern TEXT = Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*\"|'(?:[^'\\\\]|\\\\.)*'");
    private static final Pattern RESOURCE =
            Pattern.compile("(?<![\\w.])R\\.(id|layout|string|color|drawable|dimen)\\.(\\w+)\\b");
    private static final Pattern CALL = Pattern.compile("(?<![\\w.])([A-Za-z_]\\w*)\\.([a-z]\\w*)\\s*\\(");

    /**
     * The part of a suggestion that may be shown: up to its first doubtful line. Null when that is
     * the first one.
     */
    public static String filter(String head, String prevLine, String nextLine, String added, Names names) {
        String[] lines = added.split("\n", -1);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            String before = i == 0 ? head : "";
            String full = before + lines[i], trimmed = full.trim();
            if (i == 0) {
                // nothing new, or the line that is already there above or below
                if (added.trim().isEmpty()) return null;
                if (trimmed.length() > 3 && (trimmed.equals(prevLine.trim())
                        || lines.length == 1 && trimmed.equals(nextLine.trim()))) return null;
            }
            if (wrong(full, before.length(), names)) break;
            if (i > 0) out.append('\n');
            out.append(lines[i]);
        }
        return out.toString().trim().isEmpty() ? null : out.toString();
    }

    /** True when the suggested part of a line (from {@code from}) cannot be right. */
    private static boolean wrong(String line, int from, Names names) {
        // the insides of strings say nothing, but keep their length
        StringBuffer code = new StringBuffer();
        Matcher s = TEXT.matcher(line);
        while (s.find()) {
            char quote = line.charAt(s.start());
            StringBuilder blank = new StringBuilder().append(quote);
            for (int i = s.start() + 1; i < s.end() - 1; i++) blank.append(' ');
            s.appendReplacement(code, Matcher.quoteReplacement(blank.append(quote).toString()));
        }
        s.appendTail(code);
        String rest = TEXT.matcher(code).replaceAll("");
        int comment = rest.indexOf("//");
        if (comment < 0 && (rest.indexOf('"') >= 0 || rest.indexOf('\'') >= 0)) return true;    // left open
        if (names == null) return false;
        for (Matcher m = RESOURCE.matcher(code); m.find(); )
            if (m.end() > from && names.missingResource(m.group(1), m.group(2))) return true;
        for (Matcher m = CALL.matcher(code); m.find(); )
            if (m.end() > from && names.missingMethod(m.group(1), m.group(2))) return true;
        return false;
    }
}
