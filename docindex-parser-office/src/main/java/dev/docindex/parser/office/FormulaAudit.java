package dev.docindex.parser.office;

import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Numeric, deterministic, workbook-local arithmetic. Never resolve external workbooks or macros. */
public final class FormulaAudit {
    private static final Pattern SAFE = Pattern.compile(
            "(?:[0-9.+*/^%(),: $-]|[A-Z]{1,3}[$]?[1-9][0-9]{0,6}|(?:SUM|MIN|MAX|AVERAGE|ROUND|ABS|COUNT)\\()++");
    private final List<XSSFCell> formulas = new ArrayList<>();
    private final FormulaEvaluator evaluator;

    FormulaAudit(XSSFWorkbook book) {
        boolean safe = book.getExternalLinksTable().isEmpty() && !book.isMacroEnabled();
        for (var sheet : book) {
            for (var row : sheet) {
                for (var cell : row) {
                    if (cell.getCellType() != CellType.FORMULA) continue;
                    String expression = cell.getCellFormula();
                    safe &= expression.length() <= 512 && SAFE.matcher(expression).matches()
                            && !cell.isPartOfArrayFormulaGroup();
                    formulas.add((XSSFCell) cell);
                }
            }
        }
        evaluator = safe && !formulas.isEmpty() && formulas.size() <= 10000
                ? book.getCreationHelper().createFormulaEvaluator() : null;
    }

    record Result(String status, String calculated) {}

    Result check(XSSFCell cell) {
        if (evaluator == null) return new Result("UNSUPPORTED", null);
        try {
            var value = evaluator.evaluate(cell);
            if (value == null || value.getCellType() != CellType.NUMERIC || !Double.isFinite(value.getNumberValue())) {
                return new Result("ERROR", null);
            }
            double number = value.getNumberValue();
            String raw = cell.getRawValue();
            String status;
            if (raw == null || raw.isBlank()) status = "MISSING";
            else if (cell.getCachedFormulaResultType() != CellType.NUMERIC) status = "STALE";
            else {
                double cached = cell.getNumericCellValue();
                status = Double.isFinite(cached) && Math.abs(cached - number) <= 2 * Math.ulp(number)
                        ? "VERIFIED" : "STALE";
            }
            return new Result(status, Double.toString(number));
        } catch (RuntimeException unsupported) {
            return new Result("ERROR", null);
        }
    }

    /** Recalculate into a separate derived workbook only after every formula has been checked. */
    public static void refresh(Path source, Path target) throws IOException {
        if (Files.size(source) > 50L * 1024 * 1024) throw new IOException("Workbook exceeds 50 MiB");
        try (var input = Files.newInputStream(source); var book = new XSSFWorkbook(input)) {
            var audit = new FormulaAudit(book);
            if (audit.evaluator == null) throw new IOException("No supported formula set");
            for (var cell : audit.formulas) {
                if (audit.check(cell).calculated() == null) throw new IOException("Formula evaluation failed");
            }
            for (var cell : audit.formulas) audit.evaluator.evaluateFormulaCell(cell);
            var temp = Files.createTempFile(target.toAbsolutePath().getParent(), ".recalc-", ".xlsx");
            try {
                try (var output = Files.newOutputStream(temp, StandardOpenOption.TRUNCATE_EXISTING)) {
                    book.write(output);
                }
                Files.move(temp, target);
            } finally {
                Files.deleteIfExists(temp);
            }
        }
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2) throw new IllegalArgumentException("Expected input.xlsx new-output.xlsx");
        refresh(Path.of(args[0]), Path.of(args[1]));
    }
}
