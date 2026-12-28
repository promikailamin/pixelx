package pro.pixelx.pipeline;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns .aidl interfaces into the Binder Stub and Proxy classes. The SDK's aidl is a desktop
 * program, so this is a smaller one of our own. It handles methods and oneway, primitives, String,
 * CharSequence, IBinder, AIDL interfaces, Parcelables, List, Map, arrays of primitives, String,
 * IBinder and Parcelables, and in/out/inout. Constants, enums, unions, structured parcelables and
 * explicit method ids are refused with a message.
 */
final class AidlCompiler {
    private static final List<String> PRIMITIVES = Arrays.asList(
            "boolean", "byte", "char", "int", "long", "float", "double");
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z_][\\w.]*|\\S");

    private static final class Param {
        String direction = "in", type, name;
    }

    private static final class Method {
        boolean oneway;
        String type, name;
        final List<Param> params = new ArrayList<>();
    }

    /** One .aidl file: an interface, or "parcelable X;". */
    private static final class Unit {
        String pkg = "", name;
        boolean is_interface, oneway;
        final Map<String, String> imports = new HashMap<>();
        final List<Method> methods = new ArrayList<>();
    }

    private AidlCompiler() {}

    /** @return the folder with the generated .java files, or null when there is no .aidl */
    static File compile(List<File> dirs, File into) throws IOException {
        Files2.delete_recursively(into);
        List<Unit> units = new ArrayList<>();
        Map<String, Boolean> known = new HashMap<>();       // full name -> is an interface
        for (File dir : dirs) {
            for (File file : Files2.list_recursively(dir, ".aidl")) {
                try {
                    Unit u = parse(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
                    units.add(u);
                    known.put(u.pkg + "." + u.name, u.is_interface);
                } catch (RuntimeException e) {
                    throw new IOException(file.getName() + ": " + e.getMessage(), e);
                }
            }
        }
        boolean wrote = false;
        for (Unit u : units) {
            if (!u.is_interface) continue;
            try {
                File out = new File(into, u.pkg.replace('.', '/') + "/" + u.name + ".java");
                Files2.mkdirs(out.getParentFile());
                Files.write(out.toPath(), new Writer(u, known).source().getBytes(StandardCharsets.UTF_8));
                wrote = true;
            } catch (RuntimeException e) {
                throw new IOException(u.name + ".aidl: " + e.getMessage(), e);
            }
        }
        return wrote ? into : null;
    }

    private static final class Tokens {
        final List<String> list = new ArrayList<>();
        int at;

        String peek() {
            if (at >= list.size()) throw new IllegalArgumentException("unexpected end of file");
            return list.get(at);
        }

        String next() {
            String t = peek();
            at++;
            return t;
        }

        boolean take(String t) {
            if (at >= list.size() || !list.get(at).equals(t)) return false;
            at++;
            return true;
        }

        void expect(String t) {
            String got = next();
            if (!got.equals(t)) throw new IllegalArgumentException("expected " + t + " but found " + got);
        }
    }

    private static Unit parse(String text) {
        text = text.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("//[^\\n]*", " ")
                .replaceAll("@\\w+(\\([^)]*\\))?", " ");      // annotations
        Tokens t = new Tokens();
        for (Matcher m = TOKEN.matcher(text); m.find(); ) t.list.add(m.group());
        Unit u = new Unit();
        if (t.take("package")) {
            u.pkg = t.next();
            t.expect(";");
        }
        while (t.take("import")) {
            String full = t.next();
            u.imports.put(full.substring(full.lastIndexOf('.') + 1), full);
            t.expect(";");
        }
        u.oneway = t.take("oneway");
        String kind = t.next();
        u.name = t.next();
        if (kind.equals("parcelable")) {
            if (!t.take(";")) throw new IllegalArgumentException("only \"parcelable Name;\" is supported");
            return u;
        }
        if (!kind.equals("interface")) throw new IllegalArgumentException(kind + " is not supported");
        u.is_interface = true;
        t.expect("{");
        while (!t.take("}")) {
            Method m = new Method();
            m.oneway = t.take("oneway") || u.oneway;
            m.type = type(t);
            if (m.type.equals("const")) throw new IllegalArgumentException("constants are not supported");
            m.name = t.next();
            t.expect("(");
            while (!t.take(")")) {
                Param p = new Param();
                if (t.peek().equals("in") || t.peek().equals("out") || t.peek().equals("inout")) p.direction = t.next();
                p.type = type(t);
                p.name = t.next();
                m.params.add(p);
                t.take(",");
            }
            if (t.peek().equals("=")) throw new IllegalArgumentException("explicit method ids are not supported");
            t.expect(";");
            u.methods.add(m);
        }
        return u;
    }

    private static String type(Tokens t) {
        StringBuilder out = new StringBuilder(t.next());
        if (t.take("<")) {
            out.append('<').append(type(t));
            while (t.take(",")) out.append(',').append(type(t));
            t.expect(">");
            out.append('>');
        }
        while (t.take("[")) {
            t.expect("]");
            out.append("[]");
        }
        return out.toString();
    }

    private static final class Writer {
        private final Unit u;
        private final Map<String, Boolean> known;
        private final StringBuilder out = new StringBuilder();

        Writer(Unit u, Map<String, Boolean> known) {
            this.u = u;
            this.known = known;
        }

        private String full(String name) {
            if (name.indexOf('.') >= 0) return name;
            String imported = u.imports.get(name);
            if (imported != null) return imported;
            String same = u.pkg + "." + name;
            return known.containsKey(same) ? same : name;
        }

        /** The type as Java code. */
        private String java(String type) {
            if (type.endsWith("[]")) return java(type.substring(0, type.length() - 2)) + "[]";
            if (type.startsWith("List")) return "java.util.List" + type.substring(4);
            if (type.startsWith("Map")) return "java.util.Map" + type.substring(3);
            if (type.equals("IBinder")) return "android.os.IBinder";
            if (PRIMITIVES.contains(type) || type.equals("void") || type.equals("String")
                    || type.equals("CharSequence")) return type;
            return full(type);
        }

        private boolean is_interface(String type) {
            return Boolean.TRUE.equals(known.get(full(type))) || type.matches("(.*\\.)?I[A-Z]\\w*")
                    && !known.containsKey(full(type)) && !type.equals("IBinder");
        }

        private static String capital(String s) {
            return Character.toUpperCase(s.charAt(0)) + s.substring(1);
        }

        /** Statement writing {@code value} into {@code parcel}. */
        private String write(String type, String parcel, String value, String flags) {
            if (type.equals("boolean")) return parcel + ".writeInt(" + value + " ? 1 : 0);";
            if (type.equals("char")) return parcel + ".writeInt((int) " + value + ");";
            if (type.equals("byte")) return parcel + ".writeByte(" + value + ");";
            if (PRIMITIVES.contains(type) || type.equals("String")) {
                return parcel + ".write" + capital(type) + "(" + value + ");";
            }
            if (type.equals("CharSequence")) {
                return "android.text.TextUtils.writeToParcel(" + value + ", " + parcel + ", " + flags + ");";
            }
            if (type.equals("IBinder")) return parcel + ".writeStrongBinder(" + value + ");";
            if (type.endsWith("[]")) {
                String element = type.substring(0, type.length() - 2);
                if (element.equals("IBinder")) return parcel + ".writeBinderArray(" + value + ");";
                if (PRIMITIVES.contains(element) || element.equals("String")) {
                    return parcel + ".write" + capital(element) + "Array(" + value + ");";
                }
                return parcel + ".writeTypedArray(" + value + ", " + flags + ");";
            }
            if (type.startsWith("List")) return parcel + ".writeList(" + value + ");";
            if (type.startsWith("Map")) return parcel + ".writeMap(" + value + ");";
            if (is_interface(type)) {
                return parcel + ".writeStrongBinder(" + value + " == null ? null : " + value + ".asBinder());";
            }
            return "if (" + value + " != null) { " + parcel + ".writeInt(1); " + value + ".writeToParcel(" + parcel
                    + ", " + flags + "); } else { " + parcel + ".writeInt(0); }";
        }

        /** Expression reading a new value of this type from {@code parcel}. */
        private String read(String type, String parcel) {
            if (type.equals("boolean")) return parcel + ".readInt() != 0";
            if (type.equals("char")) return "(char) " + parcel + ".readInt()";
            if (PRIMITIVES.contains(type) || type.equals("String")) return parcel + ".read" + capital(type) + "()";
            if (type.equals("CharSequence")) {
                return "android.text.TextUtils.CHAR_SEQUENCE_CREATOR.createFromParcel(" + parcel + ")";
            }
            if (type.equals("IBinder")) return parcel + ".readStrongBinder()";
            if (type.endsWith("[]")) {
                String element = type.substring(0, type.length() - 2);
                if (element.equals("IBinder")) return parcel + ".createBinderArray()";
                if (PRIMITIVES.contains(element) || element.equals("String")) {
                    return parcel + ".create" + capital(element) + "Array()";
                }
                return parcel + ".createTypedArray(" + full(element) + ".CREATOR)";
            }
            if (type.startsWith("List")) return parcel + ".readArrayList(" + u.name + ".class.getClassLoader())";
            if (type.startsWith("Map")) return parcel + ".readHashMap(" + u.name + ".class.getClassLoader())";
            if (is_interface(type)) return full(type) + ".Stub.asInterface(" + parcel + ".readStrongBinder())";
            return parcel + ".readInt() != 0 ? " + full(type) + ".CREATOR.createFromParcel(" + parcel + ") : null";
        }

        /** Statement filling an existing object for out and inout parameters. */
        private String read_into(Param p, String parcel) {
            if (p.type.endsWith("[]")) {
                String element = p.type.substring(0, p.type.length() - 2);
                if (element.equals("IBinder")) return parcel + ".readBinderArray(" + p.name + ");";
                if (PRIMITIVES.contains(element) || element.equals("String")) {
                    return parcel + ".read" + capital(element) + "Array(" + p.name + ");";
                }
                return parcel + ".readTypedArray(" + p.name + ", " + full(element) + ".CREATOR);";
            }
            if (p.type.startsWith("List")) {
                return p.name + ".clear(); " + parcel + ".readList(" + p.name + ", " + u.name + ".class.getClassLoader());";
            }
            if (p.type.startsWith("Map")) {
                return p.name + ".clear(); " + parcel + ".readMap(" + p.name + ", " + u.name + ".class.getClassLoader());";
            }
            return "if (" + parcel + ".readInt() != 0) " + p.name + ".readFromParcel(" + parcel + ");";
        }

        private String signature(Method m) {
            StringBuilder s = new StringBuilder(java(m.type) + " " + m.name + "(");
            for (int i = 0; i < m.params.size(); i++) {
                if (i > 0) s.append(", ");
                s.append(java(m.params.get(i).type)).append(' ').append(m.params.get(i).name);
            }
            return s.append(") throws android.os.RemoteException").toString();
        }

        private void line(int indent, String text) {
            for (int i = 0; i < indent; i++) out.append("    ");
            out.append(text).append('\n');
        }

        String source() {
            String name = u.name, descriptor = u.pkg.isEmpty() ? name : u.pkg + "." + name;
            if (!u.pkg.isEmpty()) line(0, "package " + u.pkg + ";\n");
            line(0, "@SuppressWarnings({\"unchecked\", \"deprecation\"})");
            line(0, "public interface " + name + " extends android.os.IInterface {");
            for (Method m : u.methods) line(1, signature(m) + ";");
            line(1, "public static abstract class Stub extends android.os.Binder implements " + name + " {");
            line(2, "private static final String DESCRIPTOR = \"" + descriptor + "\";");
            line(2, "public Stub() { attachInterface(this, DESCRIPTOR); }");
            line(2, "public static " + name + " asInterface(android.os.IBinder obj) {");
            line(3, "if (obj == null) return null;");
            line(3, "android.os.IInterface local = obj.queryLocalInterface(DESCRIPTOR);");
            line(3, "return local instanceof " + name + " ? (" + name + ") local : new Proxy(obj);");
            line(2, "}");
            line(2, "@Override public android.os.IBinder asBinder() { return this; }");
            for (int i = 0; i < u.methods.size(); i++) {
                line(2, "static final int TRANSACTION_" + u.methods.get(i).name
                        + " = android.os.IBinder.FIRST_CALL_TRANSACTION + " + i + ";");
            }
            line(2, "@Override public boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, "
                    + "int flags) throws android.os.RemoteException {");
            line(3, "if (code == INTERFACE_TRANSACTION) { reply.writeString(DESCRIPTOR); return true; }");
            line(3, "switch (code) {");
            for (Method m : u.methods) {
                line(4, "case TRANSACTION_" + m.name + ": {");
                line(5, "data.enforceInterface(DESCRIPTOR);");
                StringBuilder args = new StringBuilder();
                for (int i = 0; i < m.params.size(); i++) {
                    Param p = m.params.get(i);
                    String local = "a" + i;
                    if (i > 0) args.append(", ");
                    args.append(local);
                    if (!p.direction.equals("out")) {
                        line(5, java(p.type) + " " + local + " = " + read(p.type, "data") + ";");
                    } else if (p.type.endsWith("[]")) {
                        line(5, "int n" + i + " = data.readInt();");
                        String element = java(p.type.substring(0, p.type.length() - 2));
                        line(5, java(p.type) + " " + local + " = n" + i + " < 0 ? null : new " + element + "[n" + i + "];");
                    } else if (p.type.startsWith("List")) {
                        line(5, java(p.type) + " " + local + " = new java.util.ArrayList();");
                    } else if (p.type.startsWith("Map")) {
                        line(5, java(p.type) + " " + local + " = new java.util.HashMap();");
                    } else {
                        line(5, java(p.type) + " " + local + " = new " + java(p.type) + "();");
                    }
                }
                String call = m.name + "(" + args + ");";
                line(5, m.type.equals("void") ? call : java(m.type) + " result = " + call);
                if (!m.oneway) {
                    line(5, "reply.writeNoException();");
                    if (!m.type.equals("void")) {
                        line(5, write(m.type, "reply", "result", "android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE"));
                    }
                    for (int i = 0; i < m.params.size(); i++) {
                        if (m.params.get(i).direction.equals("in")) continue;
                        line(5, write(m.params.get(i).type, "reply", "a" + i,
                                "android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE"));
                    }
                }
                line(5, "return true;");
                line(4, "}");
            }
            line(4, "default: return super.onTransact(code, data, reply, flags);");
            line(3, "}");
            line(2, "}");
            proxy(name);
            line(1, "}");
            line(0, "}");
            return out.toString();
        }

        private void proxy(String name) {
            line(2, "private static class Proxy implements " + name + " {");
            line(3, "private final android.os.IBinder remote;");
            line(3, "Proxy(android.os.IBinder remote) { this.remote = remote; }");
            line(3, "@Override public android.os.IBinder asBinder() { return remote; }");
            for (Method m : u.methods) {
                line(3, "@Override public " + signature(m) + " {");
                line(4, "android.os.Parcel _data = android.os.Parcel.obtain();");
                if (!m.oneway) line(4, "android.os.Parcel _reply = android.os.Parcel.obtain();");
                line(4, "try {");
                line(5, "_data.writeInterfaceToken(DESCRIPTOR);");
                for (Param p : m.params) {
                    if (!p.direction.equals("out")) line(5, write(p.type, "_data", p.name, "0"));
                    else if (p.type.endsWith("[]")) line(5, "_data.writeInt(" + p.name + " == null ? -1 : " + p.name + ".length);");
                }
                line(5, "remote.transact(TRANSACTION_" + m.name + ", _data, " + (m.oneway ? "null, android.os.IBinder.FLAG_ONEWAY" : "_reply, 0") + ");");
                if (!m.oneway) {
                    line(5, "_reply.readException();");
                    if (!m.type.equals("void")) line(5, java(m.type) + " _result = " + read(m.type, "_reply") + ";");
                    for (Param p : m.params) if (!p.direction.equals("in")) line(5, read_into(p, "_reply"));
                    if (!m.type.equals("void")) line(5, "return _result;");
                }
                line(4, "} finally {");
                line(5, "_data.recycle();");
                if (!m.oneway) line(5, "_reply.recycle();");
                line(4, "}");
                line(3, "}");
            }
            line(2, "}");
        }
    }
}
