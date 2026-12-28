package pro.pixelx.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import pro.pixelx.R;
import pro.pixelx.pipeline.Dependencies;
import pro.pixelx.pipeline.Libraries;
import pro.pixelx.pipeline.ProjectConfig;
import pro.pixelx.project.Projects;

/** One project as a two-sided file manager. */
public final class ProjectActivity extends Activity {
    public static final String EXTRA_PROJECT = "project";

    private Ui ui;
    private File project;
    private Pane left, right, active;
    private TextView path, summary;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String name = getIntent().getStringExtra(EXTRA_PROJECT);
        project = name == null ? null : new File(getFilesDir(), "projects/" + name);
        if (project == null || !project.isDirectory()) {
            finish();
            return;
        }
        ui = new Ui(this);
        Suggestions.load(this);
        setContentView(R.layout.activity_project);
        path = findViewById(R.id.path);
        summary = findViewById(R.id.summary);
        left = new Pane(findViewById(R.id.left), saved(state, "left"));
        right = new Pane(findViewById(R.id.right), saved(state, "right"));
        click(R.id.close, this::finish);
        click(R.id.run, () -> BuildDialog.build(this, project));
        click(R.id.menu, this::projectMenu);
        click(R.id.previous, () -> active.travel(active.back, active.forward));
        click(R.id.next, () -> active.travel(active.forward, active.back));
        click(R.id.add, this::addMenu);
        click(R.id.swap, () -> other().go(active.dir));
        click(R.id.up, () -> {
            if (!active.dir.equals(project)) active.go(active.dir.getParentFile());
        });
        activate(left);
    }

    private File saved(Bundle state, String key) {
        String value = state == null ? null : state.getString(key);
        return value != null && new File(value).isDirectory() ? new File(value) : project;
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (left == null) return;
        state.putString("left", left.dir.getPath());
        state.putString("right", right.dir.getPath());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (left != null) refresh();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (active != null && !active.dir.equals(project)) active.go(active.dir.getParentFile());
        else super.onBackPressed();
    }

    private void click(int id, Runnable run) {
        findViewById(id).setOnClickListener(v -> run.run());
    }

    private Pane other() {
        return active == left ? right : left;
    }

    private void activate(Pane pane) {
        active = pane;
        left.list.setBackgroundColor(ui.color(left == pane ? R.color.pane_active : R.color.background));
        right.list.setBackgroundColor(ui.color(right == pane ? R.color.pane_active : R.color.background));
        header();
    }

    private void header() {
        String inside = active.dir.getPath().substring(project.getPath().length());
        path.setText(project.getName() + inside + "/");
        int folders = 0, files = 0;
        for (File f : active.entries) {
            if (f == null) continue;
            if (f.isDirectory()) folders++;
            else files++;
        }
        double gb = 1024.0 * 1024 * 1024;
        summary.setText(String.format(Locale.ROOT, "Folders: %d  Files: %d  Disk: %.2fG/%.2fG", folders, files,
                (project.getTotalSpace() - project.getUsableSpace()) / gb, project.getTotalSpace() / gb));
    }

    private void refresh() {
        left.load();
        right.load();
        header();
    }

    /** One side: a folder of the project with its own history. */
    private final class Pane extends BaseAdapter {
        final ListView list;
        final List<File> entries = new ArrayList<>();     // null stands for ".."
        final ArrayDeque<File> back = new ArrayDeque<>(), forward = new ArrayDeque<>();
        private final SimpleDateFormat date = new SimpleDateFormat("yy-MM-dd HH:mm", Locale.ROOT);
        File dir;

        Pane(ListView list, File dir) {
            this.list = list;
            this.dir = dir;
            list.setAdapter(this);
            list.setOnTouchListener((v, e) -> {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN && active != this) activate(this);
                return false;
            });
            list.setOnItemClickListener((parent, v, position, id) -> open(entries.get(position)));
            list.setOnItemLongClickListener((parent, v, position, id) -> {
                File file = entries.get(position);
                if (file != null) fileMenu(file);
                return true;
            });
            load();
        }

        void load() {
            while (!dir.isDirectory() && !dir.equals(project)) dir = dir.getParentFile();
            entries.clear();
            if (!dir.equals(project)) entries.add(null);
            File[] children = dir.listFiles();
            if (children != null) {
                Arrays.sort(children, (a, b) -> {
                    if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                    return a.getName().compareToIgnoreCase(b.getName());
                });
                entries.addAll(Arrays.asList(children));
            }
            notifyDataSetChanged();
        }

        private void show(File next) {
            dir = next;
            load();
            list.setSelection(0);
            activate(this);
        }

        void go(File next) {
            if (next.equals(dir)) return;
            back.push(dir);
            forward.clear();
            show(next);
        }

        void travel(ArrayDeque<File> from, ArrayDeque<File> to) {
            while (!from.isEmpty()) {
                File next = from.pop();
                if (!next.isDirectory()) continue;      // deleted or renamed since
                to.push(dir);
                show(next);
                return;
            }
        }

        private void open(File file) {
            activate(this);
            if (file == null) go(dir.getParentFile());
            else if (file.isDirectory()) go(file);
            else if (file.getName().endsWith(".apk")) Installer.install(ProjectActivity.this, file);
            else startActivity(new Intent(ProjectActivity.this, EditorActivity.class)
                    .putExtra(EditorActivity.EXTRA_PROJECT, project.getPath())
                    .putExtra(EditorActivity.EXTRA_FILE, file.getPath()));
        }

        @Override public int getCount() { return entries.size(); }
        @Override public File getItem(int i) { return entries.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int position, View reuse, ViewGroup parent) {
            View row = reuse != null ? reuse : getLayoutInflater().inflate(R.layout.item_file, parent, false);
            File file = entries.get(position);
            boolean folder = file == null || file.isDirectory();
            ImageView icon = row.findViewById(R.id.icon);
            icon.setImageResource(folder ? R.drawable.ic_folder : R.drawable.ic_file);
            icon.setImageTintList(ColorStateList.valueOf(ui.color(R.color.text)));
            ((TextView) row.findViewById(R.id.name)).setText(file == null ? ".." : file.getName());
            TextView when = row.findViewById(R.id.date);
            when.setVisibility(file == null ? View.GONE : View.VISIBLE);
            if (file != null) when.setText(date.format(new Date(file.lastModified())));
            return row;
        }
    }

    // ---- menus ----

    private void menuItem(LinearLayout box, Dialog[] dialog, String text, Runnable run) {
        TextView item = (TextView) ui.add(box, R.layout.item_menu);
        item.setText(text);
        item.setOnClickListener(v -> {
            dialog[0].dismiss();
            run.run();
        });
    }

    private void addMenu() {
        Dialog[] d = new Dialog[1];
        LinearLayout box = (LinearLayout) ui.inflate(R.layout.sheet_menu);
        File in = active.dir;
        menuItem(box, d, "New file", () -> create(in, false));
        menuItem(box, d, "New folder", () -> create(in, true));
        d[0] = ui.sheet("New", box);
    }

    private void fileMenu(File file) {
        Dialog[] d = new Dialog[1];
        LinearLayout box = (LinearLayout) ui.inflate(R.layout.sheet_menu);
        File target = other().dir;
        menuItem(box, d, "Copy to other side", () -> transfer(file, target, false));
        menuItem(box, d, "Move to other side", () -> transfer(file, target, true));
        menuItem(box, d, "Rename", () -> rename(file));
        menuItem(box, d, "Delete", () -> ui.confirm("Delete " + file.getName() + "?", "This can't be undone.",
                "Delete", () -> {
                    try {
                        Projects.delete(file);
                    } catch (IOException e) {
                        Ui.toast(this, "Delete failed: " + e.getMessage());
                    }
                    refresh();
                }));
        d[0] = ui.sheet(file.getName(), box);
    }

    private void transfer(File file, File target, boolean move) {
        File to = new File(target, file.getName());
        if (to.exists() || (target.getPath() + File.separator).startsWith(file.getPath() + File.separator)) {
            Ui.toast(this, to.exists() ? "Already there" : "A folder can't go into itself");
            return;
        }
        try {
            if (!move) copy(file, to);
            else if (!file.renameTo(to)) throw new IOException("could not move");
        } catch (IOException e) {
            Ui.toast(this, "Failed: " + e.getMessage());
        }
        refresh();
    }

    private static void copy(File from, File to) throws IOException {
        if (!from.isDirectory()) {
            Files.copy(from.toPath(), to.toPath());
            return;
        }
        if (!to.mkdir()) throw new IOException("could not create " + to.getName());
        File[] children = from.listFiles();
        if (children != null) for (File child : children) copy(child, new File(to, child.getName()));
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
                Ui.toast(this, "That name can't be used");
                return false;
            }
            try {
                if (folder) {
                    if (!created.mkdir()) throw new IOException("could not create the folder");
                } else {
                    Files.write(created.toPath(),
                            Projects.template(project, created).getBytes(StandardCharsets.UTF_8));
                }
            } catch (IOException e) {
                Ui.toast(this, "Failed: " + e.getMessage());
                return false;
            }
            refresh();
            return true;
        });
    }

    private void rename(File file) {
        askName("Rename", file.getName(), "Rename", name -> {
            File renamed = new File(file.getParentFile(), name);
            if (!Projects.validFileName(name) || renamed.exists()) {
                Ui.toast(this, "That name can't be used");
                return false;
            }
            if (!file.renameTo(renamed)) Ui.toast(this, "Rename failed");
            refresh();
            return true;
        });
    }

    private void projectMenu() {
        Dialog[] d = new Dialog[1];
        LinearLayout box = (LinearLayout) ui.inflate(R.layout.sheet_menu);
        MiSwitch androidx = (MiSwitch) ui.add(box, R.layout.item_library_switch);
        androidx.setText(R.string.androidx);
        androidx.setChecked(Projects.usesAndroidx(project));
        androidx.setOnCheckedChangeListener((v, on) -> {
            try {
                Projects.setUsesAndroidx(project, on);
                refresh();
            } catch (IOException e) {
                Ui.toast(this, "Could not update config.json: " + e.getMessage());
            }
        });
        menuItem(box, d, "Libraries", this::dependencies);
        d[0] = ui.sheet(Projects.label(project), box);
    }

    /** Picks which of the downloaded libraries this project uses. */
    private void dependencies() {
        List<String> chosen;
        List<String> all;
        try {
            chosen = new ArrayList<>(ProjectConfig.dependencies(project));
            all = Libraries.list(LibrariesSheet.cache(this), LibrariesSheet.projects(this));
        } catch (IOException e) {
            Ui.toast(this, e.getMessage());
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
        ScrollView scroll = box.findViewById(R.id.scroll);
        if (all.size() > 5) scroll.getLayoutParams().height = ui.dp(260);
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
            try {
                ProjectConfig.set_dependencies(project, picked);
            } catch (IOException e) {
                Ui.toast(this, "Could not update config.json: " + e.getMessage());
                return;
            }
            d[0].dismiss();
            refresh();
            BuildDialog.sync(this, project);
        });
        d[0] = ui.sheet("Project libraries", box);
    }
}
