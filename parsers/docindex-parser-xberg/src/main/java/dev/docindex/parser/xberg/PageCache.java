package dev.docindex.parser.xberg;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.HexFormat;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Trusted private cache. Only successful OCR is reusable, never approval decisions. */
record PageCache(Path root, String identity) {
    private static MessageDigest hash() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static String digest(Path file) throws IOException {
        var md = hash();
        try (var in = new DigestInputStream(Files.newInputStream(file), md)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(md.digest());
    }

    static PageCache open(Path source) throws IOException {
        String dir = System.getProperty("docindex.pdf.cache");
        String profile = System.getProperty("docindex.pdf.profile");
        if (dir == null || profile == null || profile.isBlank()) return null;
        var root = Path.of(dir);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid PDF cache");
        return new PageCache(root, "page-v1:" + digest(source) + ":" + profile);
    }

    String read(int page, Path png, PdfRecovery.Ocr ocr) throws IOException {
        var key = (identity + ":" + page + ":" + digest(png)).getBytes(UTF_8);
        var file = root.resolve(HexFormat.of().formatHex(hash().digest(key)) + ".page");
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                var check = in.readNBytes(32);
                var data = in.readNBytes(8388609);
                var md = hash();
                md.update(key);
                if (data.length > 0 && data.length <= 8388608 && MessageDigest.isEqual(check, md.digest(data)))
                    return new String(data, UTF_8);
            }
        }
        var text = ocr.read(png).strip();
        if (text.isEmpty()) return text;
        var bytes = text.getBytes(UTF_8);
        if (bytes.length > 8388608) throw new IOException("OCR page exceeds limit");
        try (var files = Files.list(root)) {
            if (files.limit(4096).count() >= 4096) return text;
        }
        var temp = Files.createTempFile(root, ".ocr-", ".tmp");
        try {
            try (var out = new FileOutputStream(temp.toFile())) {
                var md = hash();
                md.update(key);
                out.write(md.digest(bytes));
                out.write(bytes);
                out.getFD().sync();
            }
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp); }
        return text;
    }
}
