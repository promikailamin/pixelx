package pro.pixelx.pipeline;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Tiny file helpers (kept dependency-free so the pipeline also runs on a desktop JVM). */
final class Files2 {
    private Files2() {
    }

    static void delete_recursively(File f) {
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) delete_recursively(c);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    static void mkdirs(File dir) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("Could not create directory " + dir);
        }
    }

    static List<File> list_recursively(File dir, String suffix) {
        List<File> out = new ArrayList<>();
        File[] children = dir.listFiles();
        if (children == null) return out;
        for (File c : children) {
            if (c.isDirectory()) out.addAll(list_recursively(c, suffix));
            else if (c.getName().endsWith(suffix)) out.add(c);
        }
        return out;
    }

    static byte[] read_all(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    /** Extract a zip/aar archive into dest directory. */
    static void extract_zip(File zip, File dest) throws IOException {
        try (ZipFile zf = new ZipFile(zip)) {
            java.util.Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                File out = new File(dest, e.getName());
                if (e.isDirectory()) {
                    Files2.mkdirs(out);
                    continue;
                }
                Files2.mkdirs(out.getParentFile());
                try (InputStream in = zf.getInputStream(e);
                     OutputStream outStream = new FileOutputStream(out)) {
                    byte[] buf = new byte[16 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) outStream.write(buf, 0, n);
                }
            }
        }
    }

    /** Copy src directory tree into dest directory (merges if dest exists). */
    static void copy_dir(File src, File dest) throws IOException {
        if (!src.isDirectory()) return;
        Files2.mkdirs(dest);
        File[] children = src.listFiles();
        if (children == null) return;
        for (File c : children) {
            File out = new File(dest, c.getName());
            if (c.isDirectory()) {
                Files2.copy_dir(c, out);
            } else {
                try (InputStream in = new java.io.FileInputStream(c);
                     OutputStream outStream = new FileOutputStream(out)) {
                    byte[] buf = new byte[16 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) outStream.write(buf, 0, n);
                }
            }
        }
    }
}
