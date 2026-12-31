package codeformatter;

/**
 * Self test (desktop only). Run: java codeformatter.FormatterSelfTest [-v]
 *
 * For every sample it checks:
 *  1. formatting twice gives the same result (idempotent)
 *  2. no token was added or removed (text without whitespace is identical)
 * Use -v to print the formatted output of every sample.
 */
public final class FormatterSelfTest {

    private static final String[] JAVA = {
        // 1: everything on one line
        "package a.b;import java.util.*;public class A{private int x=1;public void f(int a,int b){if(a>b){x=a;}else if(a<b)x=b;else{x=0;}for(int i=0;i<10;i++)x+=i;while(x>0)x--;do{x++;}while(x<5);}}",
        // 2: switch, lambda, generics, annotations, ternary, labels
        "@SuppressWarnings({\"unchecked\",\"rawtypes\"})\npublic class B<T extends Comparable<T>> implements Runnable{\n@Override public void run(){Map<String,List<Integer>> m=new HashMap<>();\nswitch(x){case 1:case 2:foo();break;default:bar();}\nint r=switch(y){case 1->10;case 2->{int q=3;yield q;}default->-1;};\nlist.forEach(e->{System.out.println(e);});\nString s=a<b?\"x\":\"y\";outer:for(;;){break outer;}\nint v=(int)-x+ ++y - -z;boolean ok=!flag&&a<b&&c>d;\nCollections.<String>emptyList();\n}\npublic static <U> U id(U u){return u;}}",
        // 3: arrays, enum, interface, try/catch, anonymous class, comments, text block
        "public enum E{A(1),B(2){void f(){}},C(3);private final int v;E(int v){this.v=v;}}\ninterface I{void a();default void b(){}}\nclass C{int[] a={1,2,3};int[][] b={{1,2},{3,4}};\nint[] c={\n1,\n2\n};\n/** doc\n * more */\nvoid f()throws Exception{try(InputStream in=open()){x();}catch(IOException|RuntimeException e){// c1\ny();}finally{z();}\nnew Thread(new Runnable(){public void run(){go();}}).start();\nString t=\"\"\"\n   hello\n     world\n   \"\"\";\nint x = 1; // trailing\n/* block */ int y;\n}}",
        // 4: broken code must not crash
        "class Broken{void f(){if(x){ foo(; }} } } int ;; \"unterminated\n/* open comment",
        // 5: already formatted input with odd wraps
        "class D {\n    void f() {\n        String s = \"a\"\n            + \"b\"\n            + \"c\";\n        foo(a,\n            b);\n        list.stream()\n            .map(x -> x + 1)\n            .collect(toList());\n    }\n}\n",
        // 6: records, annotations types, enum constant bodies, casts, dangling else, switch forms
        "@interface Foo{String value()default \"a\";int[] nums()default{1,2};}\npublic record P(int x,int y){P{if(x<0)throw new IllegalArgumentException();}static int z;static{z=1;}{z=2;}}\nenum Op{PLUS(\"+\"){public int apply(int a,int b){return a+b;}},MINUS(\"-\"){public int apply(int a,int b){return a-b;}};private final String s;Op(String s){this.s=s;}}\nclass T<K,V extends List<? extends Number>>extends Base<K>{void m(final int... xs)throws A,B{\nint i=0,j=10;if(i<j&&j>>1>i){i=j>>>2;}Object o=(String)obj;int n=(int)(x*2);boolean b2=i<j==j>i;\nif(a)if(b)c();else d();\nswitch(t){case A:{x();break;}case B:y();default:z();}\nswitch(e){case \"a\",\"b\"->f();default->{g();}}\ni=i+++ ++j;i=a- -b;int[] a2=new int[]{1,2,3};\n}}",
    };

    private static final String[] KOTLIN = {
        // 1: one-liners, declarations, when, generics, string templates
        "package a.b\nimport kotlin.math.*\ndata class User(val name:String,val age:Int=0)\nsealed class S{object E:S()\nclass C(val r:Double):S()}\nfun f(a:Int,b:String?):Int{val x=a;val y=if(a<0)-a else a\nwhen(x){1,2->println(\"a=$a ${b?.length}\")\nin 3..5->{val t=x*2\nprintln(t)}\nelse->{}}\nreturn y}",
        // 2: lambdas, chains, braceless if/else, labels, generics with >>=, annotations, comments
        "/**\n  * doc\n */\n@Composable\nfun G(m:Modifier=Modifier){Column(modifier=m\n.fillMaxSize(),\nverticalArrangement=Arrangement.Center){\n// c\nText(\"hi\") // t\n}\nval v:Map<String,List<Int>>=mapOf()\nlist.filter{it>0}.map{x->x*2}.forEach{println(it)}\nloop@ for(i in 1..3){if(i==2)break@loop}\nif(a)\nfoo()\nelse\nbar()\nval s=x?.let{it.length}?:0\nval n=a!!+b as? Int\n}",
        // 3: classes, companion, anonymous object, raw string, Allman braces, enum with body
        "class VM:ViewModel()\n{\ncompanion object{const val TAG=\"VM\"}\nval o=object:Runnable{override fun run(){go()}}\nval t=\"\"\"\n  raw $x\n\"\"\".trimIndent()\nfun load()\n{\nviewModelScope.launch{repo.fetch().map{it}.filter{true}}\n}\n}\nenum class C(val v:Int){A(1),B(2){override fun f()=1};abstract fun f():Int=0}",
        // 4: broken code must not crash
        "fun f({ if(x { foo( } } ) \"unterminated\n/* open comment",
    };

