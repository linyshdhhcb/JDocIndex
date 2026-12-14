package dev.docindex.parser.xberg;

import dev.docindex.parser.xberg.OfficeXmlParts.UnsupportedPart;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import java.util.zip.ZipFile;

/** Inspects the formula and cached result on the same source cell, independently of rendered text. */
final class XlsxFormulaCacheCheck {
    private static final long MAX_SHEET_BYTES = 64L * 1024 * 1024;
    private static final long MAX_WORKBOOK_BYTES = 128L * 1024 * 1024;
    private final SAXParser parser;
    private long remaining = MAX_WORKBOOK_BYTES;

    XlsxFormulaCacheCheck() throws SAXException {
        var factory = SAXParserFactory.newDefaultNSInstance();
        try {
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            parser = factory.newSAXParser();
            parser.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            parser.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("Could not configure worksheet XML reader", e);
        }
    }

    Optional<String> inspect(ZipFile zip, String part) throws IOException, SAXException, UnsupportedPart {
        var entry = zip.getEntry(part);
        if (entry == null || entry.getSize() < 0 || entry.getSize() > Math.min(MAX_SHEET_BYTES, remaining)) {
            throw new UnsupportedPart();
        }
        var handler = new Cells();
        try (var input = new SizedInput(zip.getInputStream(entry), entry.getSize())) {
            parser.parse(input, handler);
            if (input.remaining != 0 || !handler.worksheet) {
                throw new UnsupportedPart();
            }
        }
        remaining -= entry.getSize();
        return Optional.ofNullable(handler.issue);
    }

    private static final class SizedInput extends FilterInputStream {
        private long remaining;

        SizedInput(InputStream source, long size) {
            super(source);
            remaining = size;
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value >= 0) {
                account(1);
            }
            return value;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            int count = super.read(bytes, offset, length);
            if (count > 0) {
                account(count);
            }
            return count;
        }

        private void account(int count) throws IOException {
            remaining -= count;
            if (remaining < 0) {
                throw new IOException("Worksheet exceeds its declared XML size");
            }
        }
    }

    private static final class Cells extends DefaultHandler {
        private static final String[] PATH = {"worksheet", "sheetData", "row", "c"};
        private int depth;
        private int matched;
        private boolean worksheet;
        private String address;
        private String type;
        private boolean formula;
        private boolean value;
        private boolean inValue;
        private boolean hasText;
        private String issue;

        @Override
        public void startElement(String uri, String local, String qName, Attributes attributes) {
            depth++;
            if (matched == depth - 1 && matched < PATH.length && PATH[matched].equals(local)
                    && XlsxSheetCoverageCheck.XML.equals(uri)) {
                matched++;
                if (matched == 1) {
                    worksheet = true;
                }
                if (matched == PATH.length) {
                    address = attributes.getValue("r");
                    type = attributes.getValue("t");
                    formula = false;
                    value = false;
                    hasText = false;
                }
            } else if (matched == PATH.length && depth == PATH.length + 1 && XlsxSheetCoverageCheck.XML.equals(uri)) {
                if ("f".equals(local)) {
                    formula = true;
                } else if ("v".equals(local)) {
                    value = true;
                    inValue = true;
                }
            }
        }

        @Override
        public void characters(char[] chars, int start, int length) {
            if (inValue && !hasText) {
                for (int i = start; i < start + length; i++) {
                    if (!Character.isWhitespace(chars[i])) {
                        hasText = true;
                        break;
                    }
                }
            }
        }

        @Override
        public void endElement(String uri, String local, String qName) {
            if (depth == PATH.length + 1) {
                inValue = false;
            }
            if (depth == matched) {
                if (matched == PATH.length && formula && issue == null) {
                    String problem = null;
                    if ("e".equals(type)) {
                        problem = "has a cached Excel error";
                    } else if (!value || (!hasText && !"str".equals(type))) {
                        problem = "has no cached result";
                    }
                    if (problem != null) {
                        String cell = address == null || address.isBlank() ? "(address unavailable)" : address;
                        issue = "formula cell " + cell + " " + problem;
                    }
                }
                matched--;
            }
            depth--;
        }
    }
}
