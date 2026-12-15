# JDocIndex documentation

[Project home](../README.en.md) · [中文](README.md) · [Download 0.1.1](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.1) · [Changelog](../CHANGELOG.md)

**New to JDocIndex?** Start by [processing one document](quickstart.en.md#java-25). If you already have a server, jump to [HTTP clients](#http-clients).

## Choose how to run JDocIndex

| Goal | What you need | Next step |
| --- | --- | --- |
| Extract Markdown and chunks | CLI and JDK 25, no database or model | [Run the archive](quickstart.en.md#java-25) |
| Try ingestion through retrieval | Disposable Docker environment | [Run the search demo](quickstart.en.md#docker-compose) |
| Share a persistent index across applications | HTTP service and storage | [H2](deployment.en.md#h2) · [Compose](deployment.en.md#docker-compose) · [PostgreSQL](deployment.en.md#postgresql) |
| Process files inside Java | JDK 25 and the SDK or Spring Boot Starter | [Choose a Maven dependency](../integrations/spring-boot-starter/README.md) · [Examples](../examples/README.md) |

## HTTP clients

[OpenAPI](../apps/docindex-server/src/main/resources/http/openapi.json) · [Java 17+](../clients/java/README.md) · [Spring Boot 3.5](../integrations/spring-boot-starter/README.md#远程服务--http) · [Python](../clients/python/jdocindex.py) · [Go](../clients/go/client.go)

A successful submission saves a job. By default, someone must review the document before publication makes it searchable. Follow the [submission, review and search example](deployment.en.md#2-submit-a-document) before connecting your application.

## Process and retrieve documents

Some detailed references are in Chinese. The examples link directly to runnable code where available.

| Task | Reference |
| --- | --- |
| Run one processing stage | [Parsing, cleaning and chunking](guide.md#只提取-markdown或单独清洗分块) · [Java example](../examples/consumer/Stages.java) |
| Investigate missing pages or spreadsheet references | [Selective OCR](guide.md#混合-pdf-与扫描件) · [Headers and cell addresses](guide.md#多行表头) · [Alternative parsers](../integrations/parsers/README.md) |
| Update a document without interrupting searches | [Review and publication](guide.md#提交复核与发布) · [Versions, backups and migration](jdbc-jobs.md) |
| Choose a model, vector store or ranking strategy | [Retrieval options](guide.md#选择检索方式) · [RAG SDK](development/rag.md) · [Lucene acceleration](../integrations/lucene/README.md) |
| Connect an existing application | [LangChain4j / Spring AI](development/rag.md#42-应用接入--application-integration) · [Dify](development/rag.md#42-应用接入--application-integration) |

## Deployment and operations

- **Install and upgrade** · [Standalone deployment](deployment.en.md) · [Offline environments](development/offline-kit.md) · [Compatibility](compatibility.md)
- **Permissions and capacity** · [Shared authorization](shared-authorization.md) · [Concurrency and memory](guide.md#并发与资源限制) · [Input limits](guide.md#输入大小与解析预算)
- **Troubleshooting** · [Startup checks](deployment.en.md#troubleshooting) · [HTTP errors and recovery](operations.en.md) · [Metrics and traces](../integrations/observability/README.md)

## Explore and contribute

[Architecture and source map](architecture.md) · [Benchmarks](benchmarks.md) · [Retrieval quality](rag-evaluation.md) · [Known issues](ISSUES.md) · [Contributing](../CONTRIBUTING.md) · [Development and verification](development/README.md)
