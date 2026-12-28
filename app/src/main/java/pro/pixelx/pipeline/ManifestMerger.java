package pro.pixelx.pipeline;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;

import java.io.File;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

/**
 * Adds what libraries declare (permissions, components, meta-data, queries) to the app's manifest.
 * The app always wins; libraries only add what is missing. Of the {@code tools:} markers,
 * {@code tools:node="remove"}, {@code "removeAll"} and {@code "replace"} are honoured.
 */
final class ManifestMerger {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String TOOLS = "http://schemas.android.com/tools";
    /** Attributes holding a class name, which a library may write relative to its own package. */
    private static final List<String> CLASS_ATTRS = Arrays.asList(
            "name", "targetActivity", "backupAgent", "appComponentFactory", "parentActivityName");
    private static final List<String> CLASS_TAGS = Arrays.asList(
            "application", "activity", "activity-alias", "service", "receiver", "provider");

    private ManifestMerger() {}

    /**
     * @param app the app's manifest, already patched by config.json
     * @param placeholders values for {@code ${name}} in library manifests
     */
    static void merge(File app, List<File> libraries, Map<String, String> placeholders, File out) throws Exception {
        Document doc = parse(read(app));
        Element root = doc.getDocumentElement();
        for (File library : libraries) {
            String xml = read(library);
            for (Map.Entry<String, String> p : placeholders.entrySet()) {
                xml = xml.replace("${" + p.getKey() + "}", p.getValue());
            }
            Element lib = parse(xml).getDocumentElement();
            qualify(lib, lib.getAttribute("package"));
            merge_children(root, lib);
        }
        clean(root);
        Transformer t = TransformerFactory.newInstance().newTransformer();
        t.setOutputProperty(OutputKeys.ENCODING, "utf-8");
        StringWriter text = new StringWriter();
        t.transform(new DOMSource(doc), new StreamResult(text));
        Files2.mkdirs(out.getParentFile());
        Files.write(out.toPath(), text.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void merge_children(Element into, Element from) {
        for (Element child : children(from)) {
            String tag = child.getTagName();
            if (into.getTagName().equals("manifest") && (tag.equals("uses-sdk") || tag.equals("instrumentation"))) {
                continue;       // the app decides these
            }
            Element mine = find(into, child);
            if (mine == null) {
                if (!removes_all(into, tag)) into.appendChild(into.getOwnerDocument().importNode(child, true));
                continue;
            }
            String node = mine.getAttributeNS(TOOLS, "node");
            if (node.equals("remove") || node.equals("removeAll") || node.equals("replace")) continue;
            add_attributes(mine, child);
            merge_children(mine, child);
        }
    }

    /** The element of {@code parent} that stands for the same declaration as {@code other}. */
    private static Element find(Element parent, Element other) {
        String tag = other.getTagName();
        String key = key(other);
        for (Element e : children(parent)) {
            if (!e.getTagName().equals(tag)) continue;
            // only one of these may exist
            if (tag.equals("application") || tag.equals("queries") || tag.equals("supports-screens")) return e;
            if (!key.isEmpty() ? key.equals(key(e)) : same(e, other)) return e;
        }
        return null;
    }

    private static String key(Element e) {
        if (e.getTagName().equals("intent-filter") || e.getTagName().equals("intent")) return "";
        String name = e.getAttributeNS(ANDROID, "name");
        return name.isEmpty() ? e.getAttributeNS(ANDROID, "glEsVersion") : name;
    }

    /** Same attributes and children, for elements without a name. */
    private static boolean same(Element a, Element b) {
        return describe(a).equals(describe(b));
    }

    private static String describe(Element e) {
        List<String> parts = new ArrayList<>();
        NamedNodeMap attributes = e.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            Node a = attributes.item(i);
            if (!TOOLS.equals(a.getNamespaceURI())) parts.add(a.getNodeName() + "=" + a.getNodeValue());
        }
        for (Element child : children(e)) parts.add(describe(child));
        parts.sort(null);
        return e.getTagName() + parts;
    }

    private static boolean removes_all(Element parent, String tag) {
        for (Element e : children(parent)) {
            if (e.getTagName().equals(tag) && e.getAttributeNS(TOOLS, "node").equals("removeAll")) return true;
        }
        return false;
    }

    private static void add_attributes(Element into, Element from) {
        NamedNodeMap attributes = from.getAttributes();
        List<String> removed = Arrays.asList(into.getAttributeNS(TOOLS, "remove").split("\\s*,\\s*"));
        for (int i = 0; i < attributes.getLength(); i++) {
            Node a = attributes.item(i);
            if (!ANDROID.equals(a.getNamespaceURI()) || removed.contains("android:" + a.getLocalName())) continue;
            if (!into.hasAttributeNS(ANDROID, a.getLocalName())) {
                into.setAttributeNS(ANDROID, "android:" + a.getLocalName(), a.getNodeValue());
            }
        }
    }

    private static void qualify(Element e, String pkg) {
        if (CLASS_TAGS.contains(e.getTagName()) && !pkg.isEmpty()) {
            for (String attr : CLASS_ATTRS) {
                String value = e.getAttributeNS(ANDROID, attr);
                if (value.isEmpty()) continue;
                if (value.startsWith(".")) value = pkg + value;
                else if (value.indexOf('.') < 0) value = pkg + "." + value;
                e.setAttributeNS(ANDROID, "android:" + attr, value);
            }
        }
        for (Element child : children(e)) qualify(child, pkg);
    }

    /** Drops removed elements and the tools: attributes, which aapt2 has no use for. */
    private static void clean(Element e) {
        String node = e.getAttributeNS(TOOLS, "node");
        if (node.equals("remove") || node.equals("removeAll")) {
            e.getParentNode().removeChild(e);
            return;
        }
        NamedNodeMap attributes = e.getAttributes();
        for (int i = attributes.getLength() - 1; i >= 0; i--) {
            Node a = attributes.item(i);
            if (TOOLS.equals(a.getNamespaceURI())) e.removeAttributeNode((org.w3c.dom.Attr) a);
        }
        for (Element child : children(e)) clean(child);
    }

    private static List<Element> children(Element e) {
        List<Element> out = new ArrayList<>();
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element) out.add((Element) n);
        }
        return out;
    }

    private static Document parse(String xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
    }

    private static String read(File f) throws java.io.IOException {
        String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }
}
