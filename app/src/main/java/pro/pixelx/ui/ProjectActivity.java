package pro.pixelx.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.webkit.MimeTypeMap;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import androidx.core.content.FileProvider;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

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

    private final Handler main = new Handler(Looper.getMainLooper());
    /** Copies, moves and zips run here, one at a time, so the screen never freezes. */
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    /** Image thumbnails decode off the UI thread with a small in-memory cache. */
    private final ExecutorService thumbs = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> thumbCache = new LruCache<String, Bitmap>(4 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };
    /** One watcher per folder on screen: Android mixes up two watchers of the same folder. */
    private final Map<String, FileObserver> watched = new HashMap<>();
    private final Runnable reload = this::refresh;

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
        click(R.id.select_all, () -> active.selectAll());
        click(R.id.select_invert, () -> active.invert());
        click(R.id.select_close, () -> active.unselect());
        click(R.id.select_range, () -> active.selectBetween());
        click(R.id.select_type, () -> active.selectType());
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
        return value != null && new File(value).isDirectory() && inside(new File(value)) ? new File(value) : project;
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
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        Installer.onActivityResult(this, requestCode, resultCode);
    }

    @Override
    protected void onPause() {
        main.removeCallbacks(reload);
        for (FileObserver o : watched.values()) o.stopWatching();
        watched.clear();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (left != null) left.clearPreviousHighlight();
        if (right != null) right.clearPreviousHighlight();
        files.shutdown();       // a running copy still finishes
        thumbs.shutdownNow();
        thumbCache.evictAll();
        super.onDestroy();
    }

    /** Whether a file is the project folder or below it, with links followed. */
    private boolean inside(File file) {
        try {
            String root = project.getCanonicalPath(), path = file.getCanonicalPath();
            return path.equals(root) || path.startsWith(root + File.separator);
        } catch (IOException e) {
            return false;
        }
    }

    /** Reloads both sides whenever something changes in a folder they show. */
    @SuppressWarnings("deprecation")
    private void watch() {
        if (left == null || right == null) return;
        Set<String> wanted = new HashSet<>(Arrays.asList(left.dir.getPath(), right.dir.getPath()));
        for (Iterator<Map.Entry<String, FileObserver>> it = watched.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, FileObserver> entry = it.next();
            if (wanted.contains(entry.getKey()) && new File(entry.getKey()).isDirectory()) continue;
            entry.getValue().stopWatching();
            it.remove();
        }
        int changes = FileObserver.CREATE | FileObserver.DELETE | FileObserver.MOVED_FROM | FileObserver.MOVED_TO
                | FileObserver.CLOSE_WRITE;
        for (String dir : wanted) {
            if (watched.containsKey(dir)) continue;
            FileObserver observer = new FileObserver(dir, changes) {
                @Override
                public void onEvent(int event, String name) {
                    main.removeCallbacks(reload);       // many events, one reload
                    main.postDelayed(reload, 150);
                }
            };
            observer.startWatching();
            watched.put(dir, observer);
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (active != null && !active.selected.isEmpty()) active.unselect();
        else if (active != null && !active.dir.equals(project)) active.go(active.dir.getParentFile());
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
        // on the frame around the list, so it stays put while the list is pulled
        ((View) left.list.getParent()).setBackgroundColor(ui.color(left == pane ? R.color.pane_active : R.color.background));
        ((View) right.list.getParent()).setBackgroundColor(ui.color(right == pane ? R.color.pane_active : R.color.background));
        header();
    }

    /** The path, the counts and the bottom bar of the side in use. */
    private void header() {
        boolean selecting = !active.selected.isEmpty();
        findViewById(R.id.bar_normal).setVisibility(selecting ? View.GONE : View.VISIBLE);
        findViewById(R.id.bar_select).setVisibility(selecting ? View.VISIBLE : View.GONE);
        String inside = active.dir.getPath().substring(project.getPath().length());
        path.setText(project.getName() + inside + "/");
        int folders = 0, files = 0;
        for (File f : active.entries) {
            if (f == null) continue;
            if (f.isDirectory()) folders++;
            else files++;
        }
        double gb = 1024.0 * 1024 * 1024;
        summary.setText(String.format(Locale.ROOT, "Folders: %d  Files: %d  %sDisk: %.2fG/%.2fG", folders, files,
                selecting ? "Selected: " + active.selected.size() + "  " : "",
                (project.getTotalSpace() - project.getUsableSpace()) / gb, project.getTotalSpace() / gb));
    }

    private void refresh() {
        left.load();
        right.load();
        header();
        watch();
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot >= 0 && dot < name.length() - 1
                ? name.substring(dot + 1).toLowerCase(Locale.ROOT)
                : "";
    }

    private static boolean isImage(String name) {
        switch (extension(name)) {
            case "png":
            case "jpg":
            case "jpeg":
            case "webp":
            case "gif":
            case "bmp":
                return true;
            default:
                return false;
        }
    }

    private static Bitmap decodeThumb(File file, int targetPx) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), opts);
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;
            int sample = 1;
            while (opts.outWidth / (sample * 2) >= targetPx && opts.outHeight / (sample * 2) >= targetPx) {
                sample *= 2;
            }
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            return BitmapFactory.decodeFile(file.getPath(), opts);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void loadThumb(ImageView icon, File file) {
        String key = file.getPath() + ":" + file.lastModified() + ":" + file.length();
        icon.setTag(key);
        Bitmap cached = thumbCache.get(key);
        if (cached != null && !cached.isRecycled()) {
            icon.setImageTintList(null);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            icon.setImageBitmap(cached);
            return;
        }
        // Fallback custom icon while loading or if decoding fails.
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        icon.setImageResource(R.drawable.ic_file_image);
        icon.setImageTintList(ColorStateList.valueOf(0xFF6A8759));
        if (thumbs.isShutdown()) return;
        int targetPx = Math.max(1, ui.dp(24));
        thumbs.execute(() -> {
            Bitmap bmp = decodeThumb(file, targetPx);
            if (bmp == null) return;
            thumbCache.put(key, bmp);
            main.post(() -> {
                if (isDestroyed() || !key.equals(icon.getTag())) return;
                icon.setImageTintList(null);
                icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
                icon.setImageBitmap(bmp);
            });
        });
    }

    private static int fileIcon(String name) {
        switch (extension(name)) {
            case "java":
                return R.drawable.ic_file_java;
            case "kt":
            case "kts":
                return R.drawable.ic_file_kotlin;
            case "xml":
            case "html":
            case "htm":
            case "svg":
                return R.drawable.ic_file_xml;
            case "json":
                return R.drawable.ic_file_json;
            case "cpp":
            case "cc":
            case "cxx":
            case "hpp":
            case "hh":
            case "hxx":
                return R.drawable.ic_file_cpp;
            case "c":
            case "h":
                return R.drawable.ic_file_c;
            case "js":
            case "ts":
            case "py":
            case "sh":
            case "css":
            case "gradle":
            case "groovy":
            case "mk":
            case "cmake":
            case "smali":
            case "aidl":
                return R.drawable.ic_file_code;
            case "txt":
            case "md":
            case "markdown":
            case "log":
            case "properties":
            case "pro":
            case "cfg":
            case "conf":
            case "ini":
            case "yml":
            case "yaml":
            case "toml":
            case "csv":
            case "tsv":
                return R.drawable.ic_file_text;
            case "png":
            case "jpg":
            case "jpeg":
            case "webp":
            case "gif":
            case "bmp":
                return R.drawable.ic_file_image;
            case "zip":
            case "jar":
            case "aar":
            case "tar":
            case "gz":
            case "7z":
            case "rar":
                return R.drawable.ic_file_archive;
            case "apk":
            case "aab":
            case "apks":
                return R.drawable.ic_file_apk;
            case "so":
            case "dex":
            case "class":
            case "o":
            case "a":
            case "bin":
            case "elf":
            case "db":
            case "sqlite":
            case "keystore":
            case "jks":
                return R.drawable.ic_file_binary;
            default:
                return R.drawable.ic_file;
        }
    }

    private int fileTint(String name) {
        switch (extension(name)) {
            case "java":
                return 0xFFCC7832;
            case "kt":
            case "kts":
                return 0xFF9B72CF;
            case "xml":
            case "html":
            case "htm":
            case "svg":
            case "c":
            case "h":
                return 0xFF6897BB;
            case "json":
                return 0xFFFFC66D;
            case "cpp":
            case "cc":
            case "cxx":
            case "hpp":
            case "hh":
            case "hxx":
                return 0xFF4C8DFF;
            case "js":
            case "ts":
            case "py":
            case "sh":
            case "css":
            case "gradle":
            case "groovy":
            case "mk":
            case "cmake":
            case "smali":
            case "aidl":
                return 0xFF9AA7C2;
            case "png":
            case "jpg":
            case "jpeg":
            case "webp":
            case "gif":
            case "bmp":
                return 0xFF6A8759;
            case "zip":
            case "jar":
            case "aar":
            case "tar":
            case "gz":
            case "7z":
            case "rar":
                return 0xFFFFB74D;
            case "apk":
            case "aab":
            case "apks":
                return 0xFF7CB342;
            case "so":
            case "dex":
            case "class":
            case "o":
            case "a":
            case "bin":
            case "elf":
            case "db":
            case "sqlite":
            case "keystore":
            case "jks":
                return ui.color(R.color.subtle);
            default:
                return ui.color(R.color.text);
        }
    }

    /** One side: a folder of the project with its own history. */
    private final class Pane extends BaseAdapter {
        final ListView list;
        final List<File> entries = new ArrayList<>();     // null stands for ".."
        final ArrayDeque<File> back = new ArrayDeque<>(), forward = new ArrayDeque<>();
        private final SimpleDateFormat date = new SimpleDateFormat("yy-MM-dd HH:mm", Locale.ROOT);
        /** Not empty means this side is selecting: a tap then selects instead of opening. */
        final Set<File> selected = new LinkedHashSet<>();
        private File highlighted;
        private int highlightColor;
        private ValueAnimator highlightAnim;
        private Runnable startHighlight;
        private File anchor;       // where a swipe's range starts
        File dir;

        Pane(ListView list, File dir) {
            this.list = list;
            this.dir = dir;
            list.setSelector(android.R.color.transparent);
            list.setAdapter(this);
            list.setOnTouchListener((v, e) -> {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN && active != this) activate(this);
                return false;
            });
            list.setOnItemClickListener((parent, v, position, id) -> {
                File file = entries.get(position);
                if (file != null && !selected.isEmpty()) toggle(file);
                else open(file);
            });
            list.setOnItemLongClickListener((parent, v, position, id) -> {
                File file = entries.get(position);
                if (file == null) return true;
                fileMenu(selected.contains(file) ? new ArrayList<>(selected) : Collections.singletonList(file));
                return true;
            });
            ((PaneLayout) list.getParent()).gestures = new PaneLayout.Gestures() {
                @Override public void refresh() {
                    ProjectActivity.this.refresh();
                }

                @Override public void swiped(int position) {
                    swipe(position);
                }
            };
            load();
        }

        void load() {
            while (!dir.equals(project) && !(dir.isDirectory() && inside(dir))) dir = dir.getParentFile();
            entries.clear();
            if (!dir.equals(project)) entries.add(null);
            File[] children = dir.listFiles();
            if (children != null) {
                Arrays.sort(children, (a, b) -> {
                    if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                    return a.getName().compareToIgnoreCase(b.getName());
                });
                for (File child : children) if (inside(child)) entries.add(child);    // no links out
            }
            selected.retainAll(new HashSet<>(entries));
            notifyDataSetChanged();
        }

        private void toggle(File file) {
            if (!selected.remove(file)) {
                selected.add(file);
                anchor = file;
            }
            selectionChanged();
        }

        /** The first swipe selects a row; the next ones everything from the last one to here. */
        private void swipe(int position) {
            if (position < 0 || position >= entries.size() || entries.get(position) == null) return;
            File file = entries.get(position);
            activate(this);
            int from = selected.isEmpty() ? -1 : entries.indexOf(anchor);
            if (from < 0) selected.add(file);
            else select(from, position);
            anchor = file;
            selectionChanged();
        }

        private void select(int a, int b) {
            for (int i = Math.min(a, b); i <= Math.max(a, b); i++) {
                if (entries.get(i) != null) selected.add(entries.get(i));
            }
        }

        void selectAll() {
            for (File f : entries) if (f != null) selected.add(f);
            selectionChanged();
        }

        void invert() {
            for (File f : entries) if (f != null && !selected.remove(f)) selected.add(f);
            selectionChanged();
        }

        void unselect() {
            selected.clear();
            selectionChanged();
        }

        /** Everything from the first selected row to the last. */
        void selectBetween() {
            int first = -1, last = -1;
            for (int i = 0; i < entries.size(); i++) {
                if (!selected.contains(entries.get(i))) continue;
                if (first < 0) first = i;
                last = i;
            }
            if (first >= 0) select(first, last);
            selectionChanged();
        }

        /** Every file with the extension of a selected one; folders if a folder is selected. */
        void selectType() {
            Set<String> types = new HashSet<>();
            for (File f : selected) types.add(f.isDirectory() ? "/" : extension(f.getName()));
            for (File f : entries) {
                if (f != null && types.contains(f.isDirectory() ? "/" : extension(f.getName()))) selected.add(f);
            }
            selectionChanged();
        }

        private void selectionChanged() {
            notifyDataSetChanged();
            header();
        }

        private void show(File next) {
            File previous = dir;
            selected.clear();
            clearPreviousHighlight();
            dir = next;
            load();
            if (previous != null && next.equals(previous.getParentFile())) {
                highlightPrevious(previous);
            } else {
                list.setSelection(0);
            }
            activate(this);
            watch();
        }

        void clearPreviousHighlight() {
            if (startHighlight != null) {
                list.removeCallbacks(startHighlight);
                startHighlight = null;
            }
            if (highlightAnim != null) {
                highlightAnim.cancel();
                highlightAnim = null;
            }
            highlighted = null;
            highlightColor = 0;
        }

        private void applyHighlightColor(File target, int color) {
            int index = entries.indexOf(target);
            if (index < 0) return;
            int childIdx = index - list.getFirstVisiblePosition();
            if (childIdx >= 0 && childIdx < list.getChildCount()) {
                View row = list.getChildAt(childIdx);
                if (row != null && !selected.contains(target)) row.setBackgroundColor(color);
            }
        }

        /** Pulses the folder row we just navigated back from smoothly 0% -> 10% -> 0% opacity. */
        private void highlightPrevious(File target) {
            int index = entries.indexOf(target);
            if (index < 0) {
                list.setSelection(0);
                return;
            }
            highlighted = target;
            highlightColor = 0;
            list.setSelection(index);
            int baseColor = ui.color(R.color.ripple_file);
            int maxAlpha = Color.alpha(baseColor);
            int rgb = baseColor & 0x00FFFFFF;
            startHighlight = () -> {
                startHighlight = null;
                if (isDestroyed() || !target.equals(highlighted)) return;
                highlightAnim = ValueAnimator.ofFloat(0f, 1f, 0f);
                highlightAnim.setDuration(320);
                highlightAnim.setInterpolator(new AccelerateDecelerateInterpolator());
                highlightAnim.addUpdateListener(anim -> {
                    float factor = (Float) anim.getAnimatedValue();
                    int alpha = Math.round(maxAlpha * factor);
                    highlightColor = (alpha << 24) | rgb;
                    applyHighlightColor(target, highlightColor);
                });
                highlightAnim.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        if (target.equals(highlighted)) {
                            applyHighlightColor(target, 0);
                            highlighted = null;
                            highlightColor = 0;
                        }
                        if (highlightAnim == animation) highlightAnim = null;
                    }
                });
                highlightAnim.start();
            };
            list.post(startHighlight);
        }

        void go(File next) {
            if (next.equals(dir) || !inside(next)) return;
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
            row.setTranslationX(0);
            row.setAlpha(1f);
            int bg = 0;
            if (file != null && selected.contains(file)) bg = ui.color(R.color.selected);
            else if (file != null && file.equals(highlighted)) bg = highlightColor;
            row.setBackgroundColor(bg);
            boolean folder = file == null || file.isDirectory();
            ImageView icon = row.findViewById(R.id.icon);
            if (!folder && isImage(file.getName())) {
                icon.setBackgroundResource(R.drawable.bg_tile);
                loadThumb(icon, file);
            } else {
                int iconRes = folder ? R.drawable.ic_folder : fileIcon(file.getName());
                boolean unspecifiedFile = !folder && iconRes == R.drawable.ic_file;
                icon.setBackgroundResource(unspecifiedFile ? R.drawable.bg_tile_file : R.drawable.bg_tile);
                icon.setTag(null);
                icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
                icon.setImageResource(iconRes);
                icon.setImageTintList(ColorStateList.valueOf(folder ? ui.color(R.color.text) : fileTint(file.getName())));
            }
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

    /** The long-press menu for one file or the selection, see res/layout/dialog_file_menu.xml. */
    private void fileMenu(List<File> chosen) {
        Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View box = getLayoutInflater().inflate(R.layout.dialog_file_menu, null);
        Pane from = active;
        File target = other().dir;
        File first = chosen.get(0);
        action(d, box, R.id.copy, () -> done(from, () -> transfer(chosen, target, false)));
        action(d, box, R.id.move, () -> done(from, () -> transfer(chosen, target, true)));
        action(d, box, R.id.delete, () -> delete(from, chosen));
        action(d, box, R.id.rename, () -> done(from, () -> rename(first)));
        action(d, box, R.id.tools, () -> tools(from, chosen));
        action(d, box, R.id.compress, () -> done(from, () -> compress(chosen, target)));
        action(d, box, R.id.properties, () -> properties(chosen));
        action(d, box, R.id.share, () -> send(chosen, true));
        action(d, box, R.id.open_with, () -> send(chosen, false));
        action(d, box, R.id.bookmark, () -> done(from, () -> {
            for (File f : chosen) addBookmark(f);
        }));
        boolean files = true;
        for (File f : chosen) files &= f.isFile();
        // only files can be handed to other apps
        Ui.enable(box.findViewById(R.id.share), files);
        Ui.enable(box.findViewById(R.id.open_with), files && chosen.size() == 1);
        Ui.enable(box.findViewById(R.id.rename), chosen.size() == 1);
        d.setContentView(box);
        Window window = d.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setDimAmount(0.4f);
        d.show();
        window.setLayout(Math.min(ui.dp(320), getResources().getDisplayMetrics().widthPixels - ui.dp(32)),
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /** Acting on a selection ends it. */
    private void done(Pane from, Runnable run) {
        from.unselect();
        run.run();
    }

    private void action(Dialog dialog, View box, int id, Runnable run) {
        box.findViewById(id).setOnClickListener(v -> {
            dialog.dismiss();
            run.run();
        });
    }

    private interface Work {
        void run() throws IOException;
    }

    private void inBackground(Work work) {
        files.execute(() -> {
            String problem = null;
            try {
                work.run();
            } catch (IOException e) {
                problem = "Failed: " + e.getMessage();
            }
            String failed = problem;
            main.post(() -> {
                if (failed != null) Ui.snack(getApplicationContext(), failed);
                if (!isDestroyed()) refresh();
            });
        });
    }

    private static boolean below(File file, File folder) {
        return (file.getPath() + File.separator).startsWith(folder.getPath() + File.separator);
    }

    /** "name_copy.ext", "name_copy2.ext", ... : the first that is free. */
    private static File free(File folder, String name, String suffix) {
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot) : "";
        File out = new File(folder, base + suffix + ext);
        for (int i = 2; out.exists(); i++) out = new File(folder, base + suffix + i + ext);
        return out;
    }

    private void transfer(List<File> chosen, File target, boolean move) {
        List<File[]> plan = new ArrayList<>();
        int replaced = 0;
        for (File file : chosen) {
            if (file.isDirectory() && below(target, file)) {
                Ui.snack(this, "A folder can't go into itself");
                continue;
            }
            File to = new File(target, file.getName());
            if (to.equals(file)) {
                // both sides show the same folder
                if (move) Ui.snack(this, "Already there");
                else plan.add(new File[] {file, free(target, file.getName(), "_copy")});
            } else if (below(file, to)) {
                Ui.snack(this, "That would replace the folder it is in");
            } else {
                if (to.exists()) replaced++;
                plan.add(new File[] {file, to});
            }
        }
        if (plan.isEmpty()) return;
        Runnable run = () -> inBackground(() -> {
            for (File[] pair : plan) put(pair[0], pair[1], move);
        });
        if (replaced == 0) run.run();
        else ui.confirm(replaced == 1 ? "Replace 1 item?" : "Replace " + replaced + " items?",
                "They already exist on the other side.", "Replace", run);
    }

    /** Copies or moves, replacing {@code to} only once the new one is complete. */
    private void put(File file, File to, boolean move) throws IOException {
        File ready = file;
        if (!move) {
            ready = free(to.getParentFile(), to.getName(), ".part");
            try {
                copy(file, ready);
            } catch (IOException e) {
                Projects.delete(ready);
                throw e;
            }
        }
        if (to.exists()) Projects.delete(to);
        if (!ready.renameTo(to)) throw new IOException("could not create " + to.getName());
        if (move) retab(file, to);
    }

    private void copy(File from, File to) throws IOException {
        if (!inside(from)) return;
        if (!from.isDirectory()) {
            Files.copy(from.toPath(), to.toPath());
            return;
        }
        if (!to.mkdir()) throw new IOException("could not create " + to.getName());
        File[] children = from.listFiles();
        if (children != null) for (File child : children) copy(child, new File(to, child.getName()));
    }

    /** Keeps the editor's tabs pointing at files that were moved or renamed. */
    private void retab(File from, File to) {
        SharedPreferences tabs = getSharedPreferences("editor_tabs", MODE_PRIVATE);
        StringBuilder out = new StringBuilder();
        for (String line : tabs.getString(project.getPath(), "").split("\n")) {
            if (line.isEmpty()) continue;
            boolean moved = below(new File(line), from);
            out.append(moved ? to.getPath() + line.substring(from.getPath().length()) : line).append('\n');
        }
        tabs.edit().putString(project.getPath(), out.toString()).apply();
    }

    private void delete(Pane from, List<File> chosen) {
        String what = chosen.size() == 1 ? chosen.get(0).getName() : chosen.size() + " items";
        ui.confirm("Delete " + what + "?", "This can't be undone.", "Delete", () -> {
            from.unselect();
            inBackground(() -> {
                for (File file : chosen) Projects.delete(file);
            });
        });
    }

    private void compress(List<File> chosen, File target) {
        File first = chosen.get(0);
        String name = (chosen.size() == 1 ? first.getName() : first.getParentFile().getName()) + ".zip";
        File zip = new File(target, name);
        File out = zip.exists() ? free(target, name, "_") : zip;
        inBackground(() -> {
            try (ZipOutputStream stream = new ZipOutputStream(Files.newOutputStream(out.toPath()))) {
                for (File file : chosen) zip(stream, file, file.getName(), out);
            }
        });
    }

    private void zip(ZipOutputStream out, File from, String name, File self) throws IOException {
        if (from.equals(self) || !inside(from)) return;
        if (from.isDirectory()) {
            out.putNextEntry(new ZipEntry(name + "/"));
            File[] children = from.listFiles();
            if (children != null) for (File c : children) zip(out, c, name + "/" + c.getName(), self);
            return;
        }
        out.putNextEntry(new ZipEntry(name));
        Files.copy(from.toPath(), out);
    }

    private String relative(File file) {
        return project.getName() + file.getPath().substring(project.getPath().length());
    }

    private static long size(File file) {
        if (!file.isDirectory()) return file.length();
        long total = 0;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) total += size(child);
        return total;
    }

    private void properties(List<File> chosen) {
        View note = ui.inflate(R.layout.item_note);
        File file = chosen.get(0);
        String text;
        if (chosen.size() == 1) {
            text = "Path: " + relative(file)
                    + (file.isDirectory() ? "\nFolder" : "\nSize: " + file.length() + " bytes")
                    + "\nModified: " + new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
                    .format(new Date(file.lastModified()));
        } else {
            int folders = 0;
            long total = 0;
            for (File f : chosen) {
                if (f.isDirectory()) folders++;
                total += size(f);
            }
            text = "Folders: " + folders + "\nFiles: " + (chosen.size() - folders) + "\nSize: " + total + " bytes";
        }
        ((TextView) note).setText(text);
        ui.sheet(chosen.size() == 1 ? file.getName() : chosen.size() + " items", note);
    }

    private void tools(Pane from, List<File> chosen) {
        Dialog[] d = new Dialog[1];
        LinearLayout box = (LinearLayout) ui.inflate(R.layout.sheet_menu);
        menuItem(box, d, "Duplicate", () -> done(from, () -> inBackground(() -> {
            for (File f : chosen) put(f, free(f.getParentFile(), f.getName(), "_copy"), false);
        })));
        menuItem(box, d, chosen.size() == 1 ? "Copy path" : "Copy paths", () -> {
            StringBuilder paths = new StringBuilder();
            for (File f : chosen) paths.append(paths.length() > 0 ? "\n" : "").append(relative(f));
            ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                    .setPrimaryClip(ClipData.newPlainText("path", paths));
        });
        d[0] = ui.sheet("Tools", box);
    }

    /** Shares files, or opens one with another app. */
    private void send(List<File> chosen, boolean share) {
        String name = chosen.get(0).getName();
        String type = chosen.size() > 1 ? "*/*" : MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT));
        if (type == null) type = "text/plain";
        try {
            ArrayList<Uri> uris = new ArrayList<>();
            for (File f : chosen) uris.add(FileProvider.getUriForFile(this, "pro.pixelx.files", f));
            Intent intent;
            if (!share) intent = new Intent(Intent.ACTION_VIEW).setDataAndType(uris.get(0), type);
            else if (uris.size() == 1) intent = new Intent(Intent.ACTION_SEND).setType(type)
                    .putExtra(Intent.EXTRA_STREAM, uris.get(0));
            else intent = new Intent(Intent.ACTION_SEND_MULTIPLE).setType(type)
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
            ClipData clip = ClipData.newRawUri(name, uris.get(0));
            for (int i = 1; i < uris.size(); i++) clip.addItem(new ClipData.Item(uris.get(i)));
            intent.setClipData(clip);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, name));
        } catch (IllegalArgumentException | ActivityNotFoundException e) {
            Ui.snack(this, "No app can take this file");
        }
    }

    private Set<String> bookmarks() {
        return new TreeSet<>(getSharedPreferences("bookmarks", MODE_PRIVATE)
                .getStringSet(project.getName(), new HashSet<>()));
    }

    private void saveBookmarks(Set<String> all) {
        getSharedPreferences("bookmarks", MODE_PRIVATE).edit().putStringSet(project.getName(), all).apply();
    }

    /** Remembers a folder (for a file, the folder it is in); listed in the three-dot menu. */
    private void addBookmark(File file) {
        File folder = file.isDirectory() ? file : file.getParentFile();
        Set<String> all = bookmarks();
        all.add(folder.getPath().substring(project.getPath().length()));
        saveBookmarks(all);
        Ui.snack(this, "Bookmarked " + relative(folder));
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
                Ui.snack(this, "That name can't be used");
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
                Ui.snack(this, "Failed: " + e.getMessage());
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
                Ui.snack(this, "That name can't be used");
                return false;
            }
            if (!file.renameTo(renamed)) Ui.snack(this, "Rename failed");
            else retab(file, renamed);
            refresh();
            return true;
        });
    }

    private void projectMenu() {
        Dialog[] d = new Dialog[1];
        LinearLayout box = (LinearLayout) ui.inflate(R.layout.sheet_menu);
        section(box, "Project");
        drawerItem(box, d, R.drawable.ic_play, getString(R.string.build_apk),
                () -> BuildDialog.build(this, project));
        drawerItem(box, d, R.drawable.ic_library, getString(R.string.libraries), this::dependencies);
        Switch androidx = (Switch) ui.add(box, R.layout.item_library_switch);
        androidx.setText(R.string.androidx);
        androidx.setPadding(ui.dp(20), ui.dp(8), ui.dp(16), ui.dp(8));
        androidx.setChecked(Projects.usesAndroidx(project));
        androidx.setOnCheckedChangeListener((v, on) -> {
            try {
                Projects.setUsesAndroidx(project, on);
                refresh();
            } catch (IOException e) {
                Ui.snack(this, "Could not update config.json: " + e.getMessage());
            }
        });
        Set<String> marks = bookmarks();
        if (!marks.isEmpty()) section(box, "Bookmarks \u2022 hold to remove");
        for (String mark : marks) {
            File folder = new File(project.getPath() + mark);
            if (!folder.isDirectory()) continue;
            View item = drawerItem(box, d, R.drawable.ic_bookmark, relative(folder) + "/", () -> active.go(folder));
            item.setOnLongClickListener(v -> {
                Set<String> all = bookmarks();
                all.remove(mark);
                saveBookmarks(all);
                v.setVisibility(View.GONE);
                return true;
            });
        }
        d[0] = ui.drawer(Projects.label(project), box);
    }

    private void section(LinearLayout box, String title) {
        ((TextView) ui.add(box, R.layout.item_drawer_section)).setText(title);
    }

    private View drawerItem(LinearLayout box, Dialog[] drawer, int icon, String text, Runnable run) {
        TextView item = (TextView) ui.add(box, R.layout.item_drawer);
        item.setText(text);
        item.setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0);
        item.setOnClickListener(v -> {
            drawer[0].dismiss();
            run.run();
        });
        return item;
    }

    /** Picks which of the downloaded libraries this project uses. */
    private void dependencies() {
        List<String> chosen;
        List<String> all;
        try {
            chosen = new ArrayList<>(ProjectConfig.dependencies(project));
            all = Libraries.list(LibrariesSheet.cache(this), LibrariesSheet.projects(this));
        } catch (IOException e) {
            Ui.snack(this, e.getMessage());
            return;
        }
        // Listed in config.json but not downloaded, as in an imported project: still shown.
        for (String item : chosen) if (!all.contains(item)) all.add(item);

        Dialog[] d = new Dialog[1];
        View box = ui.inflate(R.layout.sheet_project_libraries);
        LinearLayout rows = box.findViewById(R.id.rows);
        List<Switch> checks = new ArrayList<>();
        for (String item : all) {
            Switch check = (Switch) ui.add(rows, R.layout.item_library_switch);
            check.setText(item);
            check.setChecked(chosen.contains(item));
            // one version of a library per project
            check.setOnCheckedChangeListener((button, on) -> {
                if (!on) return;
                for (Switch other : checks) {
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
            for (Switch check : checks) {
                String item = check.getText().toString();
                // Keep lines Dependencies can't read out of config.json.
                if (check.isChecked() && Dependencies.parse(item) != null) picked.add(item);
            }
            try {
                ProjectConfig.set_dependencies(project, picked);
            } catch (IOException e) {
                Ui.snack(this, "Could not update config.json: " + e.getMessage());
                return;
            }
            d[0].dismiss();
            refresh();
            BuildDialog.sync(this, project);
        });
        d[0] = ui.sheet("Project libraries", box);
    }
}
