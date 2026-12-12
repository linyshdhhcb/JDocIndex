package dev.docindex.app;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** Explicit offline language data and its identity for accepted index jobs. */
record OcrProfile(Path tessdata, List<String> languages, String digest) {
    private static final long MAX_MODEL_BYTES = 64L * 1024 * 1024;

    static OcrProfile disabled() {
        return new OcrProfile(null, List.of(), "");
    }

    static OcrProfile fromEnvironment() throws IOException {
        String directory = System.getenv("DOCINDEX_OCR_TESSDATA_DIR");
        String languages = System.getenv("DOCINDEX_OCR_LANGUAGES");
        if (directory == null && languages == null) {
            return disabled();
        }
        if (directory == null || directory.isBlank()) {
            throw new IOException("DOCINDEX_OCR_TESSDATA_DIR is required for configured OCR languages");
        }
        return load(Path.of(directory), languages == null ? "chi_sim+eng" : languages);
    }

    static OcrProfile load(Path directory, String languageList) throws IOException {
        var languages = List.of(languageList.split("\\+", -1));
        if (languages.size() > 8 || languages.stream().distinct().count() != languages.size()
                || languages.stream().anyMatch(language -> !language.matches("[a-z][a-z0-9_]{1,23}"))) {
            throw new IllegalArgumentException("Use up to eight unique OCR language codes separated by '+'");
        }
        if (!Files.isDirectory(directory)) {
            throw new IOException("Configured OCR language data directory does not exist");
        }
        Path tessdata = directory.toRealPath();
        var profileDigest = sha256();
        for (String language : languages) {
            Path model = tessdata.resolve(language + ".traineddata");
            if (!Files.isRegularFile(model, LinkOption.NOFOLLOW_LINKS) || Files.size(model) > MAX_MODEL_BYTES
                    || Files.size(model) == 0) {
                throw new IOException("Missing or invalid OCR language data for " + language);
            }
            var modelDigest = sha256();
            try (var input = new DigestInputStream(Files.newInputStream(model, LinkOption.NOFOLLOW_LINKS),
                    modelDigest)) {
                if (input.transferTo(OutputStream.nullOutputStream()) > MAX_MODEL_BYTES) {
                    throw new IOException("OCR language data exceeds its size limit for " + language);
                }
            }
            profileDigest.update(language.getBytes(StandardCharsets.US_ASCII));
            profileDigest.update((byte) 0);
            profileDigest.update(modelDigest.digest());
        }
        return new OcrProfile(tessdata, languages, HexFormat.of().formatHex(profileDigest.digest()));
    }

    String pipelineVersion() {
        return enabled() ? IndexCommands.PIPELINE_VERSION + "-tesseract-" + digest : IndexCommands.PIPELINE_VERSION;
    }

    boolean enabled() {
        return tessdata != null;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }
}
