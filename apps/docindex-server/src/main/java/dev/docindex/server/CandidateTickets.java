package dev.docindex.server;

import com.fasterxml.jackson.databind.JsonNode;
import dev.docindex.app.JDocIndex;
import dev.docindex.app.jdbc.TaskSearch;
import dev.docindex.rag.*;
import dev.docindex.task.TaskHashes;

import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.*;
import java.util.function.LongSupplier;

/** Process-local, request-scoped receipts. No plaintext credentials, request bodies or caller-supplied passages. */
final class CandidateTickets implements AutoCloseable {
    private static final long TTL = Duration.ofSeconds(20).toNanos();
    private static final long MAX_BYTES = 32L << 20;
    private static final Retrieval.Reranker LOCAL = CandidateTickets::lexical;
    private final Map<String, Round> rounds = new HashMap<>();
    private final LongSupplier clock;
    private final Retrieval.Reranker scorer;
    private long bytes;

    record Response(StrictSearch.Receipt receipt, List<TaskSearch.Result> results, UUID ticket,
                    List<String> candidateIds) {}
    record Scores(String requestId, String mode, List<Double> scores) {}
    static final class Unavailable extends IOException {
        private Unavailable(String code) { super(code); }
    }

    static CandidateTickets configured(String mode) {
        return new CandidateTickets(switch (mode) {
            case "off" -> null;
            case "local" -> LOCAL;
            default -> throw new IllegalArgumentException("invalid DOCINDEX_RERANK_MODE");
        }, System::nanoTime);
    }

    CandidateTickets(Retrieval.Reranker scorer, LongSupplier clock) {
        this.scorer = scorer;
        this.clock = clock;
    }

    private record Scope(String collection, String profileHash, String authorization, String queryHash) {
        static Scope of(StrictSearch.Request request) {
            return new Scope(request.collection(), request.manifest().profileHash(),
                    request.authorizationVersion(), TaskHashes.hash(request.query()));
        }
    }

    private static final class Round {
        final long started;
        final Scope scope;
        final int count;
        final int limit;
        final TaskSearch.QueryEncoding encoding = new TaskSearch.QueryEncoding();
        final List<String> tickets = new ArrayList<>();
        final Map<String, Long> generations = new TreeMap<>();
        final Map<String, Retrieval.Hit> hits = new LinkedHashMap<>();
        long bytes;
        boolean running;
        boolean closed;

        Round(StrictSearch.Request request, long now) {
            scope = Scope.of(request);
            started = now;
            count = request.batchCount();
            limit = request.limit();
        }
    }

    private static void require(boolean valid) {
        if (!valid) throw new SecurityException("invalid candidate authorization");
    }

    Response search(JDocIndex.DocumentIndexer index, String caller, JsonNode body)
            throws IOException, SQLException, InterruptedException {
        var request = StrictSearch.parse(body);
        var round = begin(TaskHashes.hash(caller, request.requestId()), request);
        boolean complete = false;
        try {
            var results = request.search(index, round.encoding);
            var response = register(round, request.manifest(), results);
            complete = true;
            return response;
        } finally {
            if (!complete) release(round);
        }
    }

    private synchronized Round begin(String key, StrictSearch.Request request) throws JDocIndex.CollectionLimit {
        expire();
        var round = rounds.get(key);
        if (round == null) {
            require(request.batchNo() == 1);
            if (rounds.size() >= 512) throw new JDocIndex.CollectionLimit();
            round = new Round(request, clock.getAsLong());
            rounds.put(key, round);
        }
        require(!round.closed && !round.running && round.tickets.size() + 1 == request.batchNo()
                && round.scope.equals(Scope.of(request)) && round.count == request.batchCount() && round.limit == request.limit());
        round.running = true;
        return round;
    }

