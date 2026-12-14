package dev.docindex.rag.adapters;

import dev.docindex.rag.jdbc.RagApiKeys;
import dev.docindex.rag.jdbc.JdbcRagIndex;
import dev.docindex.rag.*;
import org.h2.jdbcx.JdbcConnectionPool;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import com.sun.net.httpserver.HttpServer;

/** Run from the checkout root. No document, credential or query is sent outside loopback. */
public final class CorpusLoad {
    record Case(String query, String file, String evidence) {}
    static final List<Case> CASES = List.of(
            new Case("怎么备份数据库和索引文件", "p3-acceptance", "pg_dump"),
            new Case("任务被后续意图取代是什么状态", "p3-acceptance", "SUPERSEDED"),
            new Case("导入手册时指定来源键的参数", "p3-acceptance", "--source-key"),
            new Case("哪个报告可以看 OCR 失败和警告", "p1-acceptance", "quality-report.json"),
            new Case("子 JVM 传输结果保存在哪里", "p1-acceptance", "parser-result.json"),
            new Case("Excel 隐藏工作表的数字如何保留", "p1-acceptance", "002.70"),
            new Case("长表分块怎么重复表头", "p2-acceptance", "tableSlice"),
            new Case("复核批准命令怎么指定报告哈希", "p2-acceptance", "--report-hash"),
            new Case("Ollama 会截断超长输入吗", "p2-acceptance", "truncate=false"),
            new Case("内网离线安装程序需要什么 Python 依赖", "offline-kit", "install.py"),
            new Case("Dify 接口密钥用什么环境变量", "rag", "DIFY_KEY"),
            new Case("每秒请求数限制如何设置", "rag", "DOCINDEX_EMBEDDING_RPS"),
            new Case("中文 BM25 分词和多路候选去重", "rag", "NFKC"),
            new Case("HTTP 健康检查地址", "compose-quickstart", "/health"));
    static final EmbeddingModel MODEL = EmbeddingModel.characterNgrams(256);

