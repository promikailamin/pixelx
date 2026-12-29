package pro.pixelx;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

import dalvik.system.PathClassLoader;
import pro.pixelx.pipeline.BuildException;
import pro.pixelx.pipeline.KotlinCompiler;

/** The separate "PixelX Kotlin" app (module kotlin-plugin): the compiler and the standard library. */
final class KotlinPlugin {
    private static final String PACKAGE = "pro.pixelx.kotlin";
    private static final String API_KEY = "pro.pixelx.kotlin.api";
    private static final int API = 1;

    private KotlinPlugin() {}

    private static PackageInfo info(Context context) throws BuildException {
        PackageInfo info;
        try {
            info = context.getPackageManager().getPackageInfo(PACKAGE, PackageManager.GET_META_DATA);
        } catch (PackageManager.NameNotFoundException e) {
            throw new BuildException("This project has Kotlin: the PixelX Kotlin app is needed.");
        }
        ApplicationInfo app = info.applicationInfo;
        int api = app.metaData == null ? 0 : app.metaData.getInt(API_KEY);
        if (api != API) throw new BuildException("PixelX and PixelX Kotlin don't match: update both.");
        return info;
    }

    static KotlinCompiler compiler(Context context) throws BuildException, IOException {
        PackageInfo info = info(context);
        File home = new File(context.getFilesDir(), "kotlin-home");
        if (!home.isDirectory() && !home.mkdirs()) throw new IOException("Could not create " + home);
        System.setProperty("idea.home.path", home.getPath());
        // Only the system classes as parent: the compiler brings its own copies of everything else.
        ClassLoader loader = new PathClassLoader(info.applicationInfo.sourceDir,
                ClassLoader.getSystemClassLoader().getParent());
        return new KotlinCompiler(loader, info.versionName);
    }

    /** The standard library jars, copied out of the plugin. */
    static List<File> libraries(Context context) throws Exception {
        PackageInfo info = info(context);
        Context plugin = context.createPackageContext(PACKAGE, 0);
        File dir = new File(context.getFilesDir(), "kotlin-stdlib/" + info.lastUpdateTime);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Could not create " + dir);
        List<File> out = new ArrayList<>();
        String[] names = plugin.getAssets().list("stdlib");
        if (names == null || names.length == 0) throw new IOException("PixelX Kotlin has no standard library");
        for (String name : names) {
            File jar = new File(dir, name);
            if (!jar.isFile()) {
                File part = new File(dir, name + ".part");
                try (InputStream in = plugin.getAssets().open("stdlib/" + name);
                     OutputStream to = new FileOutputStream(part)) {
                    byte[] buffer = new byte[65536];
                    for (int n; (n = in.read(buffer)) > 0; ) to.write(buffer, 0, n);
                }
                if (!part.renameTo(jar)) throw new IOException("Could not create " + jar);
            }
            out.add(jar);
        }
        return out;
    }
}
