package pro.pixelx.kotlin.shim.beans;

/** java.beans is not on Android; this is its one method the compiler uses. */
public final class Introspector {
    private Introspector() {}

    public static String decapitalize(String name) {
        if (name == null || name.isEmpty()
                || name.length() > 1 && Character.isUpperCase(name.charAt(0)) && Character.isUpperCase(name.charAt(1))) {
            return name;
        }
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }
}
