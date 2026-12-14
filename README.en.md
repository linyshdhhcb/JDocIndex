# ![JDocIndex · Document retrieval for Java. Search pressure to find the original sentence in pump.txt.](docs/assets/jdocindex.svg)

<div align="center">

[中文](README.md) · **English** · [Quickstart](docs/quickstart.md) · [Modules](#modules) · [Benchmarks](docs/benchmarks.md) · [Docs](docs/README.md)

</div>

**JDocIndex is a Java library for indexing documents.** It handles PDFs, Word files, spreadsheets and slide decks through the Java SDK, CLI or HTTP API.

## Why build a separate tool for offline indexing in RAG?

You ask for the pump pressure. The model says the manual never mentions it. You open the manual and see `001.50 bar` right there on the page. Did search miss the passage, or did the parser miss the page?

That question led us to build JDocIndex as a standalone tool for **offline indexing**. Before you publish, you can see which pages came through, check the chunk boundaries and trace each passage back to the original.

[![RAG workflow. JDocIndex parses, cleans, splits and indexes documents offline. At query time, the application retrieves passages from the published index and passes them to a model.](docs/assets/rag-en.svg)](docs/architecture.md)

When the manual changes, you can review the new edition while readers keep searching the current one. Already have a vector store and a chat app? Just export the chunks and their source references.

## Try your own document

Pick a PDF and turn it into Markdown locally with JDK 25. You don’t need Spring, a database or a model server.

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
python scripts/quickstart/demo.py
```

The demo submits the sample, checks the report, approves publication and runs a search. Look for this final line.

```text
[4/4] PUBLISHED. Search: pressure -> pump -> Pump pressure is 001.50 bar.
```

The demo removes its temporary containers and volumes on exit. [Keep the service and data](docs/quickstart.md#docker-compose)

</details>

## Modules

Already have a vector store? Use extraction and chunking on their own. Already have text? Start with `docindex-rag`. Add a job store when you need revision tracking and review.

| Module | What it does |
| --- | --- |
| [Parsing](integrations/parsers/README.md) | Start with Xberg. Add selective OCR for mixed PDFs, OCR for scans, cross-page tables, PDF column ordering or PPTX chart extraction. |
| [Cleaning and export](docs/development/p2-acceptance.md) | Exclude reviewed headers, footers, watermarks and contents by location. Export Markdown, JSONL and a quality report. |
| [Chunking and provenance](examples/consumer/RagConsumer.java) | Choose structural, recursive, semantic, parent-child or custom splits. Keep source spans and look up the parent of a matching passage. |
| [Hybrid retrieval](docs/development/rag.md) | Match identifiers with BM25, retrieve related wording with vectors, fuse ranked lists with weighted RRF and optionally rerank. Plug in your own stores and models. |
| [Search acceleration](integrations/lucene/README.md) | Optionally maintain a Lucene HNSW index as revisions go live. Exact search remains available. |
| [Jobs and publication](docs/jdbc-jobs.md) | Manage snapshots, incremental scans, retries, review and publication with H2 or PostgreSQL. Readers see the active revision until its replacement goes live. |
| [Access and operations](docs/shared-authorization.md) | Manage credentials and source permissions centrally. Back up and restore data, and collect [Prometheus metrics and traces](integrations/observability/README.md). |

<details>
<summary><strong>Developer index · 13 default Maven modules and 3 optional modules</strong></summary>

[Architecture](docs/architecture.md) · [Maven example](examples/maven-host/pom.xml)

| Source modules | Responsibility and build options |
| --- | --- |
| [`docindex-api`](modules/docindex-api) · [`docindex-core`](modules/docindex-core) · [`docindex-parser-xberg`](parsers/docindex-parser-xberg) | Document contracts, cleaning and Xberg parsing |
| [`docindex-rag`](modules/docindex-rag) | Standalone splitting, retrieval and storage SPI with no third-party runtime dependencies |
| [`docindex-rag-jdbc`](modules/docindex-rag-jdbc) | [Incremental chunk storage](docs/development/rag.md), access control and [shared SDK, CLI and HTTP quotas](docs/shared-authorization.md) |
| [Model providers](providers) · [`docindex-rag-adapters`](modules/docindex-rag-adapters) | Embeddings, HTTP reranking and standalone catalog |
| [Vector adapters](storage) | Qdrant · Milvus · Elasticsearch · pgvector |
| [`docindex-task-api`](modules/docindex-task-api) · [`docindex-task-jdbc`](modules/docindex-task-jdbc) | Job contracts, JDBC pipeline and H2 backend |
| [`docindex-task-sdk`](modules/docindex-task-sdk) | Embedded Java SDK |
| [CLI](apps/docindex-cli) · [HTTP](apps/docindex-server) · [Worker](apps/docindex-worker) | Command line, HTTP service and worker lifecycle |
| [`docindex-store-postgres`](storage/docindex-store-postgres) · [`docindex-job-dbscheduler`](apps/docindex-job-dbscheduler) · [`docindex-app`](apps/docindex-app) | PostgreSQL store, persistent scheduling and application wiring |
| [`docindex-bom`](modules/docindex-bom) | Maven dependency version management |
| [`docindex-parser-office`](parsers/docindex-parser-office) | Excel cell evidence and formula cache checks · `-Poffice` |
| [`docindex-pdf-evidence`](parsers/docindex-pdf-evidence) | PDF blank pages, columns and highlight coordinates · `-Ppdf-evidence` |
| [`docindex-lucene`](integrations/lucene) | Incremental HNSW indexing · `-Plucene` |

</details>

## How fast is search over 100,000 chunks?

For 30 queries over synthetic vectors, [Lucene HNSW](integrations/lucene/README.md) cut **P95 latency from 136.72 ms to 16.18 ms**. The top ten results shared 297 of 300 candidates with exact search.

[![Exact and Lucene search latency and top-ten overlap](docs/assets/benchmark-latency.svg)](docs/benchmarks.md)

We also checked real GDPval-CN files. All 118 slides in four presentations mapped to chunks. Of 12 Word documents, nine reached review, two were rejected and one failed the page coverage check.

[Compare five retrieval strategies](docs/benchmarks.md#retrieval-quality) · [Replay 100,000 texts](docs/development/document-benchmark.md) · [All results and limitations](docs/benchmarks.md)

## Integrations

| Use case | Components and examples |
| --- | --- |
| Applications | [Java SDK](examples/consumer/Consumer.java) · [Java 17+ HTTP client](clients/java/README.md) · [OpenAPI](apps/docindex-server/src/main/resources/http/openapi.json) · [Python](clients/python/jdocindex.py) · [Go](clients/go/client.go) |
| Models and vector stores | [Local character vectors, Ollama, OpenAI-compatible embeddings and HTTP reranking](docs/development/rag.md) · [Qdrant, Milvus and Elasticsearch adapters](modules/docindex-rag-adapters) |
| AI frameworks | [LangChain4j and Spring AI](integrations/ai-retrievers) · [Spring Boot Starter](integrations/spring-boot-starter/README.md) · [Dify external knowledge](integrations/dify) |
| Operations | [H2 and PostgreSQL job stores and migration](docs/jdbc-jobs.md) · [Authorization](docs/shared-authorization.md) · [Metrics and traces](integrations/observability/README.md) · [Offline deployment](docs/development/offline-kit.md) |

`0.1.0-SNAPSHOT` is a development build. APIs and storage formats may change. [Changelog](CHANGELOG.md) · [Known issues](docs/ISSUES.md) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md)

JDocIndex is [MIT licensed](LICENSE). [Dependencies](distribution/licenses.tsv) and models retain their own licenses.

[Roadmap](ROADMAP.md) · [Compatibility](docs/compatibility.md) · [Operations (中文)](docs/operations.md) · [Verification status](docs/acceptance.md) · [Deployment and recovery](docs/operations.en.md)
