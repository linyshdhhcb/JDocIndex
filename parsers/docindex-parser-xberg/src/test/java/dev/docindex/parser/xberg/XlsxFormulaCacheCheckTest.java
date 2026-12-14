package dev.docindex.parser.xberg;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class XlsxFormulaCacheCheckTest {
    @TempDir Path root;

    @Test
    void distinguishesZeroFalseAndEmptyStringFromAnAbsentCachedValue() throws Exception {
        String good = """
                <c r="A1"><f>1-1</f><v>0</v></c>
                <c r="B1" t="b"><f>FALSE()</f><v>0</v></c>
                <c r="C1" t="str"><f>""</f><v/></c>
                """;
        assertEquals(Optional.empty(), inspect(good));
        assertEquals(Optional.of("formula cell D1 has no cached result"),
                inspect(good + "<c r=\"D1\" t=\"str\"><f t=\"shared\" si=\"1\"/></c>"));
    }

    private Optional<String> inspect(String cells) throws Exception {
        String part = "xl/worksheets/sheet1.xml";
        Path path = Files.createTempFile(root, "workbook", ".zip");
        try (var output = new ZipOutputStream(Files.newOutputStream(path))) {
            output.putNextEntry(new ZipEntry(part));
            output.write(("<worksheet xmlns=\"" + XlsxSheetCoverageCheck.XML + "\"><sheetData><row r=\"1\">"
                    + cells + "</row></sheetData></worksheet>").getBytes(StandardCharsets.UTF_8));
        }
        try (var zip = new ZipFile(path.toFile())) {
            return new XlsxFormulaCacheCheck().inspect(zip, part);
        }
    }
}
