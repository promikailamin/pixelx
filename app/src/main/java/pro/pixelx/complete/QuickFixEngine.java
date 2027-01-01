package pro.pixelx.complete;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight mid-line quick-fix engine for typos, missing semicolons, and small syntax repairs.
 * Works offline alongside {@link LineCompleter} and in sync with the AI suggestion engine.
 */
public final class QuickFixEngine {
    public static final class Fix {
        public final int startCol;
        public final int endCol;
        public final String replacement;
        public final String label;

        public Fix(int startCol, int endCol, String replacement, String label) {
            this.startCol = startCol;
            this.endCol = endCol;
            this.replacement = replacement;
            this.label = label;
        }
    }

    private static final Map<String, String> TYPOS = new HashMap<>();

    static {
        // Java keywords & primitives
        TYPOS.put("pubilc", "public");
        TYPOS.put("publci", "public");
        TYPOS.put("puclic", "public");
        TYPOS.put("privtae", "private");
        TYPOS.put("privte", "private");
        TYPOS.put("pirvate", "private");
        TYPOS.put("protcted", "protected");
        TYPOS.put("procted", "protected");
        TYPOS.put("statci", "static");
        TYPOS.put("staic", "static");
        TYPOS.put("satic", "static");
        TYPOS.put("fnial", "final");
        TYPOS.put("finla", "final");
        TYPOS.put("fianl", "final");
        TYPOS.put("calss", "class");
        TYPOS.put("clss", "class");
        TYPOS.put("clas", "class");
        TYPOS.put("viod", "void");
        TYPOS.put("voide", "void");
        TYPOS.put("strign", "String");
        TYPOS.put("Strnig", "String");
        TYPOS.put("stirng", "String");
        TYPOS.put("Stirng", "String");
        TYPOS.put("itn", "int");
        TYPOS.put("bolean", "boolean");
        TYPOS.put("boolen", "boolean");
        TYPOS.put("booleen", "boolean");
        TYPOS.put("doubel", "double");
        TYPOS.put("flaot", "float");
        TYPOS.put("retunr", "return");
        TYPOS.put("reutrn", "return");
        TYPOS.put("retrun", "return");
        TYPOS.put("improt", "import");
        TYPOS.put("ipmort", "import");
        TYPOS.put("packge", "package");
        TYPOS.put("pakcage", "package");
        TYPOS.put("extnds", "extends");
        TYPOS.put("exetnds", "extends");
        TYPOS.put("implments", "implements");
        TYPOS.put("implemnts", "implements");
        TYPOS.put("ture", "true");
        TYPOS.put("trur", "true");
        TYPOS.put("flase", "false");
        TYPOS.put("fales", "false");
        TYPOS.put("nuul", "null");
        TYPOS.put("nul", "null");
        TYPOS.put("thsi", "this");
        TYPOS.put("tihs", "this");
        TYPOS.put("supre", "super");
        TYPOS.put("supr", "super");
        TYPOS.put("breek", "break");
        TYPOS.put("cotinue", "continue");
        TYPOS.put("contnue", "continue");
        TYPOS.put("swtich", "switch");
        TYPOS.put("swicth", "switch");
        TYPOS.put("ctach", "catch");
        TYPOS.put("catcj", "catch");
        TYPOS.put("finallly", "finally");
        TYPOS.put("fianlly", "finally");
        TYPOS.put("trhow", "throw");
        TYPOS.put("thow", "throw");
        TYPOS.put("overide", "Override");
        TYPOS.put("Overide", "Override");
        TYPOS.put("excepiton", "Exception");
        TYPOS.put("Excepiton", "Exception");
        TYPOS.put("lenght", "length");
        TYPOS.put("lengh", "length");
        TYPOS.put("pritnln", "println");
        TYPOS.put("prinltn", "println");
        TYPOS.put("Sytsem", "System");
        TYPOS.put("Sytem", "System");
        // Common Android API casing & spelling typos
        TYPOS.put("findviewbyid", "findViewById");
        TYPOS.put("finViewById", "findViewById");
        TYPOS.put("findViewByid", "findViewById");
        TYPOS.put("setcontentview", "setContentView");
        TYPOS.put("setContentview", "setContentView");
        TYPOS.put("settext", "setText");
        TYPOS.put("gettext", "getText");
        TYPOS.put("setvisibility", "setVisibility");
        TYPOS.put("setonclicklistener", "setOnClickListener");
        TYPOS.put("setOnclickListener", "setOnClickListener");
        TYPOS.put("oncreate", "onCreate");
        TYPOS.put("onclick", "onClick");
        TYPOS.put("onresume", "onResume");
        TYPOS.put("onpause", "onPause");
        TYPOS.put("ondestroy", "onDestroy");
        TYPOS.put("tostring", "toString");
        TYPOS.put("equalsignorecase", "equalsIgnoreCase");
        TYPOS.put("startactivity", "startActivity");
        TYPOS.put("maketext", "makeText");
        TYPOS.put("TexView", "TextView");
        TYPOS.put("Textview", "TextView");
        TYPOS.put("Edittext", "EditText");
        TYPOS.put("Buton", "Button");
        TYPOS.put("Imageview", "ImageView");
        TYPOS.put("Linearlayout", "LinearLayout");
        TYPOS.put("Relativelayout", "RelativeLayout");
    }

