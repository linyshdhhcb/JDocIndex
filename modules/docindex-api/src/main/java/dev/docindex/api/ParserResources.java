package dev.docindex.api;

import java.util.List;
import java.util.Objects;

/** A flat, closed set of files relative to the immutable artifact directory. */
public record ParserResources(FileRef nativeResult, List<Image> images) {
    public static final int MAX_BYTES = 64 * 1024 * 1024;
    public static final int MAX_IMAGES = 256;

    public ParserResources {
        images = List.copyOf(images);
        if (!nativeResult.name().equals("native-result.json") || images.size() > MAX_IMAGES) {
            throw new IllegalArgumentException("Invalid native result or too many images");
        }
        long total = 0;
        for (int i = 0; i < images.size(); i++) {
            var image = images.get(i);
            if (!image.file().name().equals("image-" + i + ".bin")) {
                throw new IllegalArgumentException("Invalid image file reference");
            }
            total += image.file().bytes();
        }
        if (total > MAX_BYTES) {
            throw new IllegalArgumentException("Image byte limit exceeded");
        }
    }

    public List<FileRef> files() {
        return java.util.stream.Stream.concat(java.util.stream.Stream.of(nativeResult),
                images.stream().map(Image::file)).toList();
    }

    public record FileRef(String name, long bytes, String sha256) {
        public FileRef {
            Objects.requireNonNull(name);
            if (bytes <= 0 || bytes > MAX_BYTES || !sha256.matches("[a-f0-9]{64}")) {
                throw new IllegalArgumentException("Invalid resource size or digest");
            }
        }
    }

    public record Image(FileRef file, String mediaType, int nativeIndex, Integer nativePage,
                        Integer width, Integer height, List<String> nodeIds) {
        public Image {
            Objects.requireNonNull(file);
            Objects.requireNonNull(mediaType);
            nodeIds = List.copyOf(nodeIds);
        }
    }
}
