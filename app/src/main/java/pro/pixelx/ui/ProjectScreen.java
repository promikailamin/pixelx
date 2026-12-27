package pro.pixelx.ui;

import android.widget.CheckBox;
import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import pro.pixelx.R;
import pro.pixelx.editor.CodeView;
import pro.pixelx.pipeline.Dependencies;
import pro.pixelx.pipeline.Libraries;
import pro.pixelx.pipeline.ProjectConfig;
import pro.pixelx.project.Projects;

/** One project: Files, Editor and Build pages. */
public final class ProjectScreen implements Workspace.Screen {
    private static final int FILES = 0, EDITOR = 1, BUILD = 2;
    private static final String[] SYMBOLS = {"{", "}", "(", ")", ";", ".", "=", "\"", "<", ">", "/",
            "[", "]", "+", "-", "!", "&", "|", ":", "@"};

    private static final class Node {
        final File file;
        final int depth;
        final boolean directory;

        Node(File file, int depth) {
            this.file = file;
            this.depth = depth;
            this.directory = file.isDirectory();
        }
    }

    private final Ui ui;
    private final Workspace workspace;
    private final Consumer<File> install;
    public final View view;

    private final View[] pages = new View[3];
    private final TextView[] pageTabs = new TextView[3];
    private int page = FILES;
    private ImageView run;

    private final List<Node> nodes = new ArrayList<>();
    private final Set<String> expanded = new HashSet<>();
    private final Tree tree = new Tree();

    private LinearLayout fileTabs;
    private FrameLayout editorHost;
    private TextView status, placeholder;
    private View editor;

    private TextView logView, buildButton, installButton, dependencyButton;
    private ScrollView logScroll;
    private Switch androidx;

    public ProjectScreen(Activity activity, File project, Runnable back, Consumer<File> install) {
        this.ui = new Ui(activity);
        this.workspace = new Workspace(activity, project);
        this.install = install;

        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.background);