    private synchronized Response register(Round round, TaskSearch.Manifest manifest, StrictSearch.Response result)
            throws JDocIndex.CollectionLimit {
        require(!round.closed && clock.getAsLong() - round.started < TTL);
        var ids = new ArrayList<String>();
        long size = 512L + 768L * manifest.generations().size();
        for (var source : manifest.generations().entrySet()) {
            require(round.generations.putIfAbsent(source.getKey(), source.getValue()) == null);
        }
        for (var row : result.results()) {
            var hit = row.hit();
            require(Objects.equals(manifest.generations().get(hit.sourceKey()), hit.generation()));
            String id = TaskHashes.hash(hit.sourceKey(), Long.toString(hit.generation()), hit.chunkId(),
                    Integer.toString(hit.ordinal()), hit.provenanceJson(), hit.content());
            var passage = new Passage(UUID.nameUUIDFromBytes(id.getBytes(java.nio.charset.StandardCharsets.US_ASCII)),
                    hit.sourceKey(), hit.generation(), new ChunkStrategy.Span(0, hit.content().length()), hit.content());
            require(round.hits.putIfAbsent(id, new Retrieval.Hit(passage, 0)) == null);
            ids.add(id);
            size += 512L + 2L * hit.content().length();
        }
        if (bytes + size > MAX_BYTES) throw new JDocIndex.CollectionLimit();
        bytes += size;
        round.bytes += size;
        UUID ticket = UUID.randomUUID();
        round.tickets.add(ticket.toString());
        if (round.tickets.size() == round.count) round.encoding.close();
        round.running = false;
        return new Response(result.receipt(), result.results(), ticket, List.copyOf(ids));
    }

    private record Selection(TaskSearch.Manifest manifest, List<Retrieval.Hit> hits, long started) {}

    private synchronized Selection consume(String caller, RerankRequest request) {
        expire();
        var round = rounds.get(TaskHashes.hash(caller, request.requestId()));
        require(round != null && !round.closed && !round.running && round.count == request.tickets().size()
                && round.tickets.equals(request.tickets()) && round.limit >= request.candidateIds().size());
        var scope = new Scope(request.collection(), request.profileHash(), request.authorizationVersion(),
                TaskHashes.hash(request.query()));
        require(round.scope.equals(scope));
        var hits = request.candidateIds().stream().map(round.hits::get).toList();
        require(hits.stream().noneMatch(Objects::isNull));
        var manifest = new TaskSearch.Manifest(scope.profileHash, round.generations);
        release(round);
        return new Selection(manifest, hits, round.started);
    }

    Scores score(JDocIndex.DocumentIndexer index, String caller, JsonNode body)
            throws IOException, SQLException, InterruptedException {
        var request = RerankRequest.parse(body);
        var selected = consume(caller, request);
        if (scorer == null) throw new Unavailable("RERANK_DISABLED");
        index.recheck(request.collection(), selected.manifest);
        require(clock.getAsLong() - selected.started < TTL);
        List<Double> scores;
        try {
            scores = scorer.score(request.query(), selected.hits);
        } catch (Retrieval.InvalidScores malformed) {
            throw new Unavailable("RERANK_INVALID");
        } catch (HttpTimeoutException timeout) {
            throw new Unavailable("RERANK_TIMEOUT");
        } finally {
            // Revocation must also override errors for which the caller could otherwise fall back.
            index.recheck(request.collection(), selected.manifest);
            require(clock.getAsLong() - selected.started < TTL);
        }
        if (scores == null || scores.size() != selected.hits.size()
                || scores.stream().anyMatch(v -> v == null || !(v >= 0 && v <= 1))) {
            throw new Unavailable("RERANK_INVALID");
        }
        return new Scores(request.requestId(), scorer == LOCAL ? "LOCAL" : "MODEL", List.copyOf(scores));
    }

    private static List<Double> lexical(String query, List<Retrieval.Hit> hits) throws IOException {
        var bm25 = new Bm25.QueryIndex(List.of(query), 524288);
        for (var hit : hits) bm25.add(hit.passage().id(), hit.passage().text());
        var scores = new HashMap<UUID, Double>();
        for (var match : bm25.retrieve(query, hits.size()))
            scores.put(match.id(), match.similarity() / (1 + match.similarity()));
        return hits.stream().map(h -> scores.getOrDefault(h.passage().id(), 0d)).toList();
    }

    // Keep a small tombstone until expiry so the same request cannot acquire a second pool.
    private synchronized void release(Round round) {
        if (round.closed) return;
        round.closed = true;
        round.encoding.close();
        round.generations.clear();
        round.tickets.clear();
        round.hits.clear();
        bytes -= round.bytes;
    }

    synchronized void expire() {
        long now = clock.getAsLong();
        rounds.values().removeIf(round -> {
            if (now - round.started < TTL) return false;
            release(round);
            return true;
        });
    }

    @Override public synchronized void close() {
        rounds.values().forEach(this::release);
        rounds.clear();
    }
}
