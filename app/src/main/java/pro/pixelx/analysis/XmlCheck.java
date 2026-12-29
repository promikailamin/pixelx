package pro.pixelx.analysis;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.xml.parsers.SAXParserFactory;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.Locator;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

/** XML syntax plus Android mistakes in manifests and layouts. */
final class XmlCheck extends DefaultHandler {
    private final List<Problem> out = new ArrayList<>();
    private final Set<String> ids = new HashSet<>(), resources;
    private final boolean layout;
    private Locator at;
    private String component;
    private int component_line;
    private boolean has_exported, has_filter;

    private XmlCheck(boolean layout, Set<String> resources) {
        this.layout = layout;
        this.resources = resources;
    }

    /** @param resources every "type/name" the project defines, or null when libraries add their own */
    static List<Problem> run(String text, boolean layout, Set<String> resources) throws Exception {
        XmlCheck check = new XmlCheck(layout, resources);
        try {
            SAXParserFactory.newInstance().newSAXParser()
                    .parse(new InputSource(new StringReader(text)), check);
        } catch (SAXParseException e) {
            check.out.add(new Problem(true, Math.max(1, e.getLineNumber()), 0, e.getMessage()));
        }
        return check.out;
    }

    private void warn(String message) {
        out.add(new Problem(false, at == null ? 1 : at.getLineNumber(), 0, message));
    }

    @Override
    public void setDocumentLocator(Locator locator) {
        at = locator;
    }

    @Override
    public void startElement(String uri, String local, String tag, Attributes a) {
        for (int i = 0; i < a.getLength(); i++) {
            String name = a.getQName(i), value = a.getValue(i);
            if (name.equals("android:id") && value.startsWith("@+id/") && layout && !ids.add(value)) {
                warn("Duplicate id " + value + ": findViewById returns only the first");
            }
            if ((name.equals("android:text") || name.equals("android:hint")) && layout
                    && !value.isEmpty() && value.charAt(0) != '@' && value.charAt(0) != '?') {
                warn("Hardcoded text: put it in strings.xml");
            }
            if (name.equals("android:textSize") && value.matches("[\\d.]+(dp|dip|px)")) {
                warn("Use sp for textSize so it follows the user's font size");
            }
            if (resources != null && value.matches("@(string|color|drawable|layout|dimen|style|mipmap)/[\\w.]+")) {
                String key = value.substring(1).replace('.', '_');
                if (!resources.contains(key)) warn(value + " is not defined in this project");
            }
        }
        if (tag.equals("activity") || tag.equals("service") || tag.equals("receiver")) {
            component = tag;
            component_line = at == null ? 1 : at.getLineNumber();
            has_exported = a.getValue("android:exported") != null;
            has_filter = false;
        }
        if (tag.equals("intent-filter")) has_filter = true;
        if (tag.equals("application") && "true".equals(a.getValue("android:debuggable"))) {
            warn("debuggable=true is left in the manifest");
        }
    }

    @Override
    public void endElement(String uri, String local, String tag) {
        if (!tag.equals(component)) return;
        if (has_filter && !has_exported) {
            out.add(new Problem(true, component_line, 0, "This " + tag
                    + " has an intent-filter and needs android:exported, or install fails on Android 12+"));
        }
        component = null;
    }
}
