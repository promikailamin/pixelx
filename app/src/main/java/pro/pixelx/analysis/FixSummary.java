package pro.pixelx.analysis;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Says in English what a fixed line changes, by comparing it with the broken one. Rules only: it
 * reads both lines and changes nothing. No Android imports.
 */
public final class FixSummary {
    private static final Pattern TOKEN = Pattern.compile(
            "\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|\\w+|->|::|==|!=|<=|>=|&&|\\|\\||\\+\\+|--|\\S");

    /** Added calls that have a meaning of their own. */
    private static final String[][] CONVERSIONS = {
            {"String.valueOf(", "Turns the value into text with String.valueOf."},
            {"Integer.parseInt(", "Reads the text as a whole number (int). The app will crash if it is not a number."},
            {"Long.parseLong(", "Reads the text as a large whole number (long). The app will crash if it is not a number."},
            {"Float.parseFloat(", "Reads the text as a decimal number (float). The app will crash if it is not a number."},
            {"Double.parseDouble(", "Reads the text as a decimal number (double). The app will crash if it is not a number."},
            {"Boolean.parseBoolean(", "Reads the text as true or false; anything but \"true\" counts as false."},
            {".toString()", "Turns the value into text with toString()."},
    };

    private FixSummary() {}

    /** @return the compiler's message in everyday words, or the message itself when unknown */
    public static String problem(String message) {
        for (String[] known : Phrases.PROBLEMS) {
            Matcher m = Pattern.compile(known[0]).matcher(message);
            if (!m.find()) continue;
            String out = known[1];
            for (int i = 1; i <= m.groupCount(); i++) out = out.replace("$" + i, m.group(i));
            return out;
        }
        return message;
    }

    /** @return what the newly added parts of the line are for, at most three sentences */
    public static List<String> explain(String broken, String fixed) {
        List<String> out = new ArrayList<>(), found = new ArrayList<>();
        for (String[] known : Phrases.ADDED) {
            String part = known[0];
            if (!has(fixed, part) || has(broken, part)) continue;
            // "super.onCreate(" says it all; "super." would only repeat it.
            boolean repeat = false;
            for (String other : found) repeat |= other.contains(part);
            if (repeat) continue;
            found.add(part);
            out.add(known[1]);
            if (out.size() == 3) break;
        }
        return out;
    }

    /** Whether the line has this code, not merely as the tail of a longer name. */
    private static boolean has(String line, String part) {
        for (int at = line.indexOf(part); at >= 0; at = line.indexOf(part, at + 1)) {
            if (at == 0 || !Character.isJavaIdentifierPart(part.charAt(0))
                    || !Character.isJavaIdentifierPart(line.charAt(at - 1))) return true;
        }
        return false;
    }

