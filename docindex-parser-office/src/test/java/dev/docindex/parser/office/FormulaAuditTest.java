package dev.docindex.parser.office;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class FormulaAuditTest {
    @TempDir Path root;

    @Test void distinguishesStaleAndMissingWithoutChangingSource() throws Exception {
        Path source = root.resolve("original.xlsx"), derived = root.resolve("derived.xlsx");
        try (var book = new XSSFWorkbook()) {
            var row = book.createSheet().createRow(0);
            row.createCell(0).setCellValue(10);
            var stale = row.createCell(1);
            stale.setCellFormula("A1*2");
            stale.setCellValue(999);
            var missing = row.createCell(2);
            missing.setCellFormula("SUM(A1:B1)");
            var audit = new FormulaAudit(book);
            assertEquals(new FormulaAudit.Result("STALE", "20.0"), audit.check(stale));
            assertEquals(new FormulaAudit.Result("MISSING", "30.0"), audit.check(missing));
            try (var out = Files.newOutputStream(source)) { book.write(out); }
        }
        byte[] original = Files.readAllBytes(source);
        FormulaAudit.refresh(source, derived);
        assertThrows(IOException.class, () -> FormulaAudit.refresh(source, source));
        assertArrayEquals(original, Files.readAllBytes(source));
        try (var input = Files.newInputStream(derived); var book = new XSSFWorkbook(input)) {
            var row = book.getSheetAt(0).getRow(0);
            var audit = new FormulaAudit(book);
            assertEquals("VERIFIED", audit.check(row.getCell(1)).status());
            assertEquals(30, row.getCell(2).getNumericCellValue());
        }
    }

    @Test void rejectsUnsupportedVolatileAndBrokenExpressions() throws Exception {
        for (String expression : new String[]{"NOW()", "1/0", "A1+1"}) {
            try (var book = new XSSFWorkbook()) {
                var cell = book.createSheet().createRow(0).createCell(0);
                cell.setCellFormula(expression);
                assertNull(new FormulaAudit(book).check(cell).calculated());
            }
        }
    }
}
