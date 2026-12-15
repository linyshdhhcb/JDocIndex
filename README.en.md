# ![JDocIndex · Document indexing and retrieval for Java](docs/assets/jdocindex.svg)

<div align="center">

[中文](README.md) · **English** · [Quickstart](#quickstart) · [Deployment](docs/deployment.en.md) · [Modules](#modules) · [Benchmarks](#benchmarks) · [Documentation](docs/README.en.md)

</div>

**JDocIndex turns PDFs, Word documents, spreadsheets and slides into searchable passages linked to their sources.** Embed it in a Java application or run it as a standalone HTTP service.

A product manual might change only a few times a year, but people look things up in it every day. When a new edition arrives, we want time to check for missing pages and incomplete tables before publishing it. Readers can keep using the previous edition while we do that.

That’s why we built JDocIndex. By separating **offline indexing** from the rest of a RAG application, we can update and review documents independently. The same indexing process works even if we switch to a different framework for answering questions.

[![JDocIndex parses and splits a pump manual, then publishes a new index after review and embedding. A search for pump pressure finds 001.50 bar on page 12.](docs/assets/workflow-en.gif)](docs/architecture.md)

[Static RAG diagram](docs/assets/rag-en.svg) · [Architecture](docs/architecture.md)

## Quickstart

| What do you want to do? | Start here |
| --- | --- |
| Try a document | [Download an archive and extract text](docs/quickstart.en.md#java-25) with JDK 25 |
| See search results | [Run the Docker demo](docs/quickstart.en.md#docker-compose) to ingest, review, publish and search |
| Serve other applications | [Start an HTTP service](docs/deployment.en.md) with H2 on one machine or connect PostgreSQL |
| Integrate with an application | [Java SDK and Spring Boot](integrations/spring-boot-starter/README.md) · [HTTP clients](docs/README.en.md#http-clients) |

After extracting the archive, run the command for your platform from the directory containing `bin`.

```powershell
# Windows
.\bin\docindex.cmd process examples/consumer/example.txt --out output
```

```bash
# Linux
./bin/docindex process examples/consumer/example.txt --out output
```

Open the directory printed by the command. Look for `001.50 bar` in `document.md` or import the passages from `chunks.jsonl` into your own index. Check `quality-report.json` before publication.

[0.1.1 downloads](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.1) · [Maven Central](https://central.sonatype.com/artifact/io.github.linyshdhhcb/jdocindex-spring-boot-starter/0.1.1) · [Runnable Spring Boot example](examples/spring-boot)

## Modules

Use the modules you need. For example, if you already have a vector store, you can use JDocIndex to parse and split documents, then import the passages into your own system.

| Module | What it does |
| --- | --- |
| [Parsing](integrations/parsers/README.md) | Uses Xberg by default. Options include OCR for scans, [selective OCR for mixed PDFs](docs/guide.md#混合-pdf-与扫描件), tables that span pages and charts in slides. |
| [Cleaning and export](docs/quickstart.en.md#java-25) | Removes headers, footers and watermarks you’ve confirmed. Exports the text, chunks and a quality report. |
| [Chunking and source references](examples/consumer/RagConsumer.java) | Splits text by structure or meaning, with recursive, parent-child and custom strategies. Source locations let you read the surrounding text. |
| [Index management](docs/jdbc-jobs.md) | Tracks jobs and versions in H2 or PostgreSQL. Supports incremental updates, retries, review and publication. |
| [Hybrid search](docs/development/rag.md) | Uses BM25 for terms such as model numbers and vector search for passages with similar meanings. Combines and reranks results from multiple retrievers. |
| [Search acceleration](integrations/lucene/README.md) | Optionally uses Lucene HNSW for faster vector search. The index updates incrementally as new document versions go live. |
| [Access control and monitoring](docs/shared-authorization.md) | Controls access by document source and shares rate limits across instances. Supports [Prometheus metrics and distributed tracing](integrations/observability/README.md). |

Generate embeddings with [Ollama or an OpenAI-compatible API](docs/development/rag.md) and connect pgvector, Qdrant, Milvus or Elasticsearch. Query from [LangChain4j, Spring AI](docs/development/rag.md#42-应用接入--application-integration) or [Dify](docs/development/rag.md#42-应用接入--application-integration).

## Benchmarks

We ran 30 queries over 100,000 chunks with 64-dimensional synthetic vectors on Windows x64 with JDK 25 and H2. Lucene HNSW reduced P95 search latency from **136.72 ms to 16.18 ms**.

[![Search latency and top-ten overlap for exact search and Lucene HNSW](docs/assets/benchmark-latency.svg)](docs/benchmarks.md)

Each method returned ten results per query. Comparing the two sets for each query, 297 of the 300 results overlapped.

[Full report](docs/benchmarks.md) · [Retrieval quality](docs/benchmarks.md#retrieval-quality) · [Indexing and recovering 100,000 documents](docs/development/document-benchmark.md)

## Project status and license

[Version 0.1.1](CHANGELOG.md) fixes an intermittent failure on the first run of the RAG example on Windows. It is available on Maven Central and GitHub Releases.

APIs and storage formats may change. The project uses the [MIT license](LICENSE). [Third-party dependencies](distribution/licenses.tsv) and models retain their own licenses.

[Architecture and source map](docs/architecture.md) · [Roadmap](ROADMAP.md) · [Changelog](CHANGELOG.md) · [Known issues](docs/ISSUES.md) · [Contributing](CONTRIBUTING.md) · [Report a security issue](SECURITY.md)
