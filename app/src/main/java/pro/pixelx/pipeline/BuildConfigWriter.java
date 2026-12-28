package pro.pixelx.pipeline;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

/** Writes BuildConfig.java as Gradle does, when config.json asks for it. */
final class BuildConfigWriter {
    private BuildConfigWriter() {}

    /** @return the source folder to compile, or null when the project has no BuildConfig */
    static File write(ProjectConfig config, String manifest, File into) throws IOException {
        Files2.delete_recursively(into);
        Map<String, Object> fields = config.object("buildConfigFields");
        if (!Boolean.TRUE.equals(config.flag("buildConfig")) && fields.isEmpty()) return null;
        String pkg = ProjectConfig.attribute(manifest, "manifest", "package");
        if (pkg == null) throw new IOException("BuildConfig needs a package name");

        StringBuilder java = new StringBuilder("package " + pkg + ";\n\npublic final class BuildConfig {\n");
        field(java, "DEBUG", Boolean.TRUE.equals(config.debuggable));
        field(java, "APPLICATION_ID", config.application_id != null ? config.application_id : pkg);
        String code = ProjectConfig.attribute(manifest, "manifest", "android:versionCode");
        String name = ProjectConfig.attribute(manifest, "manifest", "android:versionName");
        field(java, "VERSION_CODE", code == null ? 1L : Long.parseLong(code.trim()));
        field(java, "VERSION_NAME", name == null ? "" : name);
        for (Map.Entry<String, Object> e : fields.entrySet()) field(java, e.getKey(), e.getValue());
        java.append("}\n");

        File file = new File(into, pkg.replace('.', '/') + "/BuildConfig.java");
        Files2.mkdirs(file.getParentFile());
        Files.write(file.toPath(), java.toString().getBytes(StandardCharsets.UTF_8));
        return into;
    }

    private static void field(StringBuilder out, String name, Object value) throws IOException {
        if (!name.matches("[A-Za-z_][A-Za-z0-9_]*")) throw new IOException("Bad BuildConfig field name: " + name);
        String type, literal;
        if (value instanceof Boolean) {
            type = "boolean";
            literal = value.toString();
        } else if (value instanceof Long || value instanceof Integer) {
            long n = ((Number) value).longValue();
            boolean small = n == (int) n;
            type = small ? "int" : "long";
            literal = small ? Long.toString(n) : n + "L";
        } else if (value instanceof Double) {
            type = "double";
            literal = value.toString();
        } else {
            type = "String";
            literal = value == null ? "null" : "\"" + String.valueOf(value).replace("\\", "\\\\")
                    .replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\"";
        }
        out.append("    public static final ").append(type).append(' ').append(name)
                .append(" = ").append(literal).append(";\n");
    }
}
