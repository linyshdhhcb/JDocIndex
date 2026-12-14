package dev.docindex.parser.xberg;

import dev.docindex.api.DocumentStructure.Merge;
import dev.docindex.api.DocumentStructure.WordSource;
import dev.docindex.parser.xberg.OfficeXmlParts.UnsupportedPart;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.zip.ZipFile;

/** Source-only evidence for merges which can be flattened in the Xberg grid. */
final class DocxSource {
    private static final String W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final List<String> REVIEW_ELEMENTS = List.of("ins", "del", "moveFrom", "moveTo",
            "vanish", "webHidden", "txbxContent", "commentReference", "headerReference", "footerReference");

    private DocxSource() {}

    static WordSource read(Path snapshot) throws IOException {
        var reasons = new ArrayList<String>();
        var merges = new ArrayList<Merge>();
        try (var zip = new ZipFile(snapshot.toFile())) {
            var xml = new OfficeXmlParts(zip);
            xml.requireOfficeDocument("word/document.xml");
            var root = xml.element("word/document.xml", W, "document");
            if (REVIEW_ELEMENTS.stream().anyMatch(name -> root.getElementsByTagNameNS(W, name).getLength() > 0)) {
                reasons.add("DOCX_CONTENT_POLICY_REVIEW");
            }
            var tables = root.getElementsByTagNameNS(W, "tbl");
            for (int i = 0; i < tables.getLength(); i++) {
                readTable((Element) tables.item(i), i, merges);
            }
            merges.removeIf(m -> m.rowSpan() == 1 && m.colSpan() == 1);
            if (!merges.isEmpty()) {
                reasons.add("DOCX_MERGE_REVIEW");
            }
            return new WordSource(merges, reasons);
        } catch (UnsupportedPart | SAXException | NumberFormatException e) {
            reasons.add("DOCX_STRUCTURE_UNVERIFIED");
            return new WordSource(List.of(), reasons);
        }
    }

    private static void readTable(Element table, int index, List<Merge> merges) throws UnsupportedPart {
        var rows = children(table, "tr");
        var columns = children(child(table, "tblGrid"), "gridCol").size();
        if (columns == 0 || rows.size() != table.getElementsByTagNameNS(W, "tr").getLength()) {
            throw new UnsupportedPart();
        }
        var active = new HashMap<Integer, Integer>();
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            var before = child(child(row, "trPr"), "gridBefore");
            int col = before == null ? 0 : Integer.parseInt(before.getAttributeNS(W, "val"));
            var next = new HashMap<Integer, Integer>();
            for (var cell : children(row, "tc")) {
                var props = child(cell, "tcPr");
                var width = child(props, "gridSpan");
                int span = width == null ? 1 : Integer.parseInt(width.getAttributeNS(W, "val"));
                if (child(props, "hMerge") != null || col < 0 || span < 1 || span > columns - col) {
                    throw new UnsupportedPart();
                }
                var vertical = child(props, "vMerge");
                String mode = vertical == null ? null : vertical.getAttributeNS(W, "val");
                if (mode != null && (mode.isEmpty() || mode.equals("continue"))) {
                    Integer previous = active.get(col);
                    if (previous == null || merges.get(previous).colSpan() != span) {
                        throw new UnsupportedPart();
                    }
                    var start = merges.get(previous);
                    merges.set(previous, new Merge(index, start.row(), col, start.rowSpan() + 1, span, start.text()));
                    next.put(col, previous);
                } else if (mode != null || span > 1) {
                    if (mode != null) {
                        if (!mode.equals("restart")) {
                            throw new UnsupportedPart();
                        }
                        next.put(col, merges.size());
                    }
                    var text = new StringBuilder();
                    var runs = cell.getElementsByTagNameNS(W, "t");
                    for (int j = 0; j < runs.getLength(); j++) {
                        text.append(runs.item(j).getTextContent());
                    }
                    merges.add(new Merge(index, i, col, 1, span, text.toString()));
                }
                col += span;
            }
            active = next;
        }
    }

    private static Element child(Element parent, String name) throws UnsupportedPart {
        var values = children(parent, name);
        if (values.size() > 1) {
            throw new UnsupportedPart();
        }
        return values.isEmpty() ? null : values.getFirst();
    }

    private static List<Element> children(Element parent, String name) {
        var values = new ArrayList<Element>();
        if (parent != null) {
            for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (node instanceof Element element && W.equals(element.getNamespaceURI())
                        && name.equals(element.getLocalName())) {
                    values.add(element);
                }
            }
        }
        return values;
    }
}
