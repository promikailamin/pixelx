package pro.pixelx.complete;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Endings that follow from what kind of line it is and which variables and resources exist. */
final class Rules {
    private final List<String> lines;
    private final int row;
    private final Map<String, ? extends Set<String>> resources;

    Rules(List<String> lines, int row, Map<String, ? extends Set<String>> resources) {
        this.lines = lines;
        this.row = row;
        this.resources = resources;
    }

    private static final Pattern DECLARATION = Pattern.compile(
            "\\b([A-Z]\\w*(?:<[^()=;]*>)?(?:\\[\\])?|(?:int|long|float|double|boolean|char|byte|short)(?:\\[\\])?)"
                    + "\\s+([a-z_]\\w*)\\s*(?=[=;,):])");

    private static final class Var {
        final String type, name;
        Var(String type, String name) { this.type = type; this.name = name; }
    }

    /** Declarations above the cursor, the nearest first; then fields declared further down. */
    private List<Var> variables() {
        List<Var> out = new ArrayList<>();
        for (int i = Math.min(row, lines.size() - 1); i >= 0; i--) read(lines.get(i), out);
        for (int i = row + 1; i < lines.size(); i++) {
            if (lines.get(i).trim().startsWith("private ")) read(lines.get(i), out);
        }
        return out;
    }

    private static void read(String line, List<Var> out) {
        Matcher m = DECLARATION.matcher(line);
        while (m.find()) out.add(new Var(m.group(1), m.group(2)));
    }

    private static boolean collection(String type) {
        return type.matches("(List|ArrayList|LinkedList|Set|HashSet|Collection|Iterable|Queue|Deque)(<.*>)?");
    }

    private static boolean isView(String type) {
        return type.matches("\\w*(View|Button|Text|Switch|CheckBox|Spinner|Bar|Layout|Toolbar|Recycler\\w*|Chip|Fab)");
    }

    void offer(String typed, Tokens t, BiConsumer<String, Double> out) {
        Matcher m;
        if ((m = match("for\\s*\\(\\s*int\\s+(\\w)(\\s*=\\s*0?;?\\s*(\\w\\s*<?\\s*)?)?", typed)) != null) {
            String i = m.group(1);
            for (Var v : variables()) {
                String size = v.type.endsWith("[]") ? v.name + ".length"
                        : collection(v.type) ? v.name + ".size()" : null;
                if (size == null) continue;
                finish(typed, "for (int " + i + " = 0; " + i + " < " + size + "; " + i + "++) {", 0.8, out);
                break;
            }
            finish(typed, "for (int " + i + " = 0; " + i + " < n; " + i + "++) {", 0.46, out);
        }
        if ((m = match("for\\s*\\(\\s*([A-Z]\\w*|int|long|char)\\s+(\\w+)\\s*(:\\s*)?", typed)) != null) {
            String element = m.group(1);
            for (Var v : variables()) {
                if (v.type.endsWith("<" + element + ">") && collection(v.type)
                        || v.type.equals(element + "[]")) {
                    finish(typed, "for (" + element + " " + m.group(2) + " : " + v.name + ") {", 0.85, out);
                    break;
                }
            }
        }
        if ((m = match("(?:(?:private|final|public)\\s+)*([A-Z]\\w*)\\s+(\\w+)\\s*=\\s*.*", typed)) != null
                && isView(m.group(1))) {
            String id = view_id(m.group(2), m.group(1));
            if (id != null) {
                String start = typed.substring(0, typed.indexOf('=') + 1);
                finish(typed, start + " findViewById(R.id." + id + ");", 0.93, out);
            }
        }
        if ((m = match("(\\w+)\\s*=\\s*.*", typed)) != null) {
            for (Var v : variables()) {
                if (!v.name.equals(m.group(1)) || !isView(v.type)) continue;
                String id = view_id(v.name, v.type);
                if (id != null) {
                    finish(typed, typed.substring(0, typed.indexOf('=') + 1) + " findViewById(R.id." + id + ");",
                            0.9, out);
                }
                break;
            }
        }
        if ((m = match("(.*\\bR\\.(\\w+)\\.)(\\w*)", typed)) != null && resources.get(m.group(2)) != null) {
            String wanted = m.group(3).isEmpty() ? context_name(typed) : m.group(3);
            String name = closest(resources.get(m.group(2)), wanted, 0.3);
            if (name != null && name.startsWith(m.group(3))) {
                String tail = typed.contains("findViewById") || typed.contains("setContentView") ? ");" : "";
                finish(typed, m.group(1) + name + tail, 0.7, out);
            }
        }
        if (match("setContentView\\s*\\(.*", typed) != null && resources.get("layout") != null) {
            String name = closest(resources.get("layout"), class_name(), 0.2);
            if (name != null) finish(typed, "setContentView(R.layout." + name + ");", 0.95, out);
        }
        if ((m = match("(.*?\\b(List|Map|Set|ArrayList|HashMap|HashSet)\\s*<.*>\\s+\\w+\\s*=)\\s*(n(e(w\\s*\\w*)?)?)?",
                typed)) != null) {
            String impl = m.group(2).equals("List") ? "ArrayList" : m.group(2).equals("Map") ? "HashMap"
                    : m.group(2).equals("Set") ? "HashSet" : m.group(2);
            finish(typed, m.group(1) + " new " + impl + "<>();", 0.95, out);
        }
        if ((m = match("(.*?\\b([A-Z]\\w*)\\s+\\w+\\s*=\\s*new)\\s*(\\w*)", typed)) != null
                && !m.group(2).matches("List|Map|Set|String|Object") && m.group(2).startsWith(m.group(3))) {
            finish(typed, m.group(1) + " " + m.group(2) + "();", 0.6, out);
        }
        if ((m = match("((\\w+)\\.setOnClickListener\\s*\\().*", typed)) != null) {
            String handler = handler(m.group(2));
            finish(typed, m.group(1) + (handler == null ? "v -> {" : "v -> " + handler + "());"),
                    handler == null ? 0.75 : 0.8, out);
        }
        if (match("\\}?\\s*catch\\s*\\(?\\s*", typed) != null) {
            finish(typed, typed.trim().endsWith("(") ? typed + "Exception e) {" : typed.trim() + " (Exception e) {",
                    0.6, out);
        }
        if ((m = match("this\\.(\\w+)\\s*=\\s*\\w*", typed)) != null) {
            finish(typed, "this." + m.group(1) + " = " + m.group(1) + ";", 0.8, out);
        }
        if ((m = match("(?:public|private|protected)?\\s*(?:static\\s+)?final\\s+String\\s+TAG\\s*=.*", typed)) != null) {
            finish(typed, typed.substring(0, typed.indexOf('=') + 1) + " \"" + class_name() + "\";", 0.95, out);
        }
        if (match("Toast\\.makeText\\s*\\(.*", typed) != null && typed.endsWith("(")) {
            finish(typed, typed + "this, \"\", Toast.LENGTH_SHORT).show();", 0.75, out);
        }
    }

