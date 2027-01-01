package pro.pixelx.ai;

/** Runs the real model on a desktop: shows what it suggests and how long it takes. */
public final class Check {
    private static final String FACTS = "//:java\n// layout activity_main: TextView id=title, Button id=send, EditText id=input\n";
    private static final String HEAD = "import android.app.Activity;\nimport android.os.Bundle;\n"
            + "import android.widget.TextView;\nimport android.widget.Button;\n\n"
            + "public class MainActivity extends Activity {\n    private TextView title;\n\n"
            + "    @Override\n    protected void onCreate(Bundle state) {\n        super.onCreate(state);\n";

    public static void main(String[] args) throws Exception {
        long t = System.currentTimeMillis();
        Engine engine = new Engine(args[0]);
        System.out.println("load " + (System.currentTimeMillis() - t) + " ms");
        String tail = "\n    }\n}\n";
        String[] typed = {"        setContentView(R.layout.", "        title = findViewById(R.id.",
                "        Button send = ", "        send.setOnClickListener(v -> {", "        for (int i = 0; i < "};
        int shown = 0;
        for (String line : typed) {
            t = System.currentTimeMillis();
            String got = engine.fill(FACTS, HEAD + line, tail, 80, 0.3f, null);
            System.out.println("--- " + (System.currentTimeMillis() - t) + " ms\n" + line + "\u2502" + got);
            if (!got.isEmpty()) shown++;
        }
        t = System.currentTimeMillis();
        String[] fixes = engine.repair(FACTS, HEAD, "        setContentView(R.layout.activity_main)", tail, "s", 3);
        System.out.println("--- repair " + (System.currentTimeMillis() - t) + " ms\n" + String.join("\n", fixes));
        engine.close();
        if (shown == 0) throw new AssertionError("the model suggested nothing at all");
        if (fixes.length == 0) throw new AssertionError("no repair candidate");
    }
}
