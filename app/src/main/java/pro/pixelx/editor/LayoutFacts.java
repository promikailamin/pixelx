package pro.pixelx.editor;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The ids of the layouts a file uses, written the way PixelX AI saw them in training. */
final class LayoutFacts {
    private static final Pattern USE = Pattern.compile("\\bR\\.layout\\.(\\w+)");
    private static final Pattern ID =
            Pattern.compile("<([\\w.]+)\\b[^<>]*?\\bandroid:id\\s*=\\s*\"@\\+id/(\\w+)\"");

    private LayoutFacts() {}

    static String of(String code, List<File> resDirs) {
        Set<String> used = new LinkedHashSet<>();
        for (Matcher m = USE.matcher(code); m.find() && used.size() < 3; ) used.add(m.group(1));
        StringBuilder out = new StringBuilder();
        for (String name : used) {
            for (File res : resDirs) {
                File layout = new File(res, "layout/" + name + ".xml");
                if (!layout.isFile() || layout.length() > 200_000) continue;
                String xml;
                try {
                    xml = new String(Files.readAllBytes(layout.toPath()), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    continue;
                }
                xml = xml.replaceAll("(?s)<!--.*?-->", "");
                StringBuilder ids = new StringBuilder();
                Matcher m = ID.matcher(xml);
                for (int n = 0; n < 24 && m.find(); n++) {
                    String type = m.group(1).substring(m.group(1).lastIndexOf('.') + 1);
                    ids.append(n > 0 ? ", " : "").append(type).append(" id=").append(m.group(2));
                }
                if (ids.length() > 0) out.append("// layout ").append(name).append(": ").append(ids).append('\n');
                break;
            }
        }
        return out.toString();
    }
}
