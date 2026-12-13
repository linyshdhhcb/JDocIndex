package dev.docindex.parser.xberg;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jdk8.Jdk8Module;
import dev.docindex.api.ParserInputException;
import dev.docindex.api.ParserResources;
import dev.docindex.api.ParserResources.FileRef;
import dev.docindex.api.ParserResources.Image;
import io.xberg.ExtractedDocument;
import io.xberg.ExtractedImage;
import io.xberg.NodeContent;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

final class XbergResources {
    private static final ObjectMapper JSON = new ObjectMapper().registerModule(new Jdk8Module());

    private XbergResources() {}

    static ParserResources write(ExtractedDocument document, Path attempt) throws IOException {
        var images = document.images() == null ? List.<ExtractedImage>of() : document.images();
        if (images.size() > ParserResources.MAX_IMAGES) {
            throw new ParserInputException(ParserInputException.Reason.PARSER_RESOURCE_LIMIT, null);
        }
        var result = new ArrayList<Image>();
        long total = 0;
        for (var image : images) {
            byte[] bytes = image.data();
            if (bytes == null || bytes.length == 0) {
                throw new IOException("Missing image data");
            }
            if ((total += bytes.length) > ParserResources.MAX_BYTES) {
                throw new ParserInputException(ParserInputException.Reason.PARSER_RESOURCE_LIMIT, null);
            }
            String name = "image-" + result.size() + ".bin";
            Files.write(attempt.resolve(name), bytes, StandardOpenOption.CREATE_NEW);
            var file = new FileRef(name, bytes.length, HexFormat.of().formatHex(sha256().digest(bytes)));
            var ids = document.document() == null ? List.<String>of() : document.document().nodes().stream()
                    .filter(node -> node.content() instanceof NodeContent.Image ref
                            && ref.imageIndex().filter(index -> index == image.imageIndex()).isPresent())
                    .map(node -> node.id()).toList();
            result.add(new Image(file, mediaType(image.format()), image.imageIndex(), image.pageNumber(),
                    image.width(), image.height(), ids));
        }
        var digest = sha256();
        Path raw = attempt.resolve("native-result.json");
        try (var stream = new DigestOutputStream(Files.newOutputStream(raw, StandardOpenOption.CREATE_NEW), digest);
             var bounded = new FilterOutputStream(stream) {
                 private int remaining = ParserResources.MAX_BYTES;

                 @Override
                 public void write(byte[] bytes, int offset, int length) throws IOException {
                     if (length > remaining) {
                         throw new ParserInputException(ParserInputException.Reason.PARSER_RESOURCE_LIMIT, null);
                     }
                     remaining -= length;
                     out.write(bytes, offset, length);
                 }

                 @Override
                 public void write(int value) throws IOException {
                     if (remaining-- == 0) {
                         throw new ParserInputException(ParserInputException.Reason.PARSER_RESOURCE_LIMIT, null);
                     }
                     out.write(value);
                 }
             }) {
            JSON.writeValue(bounded, document);
        }
        return new ParserResources(new FileRef(raw.getFileName().toString(), Files.size(raw),
                HexFormat.of().formatHex(digest.digest())), result);
    }

    private static String mediaType(String format) {
        return switch (format.toLowerCase(Locale.ROOT)) {
            case "jpg", "jpeg" -> "image/jpeg";
            case "png", "webp", "gif", "bmp", "tiff" -> "image/" + format.toLowerCase(Locale.ROOT);
            default -> "application/octet-stream";
        };
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
