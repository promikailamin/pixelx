package pro.pixelx.ui;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.content.FileProvider;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import pro.pixelx.CrashLog;
import pro.pixelx.Plugins;

/**
 * BottomSheet updater for PixelX and all its plugins. Fetches the JSON-only manifest stored in the
 * single rolling `latest` GitHub Release description, compares build commit hashes (even when
 * versionCode/versionName match), downloads APKs with progress notifications, tries root install
 * first when available, and falls back to the system installer via FileProvider. Never crashes
 * when offline — displays "N/A".
 */
public final class UpdaterSheet {
    private static final String RELEASE_API_URL =
            "https://api.github.com/repos/promikailamin/pixelx/releases/tags/latest";
    private static final String CHANNEL_ID = "pixelx_updates";
    private static final int REQ_NOTIF = 4201;
    public static final int REQ_INSTALL_PERMISSION = 4202;

    private static UpdaterSheet activeSheet;
    private static File pendingApk;

    private static final class EntryDef {
        final String key;
        final String title;
        final String pkg;
        final int notifId;
        EntryDef(String key, String title, String pkg, int notifId) {
            this.key = key;
            this.title = title;
            this.pkg = pkg;
            this.notifId = notifId;
        }
    }

    private static final class RemoteInfo {
        final String versionName;
        final String commit;
        final String asset;
        final String url;
        RemoteInfo(String versionName, String commit, String asset, String url) {
            this.versionName = versionName;
            this.commit = commit;
            this.asset = asset;
            this.url = url;
        }
    }

    private static final EntryDef[] ENTRIES = new EntryDef[]{
            new EntryDef("pixelx", "PixelX", "pro.pixelx", 9101),
            new EntryDef("kotlin", "PixelX Kotlin", Plugins.KOTLIN.packageName, 9102),
            new EntryDef("ai", "PixelX AI", Plugins.AI.packageName, 9103),
            new EntryDef("ndk", "PixelX NDK", Plugins.NDK.packageName, 9104),
    };

    private final Activity activity;
    private final Ui ui;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final float density;
    private final Map<String, RemoteInfo> remoteMap = new HashMap<>();
    private final Map<String, Integer> activeProgress = new HashMap<>();
    private final List<String> activeDownloads = new ArrayList<>();

    private LinearLayout list;
    private TextView statusLine;
    private TextView refreshBtn;
    private Dialog dialog;
    private boolean fetching;
    private boolean fetchFailed;

    private UpdaterSheet(Ui ui) {
        this.ui = ui;
        this.activity = ui.context;
        this.density = activity.getResources().getDisplayMetrics().density;
        ensureChannel(activity);
    }

    public static void show(Ui ui) {
        UpdaterSheet sheet = new UpdaterSheet(ui);
        sheet.open();
    }

    /**
     * Call from the host Activity's onActivityResult so an APK that finished downloading before
     * "install unknown apps" was granted opens the installer immediately once permission is given.
     */
    public static boolean onActivityResult(Activity activity, int requestCode, int resultCode) {
        if (requestCode != REQ_INSTALL_PERMISSION) return false;
        File apk = pendingApk;
        UpdaterSheet sheet = activeSheet;
        pendingApk = null;
        activeSheet = null;
        if (apk == null || !apk.isFile()) return true;
        if (activity.getPackageManager().canRequestPackageInstalls()) {
            if (sheet != null && sheet.activity == activity && !activity.isFinishing() && !activity.isDestroyed()) {
                sheet.statusLine.setText("Opening installer…");
                sheet.installWithSystem(apk);
            } else {
                launchInstaller(activity, apk, null);
            }
        } else {
            if (sheet != null && sheet.activity == activity && sheet.statusLine != null) {
                sheet.statusLine.setText("Install permission not granted");
            }
            Ui.snack(activity, "Install permission not granted");
        }
        return true;
    }

    private void open() {
        requestNotificationPermissionIfNeeded();

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(4), dp(16), dp(18));

        LinearLayout topRow = new LinearLayout(activity);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams topLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.bottomMargin = dp(10);
        root.addView(topRow, topLp);

