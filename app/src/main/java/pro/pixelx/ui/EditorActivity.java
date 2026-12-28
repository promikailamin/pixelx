package pro.pixelx.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.os.Bundle;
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

import codeformatter.CodeFormatter;
import pro.pixelx.Builder;
import pro.pixelx.R;
import pro.pixelx.editor.AndroidIndex;
import pro.pixelx.editor.CodeView;

/** The code editor for one file of a project. */
public final class EditorActivity extends Activity {
    public static final String EXTRA_PROJECT = "project", EXTRA_FILE = "file";
    private static final long MAX_FILE = 1_000_000;
    private static final String[] SYMBOLS = {"/", "+", "-", "*", "=", "<", ">", "{", "}", "(", ")", ";",
            ".", "\"", "[", "]", "!", "&", "|", ":", "@"};
    private static final int MAX_TABS = 10;

    /** An open file. Each keeps its own view, so cursor and undo survive tab switches. */
    private static final class Tab {
        CodeView view;
        String eol;
        long stamp;
        boolean shownModified;
    }

    /** The recently used files of this project, shown as tabs. Remembered between launches. */
    private final List<File> recent = new ArrayList<>();
    private final Map<File, Tab> loaded = new HashMap<>();
    private LinearLayout tabBar;
    private FrameLayout host;
    private Ui ui;
    private File project, file;
    private Tab tab;
    private TextView name, position;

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
        tabBar = findViewById(R.id.tabs);
        for (String line : prefs().getString(project.getPath(), "").split("\n")) {
            if (!line.isEmpty() && new File(line).isFile()) recent.add(new File(line));
        }
        if (!open(new File(path))) {
            finish();
            return;
        }

        click(R.id.close, this::finish);
        click(R.id.undo, () -> tab.view.undo());
        click(R.id.redo, () -> tab.view.redo());
        click(R.id.save, this::save);
        click(R.id.format, this::format);
        click(R.id.menu, this::menu);

        LinearLayout symbols = findViewById(R.id.symbols);
        key(symbols, "→", () -> tab.view.indent());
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
            Ui.toast(this, "Can't open " + from.getName() + " (only UTF-8 text up to 1 MB)");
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
            };
        } else if (!found.view.modified && next.lastModified() != found.stamp) {
            load(found, next);
        }
        file = next;
        tab = found;
        if (!recent.contains(next)) {
            recent.add(next);
            while (recent.size() > MAX_TABS) loaded.remove(recent.remove(0));
        }
        remember();
        host.removeAllViews();
        host.addView(tab.view);
        showTabs();
        showPosition();
        return true;
    }

    private void showTabs() {
        tabBar.removeAllViews();
        for (File f : recent) {
            View chip = ui.add(tabBar, R.layout.item_file_tab);
            Tab t = loaded.get(f);
            TextView title = chip.findViewById(R.id.name);
            title.setText((t != null && t.view.modified ? "● " : "") + f.getName());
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
        name.setText((tab.view.modified ? "● " : "") + file.getName());
        position.setText(tab.view.lineColumn());
    }

    /** Saves the file on screen; the others were saved when their tab was left. */
    private boolean save() {
        if (file == null || !file.isFile() || !tab.view.modified) return true;
        try {
            Files.write(file.toPath(),
                    tab.view.getText().replace("\n", tab.eol).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Ui.toast(this, "Could not save " + file.getName() + ": " + e.getMessage());
            return false;
        }
        tab.stamp = file.lastModified();
        tab.view.modified = false;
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
            default:
                Ui.toast(this, "The formatter handles Java, Kotlin and XML");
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

    private void menu() {
        Dialog[] d = new Dialog[1];
        LinearLayout box = (LinearLayout) ui.inflate(R.layout.sheet_menu);
        menuItem(box, d, "Build APK", () -> {
            if (save()) BuildDialog.build(this, project);
        });
        menuItem(box, d, "Select all", () -> tab.view.selectAll());
        menuItem(box, d, "Copy", () -> tab.view.copy());
        menuItem(box, d, "Cut", () -> tab.view.cut());
        menuItem(box, d, "Paste", () -> tab.view.paste());
        d[0] = ui.sheet(file.getName(), box);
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
    }

    @Override
    protected void onPause() {
        if (tab != null) save();
        super.onPause();
    }
}
