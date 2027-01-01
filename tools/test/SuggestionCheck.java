import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import pro.pixelx.complete.SuggestionEngine;

/** Runs the engine against a pretend model. */
public final class SuggestionCheck {
    private static final List<Consumer<String>> asked = new ArrayList<>();
    private static String shown;
    private static int stops;

    public static void main(String[] args) {
        SuggestionEngine engine = new SuggestionEngine(new SuggestionEngine.Model() {
            public void ask(String facts, String prefix, Consumer<String> answer) { asked.add(answer); }
            public void stop() { stops++; }
        });
        SuggestionEngine.Names names = new SuggestionEngine.Names() {
            public boolean missingResource(String type, String name) { return name.equals("gone"); }
            public boolean missingMethod(String receiver, String method) { return method.equals("fly"); }
        };
        String above = "class A {\n";

        // typing on while the model thinks does not ask again, and the late answer still fits
        engine.suggest("", above, "text.", "}", null, names, (h, r) -> shown = r);
        engine.moved(above, "text.se");
        asked.get(0).accept("setText(name);");
        check("late answer", "tText(name);", shown);
        check("one request", 1, asked.size());

        // deleting comes back from memory
        shown = null;
        engine.suggest("", above, "text.s", "}", null, names, (h, r) -> shown = r);
        check("remembered", "etText(name);", shown);
        check("still one request", 1, asked.size());

        // typing something else asks anew, and the old answer is ignored
        engine.suggest("", above, "int x", "}", null, names, (h, r) -> shown = r);
        int before = stops;
        engine.moved(above, "long");
        check("stopped", before + 1, stops);
        shown = null;
        asked.get(1).accept(" = 1;");
        check("ignored", null, shown);

        check("unknown id", null, f("v = ", "findViewById(R.id.gone);", names));
        check("known id", "findViewById(R.id.ok);", f("v = ", "findViewById(R.id.ok);", names));
        check("unknown method", null, f("bird.", "fly();", names));
        check("inside a string", "\"bird.fly()\";", f("s = ", "\"bird.fly()\";", names));
        check("open string", null, f("s = ", "\"abc", names));
        check("cut at the bad line", "go();\n    stop();",
                f("", "go();\n    stop();\n    bird.fly();\n    end();", names));
        check("repeat of the line above", null,
                SuggestionEngine.filter("", "count++;", "}", "count++;", names));
        // a request with nothing to say does not block the next one
        engine.cancel();
        int count = asked.size();
        engine.suggest("", above, "int", "}", null, names, (h, r) -> shown = r);
        engine.moved(above, "int y");
        engine.suggest("", above, "int y", "}", null, names, (h, r) -> shown = r);
        check("waits", count + 1, asked.size());
        asked.get(count).accept(null);
        check("asks again", count + 2, asked.size());
        shown = null;
        asked.get(count + 1).accept(" = 2;");
        check("new answer", " = 2;", shown);
        System.out.println("SUGGEST-OK");
    }

    private static String f(String head, String added, SuggestionEngine.Names names) {
        return SuggestionEngine.filter(head, "{", "}", added, names);
    }

    private static void check(String what, Object want, Object got) {
        if (want == null ? got != null : !want.equals(got))
            throw new AssertionError(what + ": wanted " + want + ", got " + got);
    }
}