        LinearLayout bar = ui.row();
        bar.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), 0);
        bar.addView(ui.iconButton(R.drawable.ic_back, "Projects", back), Ui.size(ui.dp(48), ui.dp(48)));
        TextView title = ui.line(Projects.label(project), 19, ui.text);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        bar.addView(title, ui.margins(Ui.weighted(0, Ui.WRAP), 8, 0, 8, 0));
        run = ui.iconButton(R.drawable.ic_play, "Build", () -> {
            if (workspace.building) workspace.cancel();
            else startBuild();
        });
        bar.addView(run, Ui.size(ui.dp(48), ui.dp(48)));
        root.addView(bar);

        LinearLayout tabs = ui.row();
        tabs.setPadding(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3));
        tabs.setBackground(ui.round(ui.field, 14));
        String[] names = {"Files", "Editor", "Build"};
        for (int i = 0; i < names.length; i++) {
            int index = i;
            pageTabs[i] = ui.label(names[i], 14, ui.text);
            pageTabs[i].setGravity(Gravity.CENTER);
            pageTabs[i].setOnClickListener(v -> show(index));
            tabs.addView(pageTabs[i], Ui.weighted(0, ui.dp(36)));
        }
        root.addView(tabs, ui.margins(Ui.size(Ui.MATCH, Ui.WRAP), 12, 6, 12, 6));

        FrameLayout host = new FrameLayout(activity);
        pages[FILES] = filesPage();
        pages[EDITOR] = editorPage();
        pages[BUILD] = buildPage();
        for (View p : pages) host.addView(p);
        root.addView(host, Ui.weighted(Ui.MATCH, 0));
        view = root;

        expandAll(project, 0);
        refreshTree();
        show(FILES);
        tabsChanged();
        buildChanged();
        workspace.attach(this);
    }

    /** @return true when the screen used the back press itself */
    public boolean back() {
        if (page == FILES) return false;
        show(FILES);
        return true;
    }

    public void pause() { workspace.saveAll(); }

    public void resume() {
        workspace.reloadFromDisk();
        refreshTree();
    }

    public void dispose() { workspace.dispose(); }

    public File project() { return workspace.project; }

    private void show(int which) {
        page = which;
        if (which != EDITOR) {
            workspace.saveAll();
            ((InputMethodManager) ui.context.getSystemService(Activity.INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(view.getWindowToken(), 0);
        }
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == which ? View.VISIBLE : View.GONE);
            pageTabs[i].setBackground(i == which ? ui.round(ui.surface, 11) : null);
            pageTabs[i].setTextColor(i == which ? ui.accent : ui.subtle);
        }
    }

    // ---- files ----

    private View filesPage() {
        LinearLayout box = ui.column();
        LinearLayout actions = ui.row();
        actions.addView(ui.button("New file", false, () -> create(workspace.project, false)), Ui.weighted(0, Ui.WRAP));
        actions.addView(ui.button("New folder", false, () -> create(workspace.project, true)),
                ui.margins(Ui.weighted(0, Ui.WRAP), 8, 0, 0, 0));
        box.addView(actions, ui.margins(Ui.size(Ui.MATCH, Ui.WRAP), 12, 0, 12, 6));
        ListView list = new ListView(ui.context);
        list.setDivider(null);
        list.setAdapter(tree);
        list.setOnItemClickListener((parent, v, position, id) -> {
            Node node = nodes.get(position);
            if (!node.directory) {
                openFile(node.file);
                return;
            }
            if (!expanded.remove(node.file.getPath())) expanded.add(node.file.getPath());
            refreshTree();
        });
        box.addView(list, Ui.weighted(Ui.MATCH, 0));
        return box;
    }

    private void openFile(File file) {
        if (workspace.open(file, () -> new CodeView(ui.context))) show(EDITOR);
    }

    /** Every folder is open on first show, like a fresh project tree. */
    private void expandAll(File dir, int depth) {
        expanded.add(dir.getPath());
        File[] children = dir.listFiles(File::isDirectory);
        if (children != null && depth < 8) for (File c : children) expandAll(c, depth + 1);
    }

    private void refreshTree() {
        nodes.clear();
        flatten(workspace.project, 0);
        tree.notifyDataSetChanged();
    }

    private void flatten(File dir, int depth) {
        File[] children = dir.listFiles();
        if (children == null) return;
        Arrays.sort(children, (a, b) -> {
            if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
            return a.getName().compareToIgnoreCase(b.getName());
        });
        for (File child : children) {
            Node node = new Node(child, depth);
            nodes.add(node);
            if (node.directory && expanded.contains(child.getPath())) flatten(child, depth + 1);
        }
    }

    private void menu(File file) {
        Dialog[] d = new Dialog[1];
        LinearLayout box = ui.column();
        if (file.isDirectory()) {
            menuItem(box, d, "New file here", () -> create(file, false));
            menuItem(box, d, "New folder here", () -> create(file, true));
        }
        menuItem(box, d, "Rename", () -> rename(file));
        menuItem(box, d, "Delete", () -> ui.confirm("Delete " + file.getName() + "?", "This can't be undone.", "Delete", () -> {
            workspace.closeUnder(file);
            try {
                Projects.delete(file);
            } catch (IOException e) {
                Ui.toast(ui.context, "Delete failed: " + e.getMessage());
            }
            refreshTree();
        }));
        d[0] = ui.sheet(file.getName(), box);
    }

    private void menuItem(LinearLayout box, Dialog[] dialog, String text, Runnable run) {
        box.addView(ui.button(text, false, () -> {
            dialog[0].dismiss();
            run.run();
        }), ui.margins(Ui.size(Ui.MATCH, Ui.WRAP), 0, 0, 0, 8));
    }

    private void askName(String title, String initial, String action, java.util.function.Predicate<String> done) {
        Dialog[] d = new Dialog[1];
        LinearLayout box = ui.column();
        EditText name = ui.input("Name", initial);
        box.addView(name, ui.margins(Ui.size(Ui.MATCH, Ui.WRAP), 0, 0, 0, 16));
        box.addView(ui.buttons(d, action, () -> done.test(name.getText().toString().trim())));
        d[0] = ui.sheet(title, box);
    }

    private void create(File parent, boolean folder) {
        askName(folder ? "New folder" : "New file", "", "Create", name -> {
            File created = new File(parent, name);
            if (!Projects.validFileName(name) || created.exists()) {
                Ui.toast(ui.context, "That name can't be used");
                return false;
            }
            try {
                if (folder) {
                    if (!created.mkdir()) throw new IOException("could not create the folder");
                    expanded.add(created.getPath());
                } else {
                    java.nio.file.Files.write(created.toPath(), Projects.template(workspace.project, created)
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
            } catch (IOException e) {
                Ui.toast(ui.context, "Failed: " + e.getMessage());
                return false;
            }
            expanded.add(parent.getPath());
            refreshTree();
            if (!folder) openFile(created);
            return true;
        });
    }

    private void rename(File file) {
        askName("Rename", file.getName(), "Rename", name -> {
            File renamed = new File(file.getParentFile(), name);
            if (!Projects.validFileName(name) || renamed.exists()) {
                Ui.toast(ui.context, "That name can't be used");
                return false;
            }
            workspace.closeUnder(file);
            if (!file.renameTo(renamed)) Ui.toast(ui.context, "Rename failed");
            else if (renamed.isDirectory()) expandAll(renamed, 0);
            refreshTree();
            return true;
        });
    }

    private final class Tree extends BaseAdapter {
        @Override public int getCount() { return nodes.size(); }
        @Override public Node getItem(int i) { return nodes.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int position, View reuse, ViewGroup parent) {
            Row row = reuse == null ? new Row() : (Row) reuse.getTag();
            Node node = nodes.get(position);
            row.root.setPadding(ui.dp(18 + node.depth * 18), 0, ui.dp(4), 0);
            row.icon.setImageResource(node.directory ? R.drawable.ic_folder : R.drawable.ic_file);
            row.icon.setImageTintList(ColorStateList.valueOf(node.directory ? ui.accent : ui.subtle));
            row.name.setText(node.file.getName());
            row.more.setOnClickListener(v -> menu(node.file));
            return row.root;
        }
    }

    private final class Row {
        final LinearLayout root = ui.row();
        final ImageView icon = ui.icon(R.drawable.ic_file, ui.subtle, null);
        final TextView name = ui.line("", 15, ui.text);
        final ImageView more = ui.iconButton(R.drawable.ic_more, "File actions", () -> {});

        Row() {
            // Keeps the row itself clickable although it holds a button.
            root.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            more.setFocusable(false);
            root.addView(icon, Ui.size(ui.dp(20), ui.dp(20)));
            root.addView(name, ui.margins(Ui.weighted(0, Ui.WRAP), 12, 0, 8, 0));
            root.addView(more, Ui.size(ui.dp(44), ui.dp(44)));
            root.setTag(this);
        }
    }

    // ---- editor ----

    private View editorPage() {
        FrameLayout outer = new FrameLayout(ui.context);
        placeholder = ui.label("Open a file from the Files tab", 15, ui.subtle);
        placeholder.setGravity(Gravity.CENTER);
        outer.addView(placeholder, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));

        LinearLayout box = ui.column();
        fileTabs = ui.row();
        box.addView(scroller(fileTabs));

        LinearLayout tools = ui.row();
        tools.addView(ui.key("Save", () -> with(t -> workspace.save(t))));
        tools.addView(ui.key("Undo", () -> with(t -> t.view.undo())));
        tools.addView(ui.key("Format", workspace::format));
        tools.addView(ui.key("Select all", () -> with(t -> t.view.selectAll())));
        tools.addView(ui.key("Copy", () -> with(t -> t.view.copy())));
        tools.addView(ui.key("Cut", () -> with(t -> t.view.cut())));
        tools.addView(ui.key("Paste", () -> with(t -> t.view.paste())));
        box.addView(scroller(tools));

        editorHost = new FrameLayout(ui.context);
        box.addView(editorHost, Ui.weighted(Ui.MATCH, 0));

        LinearLayout symbols = ui.row();
        symbols.addView(ui.key("Tab", () -> with(t -> t.view.indent())));
        for (String s : SYMBOLS) symbols.addView(ui.key(s, () -> with(t -> t.view.insert(s))));
        box.addView(scroller(symbols));

        status = ui.line("", 12, ui.subtle);
        status.setTypeface(Typeface.MONOSPACE);
        status.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(6));
        box.addView(status);
        editor = box;
        outer.addView(box);
        return outer;
    }

    private HorizontalScrollView scroller(View content) {
        HorizontalScrollView s = new HorizontalScrollView(ui.context);
        s.setHorizontalScrollBarEnabled(false);
        s.addView(content);
        return s;
    }

    private void with(Consumer<Workspace.Tab> action) {
        if (workspace.active != null) action.accept(workspace.active);
    }

    @Override
    public void tabsChanged() {
        Workspace.Tab active = workspace.active;
        editor.setVisibility(active == null ? View.GONE : View.VISIBLE);
        placeholder.setVisibility(active == null ? View.VISIBLE : View.GONE);
        fileTabs.removeAllViews();
        for (Workspace.Tab tab : workspace.tabs) {
            LinearLayout chip = ui.row();
            if (tab == active) chip.setBackground(ui.round(ui.surface, 10));
            TextView name = ui.key((tab.view.modified ? "● " : "") + tab.file.getName(), () -> workspace.select(tab));
            name.setTextColor(tab == active ? ui.accent : ui.text);
            chip.addView(name);
            TextView close = ui.key("×", () -> workspace.close(tab));
            close.setTextColor(ui.subtle);
            chip.addView(close);
            fileTabs.addView(chip);
        }
        if (active == null) {
            editorHost.removeAllViews();
        } else if (editorHost.getChildAt(0) != active.view) {
            editorHost.removeAllViews();
            editorHost.addView(active.view);
        }
        cursorMoved();
    }

    @Override
    public void cursorMoved() {
        status.setText(workspace.active == null ? "" : workspace.active.view.position());
    }

    // ---- build ----

    private View buildPage() {
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(12), 0, ui.dp(12), ui.dp(12));
        androidx = new Switch(ui.context);
        androidx.setText("AndroidX (AppCompat)");
        androidx.setTextColor(ui.text);
        androidx.setTextSize(15);
        androidx.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
        androidx.setBackground(ui.round(ui.surface, 16));
        androidx.setChecked(Projects.usesAndroidx(workspace.project));
        androidx.setOnCheckedChangeListener((v, on) -> {
            if (on == Projects.usesAndroidx(workspace.project)) return;
            try {
                workspace.saveAll();
                Projects.setUsesAndroidx(workspace.project, on);
                workspace.reloadFromDisk();
            } catch (IOException e) {
                Ui.toast(ui.context, "Could not update config.json: " + e.getMessage());
            }
        });
        box.addView(androidx, Ui.size(Ui.MATCH, Ui.WRAP));

        dependencyButton = ui.button("Libraries", false, this::dependencies);
        box.addView(dependencyButton, ui.margins(Ui.size(Ui.MATCH, Ui.WRAP), 0, 10, 0, 0));

        LinearLayout buttons = ui.row();
        buildButton = ui.button("Build APK", true, () -> {
            if (workspace.building) workspace.cancel();
            else startBuild();
        });
        installButton = ui.button("Install", false, () -> {
            if (workspace.apk != null) install.accept(workspace.apk);
        });
        buttons.addView(buildButton, Ui.weighted(0, Ui.WRAP));
        buttons.addView(installButton, ui.margins(Ui.weighted(0, Ui.WRAP), 10, 0, 0, 0));
        box.addView(buttons, ui.margins(Ui.size(Ui.MATCH, Ui.WRAP), 0, 10, 0, 10));

        logView = ui.label("", 11, ui.text);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logView.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        logScroll = new ScrollView(ui.context);
        logScroll.setFillViewport(true);
        logScroll.setBackground(ui.round(ui.surface, 16));
        logScroll.addView(logView);
        box.addView(logScroll, Ui.weighted(Ui.MATCH, 0));
        return box;
    }

    /** Picks which of the downloaded libraries this project uses. */
    private void dependencies() {
        workspace.saveAll();
        List<String> chosen;
        List<String> all;
        try {
            chosen = new ArrayList<>(ProjectConfig.dependencies(workspace.project));
            all = Libraries.list(LibrariesSheet.cache(ui.context), LibrariesSheet.projects(ui.context));
        } catch (IOException e) {
            Ui.toast(ui.context, e.getMessage());
            return;
        }
        // Listed in config.json but not downloaded, as in an imported project: still shown.
        for (String item : chosen) if (!all.contains(item)) all.add(item);

        Dialog[] d = new Dialog[1];
        LinearLayout box = ui.column();
        LinearLayout rows = ui.column();
        List<CheckBox> checks = new ArrayList<>();
        for (String item : all) {
            CheckBox check = new CheckBox(ui.context);
            check.setText(item);
            check.setTextSize(14);
            check.setTextColor(ui.text);
            check.setButtonTintList(ColorStateList.valueOf(ui.accent));
            check.setChecked(chosen.contains(item));
            check.setPadding(ui.dp(6), ui.dp(10), 0, ui.dp(10));
            // one version of a library per project
            check.setOnCheckedChangeListener((view, on) -> {
                if (!on) return;
                for (CheckBox other : checks) {
                    if (other != view && Libraries.library(other.getText().toString()).equals(Libraries.library(item))) {
                        other.setChecked(false);
                    }
                }
            });
            checks.add(check);
            rows.addView(check);
        }
        if (all.isEmpty()) rows.addView(ui.label("No libraries downloaded yet.", 14, ui.subtle));
        ScrollView scroll = new ScrollView(ui.context);
        scroll.addView(rows);
        // Long lists scroll, so the buttons stay on screen.
        box.addView(scroll, Ui.size(Ui.MATCH, all.size() > 5 ? ui.dp(260) : Ui.WRAP));
        LinearLayout buttons = ui.row();
        buttons.addView(ui.button("Download more", false, () -> {
            d[0].dismiss();
            LibrariesSheet.show(ui);
        }), Ui.weighted(0, Ui.WRAP));
        buttons.addView(ui.button("Apply", true, () -> {
            List<String> picked = new ArrayList<>();
            for (CheckBox check : checks) {
                String item = check.getText().toString();
                // Keep lines Dependencies can't read out of config.json.
                if (check.isChecked() && Dependencies.parse(item) != null) picked.add(item);
            }
            if (save(picked)) {
                d[0].dismiss();
                logView.setText("");
                workspace.sync();
            }
        }), ui.margins(Ui.weighted(0, Ui.WRAP), 12, 0, 0, 0));
        box.addView(buttons, ui.margins(Ui.size(Ui.MATCH, Ui.WRAP), 0, 12, 0, 0));
        d[0] = ui.sheet("Project libraries", box);
    }

    private boolean save(List<String> dependencies) {
        try {
            ProjectConfig.set_dependencies(workspace.project, dependencies);
        } catch (IOException e) {
            Ui.toast(ui.context, "Could not update config.json: " + e.getMessage());
            return false;
        }
        workspace.reloadFromDisk();
        return true;
    }

    private void startBuild() {
        show(BUILD);
        workspace.saveAll();
        // config.json may have been edited by hand, so read the switch from it again.
        boolean on = Projects.usesAndroidx(workspace.project);
        androidx.setChecked(on);
        logView.setText("");
        workspace.build(on);
    }

    @Override
    public void logAdded(String line) {
        logView.append(line + "\n");
        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
    }

    @Override
    public void buildChanged() {
        buildButton.setText(workspace.building ? "Cancel" : "Build APK");
        run.setImageResource(workspace.building ? R.drawable.ic_stop : R.drawable.ic_play);
        run.setContentDescription(workspace.building ? "Cancel build" : "Build");
        Ui.enable(androidx, !workspace.building);
        Ui.enable(dependencyButton, !workspace.building);
        Ui.enable(installButton, workspace.apk != null && !workspace.building);
    }
}
