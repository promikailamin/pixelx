import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipFile;

import pro.pixelx.pipeline.CancelToken;
import pro.pixelx.pipeline.Dependencies;

/** Needs the network. Usage: java DependenciesCheck cacheDir */
public class DependenciesCheck {
    public static void main(String[] args) throws Exception {
        File cache = new File(args[0]);
        Dependencies d = new Dependencies(cache, line -> {}, new CancelToken());
        check(d, cache, "com.google.code.gson:gson:2.11.0", "gson");
        check(d, cache, "com.squareup.okhttp3:okhttp:4.12.0", "okio-jvm");
        check(d, cache, "com.squareup.okhttp3:okhttp:5.1.0", "okhttp-android");
        check(d, cache, "com.google.android.material:material:1.12.0", "appcompat");
        check(d, cache, "com.github.bumptech.glide:glide:4.16.0", "gifdecoder");
    }

    private static void check(Dependencies d, File cache, String coordinate, String expected) throws Exception {
        List<Dependencies.Artifact> found = d.resolve(Arrays.asList(coordinate), new File(cache, "lock"));
        System.out.println(coordinate + " -> " + found.size() + ": " + found);
        boolean ok = false;
        for (Dependencies.Artifact a : found) {
            new ZipFile(a.file).close();
            ok |= a.name.equals(expected);
        }
        if (!ok) throw new AssertionError(expected + " missing");
    }
}
