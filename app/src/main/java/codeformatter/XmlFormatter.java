package codeformatter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Dependency-free XML formatter (pure Java 8 syntax, no javax.xml, no libraries).
 *
 * Works on the raw text with its own tolerant parser, so it also formats broken
 * or badly laid out XML (everything on one line, missing end tags, stray text...).
 * Indentation is always 4 spaces.
 *
 * Rules:
 *  - one element / comment / processing instruction per line
 *  - attributes: kept on one line when they fit, otherwise one per line
 *    (Android Studio style); attribute values are never changed
 *  - text-only elements stay inline: &lt;string name="a"&gt;Hello&lt;/string&gt;
 *  - mixed content (text + child elements) and xml:space="preserve" are kept verbatim
 *    so the meaning of the document never changes
 */
public final class XmlFormatter {

    public enum AttributeLayout {
        /** One line if it fits in the max width, otherwise one attribute per line. */
        AUTO,
        /** Every element with more than one attribute gets one attribute per line. */
        ONE_PER_LINE,
        /** Never break attributes. */
        SAME_LINE
    }

    public static final int INDENT_SIZE = 4;

    private AttributeLayout attributeLayout = AttributeLayout.AUTO;
    private int maxLineWidth = 100;
    private boolean spaceBeforeSelfClose = true;

    public XmlFormatter setAttributeLayout(AttributeLayout layout) {
        this.attributeLayout = layout == null ? AttributeLayout.AUTO : layout;
        return this;
    }

    public XmlFormatter setMaxLineWidth(int width) {
        this.maxLineWidth = Math.max(20, width);
        return this;
    }

    /** true: &lt;a /&gt;  false: &lt;a/&gt; */
    public XmlFormatter setSpaceBeforeSelfClose(boolean space) {
        this.spaceBeforeSelfClose = space;
        return this;
    }

    public String format(String xml) {
        if (xml == null || xml.length() == 0) {
            return "";
        }
        String src = xml.replace("\r\n", "\n").replace('\r', '\n');
        if (src.length() > 0 && src.charAt(0) == '\uFEFF') {
            src = src.substring(1);
        }
        Node root = new Parser(src).parse();
        return new Printer(src, attributeLayout, maxLineWidth, spaceBeforeSelfClose).print(root);
    }

    // ------------------------------------------------------------------
    // Model
    // ------------------------------------------------------------------

    private static final class Node {
        static final int ROOT = 0, ELEMENT = 1, TEXT = 2, COMMENT = 3, PI = 4, CDATA = 5,
                DOCTYPE = 6, STRAY_END = 7;
        final int type;
        String name = "";
        // leaf nodes (text, comment, ...) remember their range; the string is cut lazily
        int start;
        int end;
        private String cached;
        List<String[]> attrs = Collections.emptyList();
        List<Node> children = Collections.emptyList();
        boolean selfClosing;
        boolean hasEnd;
        boolean cutOff;
        int innerStart;
        int innerEnd;
        int col;

        Node(int type) {
            this.type = type;
        }

        String raw(String src) {
            if (cached == null) {
                cached = src.substring(start, end);
            }
            return cached;
        }

        void addChild(Node c) {
            if (children.isEmpty()) {
                children = new ArrayList<Node>(4);
            }
            children.add(c);
        }

        void addAttr(String[] a) {
            if (attrs.isEmpty()) {
                attrs = new ArrayList<String[]>(4);
            }
            attrs.add(a);
        }
    }

    // ------------------------------------------------------------------
    // Parser
    // ------------------------------------------------------------------

    private static final class Parser {
        private final String src;
        private final int n;
        private final ArrayList<Node> stack = new ArrayList<Node>();

        Parser(String src) {
            this.src = src;
            this.n = src.length();
        }

        Node parse() {
            Node root = new Node(Node.ROOT);
            stack.add(root);
            int pos = 0;
            while (pos < n) {
                if (src.charAt(pos) == '<') {
                    int next = parseMarkup(pos);
                    if (next > pos) {
                        pos = next;
                        continue;
                    }
                }
                int e = pos + 1;
                while (e < n && !(src.charAt(e) == '<' && startsMarkup(e))) {
                    e++;
                }
                addText(pos, e);
                pos = e;
            }
            while (stack.size() > 1) {
                Node x = stack.remove(stack.size() - 1);
                x.innerEnd = n;
                x.hasEnd = false;
            }
            return root;
        }

        private boolean startsMarkup(int e) {
            if (e + 1 >= n) {
                return false;
            }
            char c = src.charAt(e + 1);
            return c == '/' || c == '!' || c == '?' || isNameStart(c);
        }

        private static boolean isNameStart(char c) {
            return Character.isLetter(c) || c == '_' || c == ':';
        }

