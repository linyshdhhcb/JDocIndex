package dev.docindex.core.parser;

import java.util.concurrent.atomic.LongAdder;

/** Bounded, process-wide stage latency. No caller-supplied labels. */
public enum StageTimer {
    PARSE, CHUNK, EMBED, PUBLISH, SEARCH, RERANK;

    private static final long[] MS = {10, 50, 250, 1000, 5000, 30000};
    private final LongAdder nanos = new LongAdder();
    private final LongAdder[] counts = java.util.stream.Stream.generate(LongAdder::new)
            .limit(7).toArray(LongAdder[]::new);

    public interface Sample extends AutoCloseable { @Override void close(); }

    public Sample start() {
        long start = System.nanoTime();
        return () -> {
            long elapsed = System.nanoTime() - start;
            nanos.add(elapsed);
            int i = 0;
            while (i < MS.length && elapsed > MS[i] * 1000000L) i++;
            counts[i].increment();
        };
    }

    public static String prometheus() {
        var out = new StringBuilder("# TYPE jdocindex_stage_seconds histogram\n");
        for (var stage : values()) {
            String label = "{stage=\"" + stage.name() + "\"";
            long total = 0;
            for (int i = 0; i < stage.counts.length; i++) {
                total += stage.counts[i].sum();
                out.append("jdocindex_stage_seconds_bucket").append(label).append(",le=\"")
                        .append(i == MS.length ? "+Inf" : Double.toString(MS[i] / 1000d)).append("\"} ")
                        .append(total).append('\n');
            }
            out.append("jdocindex_stage_seconds_count").append(label).append("} ").append(total).append('\n');
            out.append("jdocindex_stage_seconds_sum").append(label).append("} ").append(stage.nanos.sum()/1e9).append('\n');
        }
        return out.toString();
    }
}
