package dev.docindex.parser.xberg;

import dev.docindex.api.DocumentStructure.Merge;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocxSourceTest {
    @Test
    void followsExplicitVerticalContinuationsAndRejectsOrphans(@TempDir Path dir) throws Exception {
        var fixture = Path.of(getClass().getResource("/fixtures/p1-word-pagination-hints.docx").toURI());
        for (boolean valid : List.of(true, false)) {
            var file = dir.resolve(valid + ".docx");
            try (var original = new ZipFile(fixture.toFile());
                 var zip = new ZipOutputStream(Files.newOutputStream(file))) {
                zip.putNextEntry(new ZipEntry("_rels/.rels"));
                try (var in = original.getInputStream(original.getEntry("_rels/.rels"))) {
                    in.transferTo(zip);
                }
                zip.putNextEntry(new ZipEntry("word/document.xml"));
                String xml = """
                        <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                        <w:body><w:tbl><w:tblGrid><w:gridCol/></w:tblGrid>
                        <w:tr><w:tc><w:tcPr><w:vMerge w:val="%s"/></w:tcPr>
                        <w:p><w:r><w:t>001.50</w:t></w:r></w:p></w:tc></w:tr>
                        <w:tr><w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p/></w:tc></w:tr>
                        </w:tbl></w:body></w:document>
                        """.formatted(valid ? "restart" : "continue");
                zip.write(xml.getBytes(StandardCharsets.UTF_8));
            }
            var source = DocxSource.read(file);
            if (valid) {
                assertEquals(List.of(new Merge(0, 0, 0, 2, 1, "001.50")), source.merges());
            } else {
                assertTrue(source.merges().isEmpty());
                assertTrue(source.reviewReasons().contains("DOCX_STRUCTURE_UNVERIFIED"));
            }
        }
    }
}
