package pro.pixelx.pipeline;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The libraries downloaded on this device, shared by all projects: one coordinate per line in
 * {@code libraries.txt} next to the Maven cache. A project picks from these in its config.json.
 * No Android imports, so it runs on a desktop JVM too.
 */
public final class Libraries {
    private Libraries() {}

    /**
     * The downloaded libraries, sorted. The first call starts the list from what existing
     * projects under {@code projects} already use.
     */
    public static synchronized List<String> list(File cache, File projects) throws IOException {
        File index = new File(cache, "libraries.txt");
        List<String> out = new ArrayList<>();
        if (index.isFile()) {
            for (String line : Files.readAllLines(index.toPath(), StandardCharsets.UTF_8)) {
                if (!line.trim().isEmpty()) out.add(line.trim());
            }
            return out;
        }
        File[] dirs = projects.listFiles(File::isDirectory);
        if (dirs != null) {
            for (File dir : dirs) {
                try {
                    for (String line : ProjectConfig.dependencies(dir)) {
                        String found = Dependencies.parse(line);
                        if (found != null && !out.contains(found) && downloaded(cache, found)) out.add(found);
                    }
                } catch (IOException ignored) { }   // a broken config.json only affects its own project
            }
        }
        save(index, out);
        return out;
    }

    public static synchronized void add(File cache, File projects, String coordinate) throws IOException {
        List<String> all = list(cache, projects);
        if (!all.contains(coordinate)) all.add(coordinate);
        save(new File(cache, "libraries.txt"), all);
    }

    /** Takes it off the list. Its files stay cached, as other libraries may need them. */
    public static synchronized void remove(File cache, File projects, String coordinate) throws IOException {
        List<String> all = list(cache, projects);
        all.remove(coordinate);
        save(new File(cache, "libraries.txt"), all);
    }

    /** "group:name:" of a coordinate: two versions of one library share it. */
    public static String library(String coordinate) {
        return coordinate.substring(0, coordinate.lastIndexOf(':') + 1);
    }

    private static boolean downloaded(File cache, String coordinate) {
        String[] p = coordinate.split(":");
        return new File(cache, p[0] + "/" + p[1] + "/" + p[2] + "/" + p[0] + "." + p[1] + "-" + p[2] + ".pom").isFile();
    }

    private static void save(File index, List<String> all) throws IOException {
        Collections.sort(all);
        Files2.mkdirs(index.getParentFile());
        Files.write(index.toPath(), all, StandardCharsets.UTF_8);
    }
}
