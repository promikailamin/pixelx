package pro.pixelx.ui;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import java.io.File;

/** Hands a built APK to root pm install when available, else Android's installer. */
final class Installer {
    static final int REQ_INSTALL_PERMISSION = 4203;
    private static File pendingApk;

    private Installer() {}

    static void install(Activity activity, File apk) {
        if (apk == null || !apk.isFile()) return;
        if (RootInstaller.isRootAvailable()) {
            Ui.snack(activity, "Requesting root to install…");
            RootInstaller.tryInstall(apk, new RootInstaller.Callback() {
                @Override
                public void onSuccess() {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        Ui.snack(activity, "Installed via root");
                    }
                }

                @Override
                public void onFallback(String reason) {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        installWithSystem(activity, apk);
                    }
                }
            });
            return;
        }
        installWithSystem(activity, apk);
    }

    private static void installWithSystem(Activity activity, File apk) {
        if (!activity.getPackageManager().canRequestPackageInstalls()) {
            pendingApk = apk;
            Ui.snack(activity, "Allow \"install unknown apps\" to continue…");
            activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.getPackageName())), REQ_INSTALL_PERMISSION);
            return;
        }
        pendingApk = null;
        launch(activity, apk);
    }

    static boolean onActivityResult(Activity activity, int requestCode, int resultCode) {
        if (requestCode != REQ_INSTALL_PERMISSION) return false;
        File apk = pendingApk;
        pendingApk = null;
        if (apk == null || !apk.isFile()) return true;
        if (activity.getPackageManager().canRequestPackageInstalls()) {
            launch(activity, apk);
        } else {
            Ui.snack(activity, "Install permission not granted");
        }
        return true;
    }

    private static void launch(Activity activity, File apk) {
        try {
            Uri uri = FileProvider.getUriForFile(activity, "pro.pixelx.files", apk);
            activity.startActivity(new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (IllegalArgumentException e) {
            Ui.snack(activity, "Can't install a file from that folder");
        }
    }
}
