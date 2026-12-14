# ![JDocIndex · Document indexing and retrieval for Java](docs/assets/jdocindex.svg)

<div align="center">

[中文](README.md) · **English** · [Modules](#modules) · [Quickstart](#quickstart) · [Benchmarks](#benchmarks) · [Documentation](docs/README.md)

</div>

**JDocIndex is a Java library for indexing documents.** It turns PDFs, Word documents, Excel spreadsheets and PowerPoint presentations into searchable passages. Each passage links back to its location in the original document.

A product manual might change only a few times a year, but people look things up in it every day. When a new edition arrives, we want time to check for missing pages and incomplete tables before publishing it. Readers can keep using the previous edition while we do that.

That’s why we built JDocIndex. By separating **offline indexing** from the rest of a RAG application, we can update and review documents independently. The same indexing process works even if we switch to a different framework for answering questions.

[![JDocIndex parses, splits and indexes documents offline. At query time, the application retrieves passages from the published index and passes them to a model.](docs/assets/rag-en.svg)](docs/architecture.md)

## Modules

Use the modules you need. For example, if you already have a vector store, you can use JDocIndex to parse and split documents, then import the passages into your own system.

| Module | What it does |
| --- | --- |
| [Parsing](integrations/parsers/README.md) | Uses Xberg by default. Options include OCR for scans, [selective OCR for mixed PDFs](docs/guide.md), tables that span pages and charts in slides. |
| [Cleaning and export](docs/development/p2-acceptance.md) | Removes headers, footers and watermarks you’ve confirmed. Exports the text, chunks and a quality report. |
| [Chunking and source references](examples/consumer/RagConsumer.java) | Splits text by structure or meaning, with recursive, parent-child and custom strategies. Source locations let you read the surrounding text. |
| [Index management](docs/jdbc-jobs.md) | Tracks jobs and versions in H2 or PostgreSQL. Supports incremental updates, retries, review and publication. |
| [Hybrid search](docs/development/rag.md) | Uses BM25 for terms such as model numbers and vector search for passages with similar meanings. Combines and reranks results from multiple retrievers. |
| [Search acceleration](integrations/lucene/README.md) | Optionally uses Lucene HNSW for faster vector search. The index updates incrementally as new document versions go live. |
| [Access control and monitoring](docs/shared-authorization.md) | Controls access by document source and shares rate limits across instances. Supports [Prometheus metrics and distributed tracing](integrations/observability/README.md). |

## Quickstart

### Maven and Spring Boot

For **Spring Boot 3.5 and JDK 25**, add the starter directly to your application. The preview is hosted on GitHub and is not yet on Maven Central. Merge the repository and dependency below into your `pom.xml`.

```xml
<repositories>
    <repository>
        <id>jdocindex-preview</id>
        <url>https://raw.githubusercontent.com/linyshdhhcb/JDocIndex/maven-repo</url>
        <releases><checksumPolicy>fail</checksumPolicy></releases>
        <snapshots><enabled>false</enabled></snapshots>
    </repository>
</repositories>
<dependencies>
    <dependency>
        <groupId>io.github.linyshdhhcb</groupId>
        <artifactId>jdocindex-spring-boot-starter</artifactId>
        <version>0.1.0-preview.2</version>
    </dependency>
</dependencies>
```

Enable embedded mode in `application.properties`. Inject `JDocIndex.DocumentProcessor` to parse files and use `LocalIndex` to index the text after review.

```properties
jdocindex.enabled=true
jdocindex.mode=embedded
jdocindex.directory=./data/index
```

Already running a JDocIndex server? Switch to [HTTP mode](integrations/spring-boot-starter/README.md) and inject `DocIndexClient`. On JDK 17 or 21, change the artifact ID to `jdocindex-http-spring-boot-starter` and configure the endpoint and token.

[Runnable Spring Boot example](examples/spring-boot) · [Plain Java SDK and HTTP client](integrations/spring-boot-starter/README.md#java)

### Run a prebuilt archive

This example processes a document locally with JDK 25. No database or model server is required. [Download a preview build](https://github.com/linyshdhhcb/JDocIndex/releases) for your platform or [build from source](docs/quickstart.md#java-25). Unzip the archive and run this command from the extracted directory.

On Linux, first run `export LD_LIBRARY_PATH="$PWD/onnx${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"` so Java can load the bundled ONNX Runtime.

```sh
java -cp "lib/*" examples/consumer/Consumer.java examples/consumer/example.txt output
```

Open the output directory printed in your terminal and check these three files.

- `document.md` contains the extracted text. The sample measurement `001.50 bar` retains its leading zeros, decimal places and unit.
- `chunks.jsonl` contains one passage and its source references per line, ready to import into your own index.
- `quality-report.json` records the results of the checks for review before publication.

Replace `examples/consumer/example.txt` with the path to your own document. To try the full workflow from ingestion and review through search, run the [Docker demo](docs/quickstart.md#docker-compose).

### Integrating with an existing application

- **Standalone deployments** can manage documents through the [CLI](apps/docindex-cli) or [HTTP API](apps/docindex-server/src/main/resources/http/openapi.json). Existing applications can connect through [LangChain4j, Spring AI](integrations/ai-retrievers) or [Dify](integrations/dify).
- **Vector search** can use [Ollama or an OpenAI-compatible embeddings API](docs/development/rag.md) to generate vectors and store them in [pgvector, Qdrant, Milvus or Elasticsearch](storage).

## Benchmarks

We ran 30 queries over 100,000 chunks with 64-dimensional synthetic vectors on Windows x64 with JDK 25 and H2. Lucene HNSW reduced P95 search latency from **136.72 ms to 16.18 ms**.

[![Search latency and top-ten overlap for exact search and Lucene HNSW](docs/assets/benchmark-latency.svg)](docs/benchmarks.md)

Each method returned ten results per query. Comparing the two sets for each query, 297 of the 300 results overlapped.

[Full report](docs/benchmarks.md) · [Retrieval quality](docs/benchmarks.md#retrieval-quality) · [Indexing and recovering 100,000 documents](docs/development/document-benchmark.md)

## Project status and license

The current development version is `0.1.0-SNAPSHOT`. APIs and storage formats may change. The project uses the [MIT license](LICENSE). [Third-party dependencies](distribution/licenses.tsv) and models retain their own licenses.

[Architecture and source map](docs/architecture.md) · [Roadmap](ROADMAP.md) · [Changelog](CHANGELOG.md) · [Known issues](docs/ISSUES.md) · [Contributing](CONTRIBUTING.md) · [Report a security issue](SECURITY.md)