    public static void main(String[] args) throws Exception {
        int requests = args.length == 0 ? 8192 : Integer.parseInt(args[0]);
        if (requests < 128 || requests > 100_000) throw new IllegalArgumentException("128..100000 requests");
        var root = Files.createTempDirectory("jdi-load");
        try {
            var docs = new TreeMap<String, String>();
            try (var paths = Files.list(Path.of("docs/development"))) {
                for (var path : paths.filter(p -> p.toString().endsWith(".md")).sorted().toList()) {
                    if (!path.endsWith("handoff.md"))
                        docs.put(path.getFileName().toString().replace(".md", ""), Files.readString(path));
                }
            }
            try (var http = HttpClient.newHttpClient()) {
                var models = new ArrayList<>(List.of(MODEL, EmbeddingModel.characterNgrams(512)));
                String endpoint = System.getenv("DOCINDEX_TEST_OLLAMA_URL");
                if (endpoint != null) {
                    var api = new dev.docindex.http.json.JsonEndpoint(URI.create(endpoint).resolve("/v1/"),
                            http, null, Duration.ofSeconds(60), 2);
                    models.add(dev.docindex.embedding.openai.OpenAiModels.open(api, "all-minilm:22m", "test", 384, 16));
                }
                for (var model : models) {
                    int dim = model.dimensions();
                    try (var index = RagIndex.open(root.resolve("memory" + dim), "quality", model, MemoryVectors::new)) {
                        for (var doc : docs.entrySet()) index.put(doc.getKey(), 1, doc.getValue(), Splitters.structured(384));
                        System.out.println("model=" + model.identity() + " dim=" + dim + " docs=" + docs.size() + " passages=" + index.stats().passages());
                        var translations = new HashMap<String, String>();
                        for (String row : Files.readAllLines(Path.of("benchmarks/evaluation/technical-terms.tsv"))) {
                            var pair = row.split("\t", 2);
                            translations.put(pair[0], pair[1]);
                        }
                        var expand = Bm25.glossary(translations);
                        for (var mode : List.of("bm25", "vector", "hybrid", "lexical-heavy", "glossary", "expanded-hybrid")) {
                            double reciprocal = 0;
                            var ranks = new ArrayList<Integer>();
                            for (var sample : CASES) {
                                if (!docs.get(sample.file).contains(sample.evidence)) throw new AssertionError(sample.file);
                                boolean glossary = mode.equals("glossary");
                                var hits = index.search(glossary || mode.equals("expanded-hybrid") ? expand.apply(sample.query) : sample.query,
                                        10, 50, mode.equals("bm25") || glossary ? 0 : 1,
                                        mode.equals("vector") ? 0 : mode.endsWith("heavy") || mode.equals("expanded-hybrid") ? 10 : 1, List.of(), null);
                                int rank = 0;
                                for (int i = 0; i < hits.size(); i++) {
                                    var p = hits.get(i).passage();
                                    if (p.source().equals(sample.file) && p.text().contains(sample.evidence)) {
                                        rank = i + 1;
                                        reciprocal += 1.0 / rank;
                                        break;
                                    }
                                }
                                ranks.add(rank);
                            }
                            long hitsAtTen = ranks.stream().filter(rank -> rank > 0).count();
                            int floor = switch (mode) {
                                case "glossary" -> CASES.size();
                                case "vector" -> dim == 384 ? 2 : dim == 512 ? 5 : 4;
                                case "hybrid" -> dim == 384 ? 5 : 11;
                                case "expanded-hybrid" -> 14;
                                default -> 11;
                            };
                            if (hitsAtTen < floor)
                                throw new AssertionError(model.identity() + " " + mode + " below " + floor + " " + ranks);
                            System.out.printf(Locale.ROOT, "%s hits@10=%d/%d MRR@10=%.3f ranks=%s%n", mode,
                                    ranks.stream().filter(i -> i > 0).count(), CASES.size(), reciprocal / CASES.size(), ranks);
                        }
                    }
                }
            }
            var db = JdbcConnectionPool.create("jdbc:h2:file:" + root.resolve("db") + ";LOCK_TIMEOUT=15000", "sa", "");
            db.setMaxConnections(32);
            try { load(db, docs, requests); } finally { db.dispose(); }
        } finally {
            try (var paths = Files.walk(root)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    static void load(JdbcConnectionPool db, Map<String, String> docs, int requests) throws Exception {
        JdbcRagIndex.install(db);
        var keys = new RagApiKeys(db, MODEL, Clock.systemUTC());
        var expiry = Instant.now().plusSeconds(1200);
        var credentials = new ArrayList<String>();
        for (String tenant : List.of("red", "blue")) {
            var writer = new JdbcRagIndex(db, tenant, "docs", MODEL, (t, c, s, a) -> true);
            for (var doc : docs.entrySet()) writer.put(doc.getKey(), 1, doc.getValue(), Splitters.structured(384));
            writer.put("restricted", 1, "isolation probe", Splitters.recursive(80));
            writer.put("shared", 1, "isolation probe " + tenant, Splitters.recursive(80));
            credentials.add(keys.issue(tenant, "docs", (t, c, s, a) ->
                    a == JdbcRagIndex.Action.QUERY || a == JdbcRagIndex.Action.SEARCH && !s.equals("restricted"),
                    expiry).token());
        }
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 256);
        server.createContext("/retrieval", new DifyKnowledge("manual", keys, 128));
        var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/retrieval");
        try (var handlers = Executors.newVirtualThreadPerTaskExecutor();
             var workers = Executors.newFixedThreadPool(128);
             var writers = Executors.newFixedThreadPool(2);
             var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) {
            server.setExecutor(handlers);
            server.start();
            try {
                var times = new long[requests];
                var start = System.nanoTime();
                var jobs = new ArrayList<Future<?>>();
                var reading = new CountDownLatch(1);
                for (String tenant : List.of("red", "blue")) {
                    jobs.add(writers.submit(() -> {
                        var writer = new JdbcRagIndex(db, tenant, "docs", MODEL, (t, c, s, a) -> true);
                        reading.await();
                        for (int revision = 2; revision <= 257; revision++) {
                            if (!writer.put("shared", revision, "isolation probe " + tenant + " " + revision,
                                    Splitters.recursive(80))) throw new AssertionError("write failed");
                            Thread.sleep(5);
                        }
                        return null;
                    }));
                }
                for (int i = 0; i < times.length; i++) {
                    int n = i;
                    jobs.add(workers.submit(() -> {
                        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(60))
                                .header("Authorization", "Bearer " + credentials.get(n % 2))
                                .POST(HttpRequest.BodyPublishers.ofString("""
                                    {"knowledge_id":"manual","query":"isolation probe","retrieval_setting":{"top_k":5,"score_threshold":0}}
                                    """)).build();
                        reading.countDown();
                        long before = System.nanoTime();
                        var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
                        times[n] = System.nanoTime() - before;
                        if (response.statusCode() != 200) throw new AssertionError(response.statusCode());
                        var rows = AdapterJson.JSON.readTree(response.body()).path("records");
                        boolean seen = false;
                        for (var row : rows) {
                            String source = row.path("title").asText();
                            if (source.equals("restricted")) throw new AssertionError("forbidden source");
                            if (source.equals("shared")) {
                                String expected = "isolation probe " + (n % 2 == 0 ? "red" : "blue");
                                long revision = row.path("metadata").path("revision").asLong();
                                if (revision != 1) expected += " " + revision;
                                if (!expected.equals(row.path("content").asText())) throw new AssertionError("tenant leak");
                                seen = true;
                            }
                        }
                        if (!seen) throw new AssertionError("missing authorized hit");
                        return null;
                    }));
                }
                for (var job : jobs) job.get(120, TimeUnit.SECONDS);
                double elapsed = (System.nanoTime() - start) / 1e9;
                Arrays.sort(times);
                System.out.printf(Locale.ROOT, "clients=128 writes=512 requests=%d qps=%.1f p50=%.2fms p95=%.2fms p99=%.2fms%n",
                        times.length, times.length / elapsed, times[(int) Math.ceil(requests * .50) - 1] / 1e6,
                        times[(int) Math.ceil(requests * .95) - 1] / 1e6,
                        times[(int) Math.ceil(requests * .99) - 1] / 1e6);
            } finally { server.stop(0); }
        }
    }
}
