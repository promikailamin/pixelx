package pro.pixelx.ui;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

import codeformatter.CodeFormatter;
import pro.pixelx.Builder;
import pro.pixelx.editor.AndroidIndex;
import pro.pixelx.editor.CodeView;
import pro.pixelx.pipeline.BuildException;

/** The open project: its editor tabs and its build. The screen only draws this. */
final class Workspace implements Builder.Listener {
    interface Screen {
        /** A tab was opened, closed, selected, or changed between saved and unsaved. */
        void tabsChanged();
        /** The cursor or text of the active editor changed. */
        void cursorMoved();
        void logAdded(String line);
        void buildChanged();
    }

    /** One file open in the editor. It keeps its own view, so cursor and undo survive tab switches. */
    static final class Tab {
        final File file;
        final CodeView view;
        String eol;
        long stamp;
        boolean shownModified;

        Tab(File file, CodeView view) {
            this.file = file;
            this.view = view;
        }
    }

    private static final long MAX_FILE = 1_000_000;

    private final Context context;
    final File project;
    final List<Tab> tabs = new ArrayList<>();
    Tab active;
    final StringBuilder log = new StringBuilder();
    boolean building;
    File apk;
    private Screen screen;
    private Builder builder;

    Workspace(Context context, File project) {
        this.context = context.getApplicationContext();
        this.project = project;
    }

    /** Offers the downloaded dependency classes to code completion. */
    void loadDependencySuggestions() {
        new Thread(() -> {
            try {
                AndroidIndex.useDependencies(Builder.dependency_jars(context, project));
            } catch (IOException e) {
                Log.e("PixelX", "No suggestions from dependencies", e);
            }
        }).start();
    }

    /** Downloads the dependencies listed in config.json. */
    void sync() {
        if (!saveAll()) return;
        if (Builder.is_busy()) {
            on_build_refused();
            return;
        }
        start().sync().setListener(this);
    }

    private Builder start() {
        if (builder != null) builder.setListener(null);
        log.setLength(0);
        apk = null;
        building = true;
        screen.buildChanged();
        return builder = new Builder(context, project.getAbsolutePath());
    }

    void attach(Screen screen) {
        this.screen = screen;
        loadDependencySuggestions();
        // Reconnect to a build of this project that is running or finished earlier.
        if (project.getAbsolutePath().equals(Builder.latest_project())) {
            builder = new Builder(context, project.getAbsolutePath()).setListener(this);
            building = builder.is_running();
            screen.buildChanged();
        }
    }

    // ---- files ----

    boolean open(File file, Supplier<CodeView> newView) {
        for (Tab tab : tabs) {
            if (tab.file.equals(file)) {
                select(tab);
                return true;
            }
        }
        Tab tab = new Tab(file, newView.get());
        tab.view.setWorkDir(new File(project, "java").getAbsolutePath());
        try {
            load(tab);
        } catch (IOException e) {
            Ui.toast(context, "Can't open " + file.getName() + " (only UTF-8 text up to 1 MB)");
            return false;
        }
        tab.view.listener = () -> {
            if (tab.view.modified != tab.shownModified) {
                tab.shownModified = tab.view.modified;
                screen.tabsChanged();
            }
            screen.cursorMoved();
        };
        tabs.add(tab);
        select(tab);
        return true;
    }

    void select(Tab tab) {
        active = tab;
        screen.tabsChanged();
    }

    private void load(Tab tab) throws IOException {
        if (tab.file.length() > MAX_FILE) throw new IOException("too big");
        // Strict decode: refuse other encodings instead of damaging them on save.
        String text = StandardCharsets.UTF_8.newDecoder()
                .decode(ByteBuffer.wrap(Files.readAllBytes(tab.file.toPath()))).toString();
        tab.eol = text.contains("\r\n") ? "\r\n" : "\n";
        tab.view.load(text.replace("\r\n", "\n"), language(tab.file));
        tab.view.setFile(tab.file.getAbsolutePath());
        tab.stamp = tab.file.lastModified();
        tab.shownModified = false;
    }

    private static String extension(File file) {
        String name = file.getName();
        return name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }

