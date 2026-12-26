package codeformatter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Dependency-free Java source formatter (pure Java 8 syntax, no libraries).
 *
 * It re-lays out the code from its token stream, so the original whitespace
 * and line breaks (even completely broken or "overlapping" layout such as
 * everything on one line) do not matter. Indentation is always 4 spaces.
 *
 * It never adds or removes tokens, it only changes whitespace. It is tolerant:
 * unbalanced braces, unterminated strings or comments never throw.
 */
public final class JavaFormatter {

    public static final int INDENT_SIZE = 4;

    private boolean keepLineWraps = true;
    private int maxBlankLines = 1;
    private boolean blankLineAfterHeader = true;

    /**
     * true (default): exactly one blank line after the package line and after the last import,
     * even if the source had none. Imports among themselves stay together.
     */
    public JavaFormatter setBlankLineAfterHeader(boolean on) {
        this.blankLineAfterHeader = on;
        return this;
    }

    /** true: line breaks inside a statement are kept (continuation indent). false: joined. */
    public JavaFormatter setKeepLineWraps(boolean keep) {
        this.keepLineWraps = keep;
        return this;
    }

    /** Maximum number of consecutive blank lines kept from the source. */
    public JavaFormatter setMaxBlankLines(int max) {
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
        return new Engine(lex(src), keepLineWraps, maxBlankLines, blankLineAfterHeader).run();
    }

    // ------------------------------------------------------------------
    // Constants
    // ------------------------------------------------------------------

    private static Set<String> words(String... w) {
        return new HashSet<String>(Arrays.asList(w));
    }

    private static final Set<String> MODIFIERS = words("public", "protected", "private", "static",
            "final", "abstract", "synchronized", "native", "strictfp", "default", "transient",
            "volatile", "sealed", "non-sealed");
    private static final Set<String> SPACE_BEFORE_PAREN = words("if", "for", "while", "switch",
            "catch", "synchronized", "try", "return", "throw", "assert", "case", "do");
    private static final Set<String> CONTROL_PAREN = words("if", "for", "while", "switch",
            "catch", "synchronized", "try");
    private static final Set<String> OPERATOR_KEYWORDS = words("return", "throw", "case", "assert",
            "else", "do", "yield", "instanceof", "default");
    private static final Set<String> PRIMITIVES = words("int", "long", "short", "byte", "char",
            "float", "double", "boolean");
    private static final Set<String> NON_GENERIC_PREV = words("return", "case", "throw", "else",
            "assert", "do", "yield");
    private static final Set<String> NON_GENERIC_WORDS = words("instanceof", "return", "new", "if",
            "else", "for", "while", "do", "switch", "case", "break", "continue", "throw", "try",
            "catch", "finally", "true", "false", "null", "this", "import", "package", "assert");

    // ------------------------------------------------------------------
    // Tokens
    // ------------------------------------------------------------------

    private enum Type { LINE_COMMENT, BLOCK_COMMENT, STRING, CHAR, TEXT_BLOCK, NUMBER, WORD, OP }

    private static final class Tok {
        final Type type;
        final String text;
        final int newlines; // line breaks in the whitespace before this token
        final int col;      // column where the token started in the source

        int mate = -1;
        boolean genOpen, genClose, genExplicitCall, wild;
        boolean unary, postfix, castPrimitive, closesNew, annotParen;
        boolean labelColon, caseColon, arrayOpen, arrayClose;
        String closesControl;

        Tok(Type type, String text, int newlines, int col) {
            this.type = type;
            this.text = text;
            this.newlines = newlines;
            this.col = col;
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

    private static final String[] OPS3 = {">>>=", ">>>", "<<=", ">>=", "..."};
    private static final String[] OPS2 = {"->", "::", "++", "--", "&&", "||", "==", "!=", "<=",
            ">=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<", ">>"};

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isHex(char c) {
        return isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean identStart(char c) {
        return Character.isJavaIdentifierStart(c) || (c >= '\uD800' && c <= '\uDFFF');
    }

    private static boolean identPart(char c) {
        return Character.isJavaIdentifierPart(c) || (c >= '\uD800' && c <= '\uDFFF');
    }

    private static List<Tok> lex(String s) {
        int n = s.length();
        List<Tok> out = new ArrayList<Tok>(n / 5 + 16);
        int i = 0;
        int lineStart = 0;
        int nl = 0;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\n') {
                nl++;
                i++;
                lineStart = i;
                continue;
            }
            if (Character.isWhitespace(c) || c == '\u00A0') {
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
                int end = s.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                type = Type.BLOCK_COMMENT;
            } else if (c == '"') {
                if (s.startsWith("\"\"\"", i)) {
                    int j = i + 3;
                    while (j < n) {
                        char d = s.charAt(j);
                        if (d == '\\') {
                            j += 2;
                            continue;
                        }
                        if (d == '"' && s.startsWith("\"\"\"", j)) {
                            j += 3;
                            break;
                        }
                        j++;
                    }
                    i = Math.min(j, n);
                    type = Type.TEXT_BLOCK;
                } else {
                    i = scanQuoted(s, i, '"');
                    type = Type.STRING;
                }
            } else if (c == '\'') {
                i = scanQuoted(s, i, '\'');
                type = Type.CHAR;
            } else if (isDigit(c) || (c == '.' && i + 1 < n && isDigit(s.charAt(i + 1)))) {
                i = scanNumber(s, i);
                type = Type.NUMBER;
            } else if (identStart(c)) {
                int j = i + 1;
                while (j < n && identPart(s.charAt(j))) {
                    j++;
                }
                if (j - i == 3 && s.startsWith("non", i) && s.startsWith("-sealed", j)
                        && (j + 7 >= n || !identPart(s.charAt(j + 7)))) {
                    j += 7;
                }
                i = j;
                type = Type.WORD;
            } else {
                i = scanOperator(s, i);
                type = Type.OP;
            }
            String text = s.substring(start, i);
            out.add(new Tok(type, text, nl, col));
            nl = 0;
            int last = text.lastIndexOf('\n');
            if (last >= 0) {
                lineStart = start + last + 1;
            }
        }
        return out;
    }

