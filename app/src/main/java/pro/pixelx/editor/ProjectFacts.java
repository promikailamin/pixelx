package pro.pixelx.editor;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the project's other classes offer, written the way PixelX AI saw it in training:
 * {@code // class UserStore: List<User> items, void save(User user)}.
 * The twin is pxai/context.py in the pixelx_ai repository: keep both in step.
 */
final class ProjectFacts {
    private static final Pattern CLASS = Pattern.compile("\\b(?:class|interface|enum|record)\\s+(\\w+)");
    private static final Pattern METHOD = Pattern.compile("^\\s*(?:(?:public|private|protected|static|final|abstract|synchronized|native|default)\\s+)*(?:<[^>]*>\\s*)?([\\w.]+(?:<.*>)?(?:\\[\\])*)\\s+(\\w+)\\s*\\(([^)]*)");
    private static final Pattern VAR = Pattern.compile("\\b(int|long|boolean|double|float|char|byte|short|(?:[a-z]\\w*\\.)*[A-Z]\\w*(?:\\.[A-Z]\\w*)*(?:<[^()=;]*>)?)((?:\\[\\])*)\\s+([a-z_A-Z]\\w*)\\s*(?=[=;,):])");
    private static final Pattern PRIVATE = Pattern.compile("^\\s*private\\b");
    private static final Pattern WORD = Pattern.compile("\\b[A-Z]\\w*\\b");
    private static final int MAX_CLASSES = 8, MAX_MEMBERS = 16;

    private ProjectFacts() {}

    /** The lines of a file without comments. */
    private static List<String> code(List<String> lines) {
        List<String> out = new ArrayList<>(lines.size());
        int state = 0;
        for (String raw : lines) {
            ConnectorEngine.Lex lex = new ConnectorEngine.Lex(raw, state, Highlighter.JAVA);
            state = lex.state;
            out.add(new String(lex.code));
        }
        return out;
    }

    /** Adds one file's classes and their visible members; a name already there stays as it is. */
    static void members(List<String> lines, Map<String, List<String>> into) {
        Map<String, List<String>> found = new HashMap<>();
        Deque<String> owners = new ArrayDeque<>();
        Deque<Integer> depths = new ArrayDeque<>();
        String pending = null;
        int depth = 0;
        for (String line : code(lines)) {
            boolean member = !depths.isEmpty() && depth == depths.peek();
            Matcher type = CLASS.matcher(line);
            boolean declares = type.find();
            if (declares) {
                pending = type.group(1);
                found.computeIfAbsent(pending, k -> new ArrayList<>());
            }
            if (member && !declares && !PRIVATE.matcher(line).find()) {
                Matcher m = METHOD.matcher(line);
                if (m.find()) {
                    if (!m.group(1).matches("new|return|else|throw|public|private|protected"))
                        found.get(owners.peek()).add(m.group(1) + " " + m.group(2) + "(" + m.group(3).trim() + ")");
                } else {
                    Matcher v = VAR.matcher(line);
                    if (v.find()) found.get(owners.peek()).add(v.group(1) + v.group(2) + " " + v.group(3));
                }
            }
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c == '{') {
                    depth++;
                    if (pending != null) {
                        owners.push(pending);
                        depths.push(depth);
                        pending = null;
                    }
                } else if (c == '}') {
                    if (!depths.isEmpty() && depth == depths.peek()) {
                        owners.pop();
                        depths.pop();
                    }
                    depth--;
                }
            }
        }
        for (Map.Entry<String, List<String>> e : found.entrySet()) into.putIfAbsent(e.getKey(), e.getValue());
    }

    /** Lines for the project classes this file names, in the order it names them. */
    static String of(List<String> file, Map<String, List<String>> project) {
        List<String> lines = code(file);
        Set<String> own = new LinkedHashSet<>(), named = new LinkedHashSet<>();
        for (String line : lines) {
            for (Matcher m = CLASS.matcher(line); m.find(); ) own.add(m.group(1));
            for (Matcher m = WORD.matcher(line); m.find(); ) named.add(m.group());
        }
        StringBuilder out = new StringBuilder();
        int classes = 0;
        for (String name : named) {
            List<String> members = project.get(name);
            if (own.contains(name) || members == null || members.isEmpty()) continue;
            out.append("// class ").append(name).append(": ")
                    .append(String.join(", ", members.subList(0, Math.min(MAX_MEMBERS, members.size()))))
                    .append('\n');
            if (++classes == MAX_CLASSES) break;
        }
        return out.toString();
    }
}