    /** @return one sentence for every change, most important first */
    public static List<String> of(String broken, String fixed) {
        List<String> out = new ArrayList<>();
        List<String> a = tokens(broken), b = tokens(fixed);

        for (String listener : new String[]{"setOnClickListener", "setOnLongClickListener"}) {
            if (broken.contains(listener + "(this)") && fixed.contains(listener + "(v ->")) {
                out.add("Replaces \"this\" in " + listener + " with an empty handler. The error goes away, "
                        + "but nothing happens on a tap until you write code inside { }.");
                return out;
            }
        }
        if (count(fixed, '"') == count(broken, '"') + 1 && count(broken, '"') % 2 == 1) {
            out.add("Adds the missing quotation mark.");
            return out;
        }
        for (String[] conversion : CONVERSIONS) {
            if (!broken.contains(conversion[0]) && fixed.contains(conversion[0])) {
                out.add(conversion[1]);
                return out;
            }
        }
        Matcher cast = Pattern.compile("\\((int|long|float)\\) \\(").matcher(fixed);
        if (cast.find() && !broken.contains(cast.group())) {
            out.add("Converts the number to " + cast.group(1) + ". Decimals or very large values can be cut off.");
            return out;
        }

        // The longest run of tokens both lines share; what lies between is what changed.
        int[][] same = new int[a.size() + 1][b.size() + 1];
        for (int i = a.size() - 1; i >= 0; i--)
            for (int j = b.size() - 1; j >= 0; j--)
                same[i][j] = a.get(i).equals(b.get(j)) ? same[i + 1][j + 1] + 1
                        : Math.max(same[i + 1][j], same[i][j + 1]);
        int i = 0, j = 0;
        while (i < a.size() || j < b.size()) {
            if (i < a.size() && j < b.size() && a.get(i).equals(b.get(j))) {
                i++;
                j++;
                continue;
            }
            List<String> removed = new ArrayList<>(), added = new ArrayList<>();
            while (i < a.size() || j < b.size()) {
                if (i < a.size() && j < b.size() && a.get(i).equals(b.get(j))) break;
                if (j >= b.size() || i < a.size() && same[i + 1][j] >= same[i][j + 1]) removed.add(a.get(i++));
                else added.add(b.get(j++));
            }
            out.add(describe(removed, added, j < b.size() ? b.get(j) : ""));
        }
        // The bracket that closes ".equals(" is part of that change, not another one.
        if (!broken.contains(".equals(") && fixed.contains(".equals(")) out.remove("Adds a missing closing bracket \")\".");
        if (out.isEmpty()) out.add("Only changes spacing.");
        if (out.size() > 4) {
            int more = out.size() - 3;
            out.subList(3, out.size()).clear();
            out.add("And " + more + " more small changes.");
        }
        return out;
    }

    private static String describe(List<String> removed, List<String> added, String next) {
        String old = join(removed), now = join(added);
        for (String[] swap : Phrases.SWAPS) {
            if (old.equals(swap[0]) && (now.equals(swap[1]) || swap[1].startsWith(".") && now.startsWith(swap[1])))
                return swap[2];
        }
        if (removed.isEmpty()) {
            switch (now) {
                case ";": return "Adds the missing semicolon.";
                case ")": return "Adds a missing closing bracket \")\".";
                case "(": return "Adds a missing opening bracket \"(\".";
                case "new": return "Adds \"new\" to create the " + (next.isEmpty() ? "" : next + " ") + "object.";
                default: return "Adds " + quote(now) + ".";
            }
        }
        if (added.isEmpty()) {
            return old.equals(")") ? "Removes an extra bracket \")\"." : "Removes " + quote(old) + ".";
        }
        if (removed.size() == 1 && added.size() == 1 && Character.isJavaIdentifierStart(old.charAt(0))
                && Character.isJavaIdentifierStart(now.charAt(0))) {
            boolean typo = QuickFix.distance(old.toLowerCase(), now.toLowerCase()) <= 2;
            return (typo ? "Corrects a misspelled name: " : "Uses a different name: ") + quote(old) + " becomes " + quote(now) + ".";
        }
        if (now.equals("\"" + old + "\"")) return "Puts " + quote(old) + " in quotes, which makes it text.";
        return "Changes " + quote(old) + " to " + quote(now) + ".";
    }

    private static String join(List<String> tokens) {
        StringBuilder out = new StringBuilder();
        String last = "";
        for (String t : tokens) {
            if (out.length() > 0 && word(last) && word(t)) out.append(' ');
            out.append(t);
            last = t;
        }
        return out.toString();
    }

    private static boolean word(String token) { return Character.isLetterOrDigit(token.charAt(token.length() - 1)); }

    private static String quote(String code) {
        return "\u201c" + (code.length() > 30 ? code.substring(0, 29) + "\u2026" : code) + "\u201d";
    }

    private static List<String> tokens(String line) {
        // A comment at the end of the line is not part of the change.
        List<String> out = new ArrayList<>();
        for (Matcher m = TOKEN.matcher(line); m.find(); ) {
            if (m.group().equals("/") && line.startsWith("//", m.start())) break;
            out.add(m.group());
        }
        return out;
    }

    private static int count(String text, char c) {
        int n = 0;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == c) n++;
        return n;
    }
}
