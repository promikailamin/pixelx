package pro.pixelx.ai;

import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;

/** The Java runner must agree with the PyTorch model. Input files come from tests/parity.py. */
public final class ParityCheck {
    public static void main(String[] args) throws Exception {
        Model model = new Model(new FileInputStream(args[0]));
        String code = new String(Files.readAllBytes(Paths.get(args[1], "code.txt")), StandardCharsets.US_ASCII);
        String[] want = new String(Files.readAllBytes(Paths.get(args[1], "expect.txt")),
                StandardCharsets.US_ASCII).split("\n");
        List<Integer> ids = model.tokenizer.encode(code);
        StringBuilder got = new StringBuilder();
        for (int id : ids) got.append(id).append(' ');
        if (!got.toString().trim().equals(want[0])) fail("tokenizer differs");
        float[] state = null;
        for (int p = 0; p < ids.size(); p++) state = model.step(ids.get(p), p);
        float[] logits = model.logits(state);
        String[] expected = want[1].split(" ");
        if (Native.LOADED) {            // activations are int8 there: close, not equal
            int mine = 0, theirs = 0;
            double error = 0, size = 0;
            for (int i = 0; i < expected.length; i++) {
                float e = Float.parseFloat(expected[i]);
                if (logits[i] > logits[mine]) mine = i;
                if (e > Float.parseFloat(expected[theirs])) theirs = i;
                error += Math.abs(e - logits[i]);
                size += Math.abs(e);
            }
            if (mine != theirs || error > 0.1 * size) fail("native: token " + mine + "/" + theirs + ", error " + error / size);
            System.out.printf("native: same next token, logits off by %.1f%%%n", 100 * error / size);
        } else for (int i = 0; i < expected.length; i++) {
            float e = Float.parseFloat(expected[i]);
            if (Math.abs(e - logits[i]) > 0.02 + 0.002 * Math.abs(e)) fail("logit " + i + ": " + logits[i] + " != " + e);
        }
        System.out.println("tokenizer and " + logits.length + " logits agree over " + ids.size() + " tokens");

        String raw = "package a;\n\n\n// note\nString u = \"http://x\"; /* c\nc */\nint a = 1; // one\nfoo(";
        String clean = "String u = \"http://x\";\nint a = 1;\nfoo(";
        if (!Engine.asTrained(raw).equals(clean)) fail("preprocessing: " + Engine.asTrained(raw));

        Engine engine = new Engine(new FileInputStream(args[0]));
        String facts = "// layout activity_main: TextView id=title, Button id=save\n";
        String head = "public class MainActivity extends Activity {\n    protected void onCreate(Bundle b) {\n"
                + "        super.onCreate(b);\n        setContentView(R.layout.activity_main);\n";
        String[] lines = {"        TextView title = findViewById(R.id.", "        Button save = (Bu", "        super.onRes"};
        for (String line : lines) {
            long t = System.nanoTime();
            String added = engine.complete(facts, head + line, 80, 0.3f, null);
            System.out.printf("%s|%s   (%d ms)%n", line, added, (System.nanoTime() - t) / 1_000_000);
        }
        String block = head + "        for (int i = 0; i < items.size(); i++) {\n";
        System.out.println("--- block ---\n" + engine.complete(facts, block + "            ", 80, 0.3f, null) + "\n---");
        if (Engine.depth("a(\"}\", '{') {") != 1) fail("bracket depth");

        String scope = Engine.scope("class A {\n    void f() {\n        if (x) {\n            Toast.");
        if (Engine.depth(scope) != 1 || !scope.startsWith("        if")) fail("scope: " + scope);
        if (!Engine.closers("", "a.set(new B() {\n    public void c() {")
                .equals("\n    }\n});")) fail("closers: " + Engine.closers("", "a.set(new B() {\n    public void c() {"));
        System.out.println("--- if ---\n" + engine.complete(facts, head + "        if (test) {\n            Toast.", 96, 0.3f, null) + "\n---");

        String[] broken = {"        TextView title = findViewById(R.id.title)", "        Buton save = findViewById(R.id.save);",
                "        super.onCreat(b);"};
        for (String bad : broken) {
            long t = System.nanoTime();
            String[] fixes = engine.repair(facts, head, bad, "    }\n}\n", "o", 3);
            System.out.printf("fix %s -> %s   (%d ms)%n", bad.trim(), java.util.Arrays.toString(fixes), (System.nanoTime() - t) / 1_000_000);
        }

        long t = System.nanoTime();
        engine.complete(facts, head + lines[2] + "u", 80, 0.3f, null);
        System.out.printf("next keystroke: %d ms%n", (System.nanoTime() - t) / 1_000_000);
        engine.close();
        model.close();
    }

    private static void fail(String why) {
        System.out.println("FAILED: " + why);
        System.exit(1);
    }
}
