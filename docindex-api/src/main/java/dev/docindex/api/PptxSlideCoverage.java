package dev.docindex.api;

import java.util.List;

/** Slide numbers are one-based positions in the source presentation's slide list. */
public record PptxSlideCoverage(int expectedSlides, boolean sourceOrderVerified, List<Slide> slides) {
    public PptxSlideCoverage {
        slides = List.copyOf(slides);
        if (expectedSlides < 0 || !sourceOrderVerified && !slides.isEmpty()) {
            throw new IllegalArgumentException("Invalid presentation coverage");
        }
        int previousNumber = 0;
        int previousEnd = 0;
        for (var slide : slides) {
            if (slide.number() <= previousNumber || slide.number() > expectedSlides
                    || slide.body() != null && slide.body().start() < previousEnd) {
                throw new IllegalArgumentException("Invalid slide order or overlapping Markdown ranges");
            }
            previousNumber = slide.number();
            if (slide.body() != null) {
                previousEnd = slide.body().end();
            }
        }
    }

    /** A null body means that no nonempty range could be verified for this slide. */
    public record Slide(int number, boolean hidden, String speakerNotes, Range body) {
        public Slide {
            if (number < 1) {
                throw new IllegalArgumentException("Invalid slide number");
            }
        }
    }

    /** Half-open UTF-16 offsets in the presentation Markdown, excluding speaker notes. */
    public record Range(int start, int end) {
        public Range {
            if (start < 0 || end <= start) {
                throw new IllegalArgumentException("Invalid slide Markdown range");
            }
        }
    }
}
