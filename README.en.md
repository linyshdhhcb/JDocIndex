# JDocIndex

[中文](README.md) · **English**　|　[Quickstart](docs/quickstart.md) · [Architecture](docs/architecture.md) · [Guide (中文)](docs/guide.md) · [Changelog](CHANGELOG.md)

**Document indexing and retrieval for Java 25.** Turn PDF, Word and Excel files into searchable passages with source references. Embed JDocIndex in a Java application or use the CLI or HTTP API. The core runs without Spring.

- **Process locally.** Extract text with Xberg, clean it and export Markdown and JSONL without a database or model server.
- **Trace each result.** Manage jobs, review and publication with H2 or PostgreSQL. Return page numbers or cell ranges when the source evidence supports them.
- **Compose retrieval.** Combine BM25, vector search, reciprocal rank fusion and reranking with your own models and storage.

## Run a search

Use Python 3.9+ and Docker Compose v2 with `--wait` and x86-64 Linux containers. The first run requires internet access.

```bash
git clone https://github.com/linyshdhhcb/JDocIndex.git
cd JDocIndex
python scripts/demo.py
```

The demo submits a pump manual excerpt, checks the quality report and approves publication. Searching for `pressure` returns the source key `pump` and the original measurement.

```text
[4/4] PUBLISHED. Search: pressure -> pump -> Pump pressure is 001.50 bar.
```

The demo removes its temporary data on exit. [Keep your data](docs/quickstart.md#docker-compose) · [Run Java without Docker](docs/quickstart.md#java-25)

## Explore

| Goal | Documentation and examples |
| --- | --- |
| Integrate an application | [Java SDK](examples/consumer/Consumer.java) · [OpenAPI](docindex-task-sdk/src/main/resources/http/openapi.json) · [Python](sdk/python/jdocindex.py) · [Go](sdk/go/client.go) |
| Tune retrieval | [RAG and adapters](docs/development/rag.md) · [Lucene](integrations/lucene/README.md) · [Evaluation](docs/rag-evaluation.md) |
| Operate a deployment | [Backends and migration](docs/jdbc-jobs.md) · [Authorization](docs/shared-authorization.md) · [Offline deployment](docs/development/offline-kit.md) |

`0.1.0-SNAPSHOT` is a development build. APIs and storage formats may change. [Known issues](docs/ISSUES.md) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md)

JDocIndex is [MIT licensed](LICENSE). [Dependencies](distribution/licenses.tsv) and models retain their own licenses.
