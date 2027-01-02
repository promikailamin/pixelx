package pro.pixelx;

import android.content.Context;
import android.content.SharedPreferences;

/** The app's choices, with their defaults in one place. */
public final class Settings {
    public static final String GHOST = "ghost", GHOST_DELAY = "ghost_delay", RULES = "rules",
            SUGGESTIONS = "suggestions", HINTS = "hints", AUTO_CLOSE = "auto_close",
            SYMBOL_BAR = "symbol_bar", SHOW_TABS = "show_tabs", TEXT_SIZE = "text_size",
            TABS = "tabs", LIVE_CHECK = "live_check", CHECK_DELAY = "check_delay",
            WARNINGS = "warnings", DEEP_CHECK = "deep_check", VIBRATION = "vibration", AI = "ai",
            ROOT_RUN = "root_run";

    private final SharedPreferences prefs;

    public Settings(Context context) {
        prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    public boolean on(String key) { return prefs.getBoolean(key, true); }
    public void set(String key, boolean value) { prefs.edit().putBoolean(key, value).apply(); }
    public int number(String key, int fallback) { return prefs.getInt(key, fallback); }
    public void set(String key, int value) { prefs.edit().putInt(key, value).apply(); }

    public boolean ghost() { return on(GHOST); }
    public boolean rules() { return on(RULES); }
    public boolean ai() { return on(AI); }
    public int ghostDelay() { return number(GHOST_DELAY, 250); }
    public boolean suggestionList() { return on(SUGGESTIONS); }
    public boolean parameterHints() { return on(HINTS); }
    public boolean autoClose() { return on(AUTO_CLOSE); }
    public boolean symbolBar() { return on(SYMBOL_BAR); }
    public boolean showTabs() { return on(SHOW_TABS); }
    public int textSize() { return number(TEXT_SIZE, 14); }
    public int tabs() { return number(TABS, 10); }
    public boolean liveCheck() { return on(LIVE_CHECK); }
    public int checkDelay() { return number(CHECK_DELAY, 900); }
    public boolean warnings() { return on(WARNINGS); }
    public boolean deepCheck() { return on(DEEP_CHECK); }
    public boolean vibration() { return on(VIBRATION); }
    /** Off until asked for: it needs root. */
    public boolean rootRun() { return prefs.getBoolean(ROOT_RUN, false); }
}