        statusLine = new TextView(activity);
        statusLine.setText("Checking latest release…");
        statusLine.setTextColor(0xFF9A9AA6);
        statusLine.setTextSize(12.5f);
        topRow.addView(statusLine, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        refreshBtn = new TextView(activity);
        refreshBtn.setText("Refresh");
        refreshBtn.setTextColor(0xFF4C8DFF);
        refreshBtn.setTextSize(13);
        refreshBtn.setTypeface(Typeface.DEFAULT_BOLD);
        refreshBtn.setPadding(dp(10), dp(6), dp(4), dp(6));
        refreshBtn.setOnClickListener(v -> fetchManifest());
        topRow.addView(refreshBtn);

        ScrollView scroll = new ScrollView(activity);
        list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        renderRows();
        dialog = ui.sheet("Updates", root);
        fetchManifest();
    }

    private void fetchManifest() {
        if (fetching) return;
        fetching = true;
        fetchFailed = false;
        statusLine.setText("Checking latest release…");
        refreshBtn.setEnabled(false);
        refreshBtn.setAlpha(0.5f);

        new Thread(() -> {
            Map<String, RemoteInfo> parsed = new HashMap<>();
            boolean ok = false;
            HttpURLConnection conn = null;
            try {
                URL url = new URL(RELEASE_API_URL);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                conn.setRequestProperty("User-Agent", "PixelX-Updater");
                int code = conn.getResponseCode();
                if (code >= 200 && code < 300) {
                    String resp = readAll(conn.getInputStream());
                    JSONObject release = new JSONObject(resp);
                    String body = release.optString("body", "").trim();
                    if (!body.isEmpty()) {
                        JSONObject manifest = new JSONObject(body);
                        for (EntryDef def : ENTRIES) {
                            JSONObject item = manifest.optJSONObject(def.key);
                            if (item != null) {
                                parsed.put(def.key, new RemoteInfo(
                                        item.optString("versionName", "0.0.1"),
                                        item.optString("commit", "").trim(),
                                        item.optString("asset", def.key + ".apk"),
                                        item.optString("url", "")
                                ));
                            }
                        }
                        ok = true;
                    }
                }
            } catch (Throwable ignored) {
                ok = false;
            } finally {
                if (conn != null) conn.disconnect();
            }

            final boolean success = ok;
            main.post(() -> {
                fetching = false;
                refreshBtn.setEnabled(true);
                refreshBtn.setAlpha(1f);
                remoteMap.clear();
                if (success) {
                    remoteMap.putAll(parsed);
                    fetchFailed = false;
                    statusLine.setText("Synced with latest release");
                } else {
                    fetchFailed = true;
                    statusLine.setText("Update info: N/A");
                }
                renderRows();
            });
        }, "pixelx-update-check").start();
    }

    private void renderRows() {
        if (list == null) return;
        list.removeAllViews();
        for (EntryDef def : ENTRIES) {
            list.addView(buildRow(def), rowLayoutParams());
        }
    }

