package codeformatter;

/**
 * Single entry point for the formatter. Pure Java, no dependencies, safe for Android.
 *
 * <pre>
 *   String pretty = CodeFormatter.format(text);                       // auto-detect Java / Kotlin / XML / JSON
 *   String java   = CodeFormatter.formatJava(javaText);
 *   String xml    = CodeFormatter.formatXml(xmlText);
 *   String json   = CodeFormatter.formatJson(jsonText);
 * </pre>
 *
 * All methods are thread-safe and never throw: if something unexpected happens
 * the original text is returned unchanged. Indentation is always 4 spaces.
 * Run it on a background thread for very large files.
 */
public final class CodeFormatter {

    public enum Language { AUTO, JAVA, KOTLIN, XML, JSON }

    private CodeFormatter() {
    }

    /** Formatted text plus where the caret (and optionally the selection end) ended up. */
    public static final class Result {
        public final String text;
        public final int cursor;
        public final int selectionEnd;

        Result(String text, int cursor, int selectionEnd) {
            this.text = text;
            this.cursor = cursor;
            this.selectionEnd = selectionEnd;
        }
    }

    /**
     * Formats and maps the caret position, so an editor (EditText) keeps the cursor on the same
     * code after formatting. The formatter only changes whitespace, so the position is found by
     * counting the non-whitespace characters before the caret.
     */
    public static Result formatWithCursor(String source, int cursor, Language language) {
        return formatWithSelection(source, cursor, cursor, language);
    }

    /** Same as {@link #formatWithCursor} for a selection [start, end]. */
    public static Result formatWithSelection(String source, int start, int end, Language language) {
        if (source == null) {
            return new Result("", 0, 0);
        }
        String text = format(source, language);
        int s = mapOffset(source, text, clamp(start, source.length()));
        int e = end == start ? s : mapOffset(source, text, clamp(end, source.length()));
        return new Result(text, s, e);
    }

    private static int clamp(int v, int max) {
        return Math.max(0, Math.min(v, max));
    }

    private static boolean ws(char c) {
        return Character.isWhitespace(c) || c == '\uFEFF' || c == '\u00A0';
    }

    private static int mapOffset(String src, String out, int pos) {
        if (src.equals(out)) {
            return pos;
        }
        int count = 0;
        for (int i = 0; i < pos; i++) {
            if (!ws(src.charAt(i))) {
                count++;
            }
        }
        boolean beforeCode = pos < src.length() && !ws(src.charAt(pos));
        // beforeCode: caret sits directly in front of a character -> stay in front of it
        int seen = 0;
        int target = beforeCode ? count + 1 : count;
        if (target == 0) {
            return 0;
        }
        for (int i = 0; i < out.length(); i++) {
            if (!ws(out.charAt(i))) {
                seen++;
                if (seen == target) {
                    return beforeCode ? i : i + 1;
                }
            }
        }
        return out.length();
    }

    public static String format(String source) {
        return format(source, Language.AUTO);
    }

    public static String format(String source, Language language) {
        if (source == null) {
            return "";
        }
        Language lang = language == null || language == Language.AUTO ? detect(source) : language;
        try {
            switch (lang) {
                case XML:
                    return new XmlFormatter().format(source);
                case KOTLIN:
                    return new KotlinFormatter().format(source);
                case JSON:
                    return new JsonFormatter().format(source);
                default:
                    return new JavaFormatter().format(source);
            }
        } catch (RuntimeException e) {
            return source;
        } catch (StackOverflowError e) {
            return source;
        }
    }

    public static String formatJava(String source) {
        return format(source, Language.JAVA);
    }

    public static String formatKotlin(String source) {
        return format(source, Language.KOTLIN);
    }

    public static String formatXml(String source) {
        return format(source, Language.XML);
    }

    public static String formatJson(String source) {
        return format(source, Language.JSON);
    }

    /**
     * XML if the text starts with a tag, comment or declaration; JSON if it starts with '{' or '[';
     * Kotlin if it contains typical Kotlin declarations (fun, val, var, data class, object ...)
     * and no typical Java ones; otherwise Java. When you know the language (file extension), pass
     * it explicitly instead.
     */
    public static Language detect(String source) {
        if (source == null) {
            return Language.JAVA;
        }
        int i = 0;
        int n = source.length();
        while (i < n && (Character.isWhitespace(source.charAt(i)) || source.charAt(i) == '\uFEFF')) {
            i++;
        }
        if (i + 1 < n && source.charAt(i) == '<') {
            char c = source.charAt(i + 1);
            if (c == '?' || c == '!' || c == '/' || Character.isLetter(c) || c == '_' || c == ':') {
                return Language.XML;
            }
        }
        if (i < n && (source.charAt(i) == '{' || source.charAt(i) == '[')) {
            return Language.JSON;
        }
        return looksLikeKotlin(source) ? Language.KOTLIN : Language.JAVA;
    }

    private static boolean looksLikeKotlin(String s) {
        int kotlin = 0;
        int java = 0;
        int n = s.length();
        int i = 0;
        while (i < n) {
            int e = s.indexOf('\n', i);
            if (e < 0) {
                e = n;
            }
            int a = i;
            while (a < e && (s.charAt(a) == ' ' || s.charAt(a) == '\t')) {
                a++;
            }
            if (startsWithWord(s, a, e, "fun") || startsWithWord(s, a, e, "val") || startsWithWord(s, a, e, "var")
                    || startsWithWord(s, a, e, "object") || startsWithWord(s, a, e, "data")
                    || startsWithWord(s, a, e, "sealed") || startsWithWord(s, a, e, "companion")
                    || startsWithWord(s, a, e, "override") || startsWithWord(s, a, e, "typealias")
                    || startsWithWord(s, a, e, "suspend") || startsWithWord(s, a, e, "when")
                    || startsWithWord(s, a, e, "lateinit") || startsWithWord(s, a, e, "internal")) {
                kotlin++;
            }
            if (startsWithWord(s, a, e, "public") || startsWithWord(s, a, e, "void")
                    || startsWithWord(s, a, e, "new") || startsWithWord(s, a, e, "throws")
                    || (e > a && s.charAt(e - 1) == ';' && !startsWithWord(s, a, e, "package")
                    && !startsWithWord(s, a, e, "import"))) {
                java++;
            }
            if (kotlin > 40 && java == 0) {
                break;
            }
            i = e + 1;
        }
        return kotlin > 0 && kotlin > java;
    }

    private static boolean startsWithWord(String s, int a, int e, String w) {
        int l = w.length();
        return a + l < e && s.startsWith(w, a) && (s.charAt(a + l) == ' ' || s.charAt(a + l) == '\t'
                || s.charAt(a + l) == '(' || s.charAt(a + l) == '{');
    }
}
