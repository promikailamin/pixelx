package pro.pixelx.ui;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import java.io.File;

/** Hands a built APK to Android's installer. */
final class Installer {
    private Installer() {}

    static void install(Activity activity, File apk) {
        if (!activity.getPackageManager().canRequestPackageInstalls()) {
            Ui.toast(activity, "Allow \"install unknown apps\", then tap Install again.");
            activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.getPackageName())));
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(activity, "pro.pixelx.files", apk);
            activity.startActivity(new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (IllegalArgumentException e) {
            Ui.toast(activity, "Can't install a file from that folder");
        }
    }
}