    private View buildRow(EntryDef def) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF262626);
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), 0xFF333338);
        card.setBackground(bg);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(header);

        LinearLayout info = new LinearLayout(activity);
        info.setOrientation(LinearLayout.VERTICAL);
        header.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView title = new TextView(activity);
        title.setText(def.title);
        title.setTextColor(0xFFEAEAEA);
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        info.addView(title);

        InstalledInfo installed = readInstalled(def.pkg);
        RemoteInfo remote = remoteMap.get(def.key);

        String instText = installed.installed
                ? "Installed: v" + installed.versionName + " (" + shortSha(installed.commit) + ")"
                : "Installed: Not installed";
        TextView instView = new TextView(activity);
        instView.setText(instText);
        instView.setTextColor(0xFF9E9EA8);
        instView.setTextSize(12);
        info.addView(instView);

        String remText = (fetchFailed || remote == null || remote.commit.isEmpty())
                ? "Latest: N/A"
                : "Latest: v" + remote.versionName + " (" + shortSha(remote.commit) + ")";
        TextView remView = new TextView(activity);
        remView.setText(remText);
        remView.setTextColor(0xFF9E9EA8);
        remView.setTextSize(12);
        info.addView(remView);

        boolean downloading = activeDownloads.contains(def.key);
        boolean hasRemote = remote != null && !remote.url.isEmpty() && !remote.commit.isEmpty();
        boolean commitDiffers = hasRemote && installed.installed
                && !sameCommit(installed.commit, remote.commit);

        if (downloading) {
            Integer pct = activeProgress.get(def.key);
            TextView badge = actionPill(pct != null && pct >= 0 ? pct + "%" : "…", 0xFF3A3A44, 0xFFD8D8E4);
            header.addView(badge);
        } else if (fetching && remote == null) {
            header.addView(actionPill("…", 0xFF33333A, 0xFF9A9AA6));
        } else if (!hasRemote) {
            header.addView(actionPill("N/A", 0xFF33333A, 0xFF9A9AA6));
        } else if (!installed.installed) {
            TextView btn = actionPill("Install", 0xFF4C8DFF, 0xFFFFFFFF);
            btn.setOnClickListener(v -> startDownload(def, remote));
            header.addView(btn);
        } else if (commitDiffers) {
            TextView btn = actionPill("Update", 0xFF4C8DFF, 0xFFFFFFFF);
            btn.setOnClickListener(v -> startDownload(def, remote));
            header.addView(btn);
        } else {
            header.addView(actionPill("Up to date", 0xFF213827, 0xFF7BE397));
        }

        if (downloading) {
            ProgressBar pb = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
            Integer pct = activeProgress.get(def.key);
            pb.setMax(100);
            if (pct != null && pct >= 0) {
                pb.setIndeterminate(false);
                pb.setProgress(pct);
            } else {
                pb.setIndeterminate(true);
            }
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
            plp.topMargin = dp(8);
            card.addView(pb, plp);
        }

        return card;
    }

    private TextView actionPill(String label, int bgColor, int fgColor) {
        TextView tv = new TextView(activity);
        tv.setText(label);
        tv.setTextColor(fgColor);
        tv.setTextSize(12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(12), dp(7), dp(12), dp(7));
        tv.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(8));
        tv.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(10);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void startDownload(EntryDef def, RemoteInfo remote) {
        if (activeDownloads.contains(def.key)) return;
        activeDownloads.add(def.key);
        activeProgress.put(def.key, 0);
        renderRows();

        Context app = activity.getApplicationContext();
        notifyProgress(app, def, 0, true);

        new Thread(() -> {
            HttpURLConnection conn = null;
            File outFile = null;
            boolean ok = false;
            String errMsg = "Download failed";
            try {
                File dir = new File(app.getCacheDir(), "updates");
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                outFile = new File(dir, remote.asset);
                if (outFile.exists()) //noinspection ResultOfMethodCallIgnored
                    outFile.delete();

                URL url = new URL(remote.url);
                conn = (HttpURLConnection) url.openConnection();
                conn.setInstanceFollowRedirects(true);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setRequestProperty("User-Agent", "PixelX-Updater");
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    throw new IllegalStateException("HTTP " + code);
                }

                long total = conn.getContentLengthLong();
                long read = 0;
                int lastPct = -1;
                long lastNotify = 0;

                try (InputStream in = new BufferedInputStream(conn.getInputStream());
                     FileOutputStream out = new FileOutputStream(outFile)) {
                    byte[] buf = new byte[16 * 1024];
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        out.write(buf, 0, n);
                        read += n;
                        int pct = total > 0 ? (int) Math.min(100, (read * 100L) / total) : -1;
                        long now = System.currentTimeMillis();
                        if (pct != lastPct && now - lastNotify > 250) {
                            lastPct = pct;
                            lastNotify = now;
                            notifyProgress(app, def, pct, false);
                            final int p = pct;
                            main.post(() -> {
                                activeProgress.put(def.key, p);
                                renderRows();
                            });
                        }
                    }
                }
                ok = true;
            } catch (Throwable e) {
                errMsg = e.getMessage() != null ? e.getMessage() : "Download failed";
            } finally {
                if (conn != null) conn.disconnect();
            }

            final boolean success = ok;
            final File apk = outFile;
            final String failText = errMsg;
            main.post(() -> {
                activeDownloads.remove(def.key);
                activeProgress.remove(def.key);
                if (success && apk != null && apk.isFile()) {
                    notifyDone(app, def, "Download complete. Installing…");
                    statusLine.setText(def.title + " ready to install");
                    installApk(def, apk);
                } else {
                    notifyError(app, def, failText);
                    statusLine.setText(def.title + ": N/A (" + failText + ")");
                }
                renderRows();
            });
        }, "pixelx-dl-" + def.key).start();
    }

    private void installApk(EntryDef def, File apk) {
        // a problem here must not take the app down with it: say what it was
        try {
            install(def, apk);
        } catch (Exception e) {
            CrashLog.write(activity, e);
            statusLine.setText("Install failed: " + e);
        }
    }

    private void install(EntryDef def, File apk) {
        if (RootInstaller.isRootAvailable() && def.pkg.equals(activity.getPackageName())) {
            statusLine.setText("Updating. PixelX will close and open again…");
            RootInstaller.updateSelf(apk, def.pkg, new RootInstaller.Callback() {
                @Override public void onSuccess() {}
                @Override public void onFallback(String reason) {
                    if (!activity.isFinishing() && !activity.isDestroyed()) installWithSystem(apk);
                }
            });
            return;
        }
        if (RootInstaller.isRootAvailable()) {
            if (statusLine != null) statusLine.setText("Requesting root to install " + def.title + "…");
            Context app = activity.getApplicationContext();
            RootInstaller.tryInstall(apk, new RootInstaller.Callback() {
                @Override
                public void onSuccess() {
                    notifyDone(app, def, "Installed via root.");
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        if (statusLine != null) statusLine.setText(def.title + " installed via root");
                        Ui.snack(activity, def.title + " installed via root");
                        renderRows();
                    }
                }

                @Override
                public void onFallback(String reason) {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        installWithSystem(apk);
                    }
                }
            });
            return;
        }
        installWithSystem(apk);
    }

    private void installWithSystem(File apk) {
        if (!activity.getPackageManager().canRequestPackageInstalls()) {
            pendingApk = apk;
            activeSheet = this;
            if (statusLine != null) statusLine.setText("Allow \"install unknown apps\" to continue…");
            Intent perm = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.getPackageName()));
            activity.startActivityForResult(perm, REQ_INSTALL_PERMISSION);
            return;
        }
        pendingApk = null;
        activeSheet = null;
        launchInstaller(activity, apk, statusLine);
    }

    private static void launchInstaller(Activity activity, File apk, TextView statusLine) {
        try {
            Uri uri = FileProvider.getUriForFile(activity, "pro.pixelx.files", apk);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
        } catch (Throwable e) {
            if (statusLine != null) statusLine.setText("Install failed: " + e.getMessage());
            Ui.snack(activity, "Install failed: " + e.getMessage());
        }
    }

    private InstalledInfo readInstalled(String pkg) {
        try {
            PackageInfo info = activity.getPackageManager().getPackageInfo(pkg, PackageManager.GET_META_DATA);
            String ver = info.versionName != null ? info.versionName : "0.0.1";
            String commit = Plugins.readCommit(activity, pkg);
            return new InstalledInfo(true, ver, commit);
        } catch (PackageManager.NameNotFoundException e) {
            return new InstalledInfo(false, "", "");
        }
    }

    private static final class InstalledInfo {
        final boolean installed;
        final String versionName;
        final String commit;
        InstalledInfo(boolean installed, String versionName, String commit) {
            this.installed = installed;
            this.versionName = versionName;
            this.commit = commit;
        }
    }

    private static boolean sameCommit(String a, String b) {
        if (a == null || b == null) return false;
        String x = a.trim().toLowerCase(Locale.ROOT);
        String y = b.trim().toLowerCase(Locale.ROOT);
        if (x.isEmpty() || y.isEmpty()) return false;
        return x.equals(y) || x.startsWith(y) || y.startsWith(x);
    }

    private static String shortSha(String sha) {
        if (sha == null || sha.trim().isEmpty()) return "N/A";
        String s = sha.trim();
        return s.length() > 7 ? s.substring(0, 7) : s;
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            }
        }
    }

    private static void ensureChannel(Context ctx) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "PixelX Updates", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Download progress for PixelX and plugin updates");
        nm.createNotificationChannel(ch);
    }

    private static void notifyProgress(Context ctx, EntryDef def, int pct, boolean indeterminate) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification.Builder b = new Notification.Builder(ctx, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentTitle("Downloading " + def.title)
                    .setContentText(pct >= 0 ? pct + "%" : "Downloading…")
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setProgress(100, Math.max(0, pct), indeterminate || pct < 0);
            nm.notify(def.notifId, b.build());
        } catch (Throwable ignored) {}
    }

    private static void notifyDone(Context ctx, EntryDef def, String text) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification.Builder b = new Notification.Builder(ctx, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle(def.title + " downloaded")
                    .setContentText(text)
                    .setAutoCancel(true);
            nm.notify(def.notifId, b.build());
        } catch (Throwable ignored) {}
    }

    private static void notifyError(Context ctx, EntryDef def, String text) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification.Builder b = new Notification.Builder(ctx, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle(def.title + " update failed")
                    .setContentText(text)
                    .setAutoCancel(true);
            nm.notify(def.notifId, b.build());
        } catch (Throwable ignored) {}
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private LinearLayout.LayoutParams rowLayoutParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * density);
    }
}
