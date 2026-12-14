package dev.docindex.parser.xberg;

import dev.docindex.parser.xberg.OfficeXmlParts.UnsupportedPart;
import dev.docindex.api.XlsxSheet;
import io.xberg.ExtractedDocument;
import io.xberg.ProcessingWarning;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/** Detects sheets that disappear between the source workbook, native pages and exported Markdown. */
final class XlsxSheetCoverageCheck {
    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    static final String XML = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final Pattern TARGET = Pattern.compile("(?:/xl/)?worksheets/([A-Za-z0-9_-]+\\.xml)");
    private static final Set<String> LAYOUT = Set.of("sheetPr", "dimension", "sheetViews", "sheetFormatPr", "pageMargins");
    static final String SOURCE = "xlsx-sheet-coverage";

    private XlsxSheetCoverageCheck() {}

    static boolean isWorkbook(ExtractedDocument document) {
        return XLSX.equals(document.mimeType());
    }

    static Result check(Path snapshot, ExtractedDocument document) throws IOException {
        if (!isWorkbook(document)) {
            return new Result(List.of(), Optional.empty());
        }
        try (var zip = new ZipFile(snapshot.toFile())) {
            var xml = new OfficeXmlParts(zip);
            xml.requireOfficeDocument("xl/workbook.xml");
            var workbook = xml.element("xl/workbook.xml", XML, "workbook");
            var lists = workbook.getElementsByTagNameNS(XML, "sheets");
            if (lists.getLength() != 1 || lists.item(0).getParentNode() != workbook) {
                throw new UnsupportedPart();
            }
            var list = (Element) lists.item(0);
            var sheets = list.getElementsByTagNameNS(XML, "sheet");
            var targets = xml.relationships("xl/_rels/workbook.xml.rels", "worksheet");
            var pages = document.pages();
            if (pages == null || pages.size() != sheets.getLength() || targets.size() != sheets.getLength()) {
                return warning("Source and extracted worksheet inventories differ");
            }
            var verified = new ArrayList<XlsxSheet>();
            var formulas = new XlsxFormulaCacheCheck();
            var names = new HashSet<String>();
            var parts = new HashSet<String>();
            String markdown = document.content();
            int cursor = 0;
            for (int i = 0; i < sheets.getLength(); i++) {
                var sheet = (Element) sheets.item(i);
                var page = pages.get(i);
                String name = sheet.getAttribute("name");
                String target = targets.get(sheet.getAttributeNS(OfficeXmlParts.R, "id"));
                if (sheet.getParentNode() != list || target == null || name.isBlank() || !names.add(name)
                        || page.pageNumber() != i + 1 || !name.equals(page.sheetName())) {
                    return warning("Could not verify worksheet name and order at source position " + (i + 1));
                }
                var match = TARGET.matcher(target);
                if (!match.matches() || !parts.add(match.group(1))) {
                    throw new UnsupportedPart();
                }
                String part = "xl/worksheets/" + match.group(1);
                if (zip.getEntry(part) == null) {
                    throw new UnsupportedPart();
                }
                var visibility = switch (sheet.hasAttribute("state") ? sheet.getAttribute("state") : "visible") {
                    case "visible" -> XlsxSheet.Visibility.VISIBLE;
                    case "hidden" -> XlsxSheet.Visibility.HIDDEN;
                    case "veryHidden" -> XlsxSheet.Visibility.VERY_HIDDEN;
                    default -> throw new UnsupportedPart();
                };
                String body = page.content();
                XlsxSheet.Range range = null;
                boolean empty = Boolean.TRUE.equals(page.isBlank()) || body == null || body.isBlank();
                var formulaIssue = formulas.inspect(zip, part);
                if (formulaIssue.isPresent()) {
                    return warning("Worksheet " + (i + 1) + " '" + name + "': " + formulaIssue.get());
                }
                if (empty && (zip.getEntry("xl/worksheets/_rels/" + match.group(1) + ".rels") != null
                        || !emptySheet(xml.element(part, XML, "worksheet")))) {
                    return warning("Worksheet " + (i + 1) + " '" + name + "' has no extracted body and its source contains cell data or unverified content");
                }
                // Xberg may return a heading for an empty sheet and omit that heading from the combined Markdown.
                if (body != null && !body.isBlank()) {
                    int start = markdown.startsWith(body, cursor) ? cursor : skipLineBreaks(markdown, cursor);
                    if (markdown.startsWith(body, start)) {
                        cursor = start + body.length();
                        range = new XlsxSheet.Range(start, cursor);
                    } else if (!empty) {
                        return warning("Body of worksheet " + (i + 1) + " '" + name + "' does not match exported Markdown");
                    }
                }
                var table = empty ? null : XlsxTableRows.map(page, range.start());
                verified.add(new XlsxSheet(new XlsxSheet.Reference(i + 1, name, visibility), empty, range, table));
            }
            return skipLineBreaks(markdown, cursor) == markdown.length() ? new Result(List.copyOf(verified), Optional.empty())
                    : warning("Exported Markdown contains text outside the verified worksheets");
        } catch (UnsupportedPart | SAXException e) {
            return warning("Could not verify source worksheet parts within supported OOXML limits");
        }
    }

    static boolean emptySheet(Element root) {
        boolean foundData = false;
        for (var child = root.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (!(child instanceof Element element)) {
                continue;
            }
            if (!XML.equals(element.getNamespaceURI())) {
                return false;
            }
            if ("sheetData".equals(element.getLocalName())) {
                if (foundData || element.getElementsByTagName("*").getLength() != 0
                        || !element.getTextContent().isBlank()) {
                    return false;
                }
                foundData = true;
            } else if ("pageSetup".equals(element.getLocalName())) {
                // Print options are attributes. Never ignore nested elements or text.
                if (element.getElementsByTagName("*").getLength() != 0 || !element.getTextContent().isBlank()) {
                    return false;
                }
            } else if (!LAYOUT.contains(element.getLocalName())) {
                return false;
            }
        }
        return foundData;
    }

    private static int skipLineBreaks(String markdown, int cursor) {
        while (cursor < markdown.length() && (markdown.charAt(cursor) == '\n' || markdown.charAt(cursor) == '\r')) {
            cursor++;
        }
        return cursor;
    }

    record Result(List<XlsxSheet> sheets, Optional<ProcessingWarning> warning) {}

    private static Result warning(String message) {
        return new Result(List.of(), Optional.of(new ProcessingWarning(SOURCE, message)));
    }
}
