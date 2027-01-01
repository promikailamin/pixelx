package pro.pixelx.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.SparseBooleanArray;
import android.widget.ScrollView;
import android.util.Log;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import codeformatter.CodeFormatter;
import pro.pixelx.Builder;
import pro.pixelx.ProjectCheck;
import pro.pixelx.Settings;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.function.Consumer;
import pro.pixelx.AiPlugin;
import pro.pixelx.analysis.Analyzer;
import pro.pixelx.analysis.FixSummary;
import pro.pixelx.analysis.Problem;
import pro.pixelx.analysis.QuickFix;
import pro.pixelx.R;
import pro.pixelx.editor.AndroidIndex;
import pro.pixelx.editor.CodeView;
import pro.pixelx.preview.LayoutPreviewActivity;

/** The code editor for one file of a project. */
public final class EditorActivity extends Activity {
    public static final String EXTRA_PROJECT = "project", EXTRA_FILE = "file", EXTRA_LINE = "line";
    private static final long MAX_FILE = 1_000_000;
    private static final String[] SYMBOLS = {"/", "+", "-", "*", "=", "<", ">", "{", "}", "(", ")", ";",
            ".", "\"", "[", "]", "!", "&", "|", ":", "@"};
    
    /** An open file. Each keeps its own view, so cursor and undo survive tab switches. */
    private static final class Tab {
        CodeView view;
        String eol;
        long stamp;
        boolean shownModified;
        /** The text the problems were found in; null before the first check. */
        String checked;
        List<Problem> problems = new ArrayList<>();
    }

    /** The recently used files of this project, shown as tabs. Remembered between launches. */
    private final List<File> recent = new ArrayList<>();
    private final Map<File, Tab> loaded = new HashMap<>();
    private LinearLayout tabBar;
    private FrameLayout host;
    private Ui ui;
    private File project, file;
    private Tab tab;
    private TextView name, position, problems, message;
    private Settings settings;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** Checks run one at a time, away from the screen. */
    private final ExecutorService checker = Executors.newSingleThreadExecutor();
    private final Runnable check = this::check;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String dir = getIntent().getStringExtra(EXTRA_PROJECT);
        String path = state != null ? state.getString(EXTRA_FILE) : getIntent().getStringExtra(EXTRA_FILE);
        if (dir == null || path == null) {
            finish();
            return;
        }
        ui = new Ui(this);
        Suggestions.load(this);
        project = new File(dir);
        setContentView(R.layout.activity_editor);
        name = findViewById(R.id.name);
        position = findViewById(R.id.position);
        host = findViewById(R.id.host);
        settings = new Settings(this);
        tabBar = findViewById(R.id.tabs);
        problems = findViewById(R.id.problems);
        message = findViewById(R.id.message);
        for (String line : prefs().getString(project.getPath(), "").split("\n")) {
            if (!line.isEmpty() && new File(line).isFile()) recent.add(new File(line));
        }
        if (!open(new File(path))) {
            finish();
            return;
        }
        int line = getIntent().getIntExtra(EXTRA_LINE, 0);
        if (line > 0 && state == null) tab.view.goTo(line - 1, 0);
        click(R.id.problems, () -> list(file.getName(), tab.problems));

        click(R.id.close, this::finish);
        click(R.id.undo, () -> tab.view.undo());
        click(R.id.redo, () -> tab.view.redo());
        click(R.id.save, this::save);
        click(R.id.format, this::format);
        click(R.id.menu, this::menu);

        LinearLayout symbols = findViewById(R.id.symbols);
        key(symbols, "\u2192", () -> tab.view.indent());
        for (String s : SYMBOLS) key(symbols, s, () -> tab.view.insert(s));