        private static boolean isNameChar(char c) {
            return Character.isLetterOrDigit(c) || c == '_' || c == ':' || c == '-' || c == '.';
        }

        private static boolean isWs(char c) {
            return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f';
        }

        // Positions are requested in increasing order, so the line start is tracked
        // incrementally (amortized O(1) instead of scanning back on every node).
        private int scanPos;
        private int lineStartPos;

        private int columnOf(int pos) {
            if (pos < scanPos) {
                return pos - (src.lastIndexOf('\n', pos - 1) + 1);
            }
            while (scanPos < pos) {
                if (src.charAt(scanPos) == '\n') {
                    lineStartPos = scanPos + 1;
                }
                scanPos++;
            }
            return pos - lineStartPos;
        }

        private Node top() {
            return stack.get(stack.size() - 1);
        }

        private void addLeaf(int type, int start, int end) {
            Node nd = new Node(type);
            nd.start = start;
            nd.end = end;
            nd.col = type == Node.COMMENT ? columnOf(start) : 0;
            top().addChild(nd);
        }

        private void addText(int start, int end) {
            Node top = top();
            int size = top.children.size();
            if (size > 0) {
                Node last = top.children.get(size - 1);
                if (last.type == Node.TEXT && last.end == start) {
                    last.end = end; // text pieces are contiguous: just extend the range
                    return;
                }
            }
            addLeaf(Node.TEXT, start, end);
        }

        /** Returns the end index of the markup starting at pos, or pos if it is not markup. */
        private int parseMarkup(int pos) {
            if (src.startsWith("<!--", pos)) {
                int e = src.indexOf("-->", pos + 4);
                int end = e < 0 ? n : e + 3;
                addLeaf(Node.COMMENT, pos, end);
                return end;
            }
            if (src.startsWith("<![CDATA[", pos)) {
                int e = src.indexOf("]]>", pos + 9);
                int end = e < 0 ? n : e + 3;
                addLeaf(Node.CDATA, pos, end);
                return end;
            }
            if (src.startsWith("<?", pos)) {
                int e = src.indexOf("?>", pos + 2);
                int end = e < 0 ? n : e + 2;
                addLeaf(Node.PI, pos, end);
                return end;
            }
            if (src.startsWith("<!", pos)) {
                int end = scanDeclaration(pos);
                addLeaf(Node.DOCTYPE, pos, end);
                return end;
            }
            if (src.startsWith("</", pos)) {
                int e = src.indexOf('>', pos + 2);
                int end = e < 0 ? n : e + 1;
                String name = src.substring(pos + 2, e < 0 ? n : e).trim();
                closeElement(name, pos, end);
                return end;
            }
            if (pos + 1 < n && isNameStart(src.charAt(pos + 1))) {
                return parseStartTag(pos);
            }
            return pos;
        }

        private int scanDeclaration(int pos) {
            int depth = 0;
            int j = pos + 2;
            while (j < n) {
                char c = src.charAt(j);
                if (c == '"' || c == '\'') {
                    int e = src.indexOf(c, j + 1);
                    j = e < 0 ? n : e + 1;
                    continue;
                }
                if (c == '[') {
                    depth++;
                } else if (c == ']') {
                    depth--;
                } else if (c == '>' && depth <= 0) {
                    return j + 1;
                }
                j++;
            }
            return n;
        }

        private void closeElement(String name, int tagStart, int tagEnd) {
            for (int k = stack.size() - 1; k >= 1; k--) {
                if (stack.get(k).name.equals(name)) {
                    while (stack.size() > k + 1) {
                        Node x = stack.remove(stack.size() - 1);
                        x.innerEnd = tagStart;
                        x.hasEnd = false;
                    }
                    Node x = stack.remove(stack.size() - 1);
                    x.innerEnd = tagStart;
                    x.hasEnd = true;
                    return;
                }
            }
            addLeaf(Node.STRAY_END, tagStart, tagEnd);
        }

