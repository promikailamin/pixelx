package codeformatter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Dependency-free Kotlin source formatter (pure Java 8 syntax, no libraries).
 *
 * Kotlin treats line breaks as statement separators, so unlike the Java formatter this
 * one never joins lines. It keeps the line breaks you wrote and only
 *  - re-indents every line (always 4 spaces),
 *  - normalizes spacing inside lines,
 *  - adds line breaks where that can never change the meaning:
 *    inside {} blocks of fun/class/if/else/for/while/when/try/... and after ';'.
 * Tolerant: broken code never throws. Only whitespace is ever changed.
 */
public final class KotlinFormatter {

    public static final int INDENT_SIZE = 4;

    private int maxBlankLines = 1;
    private boolean blankLineAfterHeader = true;

    /**
     * true (default): exactly one blank line after the package line and after the last import,
     * even if the source had none. Imports among themselves stay together.
     */
    public KotlinFormatter setBlankLineAfterHeader(boolean on) {
        this.blankLineAfterHeader = on;
        return this;
    }

    /** Maximum number of consecutive blank lines kept from the source. */
    public KotlinFormatter setMaxBlankLines(int max) {
        this.maxBlankLines = Math.max(0, max);
        return this;
    }

    public String format(String source) {
        if (source == null || source.length() == 0) {
            return "";
        }
        String src = source.replace("\r\n", "\n").replace('\r', '\n');
        if (src.length() > 0 && src.charAt(0) == '\uFEFF') {
            src = src.substring(1);
        }
        return new Engine(lex(src), maxBlankLines, blankLineAfterHeader).run();
    }

    private static Set<String> words(String... w) {
        return new HashSet<String>(Arrays.asList(w));
    }

    private static final Set<String> HEADER_KW = words("fun", "class", "interface", "object", "if",
            "else", "for", "while", "when", "try", "catch", "finally", "do", "init", "constructor",
            "get", "set");
    private static final Set<String> SPACE_BEFORE_PAREN = words("if", "for", "while", "when", "catch",
            "return", "throw", "in", "is", "as", "else", "by", "do", "try", "!in", "!is");
    private static final Set<String> OPERATOR_KW = words("return", "throw", "in", "is", "as", "else",
            "do", "try", "when", "if", "while", "for", "by", "!in", "!is", "where", "yield");
    private static final Set<String> NON_GENERIC_PREV = words("return", "throw", "in", "is", "as",
            "else", "if", "while", "when", "for", "!in", "!is");
    private static final Set<String> GEN_BAD_WORDS = words("return", "if", "else", "while", "for",
            "when", "true", "false", "null", "this", "super", "throw", "try", "val", "var", "fun",
            "class", "object", "import", "package");
    private static final Set<String> CONT_PREV = words("=", "+=", "-=", "*=", "/=", "%=", "&&", "||",
            "?:", ".", "?.", "+", "-", "*", "/", "%", "==", "!=", "===", "!==", "<=", ">=", "<", ">");
    private static final Set<String> CONT_START = words(".", "?.", "?:", "&&", "||");
    private static final Set<String> USE_SITE = words("file", "field", "get", "set", "param", "property",
            "receiver", "setparam", "delegate");

    // ------------------------------------------------------------------
    // Tokens
    // ------------------------------------------------------------------

    private enum Type { LINE_COMMENT, BLOCK_COMMENT, STRING, CHAR, NUMBER, WORD, ANNOT, OP }

    private static final class Tok {
        final Type type;
        final String text;
        final int newlines;
        final int col;
        final boolean wsBefore;

        int mate = -1;
        int openLevel = -1; // for a closing bracket: line level of its opening bracket
        boolean genOpen, genClose, unary, postfix, header, multi, closesControl, doBlock, split, splitGe;

        Tok(Type type, String text, int newlines, int col, boolean wsBefore) {
            this.type = type;
            this.text = text;
            this.newlines = newlines;
            this.col = col;
            this.wsBefore = wsBefore;
        }

        boolean is(String s) {
            return type == Type.OP && text.equals(s);
        }

        boolean isWord(String s) {
            return type == Type.WORD && text.equals(s);
        }

        boolean isComment() {
            return type == Type.LINE_COMMENT || type == Type.BLOCK_COMMENT;
        }
    }

    // ------------------------------------------------------------------
    // Lexer
    // ------------------------------------------------------------------

    private static final String[] OPS3 = {"===", "!==", "..<"};
    private static final String[] OPS2 = {"->", "::", "++", "--", "&&", "||", "==", "!=", "<=", ">=",
            "+=", "-=", "*=", "/=", "%=", "..", "?.", "?:", "!!"};

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean identStart(char c) {
        return Character.isLetter(c) || c == '_' || (c >= '\uD800' && c <= '\uDFFF');
    }

