# 架构 · Architecture

[中文首页](../README.md) · [English](../README.en.md) · [Quickstart](quickstart.md)

## 文档任务 · Document jobs

```mermaid
flowchart TB
    A["Java SDK · CLI · HTTP"] --> B["DocumentIndexer"]
    B --> C["输入快照 / Input snapshot"]
    C --> D[("任务库 / Task store")]
    D --> E["Worker"]
    E --> F["Xberg → Clean → Chunk"]
    F --> G["正文与质量报告 / Artifacts"]
    G --> H{"复核 / Review"}
    H -->|Approved| I["向量化 / Embed"]
    H -->|Rejected| J["停止发布 / Stop"]
    I --> K["发布版本 / Publish generation"]
    K --> D
    B --> L["授权检索 / Authorized search"]
    L --> M["当前版本 / Active generation"]
    M --> D
    M -.-> N["可选加速 / Lucene HNSW"]
```

**写入。** 提交端先保存输入快照，再持久化请求。`ACCEPTED` 只表示已受理。Worker 生成正文、分块和质量报告。默认人工复核，批准时必须匹配报告哈希。新版本通过发布检查后才对检索可见。提交端与 worker 需要访问同一产物目录。

**读取。** 任务库保存发布状态。H2 任务可选用 Lucene 加速，查询时按已发布版本增量刷新。权限判断和版本核对仍由任务链路执行。参见[检索回退条件](../integrations/lucene/README.md)与[集中授权](shared-authorization.md)。

**Write path.** Submission persists an input snapshot and queues a job. The worker produces text, chunks and a quality report. The default manual review checks the report hash. Search sees the new generation only after publication. Both processes need access to the same artifact directory.

**Read path.** The task store is authoritative for published versions. H2 jobs can use a Lucene index refreshed on query. The task layer still checks permissions and versions.

## 模块边界 · Module boundaries

| Layer | Entry point | Responsibility · 职责 |
| --- | --- | --- |
| Processing | [API](../modules/docindex-api) · [Core](../modules/docindex-core) · [Xberg](../parsers/docindex-parser-xberg) | Parse, clean and chunk without a task database · 独立处理文档 |
| Tasks | [Task API](../modules/docindex-task-api) · [SDK](../modules/docindex-task-sdk) | TaskStore contracts and embedded Java SDK · 任务契约与嵌入式 SDK |
| Applications | [CLI](../apps/docindex-cli) · [HTTP](../apps/docindex-server) · [Worker](../apps/docindex-worker) · [Clients](../clients) | Service processes and HTTP clients · 服务进程与客户端 |
| Persistence | [JDBC](../modules/docindex-task-jdbc) · [App](../apps/docindex-app) | H2 provider and optional PostgreSQL assembly · 存储实现与装配 |
| Retrieval | [RAG](../modules/docindex-rag) · [Adapters](../modules/docindex-rag-adapters) · [JDBC retrieval](../modules/docindex-rag-jdbc) | Chunking, embedding, retrieval and ranking · 召回与排序 |

## Source map

| 修改目标 · Change | 代码入口 · Start here |
| --- | --- |
| 通用文档契约与解析 · Document processing | [API](../modules/docindex-api) · [Core](../modules/docindex-core) · [Parsers](../parsers) |
| 添加向量适配器 · New vector driver | [VectorStore](../modules/docindex-rag/src/main/java/dev/docindex/rag/VectorStore.java) · [Qdrant](../storage/docindex-vector-qdrant) · [Service tests](../scripts/check/check-vector-services.py) |
| 添加任务后端 · New task backend | [TaskBackend](../modules/docindex-task-jdbc/src/main/java/dev/docindex/app/jdbc/TaskBackend.java) · [PostgreSQL](../apps/docindex-app/src/main/java/dev/docindex/app/pg) |
| 嵌入与重排 · Model providers | [EmbeddingModel](../modules/docindex-rag/src/main/java/dev/docindex/rag/EmbeddingModel.java) · [Implementations](../providers) |
| 调整分块与检索 · Chunking and search | [Splitters](../modules/docindex-rag/src/main/java/dev/docindex/rag/Splitters.java) · [Retrieval](../modules/docindex-rag/src/main/java/dev/docindex/rag/Retrieval.java) · [Lucene](../integrations/lucene) |
| HTTP 接口 · HTTP contract | [OpenAPI](../apps/docindex-server/src/main/resources/http/openapi.json) · [Server tests](../apps/docindex-app/src/test/java/dev/docindex/app/HttpDocumentationTest.java) · [Clients](../clients) |
| 部署和发布 · Deployment and packaging | [Docker](../docker) · [Distribution](../distribution) · [Release tools](../scripts/release) |

在根目录运行 `./mvnw -pl storage/docindex-vector-qdrant -am package` 可单独构建 Qdrant 及其上游项目。开发可选组件时启用对应 profile。新增模块需登记在根 POM，发布组件同时更新 BOM。向量驱动和应用进程不应成为嵌入式 SDK 的运行依赖。

Build a component and its prerequisites with `./mvnw -pl apps/docindex-server -am package`. Register modules in the root POM and manage published artifacts in the BOM. Run `python scripts/check/check-layout.py` to check dependency boundaries and source links. See the [migration table](development/repository-restructure.md) for new import paths.

## 组合检索 · Composable retrieval

```mermaid
flowchart LR
    Q["Query"] --> B["BM25"]
    Q --> E["Embed"]
    E --> V["Vector search"]
    B --> F["RRF"]
    V --> F
    F --> R["Optional reranker"]
    R --> H["Ranked hits"]
    F --> H
```

这是可选的混合检索组合。Qdrant、Milvus、Elasticsearch 负责向量检索。任务状态、复核与发布仍需要任务存储。只需分块或召回时可单独使用 [RAG 模块](development/rag.md)。

This diagram shows one possible hybrid pipeline. A vector adapter such as Qdrant, Milvus or Elasticsearch supplies candidates. Transactional jobs use [H2 or PostgreSQL](jdbc-jobs.md) for workflow state. Applications can also use retrieval components independently.