    private static int language(File file) {
        switch (extension(file)) {
            case "kt": case "kts": return 1;
            case "json": return 2;
            case "xml": return 3;
            default: return 0;
        }
    }

    boolean save(Tab tab) {
        if (!tab.view.modified) return true;
        try {
            Files.write(tab.file.toPath(), tab.view.getText().replace("\n", tab.eol).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Ui.toast(context, "Could not save " + tab.file.getName() + ": " + e.getMessage());
            return false;
        }
        tab.stamp = tab.file.lastModified();
        tab.view.modified = false;
        tab.shownModified = false;
        tab.view.rescan();
        screen.tabsChanged();
        return true;
    }

    boolean saveAll() {
        boolean ok = true;
        for (Tab tab : tabs) ok &= save(tab);
        return ok;
    }

    void close(Tab tab) {
        if (!save(tab)) return;
        int index = tabs.indexOf(tab);
        tabs.remove(tab);
        if (active == tab) active = tabs.isEmpty() ? null : tabs.get(Math.min(index, tabs.size() - 1));
        screen.tabsChanged();
    }

    /** Closes the tabs of a file, or of everything below a folder. */
    void closeUnder(File path) {
        for (Tab tab : new ArrayList<>(tabs)) {
            if (tab.file.equals(path) || tab.file.getPath().startsWith(path.getPath() + File.separator)) close(tab);
        }
    }

    /** Picks up edits made with a file manager while the app was away. */
    void reloadFromDisk() {
        for (Tab tab : new ArrayList<>(tabs)) {
            if (!tab.file.isFile()) {
                tabs.remove(tab);
                if (active == tab) active = tabs.isEmpty() ? null : tabs.get(0);
            } else if (!tab.view.modified && tab.file.lastModified() != tab.stamp) {
                try {
                    load(tab);
                } catch (IOException e) {
                    Ui.toast(context, "Could not reload " + tab.file.getName());
                }
            }
        }
        for (Tab tab : tabs) tab.view.rescan();        // the AndroidX switch may have changed
        screen.tabsChanged();
    }

    void format() {
        Tab tab = active;
        if (tab == null) return;
        CodeFormatter.Language language;
        switch (extension(tab.file)) {
            case "java": language = CodeFormatter.Language.JAVA; break;
            case "kt": case "kts": language = CodeFormatter.Language.KOTLIN; break;
            case "xml": language = CodeFormatter.Language.XML; break;
            default:
                Ui.toast(context, "The formatter handles Java, Kotlin and XML");
                return;
        }
        String before = tab.view.getText();
        int cursor = tab.view.cursorOffset();
        // Off the main thread: large files take a noticeable moment.
        new Thread(() -> {
            CodeFormatter.Result r = CodeFormatter.formatWithSelection(before, cursor, cursor, language);
            tab.view.post(() -> {
                if (tab.view.getText().equals(before) && !r.text.equals(before)) {
                    tab.view.replaceAll(r.text, r.cursor);
                }
            });
        }).start();
    }

    // ---- build ----

    void build(boolean androidx) {
        if (!saveAll()) return;
        if (Builder.is_busy()) {
            on_build_refused();
            return;
        }
        start().build(androidx).setListener(this);
    }

    void cancel() {
        if (builder != null) builder.cancel();
    }

    void dispose() {
        saveAll();
        if (builder != null) builder.setListener(null);
    }

    private void append(String line) {
        log.append(line).append('\n');
        screen.logAdded(line);
    }

    @Override public void on_update(String message) {
        append(message);
    }

    @Override public void on_build_complete(File apk) {
        this.apk = apk;                 // null after a dependency download
        building = false;
        loadDependencySuggestions();
        screen.buildChanged();
    }

    @Override public void on_build_cancel() {
        building = false;
        append("\nBUILD CANCELLED");
        screen.buildChanged();
    }

    @Override public void on_build_failed(String reason, Throwable error) {
        Log.e("PixelX", "Build failed", error);
        building = false;
        append("\nBUILD FAILED: " + reason);
        if (!(error instanceof BuildException)) append(Log.getStackTraceString(error));
        screen.buildChanged();
    }

    @Override public void on_build_refused() {
        append("Can't start: a build is already running.");
    }
}