    private static final String[] XML = {
        "<?xml version=\"1.0\" encoding=\"utf-8\"?><LinearLayout xmlns:android=\"http://schemas.android.com/apk/res/android\" android:layout_width=\"match_parent\" android:layout_height=\"match_parent\" android:orientation=\"vertical\"><TextView android:id=\"@+id/t\" android:text=\"Hi\"/><!-- c --><Button android:id=\"@+id/b\"></Button></LinearLayout>",
        "<resources>\n<string name=\"a\">  Hello  </string><string name=\"b\">Hello <b>bold</b> text</string>\n\n\n<string name=\"c\">\n   multi\n   line\n</string></resources>",
        "<!DOCTYPE note [<!ELEMENT note (#PCDATA)>]><note><![CDATA[ a < b ]]><x/><y a=1 b='2'/><pre xml:space=\"preserve\">  keep\n   this </pre></note>",
        "<a><b><c></a><d>text</d></x>",
    };

    private static final String[] JSON = {
        // 1: minified nested object and array
        "{\"package\":\"com.example.app\",\"versionCode\":1,\"flags\":[true,false,null],\"nested\":{\"a\":-3.14e2,\"emptyObj\":{},\"emptyArr\":[]}}",
        // 2: escaped characters and delimiters inside strings
        "{\"text\":\"a:b,c{d}[e]\\\"f\\\\g\\n\",\"unicode\":\"\\u0041\"}",
        // 3: 2-space indented input reformatted to 4-space default
        "{\n  \"name\": \"pixelx\",\n  \"items\": [\n    \"one\",\n    \"two\"\n  ]\n}",
        // 4: top-level array
        "[1,{\"k\":\"v\"},[2,3]]",
        // 5: broken / incomplete JSON must not crash
        "{\"a\":1,\"b\":[2,3,{\"c\":\"unterminated",
    };

    public static void main(String[] args) {
        boolean verbose = args.length > 0 && args[0].equals("-v");
        int fail = 0;
        JavaFormatter jf = new JavaFormatter();
        XmlFormatter xf = new XmlFormatter();
        JsonFormatter jsf = new JsonFormatter();
        for (int i = 0; i < JAVA.length; i++) {
            fail += check("java#" + (i + 1), JAVA[i], jf.format(JAVA[i]), jf.format(jf.format(JAVA[i])), verbose, true);
        }
        KotlinFormatter kf = new KotlinFormatter();
        for (int i = 0; i < KOTLIN.length; i++) {
            fail += check("kotlin#" + (i + 1), KOTLIN[i], kf.format(KOTLIN[i]), kf.format(kf.format(KOTLIN[i])), verbose, false);
        }
        for (int i = 0; i < JSON.length; i++) {
            fail += check("json#" + (i + 1), JSON[i], jsf.format(JSON[i]), jsf.format(jsf.format(JSON[i])), verbose, false);
        }
        fail += detect("detect java", "package a;\npublic class A {\n    void f() { int x = 1; }\n}\n", CodeFormatter.Language.JAVA);
        fail += detect("detect kotlin", KOTLIN[0], CodeFormatter.Language.KOTLIN);
        fail += detect("detect xml", XML[0], CodeFormatter.Language.XML);
        fail += detect("detect json object", JSON[0], CodeFormatter.Language.JSON);
        fail += detect("detect json array", JSON[3], CodeFormatter.Language.JSON);
        fail += cursorTest();
        fail += expect("java header blank lines",
                new JavaFormatter().format("package a.b;import java.util.*;import java.io.File;public class A{}"),
                "package a.b;\n\nimport java.util.*;\nimport java.io.File;\n\npublic class A {}\n");
        fail += expect("java header: no doubling, comment between imports kept together",
                new JavaFormatter().format("package a;\n\nimport b.C;\n// x\nimport d.E;\n\n\n@Foo class X{}\n"),
                "package a;\n\nimport b.C;\n// x\nimport d.E;\n\n@Foo\nclass X {}\n");
        fail += expect("java header option off",
                new JavaFormatter().setBlankLineAfterHeader(false).format("package a;import b.C;class X{}"),
                "package a;\nimport b.C;\nclass X {}\n");
        fail += expect("kotlin header blank lines",
                new KotlinFormatter().format("package a.b\nimport x.Y\nimport z.W as Q\nclass A(val x:Int)\n"),
                "package a.b\n\nimport x.Y\nimport z.W as Q\n\nclass A(val x: Int)\n");
        fail += expect("json default 4-space indent",
                CodeFormatter.formatJson("{\"a\":1,\"b\":{\"c\":[2,3],\"empty\":{},\"list\":[]}}"),
                "{\n    \"a\": 1,\n    \"b\": {\n        \"c\": [\n            2,\n            3\n        ],\n        \"empty\": {},\n        \"list\": []\n    }\n}\n");
        fail += expect("json 2-space converted to 4-space",
                CodeFormatter.formatJson(JSON[2]),
                "{\n    \"name\": \"pixelx\",\n    \"items\": [\n        \"one\",\n        \"two\"\n    ]\n}\n");
        fail += expect("json escaped string preserved",
                CodeFormatter.formatJson(JSON[1]),
                "{\n    \"text\": \"a:b,c{d}[e]\\\"f\\\\g\\n\",\n    \"unicode\": \"\\u0041\"\n}\n");
        fail += expect("json top-level array",
                CodeFormatter.formatJson(JSON[3]),
                "[\n    1,\n    {\n        \"k\": \"v\"\n    },\n    [\n        2,\n        3\n    ]\n]\n");
        for (int i = 0; i < XML.length; i++) {
            fail += check("xml#" + (i + 1), XML[i], xf.format(XML[i]), xf.format(xf.format(XML[i])), verbose, false);
        }
        System.out.println(fail == 0 ? "ALL PASSED" : fail + " FAILED");
        if (fail != 0) {
            System.exit(1);
        }
    }

