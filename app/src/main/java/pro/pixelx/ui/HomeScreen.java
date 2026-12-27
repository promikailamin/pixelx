package pro.pixelx.ui;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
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

        LinearLayout page = ui.column();
        page.setBackgroundColor(ui.background);
        TextView title = ui.label("PixelX", 32, ui.text);
        title.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        title.setPadding(ui.dp(24), ui.dp(24), ui.dp(24), ui.dp(12));
        LinearLayout header = ui.row();
        header.addView(title, Ui.weighted(0, Ui.WRAP));
        header.addView(ui.key("Plugins", this::plugins),
                ui.margins(Ui.size(Ui.WRAP, Ui.WRAP), 0, 12, 4, 0));
        header.addView(ui.key("Libraries", () -> LibrariesSheet.show(ui)),
                ui.margins(Ui.size(Ui.WRAP, Ui.WRAP), 0, 12, 16, 0));
        page.addView(header);
        empty = ui.label("No projects yet. Tap + to create one.", 15, ui.subtle);
        empty.setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(8));
        page.addView(empty);
        ListView list = new ListView(activity);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, ui.dp(96));
        list.setAdapter(adapter);
        page.addView(list, Ui.weighted(Ui.MATCH, 0));

        FrameLayout frame = new FrameLayout(activity);
        frame.addView(page);
        ImageView add = ui.icon(R.drawable.ic_add, Color.WHITE, "New project");
        add.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));
        add.setBackground(ui.touch(ui.accent, 30));
        add.setElevation(ui.dp(6));
        add.setOnClickListener(v -> newProject());
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(ui.dp(60), ui.dp(60), Gravity.BOTTOM | Gravity.END);
        p.setMargins(0, 0, ui.dp(24), ui.dp(24));
        frame.addView(add, p);
        view = frame;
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
        LinearLayout box = ui.column();
        box.addView(ui.label("PixelX NDK: builds C/C++ in a project's jni folder.", 15, ui.text));
        String state = problem != null ? problem : "Installed, version " + NdkPlugin.version(ui.context) + ".";
        box.addView(ui.label(state, 14, problem != null ? ui.danger : ui.subtle),
                ui.margins(Ui.size(Ui.MATCH, Ui.WRAP), 0, 8, 0, 0));
        ui.sheet("Plugins", box);
    }

    private void newProject() {
        Dialog[] dialog = new Dialog[1];
        LinearLayout box = ui.column();
        EditText name = ui.input("App name", "My App");
        EditText pkg = ui.input("Package name", "com.example.myapp");
        TextView error = ui.label("", 13, ui.danger);
        MiSwitch androidx = ui.toggle();
        androidx.setText("Use AndroidX (AppCompat)");
        androidx.setTextColor(ui.text);
        androidx.setTextSize(15);
        box.addView(name, Ui.size(Ui.MATCH, Ui.WRAP));
        box.addView(pkg, ui.margins(Ui.size(Ui.MATCH, Ui.WRAP), 0, 12, 0, 0));
        box.addView(error, ui.margins(Ui.size(Ui.MATCH, Ui.WRAP), 4, 6, 0, 0));
        box.addView(androidx, ui.margins(Ui.size(Ui.MATCH, Ui.WRAP), 0, 8, 0, 0));
        MiSwitch cpp = ui.toggle();
        cpp.setText("C++ (needs PixelX NDK)");
        box.addView(cpp, ui.margins(Ui.size(Ui.MATCH, Ui.WRAP), 0, 0, 0, 16));
        pkg.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                String problem = Projects.packageError(s.toString().trim());
                error.setText(problem == null ? "" : problem);
            }
        });
        box.addView(ui.buttons(dialog, "Create", () -> {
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
        }));
        dialog[0] = ui.sheet("New project", box);
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return entries.size(); }
        @Override public Entry getItem(int i) { return entries.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int position, View reuse, ViewGroup parent) {
            Holder h = reuse == null ? new Holder() : (Holder) reuse.getTag();
            Entry e = entries.get(position);
            h.name.setText(e.label);
            h.packageName.setText(e.packageName.isEmpty() ? e.dir.getName() : e.packageName);
            h.card.setOnClickListener(v -> open.accept(e.dir));
            h.more.setOnClickListener(v -> delete(e));
            h.more.setText("Delete");
            return h.root;
        }
    }

    private final class Holder {
        final FrameLayout root = new FrameLayout(ui.context);
        final LinearLayout card = ui.row();
        final TextView name = ui.line("", 17, ui.text);
        final TextView packageName = ui.line("", 13, ui.subtle);
        final TextView more = ui.key("Delete", () -> {});

        Holder() {
            LinearLayout texts = ui.column();
            texts.addView(name);
            texts.addView(packageName);
            card.setPadding(ui.dp(18), ui.dp(14), ui.dp(8), ui.dp(14));
            card.setBackground(ui.touch(ui.surface, 18));
            card.addView(texts, Ui.weighted(0, Ui.WRAP));
            more.setTextColor(ui.danger);
            card.addView(more);
            root.setPadding(ui.dp(12), ui.dp(5), ui.dp(12), ui.dp(5));
            root.addView(card);
            root.setTag(this);
        }
    }
}
