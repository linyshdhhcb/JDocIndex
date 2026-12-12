import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.api.XlsxSheet;
import dev.docindex.app.JDocIndex;
import dev.docindex.parser.office.PoiWorkbookEvidenceReader;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.nio.file.Files;
import java.util.List;

public final class MavenHost {
    public static void main(String[] args) throws Exception {
        var json = new ObjectMapper();
        var options = JDocIndex.Options.defaults();
        var restored = json.readValue(json.writeValueAsBytes(options), JDocIndex.Options.class);
        if (!options.equals(restored)) throw new AssertionError("SDK options changed");
        System.out.println("Jackson " + json.version() + " SDK options OK");

        var file = Files.createTempFile("docindex-host-", ".xlsx");
        try {
            try (var workbook = new XSSFWorkbook(); var output = Files.newOutputStream(file)) {
                workbook.createSheet("valves").createRow(0).createCell(0).setCellValue("001.50 bar");
                workbook.write(output);
            }
            String markdown = "| 001.50 bar |";
            var ref = new XlsxSheet.Reference(1, "valves", XlsxSheet.Visibility.VISIBLE);
            var range = new XlsxSheet.Range(0, markdown.length());
            var sheet = new XlsxSheet(ref, false, range, new XlsxSheet.Table(1, List.of(range)));
            var reader = new PoiWorkbookEvidenceReader();
            var evidence = reader.enrich(file, markdown, List.of(sheet)).getFirst().evidence();
            var cell = evidence.cells().getFirst();
            if (!evidence.aligned() || !"A1".equals(cell.address()) || !"001.50 bar".equals(cell.display())) {
                throw new AssertionError("Excel cell evidence changed");
            }
            System.out.println("POI " + org.apache.poi.Version.getVersion() + " SDK cell A1 OK");
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