    private static boolean identPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || (c >= '\uD800' && c <= '\uDFFF');
    }

    private static List<Tok> lex(String s) {
        int n = s.length();
        List<Tok> out = new ArrayList<Tok>(n / 5 + 16);
        int i = 0;
        int lineStart = 0;
        int nl = 0;
        boolean ws = false;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\n') {
                nl++;
                ws = true;
                i++;
                lineStart = i;
                continue;
            }
            if (Character.isWhitespace(c) || c == '\u00A0') {
                ws = true;
                i++;
                continue;
            }
            int start = i;
            int col = start - lineStart;
            Type type;
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                while (i < n && s.charAt(i) != '\n') {
                    i++;
                }
                type = Type.LINE_COMMENT;
            } else if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                i = scanBlockComment(s, i);
                type = Type.BLOCK_COMMENT;
            } else if (c == '"') {
                i = s.startsWith("\"\"\"", i) ? scanRaw(s, i) : scanString(s, i);
                type = Type.STRING;
            } else if (c == '\'') {
                i = scanChar(s, i);
                type = Type.CHAR;
            } else if (isDigit(c) || (c == '.' && i + 1 < n && isDigit(s.charAt(i + 1)))) {
                i = scanNumber(s, i);
                type = Type.NUMBER;
            } else if (identStart(c) || c == '`') {
                i = scanWord(s, i);
                type = Type.WORD;
            } else if (c == '!' && (isKeywordAt(s, i + 1, "is") || isKeywordAt(s, i + 1, "in"))) {
                i += 3;
                type = Type.WORD;
            } else if (c == '@' && i + 1 < n && identStart(s.charAt(i + 1))) {
                i = scanAnnotation(s, i);
                type = Type.ANNOT;
            } else {
                i = scanOperator(s, i);
                type = Type.OP;
            }
            String text = s.substring(start, i);
            out.add(new Tok(type, text, nl, col, ws));
            nl = 0;
            ws = false;
            int last = text.lastIndexOf('\n');
            if (last >= 0) {
                lineStart = start + last + 1;
            }
        }
        return out;
    }

    private static boolean isKeywordAt(String s, int i, String kw) {
        return s.startsWith(kw, i) && (i + kw.length() >= s.length() || !identPart(s.charAt(i + kw.length())));
    }

    private static int scanBlockComment(String s, int i) {
        int n = s.length();
        int depth = 0;
        int j = i;
        while (j < n) {
            if (s.startsWith("/*", j)) {
                depth++;
                j += 2;
            } else if (s.startsWith("*/", j)) {
                depth--;
                j += 2;
                if (depth == 0) {
                    return j;
                }
            } else {
                j++;
            }
        }
        return n;
    }

    private static int scanRaw(String s, int i) {
        int n = s.length();
        int e = s.indexOf("\"\"\"", i + 3);
        if (e < 0) {
            return n;
        }
        int j = e + 3;
        while (j < n && s.charAt(j) == '"') {
            j++;
        }
        return j;
    }

    /** Normal string with "${...}" templates (nested strings and braces are handled). */
    private static int scanString(String s, int i) {
        int n = s.length();
        int j = i + 1;
        while (j < n) {
            char d = s.charAt(j);
            if (d == '\\') {
                j += 2;
                continue;
            }
            if (d == '"') {
                return j + 1;
            }
            if (d == '\n') {
                return j;
            }
            if (d == '$' && j + 1 < n && s.charAt(j + 1) == '{') {
                j = scanTemplate(s, j + 2);
                continue;
            }
            j++;
        }
        return n;
    }

    private static int scanTemplate(String s, int j) {
        int n = s.length();
        int depth = 1;
        while (j < n && depth > 0) {
            char d = s.charAt(j);
            if (d == '"') {
                j = s.startsWith("\"\"\"", j) ? scanRaw(s, j) : scanString(s, j);
                continue;
            }
            if (d == '\'') {
                j = scanChar(s, j);
                continue;
            }
            if (d == '{') {
                depth++;
            } else if (d == '}') {
                depth--;
            }
            j++;
        }
        return Math.min(j, n);
    }

    private static int scanChar(String s, int i) {
        int n = s.length();
        int j = i + 1;
        while (j < n) {
            char d = s.charAt(j);
            if (d == '\\') {
                j += 2;
                continue;
            }
            if (d == '\'') {
                return j + 1;
            }
            if (d == '\n') {
                return j;
            }
            j++;
        }
        return Math.min(j, n);
    }

    private static int scanNumber(String s, int i) {
        int n = s.length();
        int j = i;
        if (s.charAt(j) == '0' && j + 1 < n && "xXbB".indexOf(s.charAt(j + 1)) >= 0) {
            j += 2;
            while (j < n && (Character.digit(s.charAt(j), 16) >= 0 || s.charAt(j) == '_')) {
                j++;
            }
        } else {
            while (j < n && (isDigit(s.charAt(j)) || s.charAt(j) == '_')) {
                j++;
            }
            if (j + 1 < n && s.charAt(j) == '.' && isDigit(s.charAt(j + 1))) {
                j++;
                while (j < n && (isDigit(s.charAt(j)) || s.charAt(j) == '_')) {
                    j++;
                }
            }
            if (j < n && (s.charAt(j) == 'e' || s.charAt(j) == 'E')) {
                int k = j + 1;
                if (k < n && (s.charAt(k) == '+' || s.charAt(k) == '-')) {
                    k++;
                }
                if (k < n && isDigit(s.charAt(k))) {
                    j = k;
                    while (j < n && isDigit(s.charAt(j))) {
                        j++;
                    }
                }
            }
        }
        while (j < n && "uUlLfF".indexOf(s.charAt(j)) >= 0) {
            j++;
        }
        return j;
    }

    private static int scanIdent(String s, int i) {
        int n = s.length();
        if (s.charAt(i) == '`') {
            int e = s.indexOf('`', i + 1);
            int nl = s.indexOf('\n', i + 1);
            if (e >= 0 && (nl < 0 || e < nl)) {
                return e + 1;
            }
            return i + 1;
        }
        int j = i + 1;
        while (j < n && identPart(s.charAt(j))) {
            j++;
        }
        return j;
    }

    /** Identifier; also swallows a directly attached label: "loop@", "return@forEach", "this@Foo". */
    private static int scanWord(String s, int i) {
        int n = s.length();
        int j = scanIdent(s, i);
        if (j < n && s.charAt(j) == '@') {
            if (j + 1 < n && identStart(s.charAt(j + 1))) {
                j = scanIdent(s, j + 1);
            } else {
                j++;
            }
        }
        return j;
    }

    private static int scanAnnotation(String s, int i) {
        int n = s.length();
        int j = scanIdent(s, i + 1);
        String name = s.substring(i + 1, j);
        if (j < n && s.charAt(j) == ':' && USE_SITE.contains(name) && j + 1 < n && identStart(s.charAt(j + 1))) {
            j = scanIdent(s, j + 1);
        }
        while (j + 1 < n && s.charAt(j) == '.' && identStart(s.charAt(j + 1))) {
            j = scanIdent(s, j + 1);
        }
        return j;
    }

    private static int scanOperator(String s, int i) {
        for (String op : OPS3) {
            if (s.startsWith(op, i)) {
                return i + 3;
            }
        }
        for (String op : OPS2) {
            if (s.startsWith(op, i)) {
                return i + 2;
            }
        }
        return i + 1;
    }

    // ------------------------------------------------------------------
    // Engine
    // ------------------------------------------------------------------

    private static final class Br {
        final char c;
        final int lineLevel;
        final boolean header;
        boolean multi, doBlock;
        Br(char c, int lineLevel, boolean header) {
            this.c = c;
            this.lineLevel = lineLevel;
            this.header = header;
        }
        int anchor() {
            return lineLevel + 1;
        }
    }

    private static final class Engine {
        private final List<Tok> toks;
        private final int maxBlank;
        private final StringBuilder out;
        private final ArrayList<Br> st = new ArrayList<Br>();
        private final ArrayList<String> indents = new ArrayList<String>();

        private int curLevel;
        private boolean forcedBreak;
        private boolean joinNext;
        private boolean suppressBlank;
        private boolean afterComment;
        private boolean afterLineComment;
        private Tok prevSig;
        private boolean declHeader;
        private int declDepth;
        private int angle;

        private final boolean sepHeader;
        private int topKind; // first word of the last top-level line: 1 = package, 2 = import, 0 = other

        Engine(List<Tok> toks, int maxBlank, boolean sepHeader) {
            this.sepHeader = sepHeader;
            this.toks = toks;
            this.maxBlank = maxBlank;
            this.out = new StringBuilder(toks.size() * 6 + 64);
        }

        String run() {
            matches();
            markGenerics();
            markHeadersAndControl();
            markMultiAndSplit();
            for (int i = 0; i < toks.size(); i++) {
                Tok t = toks.get(i);
                if (t.isComment()) {
                    comment(i, t);
                } else {
                    token(i, t);
                }
            }
            int e = out.length();
            while (e > 0 && (out.charAt(e - 1) == '\n' || out.charAt(e - 1) == ' ')) {
                e--;
            }
            out.setLength(e);
            if (out.length() > 0) {
                out.append('\n');
            }
            return out.toString();
        }

        // ---------------- pre passes ----------------

        private void matches() {
            ArrayList<Integer> stack = new ArrayList<Integer>();
            for (int i = 0; i < toks.size(); i++) {
                Tok t = toks.get(i);
                if (t.type != Type.OP || t.text.length() != 1) {
                    continue;
                }
                char c = t.text.charAt(0);
                if (c == '(' || c == '[' || c == '{') {
                    stack.add(i);
                } else if (c == ')' || c == ']' || c == '}') {
                    char want = c == ')' ? '(' : c == ']' ? '[' : '{';
                    for (int k = stack.size() - 1; k >= 0; k--) {
                        int o = stack.get(k);
                        if (toks.get(o).text.charAt(0) == want) {
                            toks.get(o).mate = i;
                            t.mate = o;
                            while (stack.size() > k) {
                                stack.remove(stack.size() - 1);
                            }
                            break;
                        }
                    }
                }
            }
            // a "{...}" pair that spans several source lines
            for (int i = 0; i < toks.size(); i++) {
                Tok t = toks.get(i);
                if (t.is("{") && t.mate > i) {
                    for (int j = i + 1; j <= t.mate; j++) {
                        Tok x = toks.get(j);
                        if (x.newlines > 0 || x.text.indexOf('\n') >= 0) {
                            t.multi = true;
                            break;
                        }
                    }
                }
            }
        }

        private int prevIdx(int i) {
            for (int j = i - 1; j >= 0; j--) {
                if (!toks.get(j).isComment()) {
                    return j;
                }
            }
            return -1;
        }

        private int nextIdx(int i) {
            for (int j = i + 1; j < toks.size(); j++) {
                if (!toks.get(j).isComment()) {
                    return j;
                }
            }
            return -1;
        }

        private void markGenerics() {
            for (int i = 0; i < toks.size(); i++) {
                Tok t = toks.get(i);
                if (t.is("<") && !t.genOpen) {
                    tryGeneric(i);
                }
            }
        }

        private void tryGeneric(int i) {
            Tok t0 = toks.get(i);
            for (int j = i; j < Math.min(toks.size(), i + 200); j++) {
                toks.get(j).splitGe = false; // reset marks left by an earlier rejected scan
            }
            int p = prevIdx(i);
            if (p < 0) {
                return;
            }
            Tok pt = toks.get(p);
            boolean afterFunKw = pt.isWord("fun") || pt.isWord("val") || pt.isWord("var");
            boolean ok = pt.type == Type.WORD && !NON_GENERIC_PREV.contains(pt.text);
            if (!ok) {
                return;
            }
            // "a < b" with spaces on both sides is a comparison, "fun <T> f()" is not
            int nx0 = i + 1;
            boolean wsAfter = nx0 < toks.size() && toks.get(nx0).wsBefore;
            if (t0.wsBefore && wsAfter) {
                return;
            }
            if (afterFunKw && !wsAfter) {
                // fall through: "fun <T>"
            }
            int limit = Math.min(toks.size(), i + 200);
            int depth = 0;
            int paren = 0;
            int end = -1;
            List<Integer> opens = new ArrayList<Integer>();
            List<Integer> closes = new ArrayList<Integer>();
            for (int j = i; j < limit; j++) {
                Tok t = toks.get(j);
                if (t.isComment()) {
                    continue;
                }
                if (t.type == Type.OP) {
                    String s = t.text;
                    if (s.equals("<")) {
                        depth++;
                        opens.add(j);
                    } else if (s.equals(">")) {
                        depth--;
                        closes.add(j);
                    } else if (s.equals(">=") && depth == 1) {
                        depth--;
                        closes.add(j);
                        t.splitGe = true;
                    } else if (s.equals("(")) {
                        paren++;
                    } else if (s.equals(")")) {
                        paren--;
                        if (paren < 0) {
                            return;
                        }
                    } else if (!(s.equals(",") || s.equals(".") || s.equals("?") || s.equals("*")
                            || s.equals("->") || s.equals(":") || s.equals("&") || s.equals("[")
                            || s.equals("]") || s.equals("::"))) {
                        return;
                    }
                } else if (t.type == Type.WORD) {
                    if (GEN_BAD_WORDS.contains(t.text)) {
                        return;
                    }
                } else if (t.type != Type.ANNOT) {
                    return;
                }
                if (depth < 0) {
                    return;
                }
                if (depth == 0) {
                    end = j;
                    break;
                }
            }
            if (end < 0 || paren != 0) {
                clearSplit(closes);
                return;
            }
            int nx = nextIdx(end);
            if (!toks.get(end).splitGe && nx >= 0 && !okAfterGeneric(toks.get(nx))) {
                clearSplit(closes);
                return;
            }
            for (int o : opens) {
                toks.get(o).genOpen = true;
            }
            for (int c : closes) {
                toks.get(c).genClose = true;
            }
        }

        private void clearSplit(List<Integer> closes) {
            for (int c : closes) {
                toks.get(c).splitGe = false;
            }
        }

        private boolean okAfterGeneric(Tok t) {
            if (t.type == Type.WORD || t.type == Type.ANNOT) {
                return true;
            }
            if (t.type != Type.OP) {
                return false;
            }
            String s = t.text;
            return s.equals("(") || s.equals(")") || s.equals("[") || s.equals("]") || s.equals("{")
                    || s.equals("}") || s.equals(",") || s.equals(".") || s.equals("?.") || s.equals("::")
                    || s.equals("?") || s.equals("=") || s.equals(":") || s.equals(";") || s.equals(">")
                    || s.equals("!!") || s.equals("&");
        }

        private static final Set<String> STMT_CONT_OPS = words(".", "?.", "?:", ",", ":", "&&", "||", "->");

        private void markHeadersAndControl() {
            for (int i = 0; i < toks.size(); i++) {
                Tok t = toks.get(i);
                if (t.is("{")) {
                    t.header = isHeaderBrace(i);
                    int p = prevIdx(i);
                    if (p >= 0 && toks.get(p).isWord("do")) {
                        t.doBlock = true;
                    }
                } else if (t.is(")") && t.mate >= 0) {
                    int p = prevIdx(t.mate);
                    if (p >= 0 && toks.get(p).type == Type.WORD) {
                        String w = toks.get(p).text;
                        if (w.equals("if") || w.equals("for")) {
                            t.closesControl = true;
                        } else if (w.equals("while")) {
                            // "} while (x)" closing a do-block is not a control header
                            int q = prevIdx(p);
                            boolean doWhile = false;
                            if (q >= 0 && toks.get(q).is("}") && toks.get(q).mate >= 0) {
                                doWhile = toks.get(toks.get(q).mate).doBlock
                                        || (prevIdx(toks.get(q).mate) >= 0
                                        && toks.get(prevIdx(toks.get(q).mate)).isWord("do"));
                            }
                            t.closesControl = !doWhile;
                        }
                    }
                }
            }
        }

        private void markMultiAndSplit() {
            int n = toks.size();
            int[] nonEmptyHeaders = new int[n + 1]; // prefix counts
            for (int i = 0; i < n; i++) {
                Tok t = toks.get(i);
                boolean h = t.is("{") && t.header && i + 1 < n && !toks.get(i + 1).is("}");
                nonEmptyHeaders[i + 1] = nonEmptyHeaders[i] + (h ? 1 : 0);
            }
            for (int i = 0; i < n; i++) {
                Tok t = toks.get(i);
                if (!t.is("{") || t.mate <= i) {
                    continue;
                }
                if (!t.multi && !t.header && nonEmptyHeaders[t.mate] - nonEmptyHeaders[i + 1] > 0) {
                    t.multi = true;
                }
                t.split = !t.header && t.multi && t.mate > i + 1 && !arrowOnFirstLine(i);
            }
        }

        /** "{ x, y -> ..." : a lambda parameter list on the same line as the "{". */
        private boolean arrowOnFirstLine(int open) {
            int depth = 0;
            for (int j = open + 1; j < toks.size() && j < toks.get(open).mate; j++) {
                Tok x = toks.get(j);
                if (j > open + 1 && x.newlines > 0) {
                    return false;
                }
                if (x.is("(") || x.is("[") || x.is("{")) {
                    depth++;
                } else if (x.is(")") || x.is("]") || x.is("}")) {
                    depth--;
                } else if (depth == 0 && x.is("->")) {
                    return true;
                }
            }
            return false;
        }

        /** Is this "{" the body of fun/class/if/else/for/while/when/try/... (not a lambda)? */
        private boolean isHeaderBrace(int i) {
            int steps = 0;
            int k = i - 1;
            while (k >= 0 && steps < 80) {
                Tok x = toks.get(k);
                steps++;
                if (x.isComment()) {
                    k--;
                    continue;
                }
                if ((x.is(")") || x.is("]")) && x.mate >= 0 && x.mate < k) {
                    boolean startsLine = toks.get(x.mate).newlines > 0;
                    k = x.mate - 1;
                    if (startsLine) {
                        // the whole "(...)" begins a line: look at what precedes only if it continues
                        int pk = prevIdx(x.mate);
                        if (pk < 0 || !STMT_CONT_OPS.contains(toks.get(pk).text)) {
                            return false;
                        }
                    }
                    continue;
                }
                if (x.genClose && x.mate >= 0 && x.mate < k) {
                    k = x.mate - 1;
                    continue;
                }
                if (x.type == Type.OP) {
                    String s = x.text;
                    if (s.equals("}") || s.equals("{") || s.equals(";") || s.equals("=") || s.equals("->")
                            || s.equals("+=") || s.equals("-=")) {
                        return false;
                    }
                } else if (x.type == Type.WORD && HEADER_KW.contains(x.text)) {
                    return true;
                }
                if (x.newlines > 0 && !(x.type == Type.OP && STMT_CONT_OPS.contains(x.text))
                        && !x.isWord("where") && !x.isWord("by")) {
                    return false;
                }
                k--;
            }
            return false;
        }

        // ---------------- helpers ----------------

        private int matchIndex(char closer) {
            char want = closer == ')' ? '(' : closer == ']' ? '[' : '{';
            for (int k = st.size() - 1; k >= 0; k--) {
                if (st.get(k).c == want) {
                    return k;
                }
            }
            return -1;
        }

        private String indent(int level) {
            while (indents.size() <= level) {
                StringBuilder sb = new StringBuilder();
                for (int k = 0; k < indents.size() * INDENT_SIZE; k++) {
                    sb.append(' ');
                }
                indents.add(sb.toString());
            }
            return indents.get(level);
        }

        private int bodyBase() {
            return st.isEmpty() ? 0 : st.get(st.size() - 1).anchor();
        }

        /** Is the statement continued from the previous line (operator at the end/start, braceless body)? */
        private boolean cont(Tok t) {
            Tok p = prevSig;
            if (p == null) {
                return false;
            }
            if (t.type == Type.OP && CONT_START.contains(t.text)) {
                return true;
            }
            if (p.isWord("else")) {
                return true;
            }
            if (p.type == Type.OP) {
                if (p.is(")") && p.closesControl) {
                    return true;
                }
                if (p.splitGe) {
                    return true; // "List<Int>>=" was written as "> =": a real assignment operator
                }
                if (p.genOpen || p.genClose || p.unary || p.postfix) {
                    return false;
                }
                return CONT_PREV.contains(p.text);
            }
            return false;
        }

        private int lineLevel(Tok t, boolean closer) {
            if (closer) {
                int m = matchIndex(t.text.charAt(0));
                return m >= 0 ? st.get(m).lineLevel : 0;
            }
            return bodyBase() + (cont(t) ? 1 : 0);
        }

        private boolean endsOperand(Tok p) {
            if (p == null) {
                return false;
            }
            switch (p.type) {
                case NUMBER:
                case STRING:
                case CHAR:
                    return true;
                case WORD:
                    return !OPERATOR_KW.contains(p.text);
                case OP: {
                    String s = p.text;
                    if (s.equals(")") || s.equals("]") || s.equals("}") || s.equals("!!") || s.equals("?")) {
                        return true;
                    }
                    if (s.equals("++") || s.equals("--")) {
                        return p.postfix;
                    }
                    return p.genClose;
                }
                default:
                    return false;
            }
        }

        private boolean stmtLevelBrace() {
            Br top = st.isEmpty() ? null : st.get(st.size() - 1);
            return top == null || (top.c == '{' && (top.header || top.multi));
        }

        // ---------------- tokens ----------------

        private void token(int i, Tok t) {
            String s = t.type == Type.OP ? t.text : "";
            boolean closer = s.equals(")") || s.equals("]") || s.equals("}");
            if (s.equals("+") || s.equals("-") || s.equals("*")) {
                t.unary = !endsOperand(prevSig) || (t.newlines > 0 && !s.equals("*") && stmtLevelBrace());
            } else if (s.equals("!")) {
                t.unary = true;
            } else if (s.equals("++") || s.equals("--")) {
                if (endsOperand(prevSig) && t.newlines == 0) {
                    t.postfix = true;
                } else {
                    t.unary = true;
                }
            }

            boolean srcBreak = t.newlines > 0;
            boolean brk = forcedBreak || srcBreak;
            if (t.is("{") && t.header && prevSig != null && !forcedBreak) {
                brk = false; // pull the "{" of fun/class/if/... up to its header line
            }
            if (joinNext) {
                brk = false;
            }
            boolean blankBlock = false;
            if (s.equals("}") && t.mate >= 0 && (toks.get(t.mate).header || toks.get(t.mate).split)) {
                boolean empty = prevSig != null && prevSig.is("{") && !afterComment && !afterLineComment;
                brk = !empty;
                blankBlock = true;
            }
            if (afterLineComment) {
                brk = true;
            }

            if (brk && out.length() > 0) {
                trimTrailing();
                out.append('\n');
                int blanks = 0;
                if (srcBreak && !suppressBlank && !closer && !blankBlock && maxBlank > 0 && t.newlines >= 2) {
                    blanks = Math.min(maxBlank, t.newlines - 1);
                }
                if (sepHeader && st.isEmpty() && topKind != 0 && !(topKind == 2 && t.isWord("import"))) {
                    blanks = Math.max(blanks, 1); // blank line after "package" and after the last "import"
                }
                for (int k = 0; k < blanks; k++) {
                    out.append('\n');
                }
                if (st.isEmpty()) {
                    topKind = t.isWord("package") ? 1 : t.isWord("import") ? 2 : 0;
                }
                curLevel = lineLevel(t, closer);
                out.append(indent(curLevel));
            } else if (out.length() > 0) {
                boolean sp;
                if (afterComment) {
                    sp = !(t.type == Type.OP && (s.equals(",") || s.equals(";") || s.equals(")") || s.equals("]")));
                } else {
                    sp = needSpace(prevSig, t);
                }
                if (sp) {
                    out.append(' ');
                }
            } else {
                curLevel = 0;
                topKind = t.isWord("package") ? 1 : t.isWord("import") ? 2 : 0;
            }
            out.append(t.splitGe ? "> =" : t.text);

            boolean wasForced = forcedBreak;
            forcedBreak = false;
            joinNext = false;
            suppressBlank = false;
            afterComment = false;
            afterLineComment = false;

            if (t.type == Type.OP) {
                afterOp(i, t, s, closer);
            } else if (t.type == Type.WORD) {
                String w = t.text;
                boolean afterColons = prevSig != null && prevSig.is("::");
                if ((w.equals("class") && !afterColons) || w.equals("object") || w.equals("interface")
                        || w.equals("where")) {
                    declHeader = true;
                    declDepth = st.size();
                }
            }
            prevSig = t;
        }

        private void afterOp(int i, Tok t, String s, boolean closer) {
            if (t.genOpen) {
                angle++;
            } else if (t.genClose && angle > 0) {
                angle--;
            }
            if (s.equals("(") || s.equals("[")) {
                st.add(new Br(s.charAt(0), curLevel, false));
            } else if (s.equals("{")) {
                int ll = curLevel;
                // "foo(\n  a,\n  b) {": the body is indented relative to the line where the call started
                if (prevSig != null && prevSig.openLevel >= 0 && prevSig.openLevel < ll) {
                    ll = prevSig.openLevel;
                }
                Br b = new Br('{', ll, t.header);
                b.multi = t.multi;
                b.doBlock = t.doBlock;
                st.add(b);
                if (declHeader && st.size() - 1 == declDepth) {
                    declHeader = false;
                }
                suppressBlank = true;
                if (t.header || t.split) {
                    int nx = nextIdx(i);
                    forcedBreak = !(nx >= 0 && toks.get(nx).is("}"));
                }
            } else if (closer) {
                int m = matchIndex(s.charAt(0));
                Br br = m >= 0 ? st.get(m) : null;
                if (br != null) {
                    t.openLevel = br.lineLevel;
                }
                if (m >= 0) {
                    while (st.size() > m) {
                        st.remove(st.size() - 1);
                    }
                }
                if (s.equals("}") && br != null && br.header) {
                    afterHeaderClose(i, br);
                }
            } else if (s.equals(";")) {
                if (st.size() <= declDepth) {
                    declHeader = false;
                }
                if (stmtLevelBrace()) {
                    int nx = nextIdx(i);
                    if (nx >= 0 && !toks.get(nx).is("}")) {
                        forcedBreak = true;
                    }
                }
            } else if (s.equals("=")) {
                if (declHeader && st.size() == declDepth) {
                    declHeader = false;
                }
            }
        }

        private void afterHeaderClose(int i, Br br) {
            int nx = nextIdx(i);
            if (nx < 0) {
                return;
            }
            Tok nt = toks.get(nx);
            boolean join = false;
            boolean inline = false;
            if (nt.type == Type.WORD) {
                join = nt.text.equals("else") || nt.text.equals("catch") || nt.text.equals("finally")
                        || (nt.text.equals("while") && br.doBlock);
            } else if (nt.type == Type.OP) {
                String x = nt.text;
                inline = x.equals(")") || x.equals(",") || x.equals(".") || x.equals("?.") || x.equals("]")
                        || x.equals("?:") || x.equals("!!") || x.equals("}");
            }
            if (join) {
                joinNext = true;
            } else if (!inline) {
                forcedBreak = true;
            }
        }

        private void trimTrailing() {
            int e = out.length();
            while (e > 0 && (out.charAt(e - 1) == ' ' || out.charAt(e - 1) == '\t')) {
                e--;
            }
            out.setLength(e);
        }

        // ---------------- comments ----------------

        private static String rtrim(String s) {
            int e = s.length();
            while (e > 0 && (s.charAt(e - 1) == ' ' || s.charAt(e - 1) == '\t')) {
                e--;
            }
            return s.substring(0, e);
        }

        private void comment(int i, Tok t) {
            boolean trailing = t.newlines == 0 && out.length() > 0 && !afterLineComment;
            String ind = null;
            if (!trailing && out.length() > 0) {
                trimTrailing();
                out.append('\n');
                int blanks = 0;
                if (!suppressBlank && maxBlank > 0 && t.newlines >= 2) {
                    blanks = Math.min(maxBlank, t.newlines - 1);
                }
                int nxc = nextIdx(i);
                boolean importFollows = topKind == 2 && nxc >= 0 && toks.get(nxc).isWord("import");
                if (sepHeader && st.isEmpty() && topKind != 0 && !importFollows) {
                    blanks = Math.max(blanks, 1);
                }
                if (st.isEmpty() && !importFollows) {
                    topKind = 0;
                }
                for (int q = 0; q < blanks; q++) {
                    out.append('\n');
                }
                int nx = nextIdx(i);
                int level;
                if (nx < 0) {
                    level = bodyBase();
                } else {
                    Tok n = toks.get(nx);
                    boolean cl = n.type == Type.OP && (n.text.equals(")") || n.text.equals("]") || n.text.equals("}"));
                    level = cl ? bodyBase() : lineLevel(n, false);
                }
                curLevel = level;
                ind = indent(level);
                out.append(ind);
            } else if (out.length() > 0) {
                out.append(' ');
            }
            String text = t.text;
            if (t.type == Type.LINE_COMMENT) {
                text = rtrim(text);
            } else if (text.indexOf('\n') >= 0) {
                text = reindentBlock(t, ind == null ? indent(curLevel) : ind);
            }
            out.append(text);
            suppressBlank = false;
            if (t.type == Type.LINE_COMMENT) {
                afterLineComment = true;
                forcedBreak = true;
            } else {
                afterComment = true;
                if (!trailing && text.indexOf('\n') >= 0) {
                    forcedBreak = true;
                }
            }
        }

        private String reindentBlock(Tok t, String ind) {
            String[] lines = t.text.split("\n", -1);
            StringBuilder sb = new StringBuilder(rtrim(lines[0]));
            for (int k = 1; k < lines.length; k++) {
                String ln = rtrim(lines[k]);
                int lead = 0;
                while (lead < ln.length() && (ln.charAt(lead) == ' ' || ln.charAt(lead) == '\t')) {
                    lead++;
                }
                String body = ln.substring(lead);
                sb.append('\n');
                if (body.length() == 0) {
                    continue;
                }
                if (body.charAt(0) == '*') {
                    sb.append(ind).append(' ').append(body);
                } else {
                    sb.append(ind).append(ln.substring(Math.min(lead, t.col)));
                }
            }
            return sb.toString();
        }

        // ---------------- spacing ----------------

        private boolean colonSpaced() {
            return angle > 0 || (declHeader && st.size() == declDepth);
        }

        private boolean needSpace(Tok p, Tok c) {
            if (p == null) {
                return false;
            }
            boolean co = c.type == Type.OP;
            boolean po = p.type == Type.OP;
            String cs = c.text;
            String ps = p.text;
            if (co && (cs.equals(",") || cs.equals(";") || cs.equals(")") || cs.equals("]"))) {
                return false;
            }
            if (po && (ps.equals("(") || ps.equals("["))) {
                return false;
            }
            if (po && ps.equals("?") && co && (cs.equals(":") || cs.equals(".")) && c.wsBefore) {
                return true;
            }
            if (co && (cs.equals(".") || cs.equals("?.") || cs.equals("..") || cs.equals("..<") || cs.equals("!!"))) {
                return false;
            }
            if (po && (ps.equals(".") || ps.equals("?.") || ps.equals("..") || ps.equals("..<") || ps.equals("::"))) {
                return false;
            }
            if (co && cs.equals("::")) {
                return !endsOperand(p);
            }
            if (co && c.postfix) {
                return false;
            }
            if (po && p.unary) {
                return false;
            }
            if (po && ps.equals("?") && co && (cs.equals(":") || cs.equals(".")) && c.wsBefore) {
                return true; // never fuse "?" + ":" into "?:" when the source kept them apart
            }
            if (co && cs.equals(":")) {
                return colonSpaced();
            }
            if (po && ps.equals(":")) {
                return true;
            }
            if (po && p.genOpen) {
                return false;
            }
            if (co && c.genClose) {
                return false;
            }
            if (co && c.genOpen) {
                return p.isWord("fun") || p.isWord("val") || p.isWord("var");
            }
            if (po && p.genClose) {
                return !(co && (cs.equals("(") || cs.equals("[") || cs.equals("?") || cs.equals(">")));
            }
            if (p.type == Type.ANNOT) {
                return !(co && (cs.equals("(") || cs.equals("[")));
            }
            if (co && cs.equals("(")) {
                if (p.type == Type.WORD) {
                    return SPACE_BEFORE_PAREN.contains(ps) || ps.equals("val") || ps.equals("var");
                }
                return !(po && (ps.equals(")") || ps.equals("]") || ps.equals("?") || ps.equals("!!")));
            }
            if (co && cs.equals("[")) {
                return !(p.type == Type.WORD || p.type == Type.STRING
                        || (po && (ps.equals(")") || ps.equals("]") || ps.equals("!!"))));
            }
            if (co && cs.equals("?")) {
                return false;
            }
            if (po && ps.equals("?")) {
                return true;
            }
            if (co && cs.equals("}")) {
                return !(po && ps.equals("{"));
            }
            return true;
        }
    }
}
