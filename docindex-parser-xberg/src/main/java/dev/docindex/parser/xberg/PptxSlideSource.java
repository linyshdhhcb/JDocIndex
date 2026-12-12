package dev.docindex.parser.xberg;

import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/** Compares the source slide list with the numbered parts traversed by Xberg 1.5.4. */
record PptxSlideSource(int expectedSlides, List<Part> parts) {
    /** Indexed by native part number minus one; position is its one-based source slide number. */
    record Part(int position, boolean hidden) {}

    private static final Pattern SLIDE_TARGET = Pattern.compile("(?:/ppt/)?slides/slide([1-9][0-9]{0,8})\\.xml");
    private static final String P = "http://schemas.openxmlformats.org/presentationml/2006/main";
    private static final String R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String RELS = "http://schemas.openxmlformats.org/package/2006/relationships";
    private static final int MAX_XML_BYTES = 4 * 1024 * 1024;
    private static final int MAX_TOTAL_XML_BYTES = 32 * 1024 * 1024;

    static PptxSlideSource read(Path file, int nativeCount) throws IOException {
        int expected = 0;
        try (var zip = new ZipFile(file.toFile())) {
            var xml = new Parts(zip);
            int slideParts = countSlideParts(zip);
            var rootLinks = relationships(xml, "_rels/.rels", "officeDocument");
            if (rootLinks.size() != 1 || !rootLinks.containsValue("ppt/presentation.xml")
                    && !rootLinks.containsValue("/ppt/presentation.xml")) {
                throw new UnsupportedPart();
            }
            var presentation = xml.element("ppt/presentation.xml", P, "presentation");
            var lists = presentation.getElementsByTagNameNS(P, "sldIdLst");
            if (lists.getLength() != 1 || lists.item(0).getParentNode() != presentation) {
                throw new UnsupportedPart();
            }
            var list = (Element) lists.item(0);
            var ids = list.getElementsByTagNameNS(P, "sldId");
            expected = ids.getLength();
            var targets = relationships(xml, "ppt/_rels/presentation.xml.rels", "slide");
            if (expected != nativeCount || expected != slideParts || expected != targets.size()) {
                throw new UnsupportedPart();
            }
            var parts = new Part[expected];
            var slideIds = new HashSet<String>();
            for (int i = 0; i < expected; i++) {
                var id = (Element) ids.item(i);
                String target = targets.get(id.getAttributeNS(R, "id"));
                if (id.getParentNode() != list || target == null || id.getAttribute("id").isEmpty()
                        || !slideIds.add(id.getAttribute("id"))) {
                    throw new UnsupportedPart();
                }
                var match = SLIDE_TARGET.matcher(target);
                if (!match.matches()) {
                    throw new UnsupportedPart();
                }
                int part = Integer.parseInt(match.group(1));
                if (part > expected || parts[part - 1] != null) {
                    throw new UnsupportedPart();
                }
                var root = xml.element("ppt/slides/slide" + part + ".xml", P, "sld");
                boolean hidden = switch (root.hasAttribute("show") ? root.getAttribute("show") : "true") {
                    case "1", "true" -> false;
                    case "0", "false" -> true;
                    default -> throw new UnsupportedPart();
                };
                parts[part - 1] = new Part(i + 1, hidden);
            }
            return new PptxSlideSource(expected, List.of(parts));
        } catch (SAXException | UnsupportedPart e) {
            return new PptxSlideSource(expected, List.of());
        }
    }

    private static int countSlideParts(ZipFile zip) throws UnsupportedPart {
        var names = new HashSet<String>();
        int count = 0;
        for (var entries = zip.entries(); entries.hasMoreElements();) {
            String name = entries.nextElement().getName();
            if (!names.add(name)) {
                throw new UnsupportedPart();
            }
            if (name.startsWith("ppt/slides/") && name.endsWith(".xml")
                    && name.indexOf('/', "ppt/slides/".length()) < 0) {
                count++;
            }
        }
        return count;
    }

    private static Map<String, String> relationships(Parts xml, String part, String type)
            throws IOException, SAXException, UnsupportedPart {
        var root = xml.element(part, RELS, "Relationships");
        var links = root.getElementsByTagNameNS(RELS, "Relationship");
        var ids = new HashSet<String>();
        var targets = new HashMap<String, String>();
        for (int i = 0; i < links.getLength(); i++) {
            var rel = (Element) links.item(i);
            String id = rel.getAttribute("Id");
            if (rel.getParentNode() != root || id.isEmpty() || !ids.add(id)) {
                throw new UnsupportedPart();
            }
            if ((R + "/" + type).equals(rel.getAttribute("Type"))) {
                if (rel.hasAttribute("TargetMode") && !"Internal".equals(rel.getAttribute("TargetMode"))) {
                    throw new UnsupportedPart();
                }
                targets.put(id, rel.getAttribute("Target"));
            }
        }
        return targets;
    }

    private static final class Parts {
        private final ZipFile zip;
        private final DocumentBuilder builder;
        private int remaining = MAX_TOTAL_XML_BYTES;

        Parts(ZipFile zip) {
            this.zip = zip;
            var factory = DocumentBuilderFactory.newDefaultNSInstance();
            try {
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
                factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
                builder = factory.newDocumentBuilder();
                builder.setErrorHandler(new DefaultHandler());
            } catch (ParserConfigurationException e) {
                throw new IllegalStateException("Could not configure the PPTX XML reader", e);
            }
        }

        Element element(String name, String namespace, String localName) throws IOException, SAXException, UnsupportedPart {
            var entry = zip.getEntry(name);
            int limit = Math.min(remaining, MAX_XML_BYTES);
            if (entry == null || entry.getSize() < 0 || entry.getSize() > limit) {
                throw new UnsupportedPart();
            }
            try (var input = zip.getInputStream(entry)) {
                byte[] bytes = input.readNBytes((int) entry.getSize() + 1);
                if (bytes.length != entry.getSize()) {
                    throw new UnsupportedPart();
                }
                remaining -= bytes.length;
                var root = builder.parse(new ByteArrayInputStream(bytes)).getDocumentElement();
                if (!localName.equals(root.getLocalName()) || !namespace.equals(root.getNamespaceURI())) {
                    throw new UnsupportedPart();
                }
                return root;
            }
        }
    }

    private static final class UnsupportedPart extends Exception {
    }
}
