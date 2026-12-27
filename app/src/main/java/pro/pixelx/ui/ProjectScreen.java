package pro.pixelx.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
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
    private MiSwitch androidx;

    public ProjectScreen(Activity activity, File project, Runnable back, Consumer<File> install) {
        this.ui = new Ui(activity);
        this.workspace = new Workspace(activity, project);
        this.install = install;

        view = ui.inflate(R.layout.screen_project);
        view.findViewById(R.id.back).setOnClickListener(v -> back.run());
        ((TextView) view.findViewById(R.id.title)).setText(Projects.label(project));
        run = view.findViewById(R.id.run);
        run.setOnClickListener(v -> {
            if (workspace.building) workspace.cancel();
            else startBuild();
        });
        int[] tabIds = {R.id.tab_files, R.id.tab_editor, R.id.tab_build};
        for (int i = 0; i < tabIds.length; i++) {
            int index = i;
            pageTabs[i] = view.findViewById(tabIds[i]);
            pageTabs[i].setOnClickListener(v -> show(index));
        }
        pages[FILES] = view.findViewById(R.id.page_files);
        pages[EDITOR] = view.findViewById(R.id.page_editor);
        pages[BUILD] = view.findViewById(R.id.page_build);
        setupFilesPage();
        setupEditorPage();
        setupBuildPage();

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
            pageTabs[i].setSelected(i == which);
        }
    }

    // ---- files ----

    private void setupFilesPage() {
        view.findViewById(R.id.new_file).setOnClickListener(v -> create(workspace.project, false));
        view.findViewById(R.id.new_folder).setOnClickListener(v -> create(workspace.project, true));
        ListView list = view.findViewById(R.id.tree);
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
        LinearLayout box = (LinearLayout) ui.inflate(R.layout.sheet_menu);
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
        TextView item = (TextView) ui.add(box, R.layout.item_menu);
        item.setText(text);
        item.setOnClickListener(v -> {
            dialog[0].dismiss();
            run.run();
        });
    }

    private void askName(String title, String initial, String action, java.util.function.Predicate<String> done) {
        Dialog[] d = new Dialog[1];
        View box = ui.inflate(R.layout.sheet_name);
        EditText name = box.findViewById(R.id.name);
        name.setText(initial);
        ui.buttons(box.findViewById(R.id.buttons), d, action, () -> done.test(name.getText().toString().trim()));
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
            View row = reuse != null ? reuse
                    : ui.context.getLayoutInflater().inflate(R.layout.item_tree, parent, false);
            Node node = nodes.get(position);
            row.setPadding(ui.dp(18 + node.depth * 18), 0, ui.dp(4), 0);
            ImageView icon = row.findViewById(R.id.icon);
            icon.setImageResource(node.directory ? R.drawable.ic_folder : R.drawable.ic_file);
            icon.setImageTintList(ColorStateList.valueOf(ui.color(node.directory ? R.color.accent : R.color.subtle)));
            ((TextView) row.findViewById(R.id.name)).setText(node.file.getName());
            row.findViewById(R.id.more).setOnClickListener(v -> menu(node.file));
            return row;
        }
    }

    // ---- editor ----

    private void setupEditorPage() {
        placeholder = view.findViewById(R.id.placeholder);
        editor = view.findViewById(R.id.editor);
        fileTabs = view.findViewById(R.id.file_tabs);
        editorHost = view.findViewById(R.id.editor_host);
        status = view.findViewById(R.id.status);

        tool(R.id.save, () -> with(t -> workspace.save(t)));
        tool(R.id.undo, () -> with(t -> t.view.undo()));
        tool(R.id.format, workspace::format);
        tool(R.id.select_all, () -> with(t -> t.view.selectAll()));
        tool(R.id.copy, () -> with(t -> t.view.copy()));
        tool(R.id.cut, () -> with(t -> t.view.cut()));
        tool(R.id.paste, () -> with(t -> t.view.paste()));

        tool(R.id.indent, () -> with(t -> t.view.indent()));
        LinearLayout symbols = view.findViewById(R.id.symbols);
        for (String s : SYMBOLS) {
            TextView key = (TextView) ui.add(symbols, R.layout.item_key);
            key.setText(s);
            key.setOnClickListener(v -> with(t -> t.view.insert(s)));
        }
    }

    private void tool(int id, Runnable click) {
        view.findViewById(id).setOnClickListener(v -> click.run());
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
            View chip = ui.add(fileTabs, R.layout.item_file_tab);
            chip.setSelected(tab == active);
            TextView name = chip.findViewById(R.id.name);
            name.setText((tab.view.modified ? "● " : "") + tab.file.getName());
            name.setTextColor(ui.color(tab == active ? R.color.accent : R.color.text));
            name.setOnClickListener(v -> workspace.select(tab));
            chip.findViewById(R.id.close).setOnClickListener(v -> workspace.close(tab));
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

    private void setupBuildPage() {
        androidx = view.findViewById(R.id.build_androidx);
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
        dependencyButton = view.findViewById(R.id.dependencies);
        dependencyButton.setOnClickListener(v -> dependencies());
        buildButton = view.findViewById(R.id.build_apk);
        buildButton.setOnClickListener(v -> {
            if (workspace.building) workspace.cancel();
            else startBuild();
        });
        installButton = view.findViewById(R.id.install);
        installButton.setOnClickListener(v -> {
            if (workspace.apk != null) install.accept(workspace.apk);
        });
        logView = view.findViewById(R.id.log);
        logScroll = view.findViewById(R.id.log_scroll);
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
        View box = ui.inflate(R.layout.sheet_project_libraries);
        LinearLayout rows = box.findViewById(R.id.rows);
        List<MiSwitch> checks = new ArrayList<>();
        for (String item : all) {
            MiSwitch check = (MiSwitch) ui.add(rows, R.layout.item_library_switch);
            check.setText(item);
            check.setChecked(chosen.contains(item));
            // one version of a library per project
            check.setOnCheckedChangeListener((button, on) -> {
                if (!on) return;
                for (MiSwitch other : checks) {
                    if (other != button && Libraries.library(other.getText().toString()).equals(Libraries.library(item))) {
                        other.setChecked(false);
                    }
                }
            });
            checks.add(check);
        }
        if (all.isEmpty()) ((TextView) ui.add(rows, R.layout.item_note)).setText(R.string.no_libraries);
        // Long lists scroll, so the buttons stay on screen.
        if (all.size() > 5) box.findViewById(R.id.scroll).getLayoutParams().height = ui.dp(260);
        box.findViewById(R.id.more).setOnClickListener(v -> {
            d[0].dismiss();
            LibrariesSheet.show(ui);
        });
        box.findViewById(R.id.apply).setOnClickListener(v -> {
            List<String> picked = new ArrayList<>();
            for (MiSwitch check : checks) {
                String item = check.getText().toString();
                // Keep lines Dependencies can't read out of config.json.
                if (check.isChecked() && Dependencies.parse(item) != null) picked.add(item);
            }
            if (save(picked)) {
                d[0].dismiss();
                logView.setText("");
                workspace.sync();
            }
        });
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
