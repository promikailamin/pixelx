import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import pro.pixelx.editor.ContextSummaryEngine;

/** Builds a small project and checks what the model would be told about one of its files. */
public final class ContextSummaryCheck {
    private static File root;

    public static void main(String[] args) throws Exception {
        root = new File(args[0]);
        write("manifest/AndroidManifest.xml", "<manifest package=\"com.demo\"><application>"
                + "<activity android:name=\".MainActivity\"/></application></manifest>");
        write("res/layout/main.xml", "<LinearLayout><TextView android:id=\"@+id/title\"/>"
                + "<!-- <View android:id=\"@+id/gone\"/> --><Button android:id=\"@+id/save\"/></LinearLayout>");
        write("res/values/strings.xml", "<resources><string name=\"app_name\">A</string>"
                + "<string name=\"hello\">Hi</string></resources>");
        write("src/com/demo/User.java", "package com.demo;\npublic class User {\n    public String name;\n"
                + "    private int secret;\n    public String label() { return \"{\"; }\n}\n");
        write("src/com/demo/UserStore.java", "package com.demo;\npublic class UserStore extends Base {\n"
                + "    public void save(User user) {\n        int local = 1;\n    }\n}\n");
        write("src/com/demo/Base.java", "package com.demo;\npublic class Base {\n    protected int count;\n}\n");
        write("src/com/demo/Mode.java", "package com.demo;\npublic enum Mode {\n    LIGHT, DARK;\n}\n");
        write("src/com/demo/Repo.kt", "package com.demo\nclass Repo(val url: String) {\n"
                + "    fun load(id: Int): User? {\n        val tmp = 1\n    }\n}\n");

        ContextSummaryEngine engine = new ContextSummaryEngine();
        engine.refresh(root);
        List<String> file = Arrays.asList("package com.demo;", "public class MainActivity extends Activity {",
                "    private UserStore store;", "    private TextView title;",
                "    protected void onCreate(Bundle state) {", "        setContentView(R.layout.main);",
                "        store.", "    }", "}");
        String path = new File(root, "src/com/demo/MainActivity.java").getPath();
        String out = engine.summary(file, path, 6, 2200);
        System.out.println(out);
        has(out, "// package com.demo");
        has(out, "// layout main: TextView id=title, Button id=save");
        has(out, "// class UserStore extends Base: void save(User user)");
        has(out, "// class User: String name, String label()");
        hasNot(out, "secret");
        hasNot(out, "local");
        hasNot(out, "gone");
        has(out, "// class Base: int count");
        has(out, "// other classes: Mode, Repo");

        out = engine.summary(Arrays.asList("class A {", "    String s = getString(R.string."), path, 1, 2200);
        has(out, "// string: app_name, hello");

        out = engine.summary(Arrays.asList("class A {", "    Repo repo;", "    Mode m = Mode."), path, 2, 2200);
        has(out, "// class Mode: LIGHT, DARK");
        has(out, "// class Repo: val url: String, fun load(id: Int): User?");
        hasNot(out, "tmp");

        StringBuilder filler = new StringBuilder("class Long {\n    private int counter;\n");
        for (int i = 0; i < 200; i++) filler.append("    // filler filler filler\n");
        filler.append("    void f() { co");
        List<String> big = Arrays.asList(filler.toString().split("\n"));
        has(engine.summary(big, path, big.size() - 1, 2200), "// this class Long: int counter");

        for (int budget : new int[]{0, 80, 300})
            if (engine.summary(file, path, 6, budget).length() > budget) throw new AssertionError("over " + budget);

        write("src/com/demo/User.java", "package com.demo;\npublic class User {\n    public int age;\n}\n");
        engine.refresh(root);
        has(engine.summary(file, path, 6, 2200), "// class User: int age");
        System.out.println("SUMMARY-OK");
    }

    private static void write(String name, String text) throws Exception {
        File file = new File(root, name);
        file.getParentFile().mkdirs();
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static void has(String out, String part) {
        if (!out.contains(part)) throw new AssertionError("missing " + part + " in:\n" + out);
    }

    private static void hasNot(String out, String part) {
        if (out.contains(part)) throw new AssertionError("should not have " + part + " in:\n" + out);
    }
}
