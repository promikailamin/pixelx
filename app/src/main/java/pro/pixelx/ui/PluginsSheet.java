package pro.pixelx.ui;

import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import pro.pixelx.Plugins;
import pro.pixelx.R;

/** Every plugin PixelX can use: what is installed, and a switch to turn each one off. */
final class PluginsSheet {
    private final Ui ui;
    private final LinearLayout list;

    private PluginsSheet(Ui ui, LinearLayout list) {
        this.ui = ui;
        this.list = list;
    }

    static void show(Ui ui) {
        LinearLayout list = (LinearLayout) ui.inflate(R.layout.sheet_menu);
        ScrollView scroll = new ScrollView(ui.context);
        scroll.addView(list);
        PluginsSheet sheet = new PluginsSheet(ui, list);
        sheet.fill();
        Dialog d = ui.tallSheet(ui.context.getString(R.string.plugins), scroll);
        // Plugins are installed and removed in other apps: look again on the way back.
        ViewTreeObserver.OnWindowFocusChangeListener back = focused -> {
            if (focused) sheet.fill();
        };
        list.getViewTreeObserver().addOnWindowFocusChangeListener(back);
    }

    private void fill() {
        list.removeAllViews();
        for (Plugins plugin : Plugins.values()) add(plugin);
    }

    private void add(Plugins plugin) {
        View card = ui.add(list, R.layout.item_plugin);
        Plugins.State state = plugin.state(ui.context);
        boolean installed = state != Plugins.State.NOT_INSTALLED && state != Plugins.State.ANDROID_TOO_OLD;
        ((TextView) card.findViewById(R.id.about)).setText(plugin.about);

        TextView status = card.findViewById(R.id.status);
        Switch on = card.findViewById(R.id.enabled);
        on.setText(plugin.title);
        on.setChecked(state == Plugins.State.READY && plugin.enabled(ui.context));
        Ui.enable(on, state == Plugins.State.READY);
        Runnable show = () -> {
            String problem = plugin.problem(ui.context);
            status.setText(problem == null ? "On, version " + plugin.version(ui.context) : problem);
            boolean wrong = state == Plugins.State.TOO_OLD || state == Plugins.State.TOO_NEW;
            status.setTextColor(ui.color(wrong ? R.color.danger : problem == null ? R.color.accent : R.color.subtle));
        };
        show.run();
        on.setOnCheckedChangeListener((v, checked) -> {
            plugin.setEnabled(ui.context, checked);
            show.run();
        });

        TextView action = card.findViewById(R.id.action);
        action.setText(installed ? "App info" : "Get it");
        action.setOnClickListener(v -> open(installed
                ? new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", plugin.packageName, null))
                : new Intent(Intent.ACTION_VIEW, Uri.parse(plugin.source))));
    }

    private void open(Intent intent) {
        try {
            ui.context.startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Ui.snack(ui.context, "Nothing on this phone can open that");
        }
    }
}
