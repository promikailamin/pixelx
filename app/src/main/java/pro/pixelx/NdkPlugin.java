package pro.pixelx;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import pro.pixelx.pipeline.BuildException;
import pro.pixelx.pipeline.Logger;
import pro.pixelx.pipeline.NativeBuild;
import pro.pixelx.project.Projects;

/**
 * The separate "PixelX NDK" app (repository pixelx_ndk). Its tools run from where Android
 * installed them; its headers and libraries are unpacked into PixelX's own files.
 */
public final class NdkPlugin {
    public static final String PACKAGE = "pro.pixelx.ndk";
    private static final String API_KEY = "pro.pixelx.ndk.api";
    /** The plugin layout this PixelX understands. */
    private static final int API = 1;

    private NdkPlugin() {}

    /** @return why the plugin can't be used, or null when it can */
    public static String problem(Context context) {
        if (Build.VERSION.SDK_INT < 28) return "C/C++ building needs Android 9 or newer.";
        PackageManager pm = context.getPackageManager();
        ApplicationInfo app;
        try {
            app = pm.getApplicationInfo(PACKAGE, PackageManager.GET_META_DATA);
        } catch (PackageManager.NameNotFoundException e) {
            return "PixelX NDK is not installed.";
        }
        int api = app.metaData == null ? 0 : app.metaData.getInt(API_KEY);
        if (api < API) return "Update PixelX NDK: it is too old for this PixelX.";
        if (api > API) return "Update PixelX: it is too old for this PixelX NDK.";
        return null;
    }

    public static String version(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(PACKAGE, 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    /** Makes the toolchain ready to run; unpacks it again only after the plugin was updated. */
    static synchronized NativeBuild.Toolchain toolchain(Context context, Logger log) throws Exception {
        String problem = problem(context);
        if (problem != null) throw new BuildException(problem);
        PackageManager pm = context.getPackageManager();
        PackageInfo info = pm.getPackageInfo(PACKAGE, 0);
        File tools = new File(info.applicationInfo.nativeLibraryDir);

        File home = new File(context.getFilesDir(), "ndk");
        File root = new File(home, "root");
        File stamp = new File(home, "stamp");
        String current = String.valueOf(info.lastUpdateTime);
        // Older plugins have no CMake; C/C++ without CMakeLists.txt still builds with them.
        boolean has_cmake = new File(tools, "libpx_cmake.so").isFile();
        File cmake = new File(home, "cmake");
        if (!stamp.isFile() || !current.equals(new String(Files.readAllBytes(stamp.toPath()), StandardCharsets.UTF_8))
                || has_cmake && !new File(cmake, "Modules").isDirectory()) {
            log.log("Unpacking the NDK headers and libraries ...");
            Projects.delete(home);
            if (!root.mkdirs()) throw new IOException("Could not create " + root);
            Context plugin = context.createPackageContext(PACKAGE, 0);
            unpack(plugin, "toolchain.zip", home, root);
            if (has_cmake) unpack(plugin, "cmake.zip", home, cmake);
            Files.write(stamp.toPath(), current.getBytes(StandardCharsets.UTF_8));
        }

        // Clang and lld pick their behaviour from the name they are started by. The links are
        // remade each time: the plugin's folder moves when it is reinstalled.
        File bin = new File(home, "bin");
        if (!bin.isDirectory() && !bin.mkdirs()) throw new IOException("Could not create " + bin);
        link(bin, "clang", new File(tools, "libpx_clang.so"));
        link(bin, "clang++", new File(tools, "libpx_clang.so"));
        link(bin, "ld.lld", new File(tools, "libpx_lld.so"));
        link(bin, "llvm-strip", new File(tools, "libpx_objcopy.so"));
        if (has_cmake) {
            link(bin, "cmake", new File(tools, "libpx_cmake.so"));
            link(bin, "ninja", new File(tools, "libpx_ninja.so"));
            link(bin, "llvm-ar", new File(tools, "libpx_ar.so"));
            link(bin, "llvm-ranlib", new File(tools, "libpx_ar.so"));
        }
        return new NativeBuild.Toolchain(bin, root, tools, has_cmake ? cmake : null);
    }

    private static void unpack(Context plugin, String asset, File temp, File into) throws IOException {
        File zip = new File(temp, asset);
        try (InputStream in = plugin.getAssets().open(asset); OutputStream out = new FileOutputStream(zip)) {
            byte[] buf = new byte[64 * 1024];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        }
        if (!into.isDirectory() && !into.mkdirs()) throw new IOException("Could not create " + into);
        NativeBuild.unpack(zip, into);
        Files.deleteIfExists(zip.toPath());
    }

    private static void link(File bin, String name, File target) throws IOException {
        File link = new File(bin, name);
        Files.deleteIfExists(link.toPath());
        try {
            Os.symlink(target.getPath(), link.getPath());
        } catch (ErrnoException e) {
            throw new IOException("Could not link " + name + ": " + e.getMessage(), e);
        }
    }
}
