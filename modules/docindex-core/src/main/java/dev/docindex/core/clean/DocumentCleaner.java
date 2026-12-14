package dev.docindex.core.clean;

import dev.docindex.api.ParsedDocument;
import dev.docindex.api.ParsedDocument.Block;
import dev.docindex.api.ParsedDocument.Kind;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Conservative Markdown cleanup. All offsets refer to the original UTF-16 artifact. */
public final class DocumentCleaner {
    public static final String VERSION = "clean-v1";
    private static final Pattern NAV = Pattern.compile("(?i)<nav(?:\\s|>)|(?:\\[[^\\]\\n]+\\]\\([^)\\n]+\\)[ |·>\\t]*){3}");
    private static final Pattern WRAPPED = Pattern.compile("(?<=[A-Za-z])\\u00ad(?:\\r\\n?|\\n)(?=[a-z])");

    public record Change(String ruleId, String version, String blockId, int start, int end,
                         String reason, String action) {}
    public record Entry(String blockId, String rawContent, String cleanedContent, List<Change> changes) {}
    public record Result(String version, String inputSha256, String coordinateSystem, List<Entry> blocks) {
        public boolean flagged(String rule) {
            return blocks.stream().flatMap(b -> b.changes().stream()).anyMatch(c -> c.ruleId().equals(rule));
        }
    }

    private final Set<String> approvals;

    public DocumentCleaner() {
        this(Set.of());
    }

    public DocumentCleaner(Set<String> approvals) {
        this.approvals = Set.copyOf(approvals);
        if (approvals.stream().anyMatch(id -> !id.matches("(HEADER|FOOTER|WATERMARK|TOC):[a-f0-9]{64}"))) {
            throw new IllegalArgumentException("Expected PDF exclusion reason and SHA-256");
        }
    }

    public static String evidenceId(ParsedDocument document, Block block) {
        String key = document.input().sha256() + ":" + block.pdfPage() + ":" + block.ordinal()
                + ":" + block.markdownStart() + ":" + block.markdownEnd() + ":" + block.rawContent();
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(key.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    public Result clean(ParsedDocument document) {
        return clean(document, java.util.Set.of(), java.util.Set.of());
    }

    /** Exact raw PDF paragraphs approved for exclusion at the indicated repeated page edge only. */
    public Result clean(ParsedDocument document, java.util.Set<String> headers, java.util.Set<String> footers) {
        headers = java.util.Set.copyOf(headers);
        footers = java.util.Set.copyOf(footers);
        var seen = new HashSet<String>();
        var pages = new HashMap<Integer, List<Block>>();
        for (var block : document.blocks()) {
            if (block.pdfPage() != null) {
                pages.computeIfAbsent(block.pdfPage(), ignored -> new ArrayList<>()).add(block);
            }
        }
        var edges = new HashMap<Integer, String>();
        var counts = new HashMap<String, Integer>();
        for (var page : pages.values()) {
            if (page.size() < 3) {
                continue;
            }
            markEdge(page.getFirst(), "HEADER", edges, counts);
            markEdge(page.getLast(), "FOOTER", edges, counts);
        }
        var entries = new ArrayList<Entry>();
        boolean html = document.structure() != null && "text/html".equals(document.structure().mimeType());
        for (var block : document.blocks()) {
            String raw = block.rawContent();
            String text = raw;
            String id = "b" + block.ordinal();
            var changes = new ArrayList<Change>();
            if (raw.indexOf('\uFFFD') >= 0) {
                changes.add(note(block, "REPLACEMENT_CHARACTER", "U+FFFD in decoded Markdown; source encoding unknown"));
            }
            if (!seen.add(raw)) {
                changes.add(note(block, "DUPLICATE", "Equal text at a separate location"));
            }
            if (!approvals.isEmpty() && block.pdfPage() != null
                    && (block.kind() == Kind.PARAGRAPH || block.kind() == Kind.LIST || block.kind() == Kind.HEADING)) {
                String idHash = evidenceId(document, block);
                String reason = null;
                for (String type : List.of("HEADER", "FOOTER", "WATERMARK", "TOC")) {
                    if (approvals.contains(type + ":" + idHash)) {
                        if (reason != null) throw new IllegalArgumentException("Conflicting PDF exclusions");
                        reason = type;
                    }
                }
                if (reason != null) {
                    changes.add(change(block, "APPROVED_" + reason, idHash, "EXCLUDE"));
                    entries.add(new Entry(id, raw, "", List.copyOf(changes)));
                    continue;
                }
            }
            String edge = edges.get(block.ordinal());
            if (edge != null && counts.get(edge) >= 3) {
                String side = edge.substring(0, 6);
                boolean exclude = block.kind() == Kind.PARAGRAPH
                        && (side.equals("HEADER") ? headers : footers).contains(raw);
                changes.add(change(block, "REPEATED_" + side, "Same page edge on at least three pages",
                        exclude ? "EXCLUDE" : "KEEP"));
                if (exclude) {
                    entries.add(new Entry(id, raw, "", List.copyOf(changes)));
                    continue;
                }
            }
            if (html && NAV.matcher(raw).find()) {
                changes.add(note(block, "HTML_NAVIGATION", "Navigation element or adjacent links"));
            }
            if (block.kind() == Kind.PARAGRAPH && block.xlsxSheet() == null
                    && raw.indexOf('|') < 0 && raw.indexOf('$') < 0 && raw.indexOf(96) < 0) {
                var wrapped = WRAPPED.matcher(raw);
                if (wrapped.find()) {
                    changes.add(change(block, "SOFT_HYPHEN_WRAP", "Discretionary hyphen between Latin letters", "JOIN"));
                    text = wrapped.replaceAll("");
                }
                if (text.indexOf('\r') >= 0) {
                    changes.add(change(block, "NORMALIZE_EOL", "Canonical LF for prose", "REPLACE"));
                    text = text.replace("\r\n", "\n").replace('\r', '\n');
                }
            }
            entries.add(new Entry(id, raw, text, List.copyOf(changes)));
        }
        return new Result(VERSION, document.input().sha256(), "MARKDOWN_UTF16", List.copyOf(entries));
    }

    private static void markEdge(Block b, String side, Map<Integer, String> edges, Map<String, Integer> counts) {
        if (b.rawContent().length() <= 160) {
            String key = side + b.rawContent();
            edges.put(b.ordinal(), key);
            counts.merge(key, 1, Integer::sum);
        }
    }

    private static Change note(Block b, String rule, String reason) {
        return change(b, rule, reason, "KEEP");
    }

    private static Change change(Block b, String rule, String reason, String action) {
        return new Change(rule, VERSION, "b" + b.ordinal(), b.markdownStart(), b.markdownEnd(), reason, action);
    }

    /** Map each cleaned boundary to its original boundary, including removed discretionary wraps. */
    public static int[] boundaries(Entry entry) {
        String raw = entry.rawContent();
        if (entry.cleanedContent().isEmpty()) return new int[] {0};
        if (entry.cleanedContent().equals(raw)) {
            return null;
        }
        int[] offsets = new int[entry.cleanedContent().length() + 1];
        var wraps = WRAPPED.matcher(raw);
        boolean found = wraps.find();
        for (int source = 0, target = 0; source < raw.length();) {
            if (found && source == wraps.start()) {
                source = wraps.end();
                offsets[target] = source;
                found = wraps.find();
            } else {
                source += raw.startsWith("\r\n", source) ? 2 : 1;
                offsets[++target] = source;
            }
        }
        return offsets;
    }
}
