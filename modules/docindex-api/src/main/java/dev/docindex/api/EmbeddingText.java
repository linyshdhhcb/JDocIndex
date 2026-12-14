package dev.docindex.api;

import java.util.List;

/** The profile pins these templates for both sides of a cosine search. */
public final class EmbeddingText {
    public static final String DOCUMENT = "heading-text-v1";
    public static final String QUERY = "identity-v1";
    public static final String ESTIMATOR = "unicode-runs-v1";

    private EmbeddingText() {}

    public static String prefix(List<String> headings) {
        String title = String.join(" > ", headings);
        return title.isBlank() ? "" : title + "\n\n";
    }

    public static String query(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Query cannot be blank");
        }
        return text;
    }

    /** One estimate per punctuation or non-ASCII character, and per short Latin/digit run. */
    public static int estimate(String text) {
        return scan(text, 0, text.length(), Integer.MAX_VALUE, false);
    }

    public static int fit(String text, int start, int end, int tokens) {
        return scan(text, start, end, tokens, true);
    }

    private static int scan(String text, int start, int end, int limit, boolean offset) {
        int count = 0;
        int run = 0;
        int type = 0;
        for (int i = start; i < end;) {
            int c = text.codePointAt(i);
            int next = c < 128 && Character.isLetter(c) ? 4 : c < 128 && Character.isDigit(c) ? 3 : 0;
            if (type != next || run == next) {
                run = 0;
            }
            type = next;
            if (!Character.isWhitespace(c) && (next == 0 || run == 0) && ++count > limit) {
                return i;
            }
            run = next == 0 ? 0 : run + 1;
            i += Character.charCount(c);
        }
        return offset ? end : count;
    }
}
