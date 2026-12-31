package pro.pixelx;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

/**
 * The plugin apps PixelX knows, whether each is installed, and whether the user turned it off.
 * Everything that uses a plugin asks here first.
 */
public enum Plugins {
    NDK("pro.pixelx.ndk", "PixelX NDK", "Builds the C and C++ code of a project.",
            "https://github.com/promikailamin/pixelx/actions", 28),
    KOTLIN("pro.pixelx.kotlin", "PixelX Kotlin", "Compiles the Kotlin files of a project. Experimental.",
            "https://github.com/promikailamin/pixelx/actions", 26),
    AI("pro.pixelx.ai", "PixelX AI", "A small model that completes code in the editor, on this phone.",
            "https://github.com/promikailamin/pixelx/actions", 26);

    /** The plugin layout this PixelX understands: each app declares it as "<package>.api". */
    private static final int API = 1;

    /** Manifest meta-data key carrying the build's git commit hash in PixelX and every plugin. */
    public static final String META_COMMIT = "pro.pixelx.commit";

    public enum State { NOT_INSTALLED, TOO_OLD, TOO_NEW, ANDROID_TOO_OLD, READY }

    public final String packageName, title, about, source;
    private final int minSdk;

    Plugins(String packageName, String title, String about, String source, int minSdk) {
        this.packageName = packageName;
        this.title = title;
        this.about = about;
        this.source = source;
        this.minSdk = minSdk;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("plugins", Context.MODE_PRIVATE);
    }

    public boolean enabled(Context context) {
        return prefs(context).getBoolean(packageName, true);
    }

    public void setEnabled(Context context, boolean on) {
        prefs(context).edit().putBoolean(packageName, on).apply();
        if (this == AI && !on) AiPlugin.unload();
    }

    public State state(Context context) {
        if (Build.VERSION.SDK_INT < minSdk) return State.ANDROID_TOO_OLD;
        PackageInfo info;
        try {
            info = context.getPackageManager().getPackageInfo(packageName, PackageManager.GET_META_DATA);
        } catch (PackageManager.NameNotFoundException e) {
            return State.NOT_INSTALLED;
        }
        int api = info.applicationInfo.metaData == null ? 0
                : info.applicationInfo.metaData.getInt(packageName + ".api");
        return api < API ? State.TOO_OLD : api > API ? State.TOO_NEW : State.READY;
    }

    /** The installed version, or "". */
    public String version(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(packageName, 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    /** The installed plugin's build commit hash from its manifest meta-data, or "". */
    public String commit(Context context) {
        return readCommit(context, packageName);
    }

    /** PixelX's own build commit hash from its manifest meta-data, or "". */
    public static String appCommit(Context context) {
        return readCommit(context, context.getPackageName());
    }

    public static String readCommit(Context context, String pkg) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(pkg, PackageManager.GET_META_DATA);
            if (info.applicationInfo != null && info.applicationInfo.metaData != null) {
                Object val = info.applicationInfo.metaData.get(META_COMMIT);
                return val != null ? val.toString().trim() : "";
            }
        } catch (Throwable ignored) {}
        return "";
    }

    /** @return why the plugin can't be used, or null when it can */
    public String problem(Context context) {
        switch (state(context)) {
            case NOT_INSTALLED: return title + " is not installed.";
            case TOO_OLD: return "Update " + title + ": it is too old for this PixelX.";
            case TOO_NEW: return "Update PixelX: it is too old for this " + title + ".";
            case ANDROID_TOO_OLD: return title + " needs a newer Android version.";
            default: return enabled(context) ? null : title + " is turned off in Plugins.";
        }
    }

    public boolean usable(Context context) {
        return problem(context) == null;
    }
}
