package pro.pixelx.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import pro.pixelx.Plugins;
import pro.pixelx.R;
import pro.pixelx.Settings;

/** Every choice the app has, in one list. */
public class SettingsActivity extends Activity {
    private Ui ui;
    private Settings settings;
    private LinearLayout list;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_settings);
        ui = new Ui(this);
        settings = new Settings(this);
        list = findViewById(R.id.list);
        findViewById(R.id.close).setOnClickListener(v -> finish());
        findViewById(R.id.libraries).setOnClickListener(v -> LibrariesSheet.show(ui));
    }

    @Override
    protected void onResume() {
        super.onResume();                  // a plugin may have been turned on, off or installed
        list.removeAllViews();
        fill();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        UpdaterSheet.onActivityResult(this, requestCode, resultCode);
    }

    private void fill() {
        header("Code completion");
        toggle("Line completion (ghost text)", Settings.GHOST);
        choice("Show ghost text after", Settings.GHOST_DELAY, 250,
                new int[]{100, 250, 500, 1000}, new String[]{"0.1 s", "0.25 s", "0.5 s", "1 s"});
        toggle("Rule-based completions & quick fixes", Settings.RULES);
        pluginToggle("AI line completion", Settings.AI, Plugins.AI);
        toggle("Suggestion list", Settings.SUGGESTIONS);
        toggle("Parameter hints", Settings.HINTS);

        header("Editor");
        toggle("Close brackets and quotes", Settings.AUTO_CLOSE);
        toggle("Symbol bar", Settings.SYMBOL_BAR);
        toggle("Show tabs", Settings.SHOW_TABS);
        choice("Text size", Settings.TEXT_SIZE, 14,
                new int[]{12, 14, 17, 20}, new String[]{"Small", "Normal", "Large", "Extra large"});
        choice("Files kept in tabs", Settings.TABS, 10,
                new int[]{5, 10, 20}, new String[]{"5", "10", "20"});

        header("Problems");
        toggle("Check while typing", Settings.LIVE_CHECK);
        choice("Check after a pause of", Settings.CHECK_DELAY, 900,
                new int[]{500, 900, 2000}, new String[]{"0.5 s", "0.9 s", "2 s"});
        toggle("Show warnings", Settings.WARNINGS);
        pluginToggle("Deep C/C++ analysis", Settings.DEEP_CHECK, Plugins.NDK);

        header("Build");
        rootRunToggle();

        header("General");
        toggle("Vibration", Settings.VIBRATION);
        action("Updates (PixelX & plugins)", () -> UpdaterSheet.show(ui));
    }

    private void rootRunToggle() {
        Switch view = (Switch) getLayoutInflater().inflate(R.layout.item_library_switch, list, false);
        view.setText("Install and open after a build (root)");
        view.setChecked(settings.rootRun());
        view.setOnCheckedChangeListener((v, on) -> {
            settings.set(Settings.ROOT_RUN, on);
            if (!on) return;
            RootInstaller.check(new RootInstaller.Callback() {
                @Override public void onSuccess() {}
                @Override public void onFallback(String reason) {
                    view.setChecked(false);
                    Ui.snack(SettingsActivity.this, reason);
                }
            });
        });
        list.addView(view);
    }

    private void header(String text) {
        TextView view = (TextView) getLayoutInflater().inflate(R.layout.item_setting_header, list, false);
        view.setText(text);
        list.addView(view);
    }

    private void action(String title, Runnable run) {
        TextView view = (TextView) getLayoutInflater().inflate(R.layout.item_setting_choice, list, false);
        view.setText(title);
        view.setOnClickListener(v -> run.run());
        list.addView(view);
    }

    /** A switch that only works with a plugin; without it, greyed out and saying why. */
    private void pluginToggle(String title, String key, Plugins plugin) {
        Switch view = toggle(title, key);
        String problem = plugin.problem(this);
        if (problem == null) return;
        view.setText(title + "\n" + problem);
        view.setOnCheckedChangeListener(null);
        view.setChecked(false);
        Ui.enable(view, false);
    }

    private Switch toggle(String title, String key) {
        Switch view = (Switch) getLayoutInflater().inflate(R.layout.item_library_switch, list, false);
        view.setText(title);
        view.setChecked(settings.on(key));
        view.setOnCheckedChangeListener((v, on) -> settings.set(key, on));
        list.addView(view);
        return view;
    }

    private void choice(String title, String key, int fallback, int[] values, String[] names) {
        TextView view = (TextView) getLayoutInflater().inflate(R.layout.item_setting_choice, list, false);
        Runnable show = () -> {
            int now = settings.number(key, fallback);
            String name = String.valueOf(now);
            for (int i = 0; i < values.length; i++) if (values[i] == now) name = names[i];
            view.setText(title + ":  " + name);
        };
        show.run();
        view.setOnClickListener(v -> {
            Dialog[] dialog = new Dialog[1];
            LinearLayout box = (LinearLayout) ui.inflate(R.layout.sheet_menu);
            for (int i = 0; i < values.length; i++) {
                int value = values[i];
                TextView item = (TextView) getLayoutInflater().inflate(R.layout.item_menu, box, false);
                item.setText(names[i]);
                item.setOnClickListener(x -> {
                    settings.set(key, value);
                    show.run();
                    dialog[0].dismiss();
                });
                box.addView(item);
            }
            dialog[0] = ui.sheet(title, box);
        });
        list.addView(view);
    }
}
