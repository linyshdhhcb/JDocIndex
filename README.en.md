# ![JDocIndex · Document retrieval for Java. Search pressure to find the original sentence in pump.txt.](docs/assets/jdocindex.svg)

<div align="center">

[中文](README.md) · **English** · [Quickstart](docs/quickstart.md) · [Design](docs/architecture.md) · [Benchmarks](docs/benchmarks.md)

</div>

**JDocIndex gives Java applications document search with a path back to the source.** Index PDFs, Word files, spreadsheets and slide decks through the Java SDK, CLI or HTTP API.

Suppose a pump manual specifies `001.50 bar`. Search for `pressure` and get the original sentence, the source key `pump` and the measurement exactly as printed. When the file provides enough evidence, a hit can also point to a page, slide or cell.

## Try your own document

Already have a vector store? Just need Markdown? Process a file locally on JDK 25 without starting Spring, a database or a model server.

```java
import dev.docindex.app.JDocIndex;
import java.nio.file.Path;

void main() throws Exception {
    var options = JDocIndex.Options.defaults();
    try (var processor = JDocIndex.processor(options)) {
        var file = Path.of("manual.pdf");
        var output = processor.process(file, Path.of("output"));
        IO.println(output.resolve("document.md"));
    }
}
```

[Build and extract the archive](docs/quickstart.md#java-25). Save the code as `Read.java` beside `manual.pdf` in the extracted directory and run `java -cp "lib/*" Read.java`. Open `chunks.jsonl` and `quality-report.json` in the output directory to inspect the passages and see which pages need review.

<details>
<summary><strong>Want to try search first? Run the full demo with Docker</strong></summary>

Use Python 3.9+, Docker Compose v2 with `--wait` and x86-64 Linux containers. The first run downloads images, dependencies and a model. No host JDK is required.

```bash
git clone https://github.com/linyshdhhcb/JDocIndex.git
cd JDocIndex
python scripts/demo.py
```

The demo submits the sample, checks the report, approves publication and runs a search. Look for this final line.

```text
[4/4] PUBLISHED. Search: pressure -> pump -> Pump pressure is 001.50 bar.
```

The demo removes its temporary containers and volumes on exit. [Keep the service and data](docs/quickstart.md#docker-compose)

</details>

## From one file to a changing collection

**How do I handle scans and tables?** Start with Xberg for text extraction. Add [OCR and layout parsing](integrations/parsers/README.md) for image-only slides, tables across pages or multi-column PDFs. [Exclude repeated headers by location](docs/development/p2-acceptance.md) while keeping identical words in the body.

**How do I keep the paragraph around a match?** [Parent-child chunking](examples/consumer/RagConsumer.java) matches short passages and links them to larger sections. Structural, recursive and semantic splitters are also available. Use BM25 for identifiers, add vectors for natural language and [combine the rankings with RRF](docs/development/rag.md) before optional reranking.

**What happens while a manual is being updated?** The [job pipeline](docs/jdbc-jobs.md) snapshots the input and flags missing pages, truncation and OCR failures. Readers continue searching the active revision until the next one passes its checks and is published.

## How fast is search over 100,000 chunks?

For 30 queries over synthetic vectors, [Lucene HNSW](integrations/lucene/README.md) cut **P95 latency from 136.72 ms to 16.18 ms**. The top ten results shared 297 of 300 candidates with exact search.

[![Exact and Lucene search latency and top-ten overlap](docs/assets/benchmark-latency.svg)](docs/benchmarks.md)

We also checked real GDPval-CN files. All 118 slides in four presentations mapped to chunks. Of 12 Word documents, nine reached review, two were rejected and one failed the page coverage check.

[Compare five retrieval strategies](docs/benchmarks.md#retrieval-quality) · [Replay 100,000 texts](docs/development/document-benchmark.md) · [All results and limitations](docs/benchmarks.md)

## Integrations

| Use case | Components and examples |
| --- | --- |
| Applications | [Java SDK](examples/consumer/Consumer.java) · [Java 17+ HTTP client](sdk/java/README.md) · [OpenAPI](docindex-task-sdk/src/main/resources/http/openapi.json) · [Python](sdk/python/jdocindex.py) · [Go](sdk/go/client.go) |
| Models and vector stores | [Local character vectors, Ollama, OpenAI-compatible embeddings and HTTP reranking](docs/development/rag.md) · [Qdrant, Milvus and Elasticsearch adapters](docindex-rag-adapters) |
| AI frameworks | [LangChain4j and Spring AI](integrations/ai-retrievers) · [Spring Boot Starter](integrations/spring-boot-starter/README.md) · [Dify external knowledge](integrations/dify) |
| Operations | [H2 and PostgreSQL job stores and migration](docs/jdbc-jobs.md) · [Authorization](docs/shared-authorization.md) · [Metrics and traces](integrations/observability/README.md) · [Offline deployment](docs/development/offline-kit.md) |

`0.1.0-SNAPSHOT` is a development build. APIs and storage formats may change. [Changelog](CHANGELOG.md) · [Known issues](docs/ISSUES.md) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md)

JDocIndex is [MIT licensed](LICENSE). [Dependencies](distribution/licenses.tsv) and models retain their own licenses.