        private int parseStartTag(int pos) {
            int p = pos + 1;
            int s = p;
            while (p < n && isNameChar(src.charAt(p))) {
                p++;
            }
            Node el = new Node(Node.ELEMENT);
            el.name = src.substring(s, p);
            while (true) {
                while (p < n && isWs(src.charAt(p))) {
                    p++;
                }
                if (p >= n) {
                    el.cutOff = true; // file ended inside the start tag
                    break;
                }
                char c = src.charAt(p);
                if (c == '>') {
                    p++;
                    break;
                }
                if (c == '/' && p + 1 < n && src.charAt(p + 1) == '>') {
                    el.selfClosing = true;
                    p += 2;
                    break;
                }
                if (c == '/') {
                    p++;
                    continue;
                }
                if (c == '<') {
                    break; // missing '>' : tag ends here
                }
                int as = p;
                while (p < n) {
                    char d = src.charAt(p);
                    if (isWs(d) || d == '=' || d == '>' || d == '<'
                            || (d == '/' && p + 1 < n && src.charAt(p + 1) == '>')) {
                        break;
                    }
                    p++;
                }
                if (p == as) {
                    p++;
                    continue;
                }
                String an = src.substring(as, p);
                int q = p;
                while (q < n && isWs(src.charAt(q))) {
                    q++;
                }
                String av = null;
                if (q < n && src.charAt(q) == '=') {
                    q++;
                    while (q < n && isWs(src.charAt(q))) {
                        q++;
                    }
                    if (q < n && (src.charAt(q) == '"' || src.charAt(q) == '\'')) {
                        char qc = src.charAt(q);
                        int ve = src.indexOf(qc, q + 1);
                        if (ve < 0) {
                            av = src.substring(q);
                            q = n;
                        } else {
                            av = src.substring(q, ve + 1);
                            q = ve + 1;
                        }
                    } else {
                        int vs = q;
                        while (q < n) {
                            char d = src.charAt(q);
                            if (isWs(d) || d == '>' || (d == '/' && q + 1 < n && src.charAt(q + 1) == '>')) {
                                break;
                            }
                            q++;
                        }
                        av = src.substring(vs, q);
                    }
                    p = q;
                }
                el.addAttr(new String[] {an, av});
            }
            el.innerStart = p;
            top().addChild(el);
            if (!el.selfClosing) {
                stack.add(el);
            }
            return p;
        }
    }

    // ------------------------------------------------------------------
    // Printer
    // ------------------------------------------------------------------

    private static final class Printer {
        private final String src;
        private final AttributeLayout layout;
        private final int maxWidth;
        private final boolean selfCloseSpace;
        private final StringBuilder out;
        private final ArrayList<String> indents = new ArrayList<String>();

        Printer(String src, AttributeLayout layout, int maxWidth, boolean selfCloseSpace) {
            this.src = src;
            this.layout = layout;
            this.maxWidth = maxWidth;
            this.selfCloseSpace = selfCloseSpace;
            this.out = new StringBuilder(src.length() + (src.length() >> 2) + 16);
        }

        String print(Node root) {
            printChildren(root, 0);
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

        /** Indent strings are built once per depth and reused. */
        private String indent(int depth) {
            while (indents.size() <= depth) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < indents.size() * INDENT_SIZE; i++) {
                    sb.append(' ');
                }
                indents.add(sb.toString());
            }
            return indents.get(depth);
        }

        /** true if the node's source range [start, end) is only whitespace (no substring copy). */
        private boolean blank(Node k) {
            for (int i = k.start; i < k.end; i++) {
                if (!Character.isWhitespace(src.charAt(i))) {
                    return false;
                }
            }
            return true;
        }

        private int newlines(Node k) {
            int c = 0;
            for (int i = k.start; i < k.end; i++) {
                if (src.charAt(i) == '\n') {
                    c++;
                }
            }
            return c;
        }

        /** true if src[from, to) contains a line break. */
        private boolean hasNewline(int from, int to) {
            for (int i = from; i < to; i++) {
                if (src.charAt(i) == '\n') {
                    return true;
                }
            }
            return false;
        }

        private static String rtrim(String s) {
            int e = s.length();
            while (e > 0 && (s.charAt(e - 1) == ' ' || s.charAt(e - 1) == '\t')) {
                e--;
            }
            return s.substring(0, e);
        }

        private void printChildren(Node parent, int depth) {
            boolean printed = false;
            boolean blankPending = false;
            for (Node k : parent.children) {
                if (k.type == Node.TEXT) {
                    if (blank(k)) {
                        if (printed && newlines(k) >= 2) {
                            blankPending = true;
                        }
                        continue;
                    }
                    if (blankPending) {
                        out.append('\n');
                        blankPending = false;
                    }
                    for (String line : k.raw(src).trim().split("\n")) {
                        String s = line.trim();
                        if (s.length() > 0) {
                            out.append(indent(depth)).append(s).append('\n');
                        }
                    }
                    printed = true;
                    continue;
                }
                if (blankPending) {
                    out.append('\n');
                    blankPending = false;
                }
                printNode(k, depth);
                printed = true;
            }
        }

        private void printNode(Node nd, int depth) {
            switch (nd.type) {
                case Node.ELEMENT:
                    printElement(nd, depth);
                    break;
                case Node.COMMENT:
                    printComment(nd, depth);
                    break;
                default:
                    out.append(indent(depth)).append(nd.raw(src).trim()).append('\n');
                    break;
            }
        }