    private static final Pattern WORD = Pattern.compile("\\b([A-Za-z_][A-Za-z0-9_]*)\\b");
    private static final Pattern DOUBLE_SEMI = Pattern.compile(";;+");
    private static final Pattern STATEMENT_NO_SEMI = Pattern.compile(
            "^\\s*(?:return\\b.*|super\\.[A-Za-z_]\\w*\\(.*\\)|throw\\s+new\\b.*\\)|"
                    + "(?:this\\.)?[A-Za-z_]\\w*(?:\\.[A-Za-z_]\\w*)*\\s*\\(.*\\)|"
                    + "(?:final\\s+)?[A-Za-z_][\\w.<>\\[\\]]*\\s+[A-Za-z_]\\w*\\s*=\\s*.+|"
                    + "[A-Za-z_]\\w*(?:\\.[A-Za-z_]\\w*)*\\s*=\\s*.+|"
                    + "break|continue)$");

    private QuickFixEngine() {}

    /**
     * Inspects {@code line} around {@code col} and returns the highest-priority mid-line or
     * end-of-line fix, or {@code null} when nothing needs repair.
     */
    public static Fix findFix(String line, int col) {
        if (line == null || line.isEmpty()) return null;
        String trimmed = line.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("/*") || trimmed.startsWith("*")) {
            return null;
        }

        // 1. Typo directly at or behind cursor (highest priority, works mid-line).
        Matcher m = WORD.matcher(line);
        while (m.find()) {
            String w = m.group(1);
            String fixed = TYPOS.get(w);
            if (fixed != null && !fixed.equals(w)) {
                return new Fix(m.start(1), m.end(1), fixed, w + " -> " + fixed);
            }
        }

        // 2. Duplicate semicolons anywhere on the line.
        Matcher ds = DOUBLE_SEMI.matcher(line);
        if (ds.find()) {
            return new Fix(ds.start(), ds.end(), ";", ";; -> ;");
        }

        // 3. Missing zero-arg parentheses on common calls directly before ';' or end of line.
        String[] zeroArg = {".toString", ".trim", ".getText", ".isEmpty", ".size"};
        for (String call : zeroArg) {
            int idx = line.indexOf(call);
            if (idx >= 0) {
                int end = idx + call.length();
                char after = end < line.length() ? line.charAt(end) : 0;
                if (after != '(' && (after == ';' || after == '.' || after == ')' || after == ' ' || after == 0)) {
                    // Only suggest if it looks like a call site (followed by ';', '.', or end).
                    if (after == ';' || after == '.' || after == 0) {
                        return new Fix(end, end, "()", call + " -> " + call + "()");
                    }
                }
            }
        }

        // 4. Missing semicolon at end of a complete-looking statement when cursor is at/near end.
        int lastNonSpace = line.length() - 1;
        while (lastNonSpace >= 0 && Character.isWhitespace(line.charAt(lastNonSpace))) lastNonSpace--;
        if (lastNonSpace >= 0) {
            char last = line.charAt(lastNonSpace);
            if (last != ';' && last != '{' && last != '}' && last != ',' && last != ':' && last != '('
                    && col >= lastNonSpace && STATEMENT_NO_SEMI.matcher(line).matches()
                    && !trimmed.startsWith("if ") && !trimmed.startsWith("if(")
                    && !trimmed.startsWith("for ") && !trimmed.startsWith("for(")
                    && !trimmed.startsWith("while ") && !trimmed.startsWith("while(")
                    && !trimmed.startsWith("switch ") && !trimmed.startsWith("switch(")
                    && !trimmed.startsWith("catch ") && !trimmed.startsWith("catch(")
                    && !trimmed.startsWith("class ") && !trimmed.startsWith("public class ")
                    && !trimmed.startsWith("private ") && !trimmed.startsWith("protected ")
                    && !trimmed.startsWith("@")) {
                int pos = lastNonSpace + 1;
                return new Fix(pos, pos, ";", "add ;");
            }
        }

        return null;
    }
}
