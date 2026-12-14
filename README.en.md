# JDocIndex

[中文](README.md) · **English**　｜　[Quickstart](docs/quickstart.md) · [Architecture](docs/architecture.md) · [Benchmarks](docs/benchmarks.md) · [Guide (中文)](docs/guide.md)

**Document indexing and retrieval for Java.** Build a searchable knowledge base from PDFs, Word documents, spreadsheets and slide decks. Results preserve the original wording and numbers, with page, slide or cell references when the evidence supports them.

Use the **Java SDK, CLI or HTTP API**. The core runs on JDK 25 without Spring. Extraction, cleaning and chunking work without a database or model server.

## From source files to search results

| Problem | How JDocIndex handles it |
| --- | --- |
| Scanned pages, complex layouts and tables spanning pages | Extract text with Xberg. Enable [OCR, layout and table processing](integrations/parsers/README.md) as needed. Export Markdown, JSONL and a quality report. |
| A matching sentence lacks context | Split by structure, length, meaning or custom rules. [Parent-child chunking](examples/consumer/RagConsumer.java) matches small passages while retaining their wider context. |
| Missing pages or conflicting revisions | The [job pipeline](docs/jdbc-jobs.md) snapshots input and flags missing pages, truncation and OCR failures. Review a revision before publication. Search sees only the active version. |
| Queries mix exact identifiers and natural language | Combine BM25 and vector candidates with [reciprocal rank fusion and optional reranking](docs/development/rag.md). Enable [incremental Lucene HNSW indexing](integrations/lucene/README.md) for larger job collections. |

## Run a search

Use Python 3.9+ and Docker Compose v2 with `--wait` and x86-64 Linux containers. The first run downloads images, dependencies and a model. No host JDK is required.

```bash
git clone https://github.com/linyshdhhcb/JDocIndex.git
cd JDocIndex
python scripts/demo.py
```

The demo submits a pump manual excerpt, checks the quality report and approves publication. Search for `pressure` to see the source key `pump` and the original measurement, including leading zeros, decimal places and units.

```text
[4/4] PUBLISHED. Search: pressure -> pump -> Pump pressure is 001.50 bar.
```

The demo removes its temporary data on exit. [Keep the service and data](docs/quickstart.md#docker-compose) · [Run Java without Docker](docs/quickstart.md#java-25)

## Benchmarks

For 30 queries over 100,000 synthetic chunks, **P95 latency fell from 136.72 ms to 16.18 ms** with Lucene. Its top ten results shared 297 of 300 candidates with exact search. This measures agreement between search methods.

[![Task search latency. P50 fell from 105.01 to 11.47 ms and P95 from 136.72 to 16.18 ms.](docs/assets/benchmark-latency.svg)](docs/benchmarks.md)

- **Real files** · All 118 slides across four GDPval-CN presentations mapped to chunks. Across six PDFs, 283 chunks and 277 source references stayed intact when no exclusion rules matched.
- **Chinese retrieval** · BM25 retrieved the expected evidence for 11 of 14 questions. A bilingual glossary tuned on those questions raised that to 14 of 14. [Compare five configurations](docs/benchmarks.md#retrieval-quality).
- **Recovery** · After an abrupt JVM exit, H2 recovered all 50,000 synchronously committed synthetic texts. Idempotent replay and further ingestion brought the total to 100,000 texts and 299,990 chunks. [Ingestion report](docs/development/document-benchmark.md).

## Integrations

| Use case | Components and examples |
| --- | --- |
| Applications | [Java SDK](examples/consumer/Consumer.java) · [Java 17+ HTTP client](sdk/java/README.md) · [OpenAPI](docindex-task-sdk/src/main/resources/http/openapi.json) · [Python](sdk/python/jdocindex.py) · [Go](sdk/go/client.go) |
| Models and vector stores | [Local character vectors, Ollama, OpenAI-compatible embeddings and HTTP reranking](docs/development/rag.md) · [Qdrant, Milvus and Elasticsearch adapters](docindex-rag-adapters) |
| AI frameworks | [LangChain4j and Spring AI](integrations/ai-retrievers) · [Spring Boot Starter](integrations/spring-boot-starter/README.md) · [Dify external knowledge](integrations/dify) |
| Operations | [H2 and PostgreSQL job stores and migration](docs/jdbc-jobs.md) · [Authorization](docs/shared-authorization.md) · [Metrics and traces](integrations/observability/README.md) · [Offline deployment](docs/development/offline-kit.md) |

`0.1.0-SNAPSHOT` is a development build. APIs and storage formats may change. [Changelog](CHANGELOG.md) · [Known issues](docs/ISSUES.md) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md)

JDocIndex is [MIT licensed](LICENSE). [Dependencies](distribution/licenses.tsv) and models retain their own licenses.