        private void printComment(Node nd, int depth) {
            String ind = indent(depth);
            String[] lines = nd.raw(src).split("\n", -1);
            out.append(ind).append(rtrim(lines[0]));
            for (int k = 1; k < lines.length; k++) {
                String ln = rtrim(lines[k]);
                out.append('\n');
                if (ln.length() == 0) {
                    continue;
                }
                int lead = 0;
                while (lead < ln.length() && (ln.charAt(lead) == ' ' || ln.charAt(lead) == '\t')) {
                    lead++;
                }
                out.append(ind).append(ln.substring(Math.min(lead, nd.col)));
            }
            out.append('\n');
        }

        private boolean hasPreserve(Node nd) {
            for (String[] a : nd.attrs) {
                if (a[0].equals("xml:space") && a[1] != null && a[1].contains("preserve")) {
                    return true;
                }
            }
            return false;
        }

        private void printElement(Node nd, int depth) {
            String ind = indent(depth);
            if (nd.selfClosing) {
                out.append(ind).append(startTag(nd, depth, true)).append('\n');
                return;
            }
            String open = startTag(nd, depth, false);
            if (!nd.hasEnd) {
                out.append(ind).append(open).append('\n');
                printChildren(nd, depth + 1);
                return;
            }
            int rawStart = nd.innerStart;
            int rawEnd = Math.max(nd.innerStart, nd.innerEnd);
            boolean anyText = false;
            boolean anyOther = false;
            for (Node k : nd.children) {
                if (k.type == Node.TEXT) {
                    if (!blank(k)) {
                        anyText = true;
                    }
                } else if (k.type == Node.CDATA) {
                    anyText = true;
                } else {
                    anyOther = true;
                }
            }
            // The inner text is only cut out of the source when it is really needed;
            // elements that contain only child elements never copy it.
            if (hasPreserve(nd) || (anyText && anyOther)) {
                out.append(ind).append(open).append(src, rawStart, rawEnd)
                        .append("</").append(nd.name).append(">\n");
                return;
            }
            if (!anyText && !anyOther) {
                if (rawEnd > rawStart && !hasNewline(rawStart, rawEnd)) {
                    out.append(ind).append(open).append(src, rawStart, rawEnd);
                } else {
                    out.append(ind).append(open);
                }
                out.append("</").append(nd.name).append(">\n");
                return;
            }
            String close = "</" + nd.name + ">";
            if (!anyOther) {
                String raw = src.substring(rawStart, rawEnd);
                if (raw.indexOf('\n') < 0) {
                    out.append(ind).append(open).append(raw).append(close).append('\n');
                    return;
                }
                String tr = raw.trim();
                if (tr.indexOf('\n') < 0 || tr.contains("<![CDATA[")) {
                    out.append(ind).append(open).append(tr).append(close).append('\n');
                    return;
                }
                out.append(ind).append(open).append('\n');
                for (String line : tr.split("\n")) {
                    String s = line.trim();
                    if (s.length() > 0) {
                        out.append(indent(depth + 1)).append(s).append('\n');
                    }
                }
                out.append(ind).append(close).append('\n');
                return;
            }
            out.append(ind).append(open).append('\n');
            printChildren(nd, depth + 1);
            out.append(ind).append(close).append('\n');
        }

        private String attrText(String[] a) {
            if (a[1] == null) {
                return a[0];
            }
            String v = a[1];
            if (v.length() > 0 && (v.charAt(0) == '"' || v.charAt(0) == '\'')) {
                return a[0] + "=" + v;
            }
            if (v.indexOf('"') >= 0) {
                return a[0] + "='" + v + "'";
            }
            return a[0] + "=\"" + v + "\"";
        }

        private String startTag(Node nd, int depth, boolean selfClose) {
            // a tag cut off by the end of the file is left as it is: no ">" is invented
            String close = nd.cutOff ? "" : selfClose ? (selfCloseSpace ? " />" : "/>") : ">";
            StringBuilder one = new StringBuilder("<").append(nd.name);
            for (String[] a : nd.attrs) {
                one.append(' ').append(attrText(a));
            }
            one.append(close);
            boolean multi;
            if (nd.attrs.size() < 2 || layout == AttributeLayout.SAME_LINE) {
                multi = false;
            } else if (layout == AttributeLayout.ONE_PER_LINE) {
                multi = true;
            } else {
                multi = depth * INDENT_SIZE + one.length() > maxWidth || one.indexOf("\n") >= 0;
            }
            if (!multi) {
                return one.toString();
            }
            StringBuilder sb = new StringBuilder("<").append(nd.name);
            String ai = indent(depth + 1);
            for (String[] a : nd.attrs) {
                sb.append('\n').append(ai).append(attrText(a));
            }
            sb.append(close);
            return sb.toString();
        }
    }
}
