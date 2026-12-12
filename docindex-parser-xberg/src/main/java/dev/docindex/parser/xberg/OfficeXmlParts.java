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
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.zip.ZipFile;

/** Reads bounded, local OOXML parts and internal relationships from a snapshot. */
final class OfficeXmlParts {
    static final String R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String RELS = "http://schemas.openxmlformats.org/package/2006/relationships";
    private static final int MAX_XML_BYTES = 4 * 1024 * 1024;
    private static final int MAX_TOTAL_XML_BYTES = 32 * 1024 * 1024;

    private final ZipFile zip;
    private final DocumentBuilder builder;
    private int remaining = MAX_TOTAL_XML_BYTES;

    OfficeXmlParts(ZipFile zip) throws UnsupportedPart {
        var names = new HashSet<String>();
        for (var entries = zip.entries(); entries.hasMoreElements();) {
            if (!names.add(entries.nextElement().getName())) {
                throw new UnsupportedPart();
            }
        }
        this.zip = zip;
        var factory = DocumentBuilderFactory.newDefaultNSInstance();
        try {
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("Could not configure the Office XML reader", e);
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

    void requireOfficeDocument(String part) throws IOException, SAXException, UnsupportedPart {
        var links = relationships("_rels/.rels", "officeDocument");
        if (links.size() != 1 || !links.containsValue(part) && !links.containsValue("/" + part)) {
            throw new UnsupportedPart();
        }
    }

    Map<String, String> relationships(String part, String type)
            throws IOException, SAXException, UnsupportedPart {
        var root = element(part, RELS, "Relationships");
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

    static final class UnsupportedPart extends Exception {}
}
