package dev.docindex.api;

import java.util.List;

/** A frozen paragraph slice or group with references into the Markdown artifact. */
public record DocumentChunk(String id, int ordinal, List<String> headingPath, String text,
                            String embeddingInput, String embeddingInputSha256, List<SourceRange> sourceRanges,
                            ParsedDocument.Kind kind, String codeLanguage, Integer estimatedTokens) {
    public DocumentChunk(String id, int ordinal, List<String> headingPath, String text,
                         String embeddingInput, String embeddingInputSha256, List<SourceRange> sourceRanges) {
        this(id, ordinal, headingPath, text, embeddingInput, embeddingInputSha256, sourceRanges,
                ParsedDocument.Kind.PARAGRAPH, null, EmbeddingText.estimate(embeddingInput));
    }

    public DocumentChunk {
        headingPath = List.copyOf(headingPath);
        sourceRanges = List.copyOf(sourceRanges);
    }

    /** Half-open UTF-16 range with format-specific source attribution when verified. */
    public record SourceRange(int blockOrdinal, int markdownStart, int markdownEnd, Integer pdfPage,
                              Integer docxPageHint, Integer pptxSlide, XlsxSheet.Reference xlsxSheet,
                              XlsxSheet.TableRows xlsxTableRows, String xlsxCellRange, TableSlice tableSlice) {
        public SourceRange(int blockOrdinal, int markdownStart, int markdownEnd, Integer pdfPage,
                           Integer docxPageHint, Integer pptxSlide, XlsxSheet.Reference xlsxSheet,
                           XlsxSheet.TableRows xlsxTableRows, String xlsxCellRange) {
            this(blockOrdinal, markdownStart, markdownEnd, pdfPage, docxPageHint, pptxSlide, xlsxSheet,
                    xlsxTableRows, xlsxCellRange, null);
        }

        public SourceRange(int blockOrdinal, int markdownStart, int markdownEnd, Integer pdfPage,
                           Integer docxPageHint, Integer pptxSlide, XlsxSheet.Reference xlsxSheet,
                           XlsxSheet.TableRows xlsxTableRows) {
            this(blockOrdinal, markdownStart, markdownEnd, pdfPage, docxPageHint, pptxSlide, xlsxSheet, xlsxTableRows, null);
        }

        public SourceRange(int blockOrdinal, int markdownStart, int markdownEnd, Integer pdfPage,
                           Integer docxPageHint, Integer pptxSlide, XlsxSheet.Reference xlsxSheet) {
            this(blockOrdinal, markdownStart, markdownEnd, pdfPage, docxPageHint, pptxSlide, xlsxSheet, null);
        }

        public SourceRange(int blockOrdinal, int markdownStart, int markdownEnd, Integer pdfPage,
                           Integer docxPageHint, Integer pptxSlide) {
            this(blockOrdinal, markdownStart, markdownEnd, pdfPage, docxPageHint, pptxSlide, null);
        }

        public SourceRange(int blockOrdinal, int markdownStart, int markdownEnd, Integer pdfPage,
                           Integer docxPageHint) {
            this(blockOrdinal, markdownStart, markdownEnd, pdfPage, docxPageHint, null);
        }

        public SourceRange(int blockOrdinal, int markdownStart, int markdownEnd) {
            this(blockOrdinal, markdownStart, markdownEnd, null);
        }

        public SourceRange(int blockOrdinal, int markdownStart, int markdownEnd, Integer pdfPage) {
            this(blockOrdinal, markdownStart, markdownEnd, pdfPage, null);
        }

        public SourceRange {
            if (pdfPage != null && (pdfPage < 1 || docxPageHint != null) || docxPageHint != null && docxPageHint < 1
                    || pptxSlide != null && (pptxSlide < 1 || pdfPage != null || docxPageHint != null)
                    || xlsxSheet != null && (pdfPage != null || docxPageHint != null || pptxSlide != null)
                    || xlsxTableRows != null && xlsxSheet == null
                    || xlsxCellRange != null && (xlsxTableRows == null || xlsxCellRange.isBlank())) {
                throw new IllegalArgumentException("Invalid source page or pagination hint");
            }
        }
    }

    /** One-based rows within a rendered table. The header is row 1, the divider is not a row. */
    public record TableSlice(String tableId, int firstRow, int lastRow) {
        public TableSlice {
            if (tableId == null || tableId.isBlank() || firstRow < 1 || lastRow < firstRow) {
                throw new IllegalArgumentException("Invalid table slice");
            }
        }
    }

    /** Identity of the generation owning the chunk IDs. */
    public record Scope(String namespace, String collection, String sourceId, long generation) {
        public Scope {
            if (namespace == null || namespace.isBlank() || collection == null || collection.isBlank()
                    || sourceId == null || sourceId.isBlank() || generation < 1) {
                throw new IllegalArgumentException("Chunk scope needs namespace, collection, source and generation");
            }
        }
    }
}
