package pro.pixelx.ui;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import pro.pixelx.Plugins;
import pro.pixelx.R;

/** Every plugin PixelX can use: what is installed, and a switch to turn each one off. */
public class PluginsActivity extends Activity {
    private Ui ui;
    private LinearLayout list;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_plugins);
        ui = new Ui(this);
        list = findViewById(R.id.list);
        findViewById(R.id.close).setOnClickListener(v -> finish());
    }

    @Override
    protected void onResume() {
        super.onResume();                  // plugins come and go while we are away
        list.removeAllViews();
        for (Plugins plugin : Plugins.values()) add(plugin);
    }

    private void add(Plugins plugin) {
        View card = ui.add(list, R.layout.item_plugin);
        Plugins.State state = plugin.state(this);
        boolean installed = state != Plugins.State.NOT_INSTALLED && state != Plugins.State.ANDROID_TOO_OLD;
        ((TextView) card.findViewById(R.id.about)).setText(plugin.about);

        TextView status = card.findViewById(R.id.status);
        Switch on = card.findViewById(R.id.enabled);
        on.setText(plugin.title);
        on.setChecked(state == Plugins.State.READY && plugin.enabled(this));
        Ui.enable(on, state == Plugins.State.READY);
        Runnable show = () -> {
            String problem = plugin.problem(this);
            status.setText(problem == null ? "On, version " + plugin.version(this) : problem);
            boolean wrong = state == Plugins.State.TOO_OLD || state == Plugins.State.TOO_NEW;
            status.setTextColor(ui.color(wrong ? R.color.danger : problem == null ? R.color.accent : R.color.subtle));
        };
        show.run();
        on.setOnCheckedChangeListener((v, checked) -> {
            plugin.setEnabled(this, checked);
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
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Ui.toast(this, "Nothing on this phone can open that");
        }
    }
}
