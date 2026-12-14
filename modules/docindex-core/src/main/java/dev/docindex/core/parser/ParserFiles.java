package dev.docindex.core.parser;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.type.LogicalType;
import dev.docindex.api.DocumentStructure;
import dev.docindex.api.DocxPageHint;
import dev.docindex.api.ParserDiagnostics;
import dev.docindex.api.PdfPageCoverage;
import dev.docindex.api.PptxSlideCoverage;
import dev.docindex.api.XlsxSheet;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Objects;

final class ParserFiles {
    static final int VERSION = 15;
    static final int REQUEST_LIMIT = 64 * 1024;
    static final String REQUEST = "request.json";
    static final String RESULT = "result.json";

    private static final ObjectMapper MAPPER = JsonMapper.builder()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .withCoercionConfig(LogicalType.Textual, config -> config
                    .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Float, CoercionAction.Fail))
            .build();

    private ParserFiles() {
    }

    static <T> T read(Path file, int limit, Class<T> type) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Missing or non-regular parser file: " + file.getFileName());
        }
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(limit + 1);
            if (bytes.length > limit) {
                throw new IOException("Parser file exceeds its byte limit: " + file.getFileName());
            }
            T value = MAPPER.readValue(bytes, type);
            if (value == null) {
                throw new IOException("Missing JSON object in parser file: " + file.getFileName());
            }
            return value;
        }
    }

    // Stream over base64 image fields without materializing another copy of the whole extraction.
    static void validateNativeContent(Path file, String markdown) throws IOException {
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
             var parser = MAPPER.createParser(input)) {
            if (parser.nextToken() != com.fasterxml.jackson.core.JsonToken.START_OBJECT) {
                throw new IOException("Missing native document");
            }
            boolean matches = false;
            while (parser.nextToken() == com.fasterxml.jackson.core.JsonToken.FIELD_NAME) {
                String name = parser.currentName();
                var token = parser.nextToken();
                if ("content".equals(name)) {
                    matches = token == com.fasterxml.jackson.core.JsonToken.VALUE_STRING
                            && markdown.equals(parser.getText());
                } else {
                    parser.skipChildren();
                }
            }
            if (!matches || parser.currentToken() != com.fasterxml.jackson.core.JsonToken.END_OBJECT
                    || parser.nextToken() != null) {
                throw new IOException("Invalid native document or mismatched content");
            }
        }
    }

    static void write(Path file, int limit, Object value) throws IOException {
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Parser file already exists: " + file.getFileName());
        }
        Path staged = Files.createTempFile(file.getParent(), "json-", ".tmp");
        try {
            try (var output = new LimitedOutput(Files.newOutputStream(staged), limit)) {
                MAPPER.writeValue(output, value);
            }
            Files.move(staged, file, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(staged);
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    static int requireResultLimit(int limit) {
        if (limit < 1 || limit == Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Parser result limit is out of range");
        }
        return limit;
    }

    record Request(int version, String inputPath, long sizeBytes, String inputSha256, int maxResultBytes) {
    }

    record Response(int version, String inputSha256, String markdown, PdfPageCoverage pdfPageCoverage,
                    ParserDiagnostics diagnostics, List<DocxPageHint> docxPageHints, PptxSlideCoverage pptxSlideCoverage,
                    List<XlsxSheet> xlsxSheets, DocumentStructure structure, java.util.Map<Integer, List<Integer>> columnBreaks) {
        public Response(int version, String inputSha256, String markdown, PdfPageCoverage pdfPageCoverage,
                    ParserDiagnostics diagnostics, List<DocxPageHint> docxPageHints, PptxSlideCoverage pptxSlideCoverage,
                    List<XlsxSheet> xlsxSheets) {
            this(version, inputSha256, markdown, pdfPageCoverage, diagnostics, docxPageHints, pptxSlideCoverage, xlsxSheets, null, java.util.Map.of());
        }

        Response {
            columnBreaks = java.util.Map.copyOf(columnBreaks);
            Objects.requireNonNull(diagnostics, "diagnostics");
            docxPageHints = List.copyOf(docxPageHints);
            xlsxSheets = List.copyOf(xlsxSheets);
        }
    }

    private static final class LimitedOutput extends FilterOutputStream {
        private int remaining;

        private LimitedOutput(OutputStream output, int limit) {
            super(output);
            remaining = limit;
        }

        @Override
        public void write(int value) throws IOException {
            consume(1);
            out.write(value);
        }

        @Override
        public void write(byte[] bytes, int offset, int count) throws IOException {
            consume(count);
            out.write(bytes, offset, count);
        }

        private void consume(int count) throws IOException {
            if (count > remaining) {
                throw new IOException("Parser JSON exceeds its byte limit");
            }
            remaining -= count;
        }
    }
}
