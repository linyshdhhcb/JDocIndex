package dev.docindex.app.jdbc;

import dev.docindex.api.ReviewPolicy;
import java.io.IOException;
import java.nio.file.Path;

public interface TaskSettings {
    String namespace();
    Path directory();
    String model();
    Options options();

    interface Options {
        int chunkLimit();
        ReviewPolicy policy();
        Path tessdata();
        String languages();
        boolean excelCells();
        default PythonParser external() { return null; }
    }

    static IndexPipeline pipeline(Options options) throws IOException {
        var ocr = options.tessdata() == null ? OcrProfile.disabled() : OcrProfile.load(options.tessdata(), options.languages());
        return new IndexPipeline(ocr, options.chunkLimit(),
                options.excelCells() ? IndexPipeline.excelReader().version() : null, options.policy(), options.external());
    }
}