        new Thread(() -> {
            try {
                AndroidIndex.useDependencies(Builder.dependency_jars(getApplicationContext(), project));
            } catch (IOException e) {
                Log.e("PixelX", "No suggestions from dependencies", e);
            }
        }).start();
    }

    private void click(int id, Runnable run) {
        findViewById(id).setOnClickListener(v -> run.run());
    }

    private void key(LinearLayout row, String label, Runnable run) {
        TextView key = (TextView) ui.add(row, R.layout.item_key);
        key.setText(label);
        key.setOnClickListener(v -> run.run());
    }

    private static String extension(File f) {
        String n = f.getName();
        return n.substring(n.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }

    private static int language(File f) {
        switch (extension(f)) {
            case "kt": case "kts": return 1;
            case "json": return 2;
            case "xml": return 3;
            default: return 0;
        }
    }

    private boolean isLayoutXml(File f) {
        if (f == null || !f.getName().toLowerCase(Locale.ROOT).endsWith(".xml")) return false;
        File parent = f.getParentFile();
        if (parent == null) return false;
        String dir = parent.getName();
        if (!dir.equals("layout") && !dir.startsWith("layout-")) return false;
        File res = parent.getParentFile();
        return res != null && res.getName().equals("res") && project != null
                && f.getAbsolutePath().startsWith(project.getAbsolutePath() + File.separator);
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("editor_tabs", MODE_PRIVATE);
    }

    private void remember() {
        StringBuilder out = new StringBuilder();
        for (File f : recent) out.append(f.getPath()).append('\n');
        prefs().edit().putString(project.getPath(), out.toString()).apply();
    }

    private boolean load(Tab into, File from) {
        try {
            if (from.length() > MAX_FILE) throw new IOException("too big");
            // Strict decode: refuse other encodings instead of damaging them on save.
            String text = StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(Files.readAllBytes(from.toPath()))).toString();
            into.eol = text.contains("\r\n") ? "\r\n" : "\n";
            into.stamp = from.lastModified();
            into.view.load(text.replace("\r\n", "\n"), language(from));
            into.view.setFile(from.getAbsolutePath());
            into.shownModified = false;
            return true;
        } catch (IOException e) {
            Ui.snack(this, "Can't open " + from.getName() + " (only UTF-8 text up to 1 MB)");
            return false;
        }
    }

    private boolean open(File next) {
        Tab found = loaded.get(next);
        if (found == null) {
            found = new Tab();
            found.view = new CodeView(this);
            found.view.setWorkDir(new File(project, "java").getAbsolutePath());
            if (!load(found, next)) return false;
            loaded.put(next, found);
            Tab created = found;
            found.view.listener = () -> {
                if (created.view.modified != created.shownModified) {
                    created.shownModified = created.view.modified;
                    showTabs();
                }
                showPosition();
                if (created == tab) showProblems();
                // wait for a pause in typing
                main.removeCallbacks(check);
                main.postDelayed(check, settings.checkDelay());
            };
        } else if (!found.view.modified && next.lastModified() != found.stamp) {
            load(found, next);
        }
        file = next;
        tab = found;
        if (!recent.contains(next)) {
            recent.add(next);
            while (recent.size() > settings.tabs()) loaded.remove(recent.remove(0));
        }
        remember();
        host.removeAllViews();
        host.addView(tab.view);
        showTabs();
        showPosition();
        showProblems();
        main.removeCallbacks(check);
        main.post(check);
        return true;
    }

    private void check() {
        Tab on = tab;
        File of = file;
        if (on == null || of == null || !settings.liveCheck() || !Analyzer.handles(of)) return;
        String text = on.view.getText();
        if (text.equals(on.checked)) return;
        checker.execute(() -> {
            List<Problem> found;
            try {
                found = ProjectCheck.check(getApplicationContext(), project, of, text);
            } catch (Throwable e) {
                Log.e("PixelX", "Could not check " + of, e);
                return;
            }
            main.post(() -> {
                if (!on.view.getText().equals(text)) return;       // already out of date
                on.checked = text;
                on.problems = found;
                if (on == tab) showProblems();
            });
        });
    }

    private static String count(List<Problem> list) {
        int errors = 0;
        for (Problem p : list) if (p.error) errors++;
        int warnings = list.size() - errors;
        return (errors > 0 ? errors + " \u2715" : "") + (errors > 0 && warnings > 0 ? "  " : "")
                + (warnings > 0 ? warnings + " \u26a0" : "");
    }

    /**
     * The problems worth showing now. A line that is still being typed is not wrong yet, and it
     * makes the compiler report syntax errors around it.
     */
    private static List<Problem> shown(Tab on) {
        if (!on.view.typing()) return on.problems;
        List<Problem> out = new ArrayList<>();
        for (Problem p : on.problems) {
            if (p.line - 1 == on.view.line() || p.error && p.message.startsWith("Syntax error")) continue;
            out.add(p);
        }
        return out;
    }

    private void showProblems() {
        List<Problem> list = shown(tab);
        SparseBooleanArray marks = new SparseBooleanArray();
        for (Problem p : list) marks.put(p.line - 1, p.error || marks.get(p.line - 1));
        tab.view.setMarks(marks);
        problems.setVisibility(list.isEmpty() ? View.GONE : View.VISIBLE);
        problems.setText(count(list));
        boolean error = false;
        for (Problem p : list) error |= p.error;
        problems.setTextColor(error ? 0xFFFF6B6B : 0xFFFFC107);
        showMessage();
    }

    /** What is wrong with the line the cursor is on. */
    private void showMessage() {
        StringBuilder out = new StringBuilder();
        boolean error = false;
        for (Problem p : shown(tab)) {
            if (p.line - 1 != tab.view.line()) continue;
            out.append(out.length() > 0 ? "\n" : "").append(p.message);
            error |= p.error;
        }
        message.setVisibility(out.length() == 0 ? View.GONE : View.VISIBLE);
        message.setText(out);
        message.setTextColor(error ? 0xFFFF6B6B : 0xFFFFC107);
        // A class that is only missing its import needs no model.
        Set<String> imports = error && file != null && file.getName().endsWith(".java")
                ? missingImports() : Collections.emptySet();
        if (!imports.isEmpty()) {
            message.setText(out.append("\nTap to add ").append(imports.size() == 1 ? "the import" : imports.size() + " imports"));
            message.setOnClickListener(v -> tab.view.addImports(imports));
            message.setClickable(true);
            return;
        }
        boolean java = error && file != null && file.getName().endsWith(".java");
        // Rules may know the answer even without PixelX AI.
        boolean rules = java && !rulesFor(tab, tab.view.line()).isEmpty();
        boolean fixable = rules || java && settings.ai() && AiPlugin.fixes(this);
        if (fixable) message.setText(out.append("\nTap to fix"));
        message.setOnClickListener(fixable ? v -> fix() : null);
        message.setClickable(fixable);
    }

    private static final Pattern UNRESOLVED = Pattern.compile("^([A-Z]\\w*) cannot be resolved");

    /** Every class the file names without importing it, if the cursor's line is one of those places. */
    private Set<String> missingImports() {
        Set<String> all = new LinkedHashSet<>();
        boolean here = false;
        for (Problem p : tab.problems) {
            Matcher m = UNRESOLVED.matcher(p.message);
            if (!p.error || !m.find()) continue;
            String full = tab.view.importFor(m.group(1));
            if (full == null || full.startsWith("java.lang.")) continue;
            all.add(full);
            here |= p.line - 1 == tab.view.line();
        }
        return here ? all : Collections.emptySet();
    }

    /** The error of a line that the checker reported first. */
    private static String errorOf(List<Problem> problems, int at) {
        for (Problem p : problems) if (p.error && p.line - 1 == at) return p.message;
        return "";
    }

    private List<String> rulesFor(Tab on, int at) {
        String message = errorOf(on.problems, at);
        if (message.isEmpty()) return Collections.emptyList();
        String wrong = QuickFix.unknown(message);
        Set<String> names = wrong == null ? Collections.emptySet() : on.view.similarNames(at, wrong);
        return QuickFix.of(on.view.lineText(at), message, names);
    }

    /**
     * Tries what the rules propose, then what PixelX AI does, and offers the first line the checker
     * accepts.
     */
    private void fix() {
        Tab on = tab;
        File of = file;
        int at = on.view.line();
        String text = on.view.getText();
        String broken = on.view.lineText(at);
        List<Problem> before = on.problems;
        String[] lines = text.split("\n", -1);
        StringBuilder prefix = new StringBuilder(), after = new StringBuilder();
        for (int i = 0; i < at; i++) prefix.append(lines[i]).append('\n');
        for (int i = at + 1; i < Math.min(lines.length, at + 12); i++) after.append(lines[i]).append('\n');
        String indent = broken.substring(0, broken.length() - broken.replaceAll("^\\s+", "").length());
        List<String> rules = rulesFor(on, at);

        Consumer<String[]> verify = found -> {
            if (isFinishing() || checker.isShutdown()) return;
            checker.execute(() -> {
                List<String> candidates = new ArrayList<>(rules);
                // The model's lines must still say what the broken one said.
                for (String line : found) if (keepsMeaning(broken, line)) candidates.add(line);
                String good = null;
                for (String candidate : candidates) {
                    String line = indent + candidate.trim();
                    if (line.equals(broken)) continue;
                    lines[at] = line;
                    try {
                        if (accepts(ProjectCheck.check(getApplicationContext(), project, of,
                                String.join("\n", lines)), before, at)) {
                            good = line;
                            break;
                        }
                    } catch (Throwable e) {
                        Log.e("PixelX", "Could not check a fix", e);
                        break;
                    }
                }
                String result = good;
                main.post(() -> offer(on, at, broken, text, result, errorOf(before, at)));
            });
        };
        Ui.snack(this, "Looking for a fix ...");
        if (settings.ai() && AiPlugin.fixes(this)) {
            AiPlugin.fix(this, on.view.aiFacts(at), prefix.toString(), broken, after.toString(),
                    QuickFix.code(errorOf(before, at)), verify);
        } else {
            verify.accept(new String[0]);
        }
    }

    private static final Pattern NAME = Pattern.compile("[A-Za-z_]\\w+");

    /**
     * A line that compiles is not yet a fix: every name of the broken line has to be in it, give or
     * take a typing mistake. Otherwise the model could "fix" a line by writing a different one.
     */
    private static boolean keepsMeaning(String broken, String candidate) {
        List<String> names = new ArrayList<>();
        for (Matcher m = NAME.matcher(candidate); m.find(); ) names.add(m.group().toLowerCase(Locale.ROOT));
        for (Matcher m = NAME.matcher(broken); m.find(); ) {
            String name = m.group().toLowerCase(Locale.ROOT);
            int allowed = name.length() < 4 ? 1 : 2;
            boolean kept = false;
            for (String other : names) kept |= QuickFix.distance(name, other) <= allowed;
            if (!kept) return false;
        }
        return true;
    }

    /** The line has no error any more, and no new error appeared elsewhere. */
    private static boolean accepts(List<Problem> after, List<Problem> before, int at) {
        int was = 0, is = 0;
        for (Problem p : before) if (p.error) was++;
        for (Problem p : after) {
            if (!p.error) continue;
            if (p.line - 1 == at) return false;
            is++;
        }
        return is < was;
    }

    private void offer(Tab on, int at, String broken, String text, String line, String error) {
        if (isFinishing() || on != tab || !on.view.getText().equals(text)) return;
        if (line == null) {
            Ui.snack(this, "No fix found that passes the check");
            return;
        }
        Dialog[] d = new Dialog[1];
        LinearLayout box = (LinearLayout) ui.inflate(R.layout.sheet_menu);
        // What the fix does, in words; the code itself is seen once it is applied.
        StringBuilder summary = new StringBuilder();
        if (!error.isEmpty()) summary.append("Problem: ").append(FixSummary.problem(error)).append("\n\n");
        for (String change : FixSummary.of(broken, line)) summary.append("\u2022 ").append(change).append('\n');
        List<String> about = FixSummary.explain(broken, line);
        if (!about.isEmpty()) summary.append("\nAbout the new code:\n");
        for (String sentence : about) summary.append("\u2022 ").append(sentence).append('\n');
        summary.append("\nPixelX checked it: the line has no error after this change.");
        TextView what = new TextView(this);
        what.setText(summary);
        what.setTextColor(ui.color(R.color.text));
        what.setTextSize(15);
        int side = Math.round(20 * getResources().getDisplayMetrics().density);
        what.setPadding(side, side / 2, side, side / 2);
        box.addView(what);
        menuItem(box, d, "Apply fix", () -> on.view.replaceLine(at, line));
        d[0] = ui.sheet("Fix line " + (at + 1), scrolled(box));
    }

    private void list(String title, List<Problem> found) {
        Dialog[] d = new Dialog[1];
        LinearLayout box = (LinearLayout) ui.inflate(R.layout.sheet_menu);
        for (Problem p : found) {
            menuItem(box, d, (p.error ? "\u2715 " : "\u26a0 ") + p.line + ": " + p.message,
                    () -> tab.view.goTo(p.line - 1, Math.max(0, p.column - 1)));
        }
        d[0] = ui.sheet(title, scrolled(box));
    }

    private ScrollView scrolled(View content) {
        ScrollView out = new ScrollView(this) {
            @Override
            protected void onMeasure(int width, int height) {
                int limit = getResources().getDisplayMetrics().heightPixels * 2 / 3;
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
            }
        };
        out.addView(content);
        return out;
    }

    /** Every file of the project; a tap on a finding opens it there. */
    private void checkProject() {
        if (!save()) return;
        Ui.snack(this, "Checking the project ...");
        checker.execute(() -> {
            Map<File, List<Problem>> found;
            try {
                found = ProjectCheck.check_all(getApplicationContext(), project);
            } catch (Throwable e) {
                Log.e("PixelX", "Could not check the project", e);
                main.post(() -> Ui.snack(this, "Check failed: " + e.getMessage()));
                return;
            }
            main.post(() -> {
                if (isFinishing()) return;
                if (found.isEmpty()) {
                    Ui.snack(this, "No problems found");
                    return;
                }
                Dialog[] d = new Dialog[1];
                LinearLayout box = (LinearLayout) ui.inflate(R.layout.sheet_menu);
                int shown = 0;
                for (Map.Entry<File, List<Problem>> e : found.entrySet()) {
                    for (Problem p : e.getValue()) {
                        if (++shown > 200) break;
                        menuItem(box, d, (p.error ? "\u2715 " : "\u26a0 ") + e.getKey().getName() + ":" + p.line
                                + "  " + p.message, () -> {
                            if (save() && open(e.getKey())) tab.view.goTo(p.line - 1, 0);
                        });
                    }
                }
                d[0] = ui.sheet("Problems", scrolled(box));
            });
        });
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(check);
        checker.shutdown();
        super.onDestroy();
    }

    private void showTabs() {
        tabBar.removeAllViews();
        if (!settings.showTabs()) return;
        for (File f : recent) {
            View chip = ui.add(tabBar, R.layout.item_file_tab);
            Tab t = loaded.get(f);
            TextView title = chip.findViewById(R.id.name);
            title.setText((t != null && t.view.modified ? "\u25cf " : "") + f.getName());
            title.setTextColor(ui.color(f.equals(file) ? R.color.accent : R.color.text));
            chip.setSelected(f.equals(file));
            title.setOnClickListener(v -> {
                if (!f.equals(file) && save()) open(f);
            });
            chip.findViewById(R.id.close).setOnClickListener(v -> closeTab(f));
            if (f.equals(file)) chip.post(() -> chip.requestRectangleOnScreen(
                    new android.graphics.Rect(0, 0, chip.getWidth(), chip.getHeight())));
        }
    }

    private void closeTab(File f) {
        if (!save()) return;
        int index = recent.indexOf(f);
        recent.remove(f);
        loaded.remove(f);
        remember();
        if (recent.isEmpty()) {
            finish();
        } else if (f.equals(file)) {
            file = null;
            if (!open(recent.get(Math.min(index, recent.size() - 1)))) finish();
        } else {
            showTabs();
        }
    }

    private void showPosition() {
        name.setText((tab.view.modified ? "\u25cf " : "") + file.getName());
        position.setText(tab.view.lineColumn());
        Ui.enable(findViewById(R.id.save), tab.view.modified);
    }

    /** Saves the file on screen; the others were saved when their tab was left. */
    private boolean save() {
        if (file == null || !file.isFile() || !tab.view.modified) return true;
        try {
            Files.write(file.toPath(),
                    tab.view.getText().replace("\n", tab.eol).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Ui.snack(this, "Could not save " + file.getName() + ": " + e.getMessage());
            return false;
        }
        tab.stamp = file.lastModified();
        tab.view.markSaved();
        tab.shownModified = false;
        tab.view.rescan();
        showTabs();
        showPosition();
        return true;
    }

    private void format() {
        CodeFormatter.Language language;
        switch (extension(file)) {
            case "java": language = CodeFormatter.Language.JAVA; break;
            case "kt": case "kts": language = CodeFormatter.Language.KOTLIN; break;
            case "xml": language = CodeFormatter.Language.XML; break;
            case "json": language = CodeFormatter.Language.JSON; break;
            default:
                Ui.snack(this, "The formatter handles Java, Kotlin, XML and JSON");
                return;
        }
        CodeView view = tab.view;
        String before = view.getText();
        int cursor = view.cursorOffset();
        // Off the main thread: large files take a noticeable moment.
        new Thread(() -> {
            CodeFormatter.Result r = CodeFormatter.formatWithSelection(before, cursor, cursor, language);
            view.post(() -> {
                if (view.getText().equals(before) && !r.text.equals(before)) view.replaceAll(r.text, r.cursor);
            });
        }).start();
    }

    private void menuItem(LinearLayout box, Dialog[] dialog, String text, Runnable run) {
        TextView item = (TextView) ui.add(box, R.layout.item_menu);
        item.setText(text);
        item.setOnClickListener(v -> {
            dialog[0].dismiss();
            run.run();
        });
    }

    private void choosePreview() {
        if (!save()) return;
        Dialog[] d = new Dialog[1];
        LinearLayout box = (LinearLayout) ui.inflate(R.layout.sheet_menu);
        drawerItem(box, d, R.drawable.ic_preview, "Full preview",
                () -> openPreview(LayoutPreviewActivity.MODE_FULL));
        drawerItem(box, d, R.drawable.ic_outline, "Outline only",
                () -> openPreview(LayoutPreviewActivity.MODE_OUTLINE));
        d[0] = ui.sheet("Preview " + file.getName(), box);
    }

    private void openPreview(int mode) {
        Intent intent = new Intent(this, LayoutPreviewActivity.class);
        intent.putExtra(LayoutPreviewActivity.EXTRA_PROJECT, project.getAbsolutePath());
        intent.putExtra(LayoutPreviewActivity.EXTRA_LAYOUT, file.getAbsolutePath());
        intent.putExtra(LayoutPreviewActivity.EXTRA_MODE, mode);
        startActivity(intent);
    }

    private void menu() {
        Dialog[] d = new Dialog[1];
        LinearLayout box = (LinearLayout) ui.inflate(R.layout.sheet_menu);
        section(box, "Project");
        if (isLayoutXml(file)) {
            drawerItem(box, d, R.drawable.ic_preview, "Preview layout", this::choosePreview);
        }
        drawerItem(box, d, R.drawable.ic_play, "Build APK", () -> {
            if (save()) BuildDialog.build(this, project);
        });
        drawerItem(box, d, R.drawable.ic_check, "Check project for problems", this::checkProject);
        section(box, "Edit");
        drawerItem(box, d, R.drawable.ic_select_all, "Select all", () -> tab.view.selectAll());
        drawerItem(box, d, R.drawable.ic_copy, "Copy", () -> tab.view.copy());
        drawerItem(box, d, R.drawable.ic_cut, "Cut", () -> tab.view.cut());
        drawerItem(box, d, R.drawable.ic_paste, "Paste", () -> tab.view.paste());
        section(box, "App");
        drawerItem(box, d, R.drawable.ic_settings, "Settings",
                () -> startActivity(new Intent(this, SettingsActivity.class)));
        d[0] = ui.drawer(file.getName(), box);
    }

    private void section(LinearLayout box, String title) {
        ((TextView) ui.add(box, R.layout.item_drawer_section)).setText(title);
    }

    private void drawerItem(LinearLayout box, Dialog[] drawer, int icon, String text, Runnable run) {
        TextView item = (TextView) ui.add(box, R.layout.item_drawer);
        item.setText(text);
        item.setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0);
        item.setOnClickListener(v -> {
            drawer[0].dismiss();
            run.run();
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (file != null) state.putString(EXTRA_FILE, file.getPath());
    }

    @Override
    protected void onResume() {
        super.onResume();
        // picks up changes made by another app while this one was away
        if (file != null && !tab.view.modified && file.isFile() && file.lastModified() != tab.stamp) load(tab, file);
        if (tab != null) apply_settings();
    }

    /** Settings may have changed while another screen was in front. */
    private void apply_settings() {
        ((View) findViewById(R.id.symbols).getParent()).setVisibility(settings.symbolBar() ? View.VISIBLE : View.GONE);
        ((View) tabBar.getParent()).setVisibility(settings.showTabs() ? View.VISIBLE : View.GONE);
        showTabs();
        for (Tab t : loaded.values()) {
            t.view.applySettings();
            t.checked = null;
            if (!settings.liveCheck()) {
                t.problems = new ArrayList<>();
                t.view.setMarks(new SparseBooleanArray());
            }
        }
        showProblems();
        main.removeCallbacks(check);
        main.post(check);
    }

    @Override
    protected void onPause() {
        if (tab != null) save();
        super.onPause();
    }
}
