package dev.docindex.parser.office;

import dev.docindex.api.WorkbookEvidenceReader;
import dev.docindex.api.XlsxSheet;
import dev.docindex.api.XlsxSheet.Cell;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Reads source cells in the parser JVM. Preserves raw caches alongside independent local arithmetic checks. */
public final class PoiWorkbookEvidenceReader implements WorkbookEvidenceReader {
    @Override
    public String version() {
        return "poi-5.4.1-us-audit-v2";
    }

    @Override
    public List<XlsxSheet> enrich(Path snapshot, String markdown, List<XlsxSheet> sheets) throws IOException {
        if (sheets.isEmpty()) {
            return sheets;
        }
        var formatter = new DataFormatter(Locale.US);
        formatter.setUseCachedValuesForFormulaCells(true);
        try (var pkg = OPCPackage.open(snapshot.toFile(), PackageAccess.READ);
             var workbook = new XSSFWorkbook(pkg)) {
            if (workbook.getNumberOfSheets() != sheets.size()) {
                throw new IOException("Excel worksheet inventories differ");
            }
            var audit = new FormulaAudit(workbook);
            var result = new ArrayList<XlsxSheet>();
            for (int i = 0; i < sheets.size(); i++) {
                var sheet = sheets.get(i);
                var source = workbook.getSheetAt(i);
                if (sheet.source().position() != i + 1 || !source.getSheetName().equals(sheet.source().name())) {
                    throw new IOException("Excel worksheet order or names differ");
                }
                var cells = readCells(source, formatter, audit);
                var merged = source.getMergedRegions().stream().map(CellRangeAddress::formatAsString).toList();
                boolean aligned = merged.isEmpty() && matches(source, cells, sheet.table(), markdown);
                var evidence = new XlsxSheet.Evidence(version(), aligned, cells, merged);
                result.add(new XlsxSheet(sheet.source(), sheet.empty(), sheet.body(), sheet.table(), evidence));
            }
            return List.copyOf(result);
        } catch (InvalidFormatException e) {
            throw new IOException("Cannot read Excel source package", e);
        }
    }

    private static List<Cell> readCells(XSSFSheet source, DataFormatter formatter, FormulaAudit audit) throws IOException {
        var cells = new ArrayList<Cell>();
        for (var row : source) {
            for (var value : row) {
                var cell = (XSSFCell) value;
                if (!cell.getCTCell().isSetR() || !cell.getAddress().formatAsString().equals(cell.getReference())) {
                    throw new IOException("Missing or inconsistent Excel cell address");
                }
                boolean formula = cell.getCellType() == CellType.FORMULA;
                String raw = cell.getRawValue();
                if (raw == null && cell.getCellType() == CellType.STRING) {
                    raw = cell.getStringCellValue();
                }
                var check = formula ? audit.check(cell) : null;
                cells.add(new Cell(cell.getReference(), cell.getCellType().name(), raw,
                        formatter.formatCellValue(cell), cell.getCellStyle().getDataFormatString(),
                        formula ? cell.getCellFormula() : null,
                        formula ? cell.getCachedFormulaResultType().name() : null, formula ? raw : null,
                        formula ? check.status() : null, formula ? check.calculated() : null));
            }
        }
        return cells;
    }

    /** Match the complete physical rectangle and each displayed row, including duplicate values. */
    private static boolean matches(XSSFSheet source, List<Cell> cells, XlsxSheet.Table table, String markdown) {
        if (table == null || cells.isEmpty() || table.rows().size() != source.getPhysicalNumberOfRows()
                || (long) table.rows().size() * table.columns() != cells.size()) {
            return false;
        }
        int firstRow = source.getFirstRowNum();
        int firstColumn = source.getRow(firstRow).getFirstCellNum();
        for (int i = 0; i < table.rows().size(); i++) {
            var row = source.getRow(firstRow + i);
            if (row == null || firstColumn < 0 || row.getFirstCellNum() != firstColumn
                    || row.getLastCellNum() != firstColumn + table.columns()
                    || row.getPhysicalNumberOfCells() != table.columns()) {
                return false;
            }
            var line = new StringBuilder("|");
            for (int j = 0; j < table.columns(); j++) {
                String display = cells.get(i * table.columns() + j).display();
                if (display.contains("|") || display.contains("\n") || display.contains("\r")) {
                    return false;
                }
                line.append(' ').append(display).append(" |");
            }
            var span = table.rows().get(i);
            if (!markdown.substring(span.start(), span.end()).contentEquals(line)) {
                return false;
            }
        }
        return true;
    }
}
