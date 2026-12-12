package dev.docindex.api;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** Ranges follow the accompanying Markdown. Slide numbers are one-based positions in the source presentation. */
public record PptxSlideCoverage(int expectedSlides, boolean sourceOrderVerified, List<Slide> slides) {
    public PptxSlideCoverage {
        slides = List.copyOf(slides);
        if (expectedSlides < 0 || !sourceOrderVerified && !slides.isEmpty()) {
            throw new IllegalArgumentException("Invalid presentation coverage");
        }
        var numbers = new HashSet<Integer>();
        int previousEnd = 0;
        for (var slide : slides) {
            if (!numbers.add(slide.number()) || slide.number() > expectedSlides
                    || slide.body() != null && slide.body().start() < previousEnd) {
                throw new IllegalArgumentException("Invalid slide order or overlapping Markdown ranges");
            }
            if (slide.body() != null) {
                previousEnd = slide.body().end();
            }
        }
    }

    public boolean bodyCoverageComplete() {
        return sourceOrderVerified && expectedSlides > 0 && slides.size() == expectedSlides
                && slides.stream().allMatch(slide -> slide.body() != null || slide.emptyBodyConfirmed());
    }

    /** Projects native part-order Markdown into presentation order, retaining the original separators. */
    public Markdown inPresentationOrder(String markdown) {
        Objects.requireNonNull(markdown, "markdown");
        boolean reordered = false;
        int previous = 0;
        for (var slide : slides) {
            if (slide.body() != null && slide.body().end() > markdown.length()) {
                throw new IllegalArgumentException("Slide range exceeds Markdown length");
            }
            reordered |= previous > slide.number();
            previous = slide.number();
        }
        if (!reordered) {
            return new Markdown(markdown, this);
        }

        var slots = slides.stream().map(Slide::body).filter(Objects::nonNull).toList();
        // Preserve any unassigned native content for review rather than moving it to an unrelated slide.
        int cursor = 0;
        for (var slot : slots) {
            if (!onlyLineBreaks(markdown, cursor, slot.start())) {
                return new Markdown(markdown, new PptxSlideCoverage(expectedSlides, false, List.of()));
            }
            cursor = slot.end();
        }
        if (!onlyLineBreaks(markdown, cursor, markdown.length())) {
            return new Markdown(markdown, new PptxSlideCoverage(expectedSlides, false, List.of()));
        }

        var output = new StringBuilder(markdown.length());
        var ordered = new ArrayList<Slide>(slides.size());
        var slotsInOrder = slots.iterator();
        cursor = 0;
        for (var slide : slides.stream().sorted(Comparator.comparingInt(Slide::number)).toList()) {
            var body = slide.body();
            if (body == null) {
                ordered.add(slide);
                continue;
            }
            var slot = slotsInOrder.next();
            output.append(markdown, cursor, slot.start());
            int start = output.length();
            output.append(markdown, body.start(), body.end());
            ordered.add(new Slide(slide.number(), slide.hidden(), slide.speakerNotes(), new Range(start, output.length())));
            cursor = slot.end();
        }
        output.append(markdown, cursor, markdown.length());
        return new Markdown(output.toString(), new PptxSlideCoverage(expectedSlides, true, ordered));
    }

    private static boolean onlyLineBreaks(String text, int start, int end) {
        for (int i = start; i < end; i++) {
            if (text.charAt(i) != '\r' && text.charAt(i) != '\n') {
                return false;
            }
        }
        return true;
    }

    public record Markdown(String text, PptxSlideCoverage coverage) {}

    /** A null body means that no nonempty range could be verified for this slide. */
    public record Slide(int number, boolean hidden, String speakerNotes, Range body, boolean emptyBodyConfirmed) {
        public Slide(int number, boolean hidden, String speakerNotes, Range body) {
            this(number, hidden, speakerNotes, body, false);
        }

        public Slide {
            if (number < 1 || emptyBodyConfirmed && body != null) {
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
