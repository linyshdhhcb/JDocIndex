import dev.docindex.http.json.SiliconFlow;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/** Explicitly authorized, fixed synthetic probes only. No input text, URLs or credentials from argv. */
public class SiliconFlowCheck {
    private static Queue<UUID> tickets(Map<String, String> env, String role, Set<UUID> used) {
        String prefix = "DOCINDEX_" + role;
        var queue = new ArrayDeque<UUID>();
        for (String suffix : List.of("_PERMIT_ID", "_RETRY_PERMIT_ID")) {
            String value = env.get(prefix + suffix);
            if (!queue.isEmpty() && (value == null || value.isBlank())) continue;
            UUID ticket;
            try {
                ticket = UUID.fromString(value);
            } catch (IllegalArgumentException | NullPointerException e) {
                throw new IllegalArgumentException("approved probe permit required");
            }
            if (!ticket.toString().equals(value) || !used.add(ticket)) {
                throw new IllegalArgumentException("distinct probe permits required");
            }
            queue.add(ticket);
        }
        return queue;
    }

    public static void main(String[] args) throws Exception {
        var env = System.getenv();
        if (args.length != 0 || !"true".equals(env.get("DOCINDEX_SILICONFLOW_ENABLED"))
                || !env.containsKey("DOCINDEX_EMBEDDING_KEY") || !env.containsKey("DOCINDEX_RERANK_KEY")) {
            throw new IllegalArgumentException("explicitly authorized synthetic configuration required");
        }
        var used = new HashSet<UUID>();
        var embed = tickets(env, "EMBEDDING", used);
        var rerank = tickets(env, "RERANK", used);
        try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            var deadline = Instant.now().plusSeconds(20);
            var vectors = new SiliconFlow(http, env, deadline, embed::poll);
            var scores = new SiliconFlow(http, env, deadline, rerank::poll);
            var start = System.nanoTime();
            int dimension = vectors.probeDimensions();
            System.out.printf(Locale.ROOT, "%s %s dimensions=%d batch=1 elapsedMs=%d%n",
                    Instant.now(), SiliconFlow.EMBEDDING, dimension, (System.nanoTime() - start) / 1_000_000);
            start = System.nanoTime();
            var result = scores.rerank(SiliconFlow.PROBE, List.of("育苗表标记为甲。", "采收表标记为乙。"));
            System.out.printf(Locale.ROOT, "%s %s batch=%d elapsedMs=%d%n",
                    Instant.now(), SiliconFlow.RERANK, result.size(), (System.nanoTime() - start) / 1_000_000);
            if (result.getFirst() <= result.getLast()) throw new AssertionError("synthetic ranking mismatch");
        }
    }
}
