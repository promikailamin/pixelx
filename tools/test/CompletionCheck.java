import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import pro.pixelx.complete.Corpus;
import pro.pixelx.complete.LineCompleter;

/**
 * Checks ghost-line completion: fixed cases that must work, then a replay over real sources.
 * For each line, the file is cut there, the first words are "typed", and the guess is compared.
 */
public final class CompletionCheck {
    private static int failed;

    public static void main(String[] args) throws Exception {
        cases();
        if (args.length > 0) replay(new File(args[0]));
        if (failed > 0) {
            System.out.println(failed + " case(s) failed");
            System.exit(1);
        }
    }

    private static Map<String, Set<String>> resources() {
        Map<String, Set<String>> r = new HashMap<>();
        r.put("id", new TreeSet<>(Arrays.asList("save", "load", "btn_delete", "title", "list")));
        r.put("layout", new TreeSet<>(Arrays.asList("activity_main", "item_row")));
        return r;
    }

    /** "|" marks the cursor; expected null means no ghost. */
    private static void expect(String expected, String... lines) {
        List<String> file = new ArrayList<>(Arrays.asList(lines));
        int row = 0;
        while (!file.get(row).contains("|")) row++;
        String head = file.get(row).substring(0, file.get(row).indexOf('|'));
        file.set(row, head);
        String got = new LineCompleter(new Corpus(), resources()).complete(file, row, head);
        boolean ok = expected == null ? got == null : expected.equals(got);
        if (!ok) failed++;
        System.out.println((ok ? "ok   " : "FAIL ") + head.trim() + " -> " + got + (ok ? "" : "   wanted " + expected));
    }

    private static void cases() {
        expect("findViewById(R.id.save);", "Button save = |");
        expect("findViewById(R.id.load);", "Button save = findViewById(R.id.save);", "Button load = |");
        expect("ewById(R.id.load);", "Button save = findViewById(R.id.save);", "Button load = findVi|");
        expect(" findViewById(R.id.btn_delete);", "Button deleteButton =|");
        expect("R.layout.activity_main);", "class MainActivity {", "  setContentView(|");
        expect("items.size(); i++) {", "List<String> items = load();", "for (int i = 0; i < |");
        expect(": items) {", "List<String> items = load();", "for (String s |");
        expect("new ArrayList<>();", "List<String> names = |");
        expect("v -> save());", "void save() {}", "saveButton.setOnClickListener(|");
        expect("v -> {", "go.setOnClickListener(|");
        expect("name;", "this.name = |");
        expect("Exception e) {", "} catch (|");
        expect("\"Player\";", "class Player {", "private static final String TAG = |");
        expect(".height;", "width = other.width;", "height = other|");
        expect("super.onCreate(state);", "protected void onCreate(Bundle state) {", "    |");
        expect(null, "String s = \"abc|");
        expect(null, "// set the |");
        expect(null, "zzz qqq |");
    }

    private static void collect(File dir, List<File> out) {
        File[] all = dir.listFiles();
        if (all == null) return;
        Arrays.sort(all);
        for (File f : all) {
            if (f.isDirectory()) collect(f, out);
            else if (f.getName().endsWith(".java")) out.add(f);
        }
    }

    private static void replay(File sources) throws Exception {
        List<File> files = new ArrayList<>();
        collect(sources, files);
        Map<File, List<String>> text = new HashMap<>();
        for (File f : files) text.put(f, Files.readAllLines(f.toPath(), StandardCharsets.UTF_8));
        int asked = 0, shown = 0, exact = 0, correct = 0;
        long saved = 0, possible = 0;
        List<Long> times = new ArrayList<>();
        for (int n = 0; n < files.size(); n += 3) {             // every third file is held out
            File file = files.get(n);
            Corpus project = new Corpus();
            for (File other : files) if (other != file) project.add(text.get(other));
            LineCompleter completer = new LineCompleter(project, Collections.emptyMap());
            List<String> lines = text.get(file);
            for (int row = 0; row < lines.size(); row++) {
                String line = lines.get(row).trim();
                if (line.length() < 12 || line.startsWith("import ") || line.startsWith("//")
                        || line.startsWith("*") || line.startsWith("/*") || line.startsWith("package ")) continue;
                int cut = line.length() * 2 / 5;
                while (cut < line.length() && Character.isJavaIdentifierPart(line.charAt(cut))) cut++;
                if (cut >= line.length() - 2) continue;
                List<String> so_far = new ArrayList<>(lines.subList(0, row));
                so_far.add(line.substring(0, cut));
                long before = System.nanoTime();
                String ghost = completer.complete(so_far, row, line.substring(0, cut));
                times.add(System.nanoTime() - before);
                asked++;
                String rest = line.substring(cut);
                possible += rest.length();
                if (ghost == null) continue;
                shown++;
                if (ghost.trim().equals(rest.trim())) {
                    exact++;
                    saved += rest.length();
                }
                if (rest.startsWith(ghost)) correct++;
            }
        }
        Collections.sort(times);
        long total = 0;
        for (long t : times) total += t;
        System.out.printf("replay: %d lines, ghost shown %.1f%%, of those whole line %.1f%%, usable as typed %.1f%%%n",
                asked, 100.0 * shown / asked, 100.0 * exact / Math.max(1, shown), 100.0 * correct / Math.max(1, shown));
        System.out.printf("time per guess on this computer: average %.1f ms, 99th %.1f ms%n",
                total / 1e6 / times.size(), times.get(times.size() * 99 / 100) / 1e6);
    }
}
