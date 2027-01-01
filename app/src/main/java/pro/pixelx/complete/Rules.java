package pro.pixelx.complete;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dynamic, pluggable rule engine for Java & Android code completion.
 * Evaluates registered rules based on typed text, nearby declarations, lifecycle context,
 * and project resources—works fully offline and in sync with the AI plugin.
 */
final class Rules {
    private interface Rule {
        void apply(Rules ctx, String typed, Tokens t, BiConsumer<String, Double> out);
    }

    private static final List<Rule> REGISTRY = new ArrayList<>();

    static {
        // --- Control flow & loops ---
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("for\\s*\\(\\s*int\\s+(\\w)(\\s*=\\s*0?;?\\s*(\\w\\s*<?\\s*)?)?", typed);
            if (m == null) return;
            String i = m.group(1);
            for (Var v : ctx.variables()) {
                String size = v.type.endsWith("[]") ? v.name + ".length"
                        : collection(v.type) ? v.name + ".size()" : null;
                if (size == null) continue;
                finish(typed, "for (int " + i + " = 0; " + i + " < " + size + "; " + i + "++) {", 0.82, out);
                break;
            }
            finish(typed, "for (int " + i + " = 0; " + i + " < n; " + i + "++) {", 0.46, out);
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("for\\s*\\(\\s*([A-Z]\\w*|int|long|char)\\s+(\\w+)\\s*(:\\s*)?", typed);
            if (m == null) return;
            String element = m.group(1);
            for (Var v : ctx.variables()) {
                if (v.type.endsWith("<" + element + ">") && collection(v.type)
                        || v.type.equals(element + "[]")) {
                    finish(typed, "for (" + element + " " + m.group(2) + " : " + v.name + ") {", 0.86, out);
                    break;
                }
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("if\\s*\\(\\s*(\\w+)\\s*==\\s*n?u?l?l?", typed);
            if (m != null) finish(typed, "if (" + m.group(1) + " == null) return;", 0.72, out);
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("if\\s*\\(\\s*(\\w+)\\s*!=\\s*n?u?l?l?", typed);
            if (m != null) finish(typed, "if (" + m.group(1) + " != null) {", 0.72, out);
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("if\\s*\\(\\s*(\\w+)\\.isE?m?p?t?y?", typed);
            if (m != null) finish(typed, "if (" + m.group(1) + ".isEmpty()) return;", 0.76, out);
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("if\\s*\\(\\s*v\\.getId\\(\\)\\s*==\\s*(R\\.id\\.)?(\\w*)", typed);
            if (m == null || ctx.resources.get("id") == null) return;
            String wanted = m.group(2) == null ? "" : m.group(2);
            String id = closest(ctx.resources.get("id"), wanted, 0.25);
            if (id != null && id.startsWith(wanted)) {
                finish(typed, "if (v.getId() == R.id." + id + ") {", 0.84, out);
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            if (match("try\\s*\\{?", typed) != null) finish(typed, "try {", 0.55, out);
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            if (match("\\}?\\s*catch\\s*\\(?\\s*", typed) != null) {
                finish(typed, typed.trim().endsWith("(") ? typed + "Exception e) {" : typed.trim() + " (Exception e) {",
                        0.68, out);
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            if (match("\\}?\\s*finally\\s*\\{?", typed) != null) finish(typed, typed.trim() + " {", 0.62, out);
        });

        // --- View binding & resources ---
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("(?:(?:private|final|public)\\s+)*([A-Z]\\w*)\\s+(\\w+)\\s*=\\s*.*", typed);
            if (m == null || !isView(m.group(1))) return;
            String id = ctx.view_id(m.group(2), m.group(1));
            if (id != null) {
                String start = typed.substring(0, typed.indexOf('=') + 1);
                finish(typed, start + " findViewById(R.id." + id + ");", 0.93, out);
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("(\\w+)\\s*=\\s*.*", typed);
            if (m == null) return;
            for (Var v : ctx.variables()) {
                if (!v.name.equals(m.group(1)) || !isView(v.type)) continue;
                String id = ctx.view_id(v.name, v.type);
                if (id != null) {
                    finish(typed, typed.substring(0, typed.indexOf('=') + 1) + " findViewById(R.id." + id + ");",
                            0.9, out);
                }
                break;
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("(.*\\bR\\.(\\w+)\\.)(\\w*)", typed);
            if (m == null || ctx.resources.get(m.group(2)) == null) return;
            String wanted = m.group(3).isEmpty() ? ctx.context_name(typed) : m.group(3);
            String name = closest(ctx.resources.get(m.group(2)), wanted, 0.3);
            if (name != null && name.startsWith(m.group(3))) {
                String tail = typed.contains("findViewById") || typed.contains("setContentView") ? ");" : "";
                finish(typed, m.group(1) + name + tail, 0.72, out);
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            if (match("setContentView\\s*\\(.*", typed) != null && ctx.resources.get("layout") != null) {
                String name = closest(ctx.resources.get("layout"), ctx.class_name(), 0.2);
                if (name != null) finish(typed, "setContentView(R.layout." + name + ");", 0.95, out);
            }
        });

        // --- View actions & helpers ---
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("((\\w+)\\.setOnClickListener\\s*\\().*", typed);
            if (m == null) return;
            String handler = ctx.handler(m.group(2));
            finish(typed, m.group(1) + (handler == null ? "v -> {" : "v -> " + handler + "());"),
                    handler == null ? 0.75 : 0.85, out);
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("(\\w+)\\.setV(i(s(i(b(i(l(i(t(y)?)?)?)?)?)?)?)?)?", typed);
            if (m != null && ctx.hasViewVar(m.group(1))) {
                finish(typed, m.group(1) + ".setVisibility(View.VISIBLE);", 0.78, out);
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("(\\w+)\\.setVisibility\\(\\s*View\\.G?O?N?E?", typed);
            if (m != null) finish(typed, m.group(1) + ".setVisibility(View.GONE);", 0.8, out);
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("(\\w+)\\.setVisibility\\(\\s*View\\.I?N?V?", typed);
            if (m != null) finish(typed, m.group(1) + ".setVisibility(View.INVISIBLE);", 0.78, out);
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("(?:String\\s+\\w+\\s*=\\s*)?(\\w+)\\.getT(e(x(t)?)?)?", typed);
            if (m != null && ctx.varOfType(m.group(1), "EditText|TextView")) {
                finish(typed, typed.substring(0, typed.indexOf(m.group(1))) + m.group(1) + ".getText().toString().trim();",
                        0.82, out);
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("(\\w+)\\.setT(e(x(t)?)?)?", typed);
            if (m != null && ctx.varOfType(m.group(1), "TextView|EditText|Button")) {
                finish(typed, m.group(1) + ".setText(\"\");", 0.7, out);
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("(\\w+)\\.setE(n(a(b(l(e(d)?)?)?)?)?)?", typed);
            if (m != null && ctx.hasViewVar(m.group(1))) {
                finish(typed, m.group(1) + ".setEnabled(true);", 0.7, out);
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("(\\w+)\\.isC(h(e(c(k(e(d)?)?)?)?)?)?", typed);
            if (m != null && ctx.varOfType(m.group(1), "CheckBox|Switch|ToggleButton|CompoundButton|RadioButton")) {
                finish(typed, m.group(1) + ".isChecked()", 0.74, out);
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("(\\w+)\\.setLayoutM(a(n(a(g(e(r)?)?)?)?)?)?", typed);
            if (m != null) finish(typed, m.group(1) + ".setLayoutManager(new LinearLayoutManager(this));", 0.86, out);
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("(\\w+)\\.notifyD(a(t(a(S(e(t(C(h(a(n(g(e(d)?)?)?)?)?)?)?)?)?)?)?)?)?", typed);
            if (m != null) finish(typed, m.group(1) + ".notifyDataSetChanged();", 0.88, out);
        });

        // --- Lifecycle super calls ---
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("super\\.on([A-Za-z]+)?\\s*\\(?.*", typed);
            if (m == null) return;
            String sig = ctx.enclosingMethodSignature();
            if (sig == null) return;
            Matcher sm = Pattern.compile("\\bvoid\\s+(on[A-Z]\\w*)\\s*\\(([^)]*)\\)").matcher(sig);
            if (sm.find()) {
                String method = sm.group(1);
                String args = paramNames(sm.group(2));
                finish(typed, "super." + method + "(" + args + ");", 0.94, out);
            }
        });

        // --- Android Dialogs, Toasts, Intents, Prefs, Threading, Logs ---
        REGISTRY.add((ctx, typed, t, out) -> {
            if (match("Toast\\.makeText\\s*\\(.*", typed) != null && typed.endsWith("(")) {
                finish(typed, typed + "this, \"\", Toast.LENGTH_SHORT).show();", 0.8, out);
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            if (match("new\\s+AlertDialog\\.Builder\\s*\\(?.*", typed) != null) {
                finish(typed, "new AlertDialog.Builder(this).setTitle(\"\").setMessage(\"\").setPositiveButton(\"OK\", null).show();",
                        0.82, out);
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            if (match("Intent\\s+(\\w+)\\s*=\\s*(n(e(w)?)?)?", typed) != null) {
                Matcher m = match("Intent\\s+(\\w+)\\s*=\\s*.*", typed);
                if (m != null) {
                    finish(typed, "Intent " + m.group(1) + " = new Intent(this, " + ctx.class_name() + ".class);",
                            0.74, out);
                }
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("startActivity\\s*\\(?.*", typed);
            if (m != null) {
                for (Var v : ctx.variables()) {
                    if (v.type.equals("Intent")) {
                        finish(typed, "startActivity(" + v.name + ");", 0.86, out);
                        return;
                    }
                }
                finish(typed, "startActivity(intent);", 0.65, out);
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("(\\w+)\\.putE(x(t(r(a)?)?)?)?", typed);
            if (m != null && ctx.varOfType(m.group(1), "Intent|Bundle")) {
                finish(typed, m.group(1) + ".putExtra(\"\", \"\");", 0.72, out);
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            if (match("SharedPreferences\\s+(\\w+)\\s*=.*", typed) != null) {
                Matcher m = match("SharedPreferences\\s+(\\w+)\\s*=.*", typed);
                if (m != null) {
                    finish(typed, "SharedPreferences " + m.group(1) + " = getSharedPreferences(\"prefs\", MODE_PRIVATE);",
                            0.84, out);
                }
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("(\\w+)\\.edit\\(\\)\\.putS?t?r?i?n?g?", typed);
            if (m != null) finish(typed, m.group(1) + ".edit().putString(\"\", \"\").apply();", 0.8, out);
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            if (match("runOnUiT(h(r(e(a(d)?)?)?)?)?\\(?.*", typed) != null) {
                finish(typed, "runOnUiThread(() -> {", 0.86, out);
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            if (match("new\\s+Handler\\s*\\(?.*", typed) != null) {
                finish(typed, "new Handler(Looper.getMainLooper()).post(() -> {", 0.84, out);
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            if (match("new\\s+Thread\\s*\\(?.*", typed) != null) {
                finish(typed, "new Thread(() -> {", 0.8, out);
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("Log\\.([deiwv])\\s*\\(?.*", typed);
            if (m != null) finish(typed, "Log." + m.group(1) + "(TAG, \"\");", 0.82, out);
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            if (match("(?:public|private|protected)?\\s*(?:static\\s+)?final\\s+String\\s+TAG\\s*=.*", typed) != null) {
                finish(typed, typed.substring(0, typed.indexOf('=') + 1) + " \"" + ctx.class_name() + "\";", 0.95, out);
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            if (match("System\\.out\\.p(r(i(n(t(l(n)?)?)?)?)?)?", typed) != null) {
                finish(typed, "System.out.println();", 0.82, out);
            }
        });

        // --- Collections, constructors, assignments, getters/setters ---
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("(.*?\\b(List|Map|Set|ArrayList|HashMap|HashSet)\\s*<.*>\\s+\\w+\\s*=)\\s*(n(e(w\\s*\\w*)?)?)?", typed);
            if (m == null) return;
            String impl = m.group(2).equals("List") ? "ArrayList" : m.group(2).equals("Map") ? "HashMap"
                    : m.group(2).equals("Set") ? "HashSet" : m.group(2);
            finish(typed, m.group(1) + " new " + impl + "<>();", 0.95, out);
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("(.*?\\b([A-Z]\\w*)\\s+\\w+\\s*=\\s*new)\\s*(\\w*)", typed);
            if (m != null && !m.group(2).matches("List|Map|Set|String|Object") && m.group(2).startsWith(m.group(3))) {
                finish(typed, m.group(1) + " " + m.group(2) + "();", 0.65, out);
            }
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("this\\.(\\w+)\\s*=\\s*\\w*", typed);
            if (m != null) finish(typed, "this." + m.group(1) + " = " + m.group(1) + ";", 0.82, out);
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("public\\s+([A-Z]\\w*|int|long|float|double|boolean)\\s+get([A-Z]\\w*)\\s*\\(?\\)?\\s*\\{?", typed);
            if (m == null) return;
            String field = Character.toLowerCase(m.group(2).charAt(0)) + m.group(2).substring(1);
            finish(typed, "public " + m.group(1) + " get" + m.group(2) + "() { return " + field + "; }", 0.78, out);
        });
        REGISTRY.add((ctx, typed, t, out) -> {
            Matcher m = match("public\\s+void\\s+set([A-Z]\\w*)\\s*\\(\\s*([A-Z]\\w*|int|long|float|double|boolean)\\s+(\\w+)\\s*\\)?\\s*\\{?", typed);
            if (m == null) return;
            String field = Character.toLowerCase(m.group(1).charAt(0)) + m.group(1).substring(1);
            finish(typed, "public void set" + m.group(1) + "(" + m.group(2) + " " + m.group(3) + ") { this." + field + " = " + m.group(3) + "; }", 0.78, out);
        });
    }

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

    private boolean hasViewVar(String name) {
        for (Var v : variables()) {
            if (v.name.equals(name) && isView(v.type)) return true;
        }
        return false;
    }

    private boolean varOfType(String name, String typeRegex) {
        for (Var v : variables()) {
            if (v.name.equals(name) && v.type.matches(typeRegex)) return true;
        }
        return false;
    }

    private String enclosingMethodSignature() {
        for (int i = row - 1; i >= Math.max(0, row - 6); i--) {
            String l = lines.get(i).trim();
            if (l.contains("(") && l.endsWith("{")) return l;
        }
        return null;
    }

    private static String paramNames(String params) {
        if (params == null || params.trim().isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String p : params.split(",")) {
            String[] parts = p.trim().split("\\s+");
            if (parts.length >= 2) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(parts[parts.length - 1]);
            }
        }
        return sb.toString();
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
        for (Rule r : REGISTRY) {
            r.apply(this, typed, t, out);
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
