package dev.docindex.parser.xberg;

import dev.docindex.api.XlsxSheet.TableRows;
import io.xberg.PageContent;
import io.xberg.Table;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class XlsxTableRowsTest {
    private static final String BODY = "## 工作 😀\n\n| Name |\n| --- |\n| 重复 |\n| 重复 |\n";

    @Test
    void locatesRepeatedRowsByPositionAndExcludesTheMarkdownDivider() {
        var rows = XlsxTableRows.map(page("重复"), 7);
        int divider = BODY.indexOf("---") + 7;
        int last = BODY.lastIndexOf("重复") + 7;
        assertEquals(new TableRows(3, 3), rows.rowsFor(last, last + 1));
        assertEquals(new TableRows(2, 3), rows.rowsFor(BODY.indexOf("重复") + 7, last + 2));
        assertNull(rows.rowsFor(divider, divider + 2));
        assertNull(rows.rowsFor(0, last));
    }

    @Test
    void withholdsRelativeRowsWhenCellTextDiffersOrRequiresEscaping() {
        assertNull(XlsxTableRows.map(page("不同"), 0));
        assertNull(XlsxTableRows.map(page("混合|符号"), 0));
    }

    private static PageContent page(String value) {
        var table = Table.builder().withPageNumber(3).withCells(List.of(List.of("Name"), List.of(value),
                List.of("重复"))).build();
        return PageContent.builder().withPageNumber(3).withContent(BODY).withTables(List.of(table)).build();
    }
}
