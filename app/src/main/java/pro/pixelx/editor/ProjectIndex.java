package pro.pixelx.editor;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/** Lightweight regex indexer for the .java files of a work directory. Not a compiler. */
final class ProjectIndex {
    static final class Sym {
        final String name, type, owner, detail, file;
        final char kind;                      // 'c' class, 'm' method, 'v' variable
        final boolean member;
        Sym(char kind, String name, String type, String owner, String detail, String file, boolean member) {
            this.kind = kind; this.name = name; this.type = type; this.owner = owner;
            this.detail = detail; this.file = file; this.member = member;
        }
    }

    private static final Pattern CLASS = Pattern.compile("\\b(?:class|interface|enum|record)\\s+(\\w+)(?:.*?\\bextends\\s+(\\w+))?");
    private static final Pattern METHOD = Pattern.compile("^\\s*(?:(?:public|private|protected|static|final|abstract|synchronized|native|default)\\s+)*(?:<[^>]*>\\s*)?([\\w.]+(?:<.*>)?(?:\\[\\])*)\\s+(\\w+)\\s*\\(([^)]*)");
    private static final Pattern VAR = Pattern.compile("\\b(int|long|boolean|double|float|char|byte|short|var|[A-Z]\\w*(?:<[^()=;]*>)?)(?:\\[\\])*\\s+([a-z_A-Z]\\w*)\\s*(?=[=;,):])");

    private volatile List<Sym> project = new ArrayList<>();
    private volatile Map<String, String> parents = new HashMap<>();

    /** All files the editor can open; only the .java ones are indexed. */
    static List<File> sourceFiles(File dir) {
        List<File> out = new ArrayList<>();
        walk(dir, out, 0);
        Collections.sort(out);
        return out;
    }

    private static void walk(File dir, List<File> out, int depth) {
        File[] list = dir.listFiles();
        if (list == null || depth > 12) return;
        for (File f : list) {
            if (out.size() >= 2000) return;
            if (f.isDirectory() && !f.getName().startsWith(".")) walk(f, out, depth + 1);
            else if (f.getName().matches(".*\\.(java|kt|json|xml)") && f.length() < 1_000_000) out.add(f);
        }
    }

    /** Scans in the background so typing never waits. */
    void scan(String path) {
        new Thread(() -> {
            List<Sym> all = new ArrayList<>();
            Map<String, String> up = new HashMap<>();
            for (File f : sourceFiles(new File(path))) {
                if (!f.getName().endsWith(".java")) continue;
                try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                    List<String> lines = new ArrayList<>();
                    for (String s; (s = in.readLine()) != null; ) lines.add(s);
                    parse(lines, f.getAbsolutePath(), all, up);
                } catch (IOException ignored) { }    // unreadable file: leave it out
            }
            parents = up;
            project = all;
        }).start();
    }

    static void parse(List<String> lines, String file, List<Sym> out, Map<String, String> up) {
        Deque<String> owners = new ArrayDeque<>();
        Deque<Integer> depths = new ArrayDeque<>();
        String pending = null;
        int depth = 0, state = 0;
        for (String raw : lines) {
            ConnectorEngine.Lex lex = new ConnectorEngine.Lex(raw, state, Highlighter.JAVA);
            state = lex.state;
            String s = new String(lex.code);
            String owner = owners.isEmpty() ? "" : owners.peek();
            boolean member = !depths.isEmpty() && depth == depths.peek();
            Matcher m = CLASS.matcher(s);
            if (m.find()) {
                pending = m.group(1);
                out.add(new Sym('c', pending, pending, owner, "class " + pending, file, true));
                if (m.group(2) != null) up.put(pending, m.group(2));
            }
            m = METHOD.matcher(s);
            if (m.find() && !m.group(1).matches("new|return|else|throw|public|private|protected")) {
                String args = m.group(3).trim();
                out.add(new Sym('m', m.group(2), m.group(1), owner, m.group(1) + " " + m.group(2) + "(" + args + ")", file, true));
            }
            m = VAR.matcher(s);
            while (m.find())
                out.add(new Sym('v', m.group(2), m.group(1).replaceAll("<.*", ""), owner, m.group(1) + " " + m.group(2), file, member));
            for (char c : lex.code) {
                if (c == '{') {
                    depth++;
                    if (pending != null) { owners.push(pending); depths.push(depth); pending = null; }
                } else if (c == '}') {
                    if (!depths.isEmpty() && depth == depths.peek()) { owners.pop(); depths.pop(); }
                    depth--;
                }
            }
        }
    }

    /** Suggestions for the text left of the cursor. */
    List<Sym> complete(List<String> lines, int row, String head, String file) {
        List<Sym> found = new ArrayList<>();
        Matcher m = Pattern.compile("(?:(\\w+)\\s*\\.\\s*)?(\\b[A-Za-z_]\\w*)?$").matcher(head);
        if (!m.find()) return found;
        String receiver = m.group(1), prefix = m.group(2) == null ? "" : m.group(2);
        if (receiver == null && (prefix.isEmpty() || head.substring(0, head.length() - prefix.length()).endsWith("."))) return found;
        List<Sym> all = new ArrayList<>();
        Map<String, String> up = new HashMap<>(parents);
        parse(lines, "", all, up);           // live buffer first, so it ranks first
        for (Sym s : project) if (!s.file.equals(file)) all.add(s);
        Set<String> seen = new HashSet<>();
        if (receiver == null) {
            for (Sym s : all)
                if (s.name.startsWith(prefix) && !s.name.equals(prefix) && (s.file.isEmpty() || s.kind == 'c') && seen.add(s.name))
                    found.add(s);
        } else {
            String type = receiver;
            if (receiver.equals("this")) {
                for (Sym s : all) if (s.file.isEmpty() && s.kind == 'c') { type = s.name; break; }
            } else for (Sym s : all) if (s.kind == 'v' && s.name.equals(receiver)) { type = s.type; break; }
            for (int i = 0; type != null && i < 8; i++, type = up.get(type))
                for (Sym s : all)
                    if (s.member && s.owner.equals(type) && s.name.startsWith(prefix) && !s.name.equals(prefix) && seen.add(s.name))
                        found.add(s);
        }
        return found.size() > 5 ? new ArrayList<>(found.subList(0, 5)) : found;
    }

    /** Signature of the method whose argument list the cursor is in, or null. */
    String signature(List<String> lines, String head, String file) {
        int depth = 0;
        for (int i = head.length() - 1; i >= 0; i--) {
            char c = head.charAt(i);
            if (c == ')') depth++;
            else if (c == '(' && depth-- == 0) {
                Matcher m = Pattern.compile("(\\w+)\\s*$").matcher(head.substring(0, i));
                if (!m.find()) return null;
                List<Sym> all = new ArrayList<>();
                parse(lines, "", all, new HashMap<>());
                for (Sym s : project) if (!s.file.equals(file)) all.add(s);
                for (Sym s : all) if (s.kind == 'm' && s.name.equals(m.group(1))) return s.detail;
                return null;
            }
        }
        return null;
    }
}
