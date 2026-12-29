package pro.pixelx.ui;

import android.app.Activity;
import android.app.Dialog;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

import pro.pixelx.Builder;
import pro.pixelx.NdkPlugin;
import pro.pixelx.R;
import pro.pixelx.project.Projects;

/** The list of projects, with "new project" and delete. */
public final class HomeScreen {
    private static final class Entry {
        File dir;
        String label, packageName;
    }

    private final Ui ui;
    private final File root;
    private final Consumer<File> open;
    private final List<Entry> entries = new ArrayList<>();
    private final Adapter adapter = new Adapter();
    private final TextView empty;
    public final View view;

    public HomeScreen(Activity activity, File root, Consumer<File> open) {
        this.ui = new Ui(activity);
        this.root = root;
        this.open = open;

        view = ui.inflate(R.layout.screen_home);
        view.findViewById(R.id.plugins).setOnClickListener(v -> plugins());
        view.findViewById(R.id.libraries).setOnClickListener(v -> LibrariesSheet.show(ui));
        view.findViewById(R.id.settings).setOnClickListener(v -> activity.startActivity(
                new android.content.Intent(activity, SettingsActivity.class)));
        view.findViewById(R.id.add).setOnClickListener(v -> newProject());
        empty = view.findViewById(R.id.empty);
        ((ListView) view.findViewById(R.id.list)).setAdapter(adapter);
        refresh();
    }

    public void refresh() {
        entries.clear();
        File[] dirs = root.listFiles(File::isDirectory);
        if (dirs != null) {
            Arrays.sort(dirs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            for (File dir : dirs) {
                Entry e = new Entry();
                e.dir = dir;
                e.label = Projects.label(dir);
                e.packageName = Projects.packageName(dir);
                entries.add(e);
            }
        }
        empty.setVisibility(entries.isEmpty() ? View.VISIBLE : View.GONE);
        adapter.notifyDataSetChanged();
    }

    private void delete(Entry entry) {
        ui.confirm("Delete " + entry.label + "?", "All of its files are removed. This can't be undone.", "Delete", () -> {
            if (Builder.is_busy() && entry.dir.getAbsolutePath().equals(Builder.latest_project())) {
                Ui.toast(ui.context, "This project is being built");
                return;
            }
            try {
                Projects.delete(entry.dir);
                Projects.delete(new File(ui.context.getFilesDir(), "work/" + entry.dir.getName()));
            } catch (IOException e) {
                Ui.toast(ui.context, "Delete failed: " + e.getMessage());
            }
            refresh();
        });
    }

    private void plugins() {
        String problem = NdkPlugin.problem(ui.context);
        View box = ui.inflate(R.layout.sheet_plugins);
        TextView state = box.findViewById(R.id.state);
        state.setText(problem != null ? problem : "Installed, version " + NdkPlugin.version(ui.context) + ".");
        state.setTextColor(ui.color(problem != null ? R.color.danger : R.color.subtle));
        ui.sheet("Plugins", box);
    }

    private void newProject() {
        Dialog[] dialog = new Dialog[1];
        View box = ui.inflate(R.layout.sheet_new_project);
        EditText name = box.findViewById(R.id.name);
        EditText pkg = box.findViewById(R.id.package_name);
        TextView error = box.findViewById(R.id.error);
        Switch androidx = box.findViewById(R.id.androidx);
        Switch cpp = box.findViewById(R.id.cpp);
        pkg.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                String problem = Projects.packageError(s.toString().trim());
                error.setText(problem == null ? "" : problem);
            }
        });
        ui.buttons(box.findViewById(R.id.buttons), dialog, "Create", () -> {
            try {
                String label = name.getText().toString(), id = pkg.getText().toString();
                File dir = cpp.isChecked() ? Projects.createNative(root, label, id, androidx.isChecked())
                        : Projects.create(root, label, id, androidx.isChecked());
                open.accept(dir);
                return true;
            } catch (IOException e) {
                error.setText(e.getMessage());
                return false;
            }
        });
        dialog[0] = ui.sheet("New project", box);
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return entries.size(); }
        @Override public Entry getItem(int i) { return entries.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int position, View reuse, ViewGroup parent) {
            View row = reuse != null ? reuse
                    : ui.context.getLayoutInflater().inflate(R.layout.item_project, parent, false);
            Entry e = entries.get(position);
            ((TextView) row.findViewById(R.id.name)).setText(e.label);
            ((TextView) row.findViewById(R.id.package_name))
                    .setText(e.packageName.isEmpty() ? e.dir.getName() : e.packageName);
            row.findViewById(R.id.card).setOnClickListener(v -> open.accept(e.dir));
            row.findViewById(R.id.delete).setOnClickListener(v -> delete(e));
            return row;
        }
    }
}