    private static int check(String name, String in, String once, String twice, boolean verbose, boolean java) {
        int fail = 0;
        StringBuilder why = new StringBuilder();
        if (!once.equals(twice)) {
            why.append(" not-idempotent");
            fail = 1;
        }
        if (!strip(in).equals(strip(once))) {
            why.append(" tokens-changed");
            fail = 1;
        }
        System.out.println((fail == 0 ? "PASS " : "FAIL ") + name + why);
        if (verbose || fail != 0) {
            System.out.println("-----");
            System.out.print(once);
            if (!once.equals(twice)) {
                System.out.println("----- second pass:");
                System.out.print(twice);
            }
            System.out.println("-----");
        }
        return fail;
    }

    /** For every caret position the number of code characters before the caret must stay the same. */
    private static int cursorTest() {
        String[][] samples = {
            {JAVA[1], "J"}, {JAVA[2], "J"},
            {KOTLIN[1], "K"}, {KOTLIN[2], "K"},
            {XML[0], "X"}, {XML[1], "X"},
            {JSON[0], "S"}, {JSON[2], "S"}, {JSON[3], "S"}
        };
        int bad = 0;
        int checks = 0;
        for (String[] smp : samples) {
            String src = smp[0];
            CodeFormatter.Language lang = smp[1].equals("J") ? CodeFormatter.Language.JAVA
                    : smp[1].equals("K") ? CodeFormatter.Language.KOTLIN
                    : smp[1].equals("S") ? CodeFormatter.Language.JSON : CodeFormatter.Language.XML;
            for (int pos = 0; pos <= src.length(); pos++) {
                CodeFormatter.Result r = CodeFormatter.formatWithCursor(src, pos, lang);
                checks++;
                boolean inRange = r.cursor >= 0 && r.cursor <= r.text.length();
                if (!inRange || strip(src.substring(0, pos)).length() != strip(r.text.substring(0, r.cursor)).length()) {
                    bad++;
                }
            }
        }
        System.out.println((bad == 0 ? "PASS " : "FAIL ") + "cursor mapping (" + checks + " positions)");
        return bad == 0 ? 0 : 1;
    }

    private static int expect(String name, String got, String want) {
        boolean ok = got.equals(want);
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) {
            System.out.println("--- got:\n" + got + "--- want:\n" + want + "---");
        }
        return ok ? 0 : 1;
    }

    private static int detect(String name, String text, CodeFormatter.Language want) {
        CodeFormatter.Language got = CodeFormatter.detect(text);
        System.out.println((got == want ? "PASS " : "FAIL ") + name + (got == want ? "" : " (got " + got + ")"));
        return got == want ? 0 : 1;
    }

    private static String strip(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isWhitespace(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