    private static Matcher match(String regex, String typed) {
        Matcher m = Pattern.compile(regex).matcher(typed);
        return m.matches() ? m : null;
    }

    /** Offers a full line if what was typed agrees with it, however it was spaced. */
    private static void finish(String typed, String full, double score, BiConsumer<String, Double> out) {
        int i = 0, j = 0;
        while (i < typed.length()) {
            char a = typed.charAt(i);
            if (j < full.length() && a == full.charAt(j)) {
                i++;
                j++;
            } else if (a == ' ') {
                i++;
            } else if (j < full.length() && full.charAt(j) == ' ') {
                j++;
            } else {
                return;
            }
        }
        if (typed.endsWith(" ")) while (j < full.length() && full.charAt(j) == ' ') j++;
        out.accept(typed + full.substring(j), score);
    }

    private String class_name() {
        for (String line : lines) {
            Matcher m = Pattern.compile("\\bclass\\s+(\\w+)").matcher(line);
            if (m.find()) return m.group(1);
        }
        return "Main";
    }

    private String view_id(String variable, String type) {
        Set<String> ids = resources.get("id");
        if (ids == null) return null;
        String id = closest(ids, variable, 0.45);
        return id != null ? id : closest(ids, variable + type, 0.45);
    }

    /** The method a button named like this would call, if the file has one without parameters. */
    private String handler(String button) {
        List<String> words = words(button);
        words.removeIf(w -> w.matches("button|btn|view"));
        for (String word : words) {
            Pattern method = Pattern.compile("\\bvoid\\s+((?:on)?" + Pattern.quote(Renames.capital(word))
                    + "|" + Pattern.quote(word) + ")\\s*\\(\\s*\\)");
            for (String line : lines) {
                Matcher m = method.matcher(line);
                if (m.find()) return m.group(1);
            }
        }
        return null;
    }

    /** The name a resource would have after "x = ... R.id." */
    private String context_name(String typed) {
        Matcher m = Pattern.compile("(\\w+)\\s*=").matcher(typed);
        if (m.find()) return m.group(1);
        return typed.contains("layout") ? class_name() : "";
    }

    private static List<String> words(String name) {
        List<String> out = new ArrayList<>();
        for (String p : Tokens.parts(name)) {
            if (!p.equals("_")) out.add(p.toLowerCase(Locale.ROOT));
        }
        return out;
    }

    /** The candidate sharing the most words with the name, at least this much (0..1); btn counts as button. */
    static String closest(Set<String> all, String name, double least) {
        if (all.contains(name)) return name;
        List<String> want = short_words(name);
        if (want.isEmpty()) return null;
        String best = null;
        double top = 0;
        for (String candidate : all) {
            List<String> have = short_words(candidate);
            int shared = 0;
            for (String w : want) if (have.contains(w)) shared++;
            double score = 2.0 * shared / (want.size() + have.size());
            if (score > top) {
                top = score;
                best = candidate;
            }
        }
        return top >= least ? best : null;
    }

    private static List<String> short_words(String name) {
        List<String> out = words(name);
        for (int i = 0; i < out.size(); i++) {
            String w = out.get(i);
            out.set(i, w.equals("button") ? "btn" : w.equals("textview") || w.equals("text") ? "tv"
                    : w.equals("image") || w.equals("img") ? "iv" : w);
        }
        return out;
    }
}
