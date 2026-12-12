package dev.docindex.parser.office;

import dev.docindex.api.XlsxSheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PoiWorkbookEvidenceReaderTest {
    @TempDir Path root;

    @Test
    void keepsOriginalCellsSeparateForMergedOrDifferentlyFormattedRows() throws Exception {
        var file = root.resolve("locations.xlsx");
        try (var book = new XSSFWorkbook()) {
            var sheet = book.createSheet("核验");
            var row = sheet.createRow(6);
            row.createCell(26).setCellValue("值");
            var code = row.createCell(27);
            code.setCellValue(2);
            var style = book.createCellStyle();
            style.setDataFormat(book.createDataFormat().getFormat("000.00"));
            code.setCellStyle(style);
            sheet.addMergedRegion(CellRangeAddress.valueOf("AA9:AC9"));
            try (var output = Files.newOutputStream(file)) {
                book.write(output);
            }
        }
        var source = read(file, "| 值 | 002.00 |");
        assertFalse(source.evidence().aligned());
        assertEquals(List.of("AA9:AC9"), source.evidence().mergedRanges());
        var cell = source.evidence().cells().getLast();
        assertEquals("AB7", cell.address());
        assertEquals("002.00", cell.display());
        assertEquals("000.00", cell.format());
        assertNull(source.cellRange(new XlsxSheet.TableRows(1, 1), 0, source.body().end()));
    }

    @Test
    void requiresExactDisplayedTextAndCompleteRowSpans() throws Exception {
        var file = root.resolve("repeat.xlsx");
        try (var book = new XSSFWorkbook()) {
            var row = book.createSheet("核验").createRow(6);
            row.createCell(26).setCellValue("同");
            row.createCell(27).setCellValue("同");
            try (var output = Files.newOutputStream(file)) {
                book.write(output);
            }
        }
        assertFalse(read(file, "| 同 | 异 |").evidence().aligned());
        var aligned = read(file, "| 同 | 同 |");
        assertTrue(aligned.evidence().aligned());
        var group = new XlsxSheet.TableRows(1, 1);
        assertEquals("AA7:AB7", aligned.cellRange(group, 0, aligned.body().end()));
        assertNull(aligned.cellRange(group, 0, aligned.body().end() - 1));
    }

    private XlsxSheet read(Path file, String markdown) throws Exception {
        var source = new XlsxSheet.Reference(1, "核验", XlsxSheet.Visibility.VISIBLE);
        var range = new XlsxSheet.Range(0, markdown.length());
        var sheet = new XlsxSheet(source, false, range, new XlsxSheet.Table(2, List.of(range)));
        return new PoiWorkbookEvidenceReader().enrich(file, markdown, List.of(sheet)).getFirst();
    }
}
