package dev.docindex.parser.xberg;

import dev.docindex.parser.xberg.OfficeXmlParts.UnsupportedPart;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/** Compares the source slide list with the numbered parts traversed by Xberg 1.5.4. */
record PptxSlideSource(int expectedSlides, List<Part> parts) {
    /** Indexed by native part number minus one; position is its one-based source slide number. */
    record Part(int position, boolean hidden) {}

    private static final Pattern SLIDE_TARGET = Pattern.compile("(?:/ppt/)?slides/slide([1-9][0-9]{0,8})\\.xml");
    private static final String P = "http://schemas.openxmlformats.org/presentationml/2006/main";

    static PptxSlideSource read(Path file, int nativeCount) throws IOException {
        int expected = 0;
        try (var zip = new ZipFile(file.toFile())) {
            var xml = new OfficeXmlParts(zip);
            int slideParts = countSlideParts(zip);
            xml.requireOfficeDocument("ppt/presentation.xml");
            var presentation = xml.element("ppt/presentation.xml", P, "presentation");
            var lists = presentation.getElementsByTagNameNS(P, "sldIdLst");
            if (lists.getLength() != 1 || lists.item(0).getParentNode() != presentation) {
                throw new UnsupportedPart();
            }
            var list = (Element) lists.item(0);
            var ids = list.getElementsByTagNameNS(P, "sldId");
            expected = ids.getLength();
            var targets = xml.relationships("ppt/_rels/presentation.xml.rels", "slide");
            if (expected != nativeCount || expected != slideParts || expected != targets.size()) {
                throw new UnsupportedPart();
            }
            var parts = new Part[expected];
            var slideIds = new HashSet<String>();
            for (int i = 0; i < expected; i++) {
                var id = (Element) ids.item(i);
                String target = targets.get(id.getAttributeNS(OfficeXmlParts.R, "id"));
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

    private static int countSlideParts(ZipFile zip) {
        int count = 0;
        for (var entries = zip.entries(); entries.hasMoreElements();) {
            String name = entries.nextElement().getName();
            if (name.startsWith("ppt/slides/") && name.endsWith(".xml")
                    && name.indexOf('/', "ppt/slides/".length()) < 0) {
                count++;
            }
        }
        return count;
    }
}