    private static int scanQuoted(String s, int i, char q) {
        int n = s.length();
        int j = i + 1;
        while (j < n) {
            char d = s.charAt(j);
            if (d == '\\') {
                j += 2;
                continue;
            }
            if (d == q) {
                j++;
                break;
            }
            if (d == '\n') {
                break;
            }
            j++;
        }
        return Math.min(j, n);
    }

    private static int scanNumber(String s, int i) {
        int n = s.length();
        int j = i;
        char c0 = s.charAt(j);
        if (c0 == '0' && j + 1 < n && (s.charAt(j + 1) == 'x' || s.charAt(j + 1) == 'X')) {
            j += 2;
            while (j < n && (isHex(s.charAt(j)) || s.charAt(j) == '_' || s.charAt(j) == '.')) {
                j++;
            }
            if (j < n && (s.charAt(j) == 'p' || s.charAt(j) == 'P')) {
                j++;
                if (j < n && (s.charAt(j) == '+' || s.charAt(j) == '-')) {
                    j++;
                }
                while (j < n && (isDigit(s.charAt(j)) || s.charAt(j) == '_')) {
                    j++;
                }
            }
            if (j < n && (s.charAt(j) == 'l' || s.charAt(j) == 'L' || s.charAt(j) == 'f' || s.charAt(j) == 'F')) {
                j++;
            }
            return j;
        }
        if (c0 == '0' && j + 1 < n && (s.charAt(j + 1) == 'b' || s.charAt(j + 1) == 'B')) {
            j += 2;
            while (j < n && (s.charAt(j) == '0' || s.charAt(j) == '1' || s.charAt(j) == '_')) {
                j++;
            }
            if (j < n && (s.charAt(j) == 'l' || s.charAt(j) == 'L')) {
                j++;
            }
            return j;
        }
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
                while (j < n && (isDigit(s.charAt(j)) || s.charAt(j) == '_')) {
                    j++;
                }
            }
        }
        if (j < n && "fFdDlL".indexOf(s.charAt(j)) >= 0) {
            j++;
        }
        return j;
    }

    private static int scanOperator(String s, int i) {
        // characters that can never start a longer operator: skip the table lookups
        switch (s.charAt(i)) {
            case '{':
            case '}':
            case '(':
            case ')':
            case '[':
            case ']':
            case ';':
            case ',':
            case '@':
            case '~':
            case '?':
                return i + 1;
            default:
                break;
        }
        for (String op : OPS3) {
            if (s.startsWith(op, i)) {
                return i + op.length();
            }
        }
        for (String op : OPS2) {
            if (s.startsWith(op, i)) {
                return i + op.length();
            }
        }
        return i + 1;
    }

    // ------------------------------------------------------------------
    // Layout state classes
    // ------------------------------------------------------------------

    private enum BK { CLASS, ENUM, SWITCH, CONTROL, BLOCK, ARRAY }

    private static final class Ctx {
        static final int PAREN = 0, BRACKET = 1, BRACE = 2;
        final int kind;
        BK bk = BK.BLOCK;
        String ctrl;
        boolean newExpr, annot;
        boolean inlineArray, empty, controlBody, doBody, caseBody, enumConstants, noCont;

        Ctx(int kind) {
            this.kind = kind;
        }
    }

    /** A statement body without braces: "if (x) foo();" */
    private static final class Frame {
        static final int IF = 1, ELSE = 2, OTHER = 3;
        final int ctxSize;
        final int owner;

        Frame(int ctxSize, int owner) {
            this.ctxSize = ctxSize;
            this.owner = owner;
        }
    }

    // ------------------------------------------------------------------
    // Engine
    // ------------------------------------------------------------------

    private static final class Engine {
        private final List<Tok> toks;
        private final boolean keepWraps;
        private final int maxBlank;
        private final StringBuilder out;
        private final ArrayList<Ctx> ctx = new ArrayList<Ctx>();
        private final ArrayList<Frame> frames = new ArrayList<Frame>();
        private final ArrayList<String> indents = new ArrayList<String>();

        private int level;
        private int pendingBreak;
        private boolean atStmtStart = true;
        private boolean suppressBlank;
        private boolean joinNext;
        private boolean afterComment;
        private Tok prevSig;
        private boolean inCaseLabel;
        private int caseLabelCtxSize;
        private int caseTernary;
        private int pendingType; // 0 none, 1 class-like, 2 enum
        private int annBreakAt = -1;

        private final boolean sepHeader;
        private int stmtKind;   // 1 = package statement being read, 2 = import statement being read
        private int headerDone; // kind of the package/import statement that just ended (0 = none)

        Engine(List<Tok> toks, boolean keepWraps, int maxBlank, boolean sepHeader) {
            this.sepHeader = sepHeader;
            this.toks = toks;
            this.keepWraps = keepWraps;
            this.maxBlank = maxBlank;
            this.out = new StringBuilder(toks.size() * 6 + 64);
        }

        String run() {
            markGenerics();
            computeMatches();
            for (int i = 0; i < toks.size(); i++) {
                process(i);
                if (i == annBreakAt) {
                    pendingBreak = 1;
                    atStmtStart = true;
                    annBreakAt = -1;
                }
            }
            trimTrailingSpaces();
            int e = out.length();
            while (e > 0 && out.charAt(e - 1) == '\n') {
                e--;
            }
            out.setLength(e);
            if (out.length() > 0) {
                out.append('\n');
            }
            return out.toString();
        }

        // ---------------- pre passes ----------------

        private void computeMatches() {
            ArrayList<Integer> st = new ArrayList<Integer>();
            int[] open = new int[3]; // how many ( [ { are currently on the stack
            for (int i = 0; i < toks.size(); i++) {
                Tok t = toks.get(i);
                if (t.type != Type.OP || t.text.length() != 1) {
                    continue;
                }
                char c = t.text.charAt(0);
                int kind = c == '(' || c == ')' ? 0 : c == '[' || c == ']' ? 1 : c == '{' || c == '}' ? 2 : -1;
                if (kind < 0) {
                    continue;
                }
                if (c == '(' || c == '[' || c == '{') {
                    st.add(i);
                    open[kind]++;
                } else if (open[kind] > 0) { // an unmatched closer is ignored in O(1)
                    String want = c == ')' ? "(" : c == ']' ? "[" : "{";
                    for (int k = st.size() - 1; k >= 0; k--) {
                        int o = st.get(k);
                        if (toks.get(o).text.equals(want)) {
                            toks.get(o).mate = i;
                            t.mate = o;
                            while (st.size() > k) {
                                int r = st.remove(st.size() - 1);
                                char rc = toks.get(r).text.charAt(0);
                                open[rc == '(' ? 0 : rc == '[' ? 1 : 2]--;
                            }
                            break;
                        }
                    }
                }
            }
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
            int p = prevSigIdx(i);
            if (p < 0) {
                return;
            }
            Tok pt = toks.get(p);
            boolean ok = pt.is(".") || (pt.type == Type.WORD && !NON_GENERIC_PREV.contains(pt.text));
            if (!ok) {
                return;
            }
            int n = toks.size();
            int limit = Math.min(n, i + 200);
            int depth = 0;
            int end = -1;
            List<Integer> opens = new ArrayList<Integer>();
            List<Integer> closes = new ArrayList<Integer>();
            List<Integer> wilds = new ArrayList<Integer>();
            for (int j = i; j < limit; j++) {
                Tok t = toks.get(j);
                if (t.type == Type.OP) {
                    String s = t.text;
                    if (s.equals("<")) {
                        depth++;
                        opens.add(j);
                    } else if (s.equals(">")) {
                        depth--;
                        closes.add(j);
                    } else if (s.equals(">>")) {
                        depth -= 2;
                        closes.add(j);
                    } else if (s.equals(">>>")) {
                        depth -= 3;
                        closes.add(j);
                    } else if (s.equals("?")) {
                        Tok pr = toks.get(j - 1);
                        if (!(pr.is("<") || pr.is(","))) {
                            return;
                        }
                        wilds.add(j);
                    } else if (!(s.equals(",") || s.equals(".") || s.equals("&") || s.equals("[")
                            || s.equals("]") || s.equals("@"))) {
                        return;
                    }
                } else if (t.type == Type.WORD) {
                    if (NON_GENERIC_WORDS.contains(t.text)) {
                        return;
                    }
                } else {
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
            if (end < 0) {
                return;
            }
            int nx = nextSig(end);
            if (nx >= 0 && !okAfterGeneric(toks.get(nx))) {
                return;
            }
            for (int o : opens) {
                toks.get(o).genOpen = true;
            }
            for (int c : closes) {
                toks.get(c).genClose = true;
            }
            for (int w : wilds) {
                toks.get(w).wild = true;
            }
            toks.get(i).mate = end;
            toks.get(end).mate = i;
            toks.get(end).genExplicitCall = pt.is(".");
        }

        private boolean okAfterGeneric(Tok t) {
            if (t.type == Type.WORD) {
                return true;
            }
            if (t.type != Type.OP) {
                return false;
            }
            String s = t.text;
            return s.equals("(") || s.equals(")") || s.equals("[") || s.equals("]") || s.equals("{")
                    || s.equals("}") || s.equals(",") || s.equals(".") || s.equals("::")
                    || s.equals("...") || s.equals(";") || s.equals("&") || s.equals("@");
        }

        // ---------------- navigation helpers ----------------

        private int nextSig(int i) {
            for (int j = i + 1; j < toks.size(); j++) {
                if (!toks.get(j).isComment()) {
                    return j;
                }
            }
            return -1;
        }

        private int prevSigIdx(int i) {
            for (int j = i - 1; j >= 0; j--) {
                if (!toks.get(j).isComment()) {
                    return j;
                }
            }
            return -1;
        }

        private Ctx top() {
            return ctx.isEmpty() ? null : ctx.get(ctx.size() - 1);
        }

        private boolean topNoCont() {
            Ctx c = top();
            return c != null && c.noCont;
        }

        private void dec() {
            if (level > 0) {
                level--;
            }
        }

        // ---------------- dispatch ----------------

        private void process(int i) {
            Tok t = toks.get(i);
            if (t.isComment()) {
                comment(i, t);
                return;
            }
            switch (t.type) {
                case WORD:
                    word(i, t);
                    break;
                case OP:
                    op(i, t);
                    break;
                default:
                    write(t);
                    break;
            }
        }

        private void op(int i, Tok t) {
            String s = t.text;
            switch (s) {
                case "(":
                    openParen(i, t);
                    break;
                case ")":
                    closeParen(i, t);
                    break;
                case "[":
                    write(t);
                    ctx.add(new Ctx(Ctx.BRACKET));
                    break;
                case "]":
                    closeBracket(t);
                    break;
                case "{":
                    openBrace(i, t);
                    break;
                case "}":
                    closeBrace(i, t);
                    break;
                case ";":
                    semicolon(i, t);
                    break;
                case ":":
                    colon(i, t);
                    break;
                case "->":
                    if (inCaseLabel && ctx.size() == caseLabelCtxSize) {
                        inCaseLabel = false;
                    }
                    write(t);
                    break;
                case "@":
                    annotation(i, t);
                    break;
                case "+":
                case "-":
                    t.unary = !endsOperand(prevSig);
                    write(t);
                    break;
                case "++":
                case "--":
                    if (endsOperand(prevSig)) {
                        t.postfix = true;
                    } else {
                        t.unary = true;
                    }
                    write(t);
                    break;
                case "!":
                case "~":
                    t.unary = true;
                    write(t);
                    break;
                case "?":
                    if (!t.wild && inCaseLabel && ctx.size() == caseLabelCtxSize) {
                        caseTernary++;
                    }
                    write(t);
                    break;
                case ",": {
                    // enum constant with a body: "A { ... }, B { ... }" -> one constant per line
                    Ctx top = top();
                    boolean afterBody = prevSig != null && prevSig.is("}") && !prevSig.arrayClose;
                    write(t);
                    if (afterBody && top != null && top.kind == Ctx.BRACE && top.bk == BK.ENUM
                            && top.enumConstants) {
                        pendingBreak = 1;
                        atStmtStart = true;
                    }
                    break;
                }
                default:
                    write(t);
                    break;
            }
        }

        // ---------------- words ----------------

        private void word(int i, Tok t) {
            String w = t.text;
            Ctx top = top();
            if (atStmtStart && ctx.isEmpty() && (w.equals("package") || w.equals("import"))) {
                stmtKind = w.equals("package") ? 1 : 2;
            }
            if (top != null && top.kind == Ctx.BRACE && top.bk == BK.SWITCH
                    && (w.equals("case") || (w.equals("default") && isLabelDefault(i)))) {
                if (top.caseBody) {
                    dec();
                    top.caseBody = false;
                }
                pendingBreak = 1;
                atStmtStart = true;
                write(t);
                inCaseLabel = true;
                caseLabelCtxSize = ctx.size();
                caseTernary = 0;
                return;
            }
            if (atStmtStart && !inCaseLabel && (top == null || top.kind == Ctx.BRACE)
                    && !w.equals("default")) {
                int nx = nextSig(i);
                if (nx >= 0 && toks.get(nx).is(":")) {
                    toks.get(nx).labelColon = true;
                }
            }
            if ((w.equals("class") || w.equals("interface") || w.equals("enum") || w.equals("record"))
                    && isTypeDecl(i)) {
                pendingType = w.equals("enum") ? 2 : 1;
            }
            write(t);
            if (w.equals("else")) {
                int nx = nextSig(i);
                if (nx >= 0 && !toks.get(nx).is("{") && !toks.get(nx).isWord("if")) {
                    frames.add(new Frame(ctx.size(), Frame.ELSE));
                    level++;
                    pendingBreak = 1;
                    atStmtStart = true;
                }
            } else if (w.equals("do")) {
                int nx = nextSig(i);
                if (nx >= 0 && !toks.get(nx).is("{")) {
                    frames.add(new Frame(ctx.size(), Frame.OTHER));
                    level++;
                    pendingBreak = 1;
                    atStmtStart = true;
                }
            }
        }

        private boolean isLabelDefault(int i) {
            int a = nextSig(i);
            return a >= 0 && (toks.get(a).is(":") || toks.get(a).is("->"));
        }

        private boolean isTypeDecl(int i) {
            int p = prevSigIdx(i);
            if (p >= 0 && toks.get(p).is(".")) {
                return false;
            }
            if (toks.get(i).text.equals("record")) {
                int a = nextSig(i);
                if (a < 0 || toks.get(a).type != Type.WORD) {
                    return false;
                }
                int b = nextSig(a);
                return b >= 0 && (toks.get(b).is("(") || toks.get(b).is("<"));
            }
            return true;
        }

        // ---------------- annotations ----------------

        private void annotation(int i, Tok t) {
            int n = toks.size();
            if (i + 1 < n && toks.get(i + 1).type == Type.WORD && !toks.get(i + 1).text.equals("interface")) {
                int last = i + 1;
                while (last + 2 < n && toks.get(last + 1).is(".") && toks.get(last + 2).type == Type.WORD) {
                    last += 2;
                }
                int end = last;
                if (last + 1 < n && toks.get(last + 1).is("(") && toks.get(last + 1).mate > 0) {
                    toks.get(last + 1).annotParen = true;
                    end = toks.get(last + 1).mate;
                }
                Ctx top = top();
                boolean member = atStmtStart && (top == null || (top.kind == Ctx.BRACE
                        && (top.bk == BK.CLASS || (top.bk == BK.ENUM && !top.enumConstants))));
                if (member) {
                    annBreakAt = end;
                }
            }
            write(t);
        }

        // ---------------- parentheses / brackets ----------------

        private void openParen(int i, Tok t) {
            Ctx c = new Ctx(Ctx.PAREN);
            Tok p = prevSig;
            if (p != null && p.type == Type.WORD && CONTROL_PAREN.contains(p.text)) {
                c.ctrl = p.text;
            }
            c.newExpr = isNewParen(i);
            c.annot = t.annotParen;
            markPrimitiveCast(i, t);
            write(t);
            ctx.add(c);
        }

        private void markPrimitiveCast(int i, Tok t) {
            int m = t.mate;
            if (m < 0 || endsOperand(prevSig)) {
                return;
            }
            int j = i + 1;
            if (j >= m) {
                return;
            }
            Tok w = toks.get(j);
            if (w.type != Type.WORD || !PRIMITIVES.contains(w.text)) {
                return;
            }
            j++;
            while (j + 1 < m && toks.get(j).is("[") && toks.get(j + 1).is("]")) {
                j += 2;
            }
            if (j == m) {
                toks.get(m).castPrimitive = true;
            }
        }

        private boolean isNewParen(int i) {
            int j = prevSigIdx(i);
            if (j < 0) {
                return false;
            }
            Tok t = toks.get(j);
            if (t.genClose) {
                if (t.mate < 0) {
                    return false;
                }
                j = prevSigIdx(t.mate);
                if (j < 0) {
                    return false;
                }
                t = toks.get(j);
            }
            if (t.type != Type.WORD) {
                return false;
            }
            while (true) {
                int k = prevSigIdx(j);
                if (k >= 0 && toks.get(k).is(".")) {
                    int m = prevSigIdx(k);
                    if (m >= 0 && toks.get(m).type == Type.WORD) {
                        j = m;
                        continue;
                    }
                }
                break;
            }
            int k = prevSigIdx(j);
            return k >= 0 && toks.get(k).isWord("new");
        }

        private void closeParen(int i, Tok t) {
            Ctx c = null;
            for (int k = ctx.size() - 1; k >= 0; k--) {
                Ctx x = ctx.get(k);
                if (x.kind == Ctx.BRACE) {
                    break;
                }
                if (x.kind == Ctx.PAREN) {
                    c = x;
                    while (ctx.size() > k) {
                        ctx.remove(ctx.size() - 1);
                    }
                    break;
                }
            }
            if (c != null) {
                if (c.newExpr) {
                    t.closesNew = true;
                }
                if (c.ctrl != null) {
                    t.closesControl = c.ctrl;
                }
            }
            write(t);
            if (c != null && c.ctrl != null && (c.ctrl.equals("if") || c.ctrl.equals("for") || c.ctrl.equals("while"))) {
                int nx = nextSig(i);
                if (nx >= 0 && !toks.get(nx).is("{") && !toks.get(nx).is(";")) {
                    frames.add(new Frame(ctx.size(), c.ctrl.equals("if") ? Frame.IF : Frame.OTHER));
                    level++;
                    pendingBreak = 1;
                    atStmtStart = true;
                }
            }
        }

        private void closeBracket(Tok t) {
            for (int k = ctx.size() - 1; k >= 0; k--) {
                Ctx x = ctx.get(k);
                if (x.kind == Ctx.BRACE) {
                    break;
                }
                if (x.kind == Ctx.BRACKET) {
                    while (ctx.size() > k) {
                        ctx.remove(ctx.size() - 1);
                    }
                    break;
                }
            }
            write(t);
        }

        // ---------------- braces ----------------

        private boolean isMultilineArray(int i) {
            int m = toks.get(i).mate;
            if (m < 0) {
                return true;
            }
            for (int j = i + 1; j <= m; j++) {
                Tok t = toks.get(j);
                if (t.newlines > 0 || t.is(";") || t.type == Type.LINE_COMMENT) {
                    return true;
                }
            }
            return false;
        }

        private void openBrace(int i, Tok t) {
            Tok p = prevSig;
            Ctx top = top();
            boolean inParen = top != null && top.kind != Ctx.BRACE;
            boolean array = false;
            if (p != null) {
                if (p.is("=") || p.is("]") || p.isWord("default")) {
                    array = true;
                } else if ((p.is(",") || p.is("{") || p.is("(")) && top != null
                        && ((top.kind == Ctx.BRACE && top.bk == BK.ARRAY)
                        || (top.kind == Ctx.PAREN && top.annot))) {
                    array = true;
                }
            }
            Ctx c = new Ctx(Ctx.BRACE);
            if (array) {
                boolean multi = isMultilineArray(i);
                c.bk = BK.ARRAY;
                c.inlineArray = !multi;
                t.arrayOpen = !multi;
                write(t);
                ctx.add(c);
                if (multi) {
                    level++;
                    pendingBreak = 1;
                    suppressBlank = true;
                    c.noCont = true;
                    atStmtStart = true;
                }
                return;
            }
            BK bk;
            if (pendingType != 0 && !inParen) {
                bk = pendingType == 2 ? BK.ENUM : BK.CLASS;
                pendingType = 0;
            } else if (top != null && top.kind == Ctx.BRACE && top.bk == BK.ENUM && top.enumConstants) {
                bk = BK.CLASS;
            } else if (p != null && p.type == Type.WORD
                    && (p.text.equals("else") || p.text.equals("try") || p.text.equals("finally") || p.text.equals("do"))) {
                bk = BK.CONTROL;
                c.doBody = p.text.equals("do");
            } else if (p != null && p.is(")") && p.closesControl != null) {
                bk = p.closesControl.equals("switch") ? BK.SWITCH : BK.CONTROL;
            } else if (p != null && p.is(")") && p.closesNew) {
                bk = BK.CLASS;
            } else {
                bk = BK.BLOCK;
            }
            c.bk = bk;
            c.controlBody = bk == BK.CONTROL || bk == BK.SWITCH;
            int nx = i + 1;
            c.empty = nx < toks.size() && toks.get(nx).is("}");
            if (bk == BK.ENUM) {
                c.enumConstants = true;
                c.noCont = true;
            }
            write(t);
            ctx.add(c);
            level++;
            pendingBreak = c.empty ? 0 : 1;
            suppressBlank = true;
            atStmtStart = true;
        }

        private void closeBrace(int i, Tok t) {
            int idx = -1;
            for (int k = ctx.size() - 1; k >= 0; k--) {
                if (ctx.get(k).kind == Ctx.BRACE) {
                    idx = k;
                    break;
                }
            }
            if (idx < 0) {
                level = 0;
                pendingBreak = 1;
                suppressBlank = true;
                write(t);
                pendingBreak = 1;
                atStmtStart = true;
                return;
            }
            while (ctx.size() - 1 > idx) {
                ctx.remove(ctx.size() - 1);
            }
            Ctx c = ctx.get(idx);
            inCaseLabel = false;
            if (c.bk == BK.ARRAY && c.inlineArray) {
                ctx.remove(idx);
                t.arrayClose = true;
                write(t);
                return;
            }
            int sz = ctx.size();
            while (!frames.isEmpty() && frames.get(frames.size() - 1).ctxSize >= sz) {
                frames.remove(frames.size() - 1);
                dec();
            }
            if (c.caseBody) {
                dec();
            }
            ctx.remove(idx);
            dec();
            boolean emptyBody = c.empty && prevSig != null && prevSig.is("{");
            pendingBreak = emptyBody ? 0 : 1;
            suppressBlank = true;
            write(t);

            int nx = nextSig(i);
            Tok nt = nx < 0 ? null : toks.get(nx);
            boolean join = false;
            if (nt != null) {
                if (nt.type == Type.WORD && c.controlBody
                        && (nt.text.equals("else") || nt.text.equals("catch") || nt.text.equals("finally"))) {
                    join = true;
                } else if (nt.type == Type.WORD && c.doBody && nt.text.equals("while")) {
                    join = true;
                } else if (nt.type == Type.OP && (nt.text.equals(")") || nt.text.equals(",")
                        || nt.text.equals(";") || nt.text.equals(".") || nt.text.equals("]")
                        || nt.text.equals("::"))) {
                    join = true;
                }
            }
            if (join) {
                pendingBreak = 0;
                joinNext = true;
            } else {
                pendingBreak = 1;
                atStmtStart = true;
                if (c.controlBody) {
                    statementEnd(i);
                }
            }
        }

        /** Pops finished brace-less statement bodies (if/for/while/else/do without braces). */
        private void statementEnd(int i) {
            int sz = ctx.size();
            int nx = nextSig(i);
            boolean nextElse = nx >= 0 && toks.get(nx).isWord("else");
            while (!frames.isEmpty() && frames.get(frames.size() - 1).ctxSize == sz) {
                Frame f = frames.remove(frames.size() - 1);
                dec();
                if (f.owner == Frame.IF && nextElse) {
                    break;
                }
            }
        }

        private void semicolon(int i, Tok t) {
            Ctx top = top();
            if (top != null && top.kind != Ctx.BRACE) {
                write(t);
                return;
            }
            write(t);
            if (top == null && stmtKind != 0) {
                headerDone = stmtKind;
                stmtKind = 0;
            }
            if (top != null && top.bk == BK.ENUM && top.enumConstants) {
                top.enumConstants = false;
                top.noCont = false;
            }
            pendingType = 0;
            inCaseLabel = false;
            pendingBreak = 1;
            atStmtStart = true;
            statementEnd(i);
        }

        private void colon(int i, Tok t) {
            if (inCaseLabel && ctx.size() == caseLabelCtxSize) {
                if (caseTernary > 0) {
                    caseTernary--;
                    write(t);
                    return;
                }
                t.caseColon = true;
                write(t);
                inCaseLabel = false;
                Ctx top = top();
                int nx = nextSig(i);
                boolean blockNext = nx >= 0 && toks.get(nx).is("{");
                if (top != null && top.bk == BK.SWITCH && !blockNext) {
                    top.caseBody = true;
                    level++;
                }
                if (blockNext) {
                    pendingBreak = 0;
                } else {
                    pendingBreak = 1;
                    atStmtStart = true;
                }
                return;
            }
            write(t);
        }

        // ---------------- comments ----------------

        private void comment(int i, Tok t) {
            boolean trailing = t.newlines == 0 && i > 0 && out.length() > 0;
            int saved = pendingBreak;
            boolean savedStmt = atStmtStart;
            if (trailing) {
                pendingBreak = 0;
            } else if (out.length() > 0) {
                pendingBreak = 1;
            }
            boolean multi = t.type == Type.BLOCK_COMMENT
                    && (t.text.indexOf('\n') >= 0 || t.text.startsWith("/**"));
            int savedHeader = headerDone;
            int nxi = nextSig(i);
            boolean importFollows = savedHeader == 2 && nxi >= 0 && toks.get(nxi).isWord("import");
            if (importFollows) {
                headerDone = 0;
            }
            write(t);
            if (importFollows) {
                headerDone = savedHeader;
            }
            atStmtStart = savedStmt;
            if (t.type == Type.LINE_COMMENT) {
                pendingBreak = 1;
            } else {
                afterComment = true;
                if (trailing) {
                    pendingBreak = saved;
                } else if (multi) {
                    pendingBreak = 1;
                } else {
                    boolean nextOnNewLine = i + 1 < toks.size() && toks.get(i + 1).newlines > 0;
                    pendingBreak = nextOnNewLine ? 1 : 0;
                }
            }
        }

        // ---------------- output ----------------

        private void trimTrailingSpaces() {
            int e = out.length();
            while (e > 0 && (out.charAt(e - 1) == ' ' || out.charAt(e - 1) == '\t')) {
                e--;
            }
            out.setLength(e);
        }

        private String indentString(boolean closing) {
            int lvl = level;
            if (!closing && !atStmtStart && !topNoCont()) {
                lvl++;
            }
            while (indents.size() <= lvl) {
                StringBuilder sb = new StringBuilder();
                for (int k = 0; k < indents.size() * INDENT_SIZE; k++) {
                    sb.append(' ');
                }
                indents.add(sb.toString());
            }
            return indents.get(lvl);
        }

        private static String rtrim(String s) {
            int e = s.length();
            while (e > 0 && (s.charAt(e - 1) == ' ' || s.charAt(e - 1) == '\t')) {
                e--;
            }
            return s.substring(0, e);
        }

        private boolean canWrapBefore(Tok t) {
            if (!(keepWraps || topNoCont())) {
                return false;
            }
            if (t.isComment()) {
                return false;
            }
            if (t.type == Type.OP) {
                String s = t.text;
                if (s.equals(",") || s.equals(";") || s.equals(")") || s.equals("]")
                        || s.equals("{") || s.equals("}")) {
                    return false;
                }
                if (t.genOpen || t.genClose || t.postfix) {
                    return false;
                }
                if (s.equals(":") && (t.caseColon || t.labelColon)) {
                    return false;
                }
            }
            Tok p = prevSig;
            if (p == null) {
                return false;
            }
            if (p.type == Type.OP && (p.text.equals("@") || p.unary || p.genOpen || p.arrayOpen)) {
                return false;
            }
            return true;
        }

        private void write(Tok t) {
            boolean comment = t.isComment();
            boolean closing = t.type == Type.OP && t.text.equals("}") && !t.arrayClose;
            int breaks = pendingBreak;
            boolean wrapped = false;
            if (breaks == 0 && t.newlines > 0 && out.length() > 0 && !joinNext && canWrapBefore(t)) {
                breaks = 1;
                wrapped = true;
            }
            String text = t.text;
            if (t.type == Type.LINE_COMMENT) {
                text = rtrim(text);
            }
            String ind = null;
            if (breaks > 0 && out.length() > 0) {
                trimTrailingSpaces();
                out.append('\n');
                int blanks = 0;
                if (!wrapped && !suppressBlank && !closing && maxBlank > 0 && t.newlines >= 2) {
                    blanks = Math.min(maxBlank, t.newlines - 1);
                }
                if (headerDone != 0 && sepHeader && ctx.isEmpty()
                        && !(headerDone == 2 && t.type == Type.WORD && t.text.equals("import"))) {
                    blanks = Math.max(blanks, 1); // blank line after "package" and after the last "import"
                }
                headerDone = 0;
                for (int k = 0; k < blanks; k++) {
                    out.append('\n');
                }
                ind = indentString(closing);
                out.append(ind);
            } else if (out.length() > 0) {
                boolean sp;
                if (afterComment) {
                    sp = !(t.type == Type.OP && (t.text.equals(",") || t.text.equals(";")
                            || t.text.equals(")") || t.text.equals("]")));
                } else if (comment) {
                    sp = prevSig != null && !prevSig.is("(") && !prevSig.is("[");
                } else {
                    sp = needSpace(prevSig, t);
                }
                if (sp) {
                    out.append(' ');
                }
            }
            if (t.type == Type.BLOCK_COMMENT && text.indexOf('\n') >= 0) {
                if (ind == null) {
                    ind = indentString(false);
                }
                text = reindentBlock(t, ind);
            }
            out.append(text);
            pendingBreak = 0;
            suppressBlank = false;
            joinNext = false;
            afterComment = false;
            if (!comment) {
                prevSig = t;
                atStmtStart = false;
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

        private boolean endsOperand(Tok p) {
            if (p == null) {
                return false;
            }
            switch (p.type) {
                case NUMBER:
                case STRING:
                case CHAR:
                case TEXT_BLOCK:
                    return true;
                case WORD:
                    return !OPERATOR_KEYWORDS.contains(p.text);
                case OP: {
                    String s = p.text;
                    if (s.equals(")")) {
                        return !p.castPrimitive;
                    }
                    if (s.equals("]")) {
                        return true;
                    }
                    if (s.equals("++") || s.equals("--")) {
                        return p.postfix;
                    }
                    if (p.genClose) {
                        return true;
                    }
                    if (s.equals("}")) {
                        return p.arrayClose;
                    }
                    return false;
                }
                default:
                    return false;
            }
        }

        private boolean needSpace(Tok p, Tok c) {
            if (p == null) {
                return false;
            }
            boolean co = c.type == Type.OP;
            boolean po = p.type == Type.OP;
            String cs = c.text;
            String ps = p.text;
            if (co && (cs.equals(",") || cs.equals(";"))) {
                return false;
            }
            if (co && (cs.equals(".") || cs.equals("::") || cs.equals("..."))) {
                return false;
            }
            if (po && (ps.equals(".") || ps.equals("::"))) {
                return false;
            }
            if (po && (ps.equals("(") || ps.equals("["))) {
                return false;
            }
            if (co && (cs.equals(")") || cs.equals("]"))) {
                return false;
            }
            if (po && p.unary) {
                return false;
            }
            if (co && c.postfix) {
                return false;
            }
            if (po && ps.equals("@")) {
                return false;
            }
            if (po && p.genOpen) {
                return false;
            }
            if (co && c.genClose) {
                return false;
            }
            if (co && c.genOpen) {
                return p.type == Type.WORD && MODIFIERS.contains(ps);
            }
            if (po && p.genClose) {
                if (co && (cs.equals("(") || cs.equals("["))) {
                    return false;
                }
                if (c.type == Type.WORD) {
                    return !p.genExplicitCall;
                }
                return true;
            }
            if (po && p.arrayOpen) {
                return false;
            }
            if (co && c.arrayClose) {
                return false;
            }
            if (co && cs.equals("}") && po && ps.equals("{")) {
                return false;
            }
            if (co && cs.equals("(")) {
                if (p.type == Type.WORD) {
                    return SPACE_BEFORE_PAREN.contains(ps);
                }
                if (po && ps.equals("]")) {
                    return false;
                }
                return true;
            }
            if (co && cs.equals("[")) {
                return false;
            }
            if (po && ps.equals(",")) {
                return true;
            }
            if (co && cs.equals(":")) {
                return !(c.caseColon || c.labelColon);
            }
            return true;
        }
    }
}
