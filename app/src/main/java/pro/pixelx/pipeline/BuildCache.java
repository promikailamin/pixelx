package pro.pixelx.pipeline;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/** A step's output folder is reused as long as everything that went into it is unchanged. */
final class BuildCache {
    interface Producer {
        void produce(File out_dir) throws Exception;
    }

    private final File root;
    private final Logger log;

    private final CancelToken cancel;

    BuildCache(File root, Logger log, CancelToken cancel) {
        this.cancel = cancel;
        this.root = root;
        this.log = log;
    }

    /** @param keep how many results of this kind stay on disk */
    File get(String kind, String key, int keep, Producer producer) throws Exception {
        File parent = new File(root, kind);
        File dir = new File(parent, key);
        cancel.check();
        if (dir.isDirectory()) {
            log.log(kind + ": unchanged, using cache");
        } else {
            File tmp = new File(parent, "tmp");
            Files2.delete_recursively(tmp);
            Files2.mkdirs(tmp);
            producer.produce(tmp);
            cancel.check();
            // Renamed only when complete, so a failed build never leaves a half-filled entry.
            if (!tmp.renameTo(dir)) throw new IOException("Could not save cache " + dir);
        }
        //noinspection ResultOfMethodCallIgnored
        dir.setLastModified(System.currentTimeMillis());
        File[] all = parent.listFiles();
        if (all != null && all.length > keep) {
            Arrays.sort(all, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            for (int i = keep; i < all.length; i++) {
                if (!all[i].equals(dir)) Files2.delete_recursively(all[i]);
            }
        }
        return dir;
    }

    /** Hash of strings and of the names + contents of files and folders. Streams, so size is no issue. */
    static String key(Object... inputs) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (Object input : inputs) add(digest, input);
            return new BigInteger(1, digest.digest()).toString(16);
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static void add(MessageDigest digest, Object input) throws IOException {
        if (input instanceof Iterable) {
            for (Object o : (Iterable<?>) input) add(digest, o);
        } else if (input instanceof File) {
            File f = (File) input;
            File[] children = f.listFiles();
            if (children != null) {
                Arrays.sort(children);
                for (File c : children) {
                    add(digest, c.getName());
                    add(digest, c);
                }
                add(digest, "end of folder");
            } else if (f.isFile()) {
                add(digest, "file " + f.length());
                byte[] buf = new byte[64 * 1024];
                try (InputStream in = new FileInputStream(f)) {
                    int n;
                    while ((n = in.read(buf)) > 0) digest.update(buf, 0, n);
                }
            }
        } else {
            digest.update((input + "\0").getBytes(StandardCharsets.UTF_8));
        }
    }
}
