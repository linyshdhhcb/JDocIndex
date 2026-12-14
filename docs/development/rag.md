# RAG SDK

## 38–39 模型 / Models

JDK 25，使用项目 BOM 的 dev.docindex:docindex-rag。内核无运行依赖。按需加入 docindex-rag-adapters（Jackson）或 docindex-embedding-ollama。版本与仓库一致。向量存储、HTTP 传输与模型实现已拆分。请按[模块和导入路径](repository-restructure.md)添加实现依赖与 import。以下示例使用 java.util、java.net、java.net.http、java.time、dev.docindex.rag 及 dev.docindex.rag.adapters。JDBC 检索、临时令牌与共享授权使用 docindex-rag-jdbc 的 dev.docindex.rag.jdbc 包。

Use the BOM with dev.docindex:docindex-rag on JDK 25. Add the Jackson adapters or native Ollama module only when needed. The host owns the HTTP client. Embeddings are ordered, finite, nonzero and dimension checked.

```java
var local = EmbeddingModel.characterNgrams(512);
var vectors = local.embed(List.of("索引", "retrieval"));
try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
    var endpoint = new JsonEndpoint(URI.create("http://127.0.0.1:11434/v1/"),
            http, System.getenv("MODEL_KEY"), Duration.ofSeconds(30), 2);
    var model = OpenAiModels.open(endpoint, "all-minilm:22m", "deployment-1", 384, 16);
    var batch = model.embed(List.of("索引", "retrieval"));
}
```

字符二元组是离线词面基线，不具备神经语义能力。自定义编码器用 `new EmbeddingModel(identity, dimensions, batch, encoder)`，encoder 接收一批文本并按原顺序返回 List<List<Float>>。原生 Ollama 使用 dev.docindex.embedding.ollama.OllamaModels.open(client, name, batch)。兼容端点必须固定模型版本，模型别名指向改变时轮换 revision 并重建索引。仅向可信端点发送获准文本。禁用重定向，非本机要求 HTTPS。请求和响应各限 16 MiB，429/502/503/504 最多重试两次，可能增加推理费用。

Character bigrams are lexical features. Provide a batch encoder for custom inference. Native Ollama checks the model digest. Pin compatible deployments and rotate the revision on changes. Send permitted text only to trusted endpoints. Use TLS outside loopback, disable redirects, and size batches below 16 MiB. Up to two retries on 429/502/503/504 can incur additional cost. ModelIT compares both APIs on a real local model, without calling a hosted provider.

## 40、43 分块 / Splitting and export

```java
var strategy = Splitters.parentChild(Splitters.structured(1800), Splitters.recursive(320));
var spans = ChunkStrategy.checked(strategy, markdown);
var semantic = Splitters.semantic(model, 512, 0.6);
ChunkExport.jsonLines("manual", markdown, semantic, writer);
```

CLI 的 parse、clean、chunk、process 分别执行解析、清洗、分块及整条离线链路。原有产物格式不变。SDK 也可以直接读 document.md 传给上述策略。结构策略识别围栏外的 ATX 标题。长度按 Unicode 码点，范围用 UTF-16 左闭右开，父范围可用于回填上下文。语义策略以相邻句余弦阈值和硬长度限制断开，需按语料校准。自定义策略返回递增 Span 列表，允许交叠，禁止漏正文。JSONL 的 rag-span/v1 只含来源、序号、范围和正文，需配套保存原文。

Use parse, clean, chunk or process for the original evidence files. Pass the exact Markdown to the standalone splitter. Budgets count code points. Child and parent offsets are half-open UTF-16 ranges. Semantic splitting uses adjacent sentence cosine and a hard cap. Calibrate the threshold on your corpus. A custom strategy returns ordered spans and must cover all nonblank text. Keep the original text beside rag-span/v1 JSONL for parent expansion. The caller flushes and closes the writer.

## 36 存储 / Storage

```java
var model = EmbeddingModel.characterNgrams(512);
VectorStore.Factory factory = MemoryVectors::new;
// For PostgreSQL use (name, dim) -> new PgVectors(dataSource, name, dim)
try (var index = RagIndex.open(directory, "tenant-a/manual/local-v1", model, factory)) {
    index.put("guide", 1, "# Search\n索引说明", Splitters.structured(500));
    var hits = index.nearest("索引", 5);
    index.delete("guide", 2);
}
```

每个独占目录只绑定一个租户、集合、后端部署和模型。使用受信任、支持原子改名及文件锁的本地盘。保存原文，限制目录权限。每次更新传入递增正版本号，同版本内容与分块相同则返回 false，删除保留墓碑。同步写入时先持久化待办，再分批投影、删除旧 ID、原子激活。失败时阻止读写，修复原因后 recover() 或重开。单进程互斥，语料需装入内存，内存后端重开会重新向量化。内置持久后端重建缺失集合或上次打开中断时自动重放，可能产生模型费用。部分数据丢失需 rebuild()。不得复制目录后双写。pgvector 需预装 public.vector 和建表权限，每个目录独立一张表。原有带复核、租约、证据的 PG 工作流保持不变。

Use a protected local directory with file locks and atomic rename per tenant, collection, deployment and model. Back up text and metadata together while closed. Source revisions start at 1. Replay the identical change safely. A pending write blocks reads until recover() or reopen succeeds. A single owner serializes operations and keeps active text in RAM. Memory projections re-embed on open. Built-in adapters replay after recreating a missing collection or an interrupted open. This can incur embedding charges. Call rebuild() for partial loss. Never run two copies against one physical collection. Provision public.vector and CREATE rights for one table per PG projection. Custom factories bind one physical collection and implement idempotent upsert/delete and cosine search. Borrowed clients and pools remain host-owned.

## 37 远程投影 / Remote projections

```java
var endpoint = new JsonEndpoint(baseUri, http, token, Duration.ofSeconds(30), 4);
VectorStore.Factory qdrant = (n, d) -> new QdrantVectors(endpoint, n, d);
VectorStore.Factory milvus = (n, d) -> new MilvusVectors(endpoint, n, d);
VectorStore.Factory elastic = (n, d) -> new ElasticVectors(endpoint, n, d);
```

根 URI 不含 API 路径。Qdrant 使用 api-key，Milvus 使用 Bearer，Elasticsearch 使用已编码的 ApiKey。分别使用 wait=true、Strong 和 refresh=wait_for。所有服务只接收 UUID 和向量，文本留在本地目录。密钥从宿主注入。更换服务或后端类型时使用新 scope 和新目录，重新导入。目录与服务必须同时备份，独立清理需由管理员核对 collection()。

Supply a root URL and a service-specific key. Payloads contain IDs and vectors. Back up the catalog with its projection. Use a fresh directory and scope when changing deployments. The service lifecycle test creates and removes a unique disposable physical collection. Never run acceptance against production.

真实服务验收待执行 / Pending real-service runs. Use [Compose](../../scripts/check/rag-services.yaml) and [CI](../../.github/workflows/rag-services.yml). Example for a disposable local instance from the repository root:

```sh
docker compose -p jdi-rag-tests -f scripts/check/rag-services.yaml up -d qdrant
export DOCINDEX_TEST_STORE=qdrant DOCINDEX_TEST_STORE_URL=http://127.0.0.1:16333
./mvnw -pl modules/docindex-rag-adapters -am verify
docker compose -p jdi-rag-tests -f scripts/check/rag-services.yaml down -v
```

Other service/port pairs are milvus/19531 and elastic/19200. Wait for readiness as in CI. ProtocolTest injects failures only. RemoteStoreIT must run without skipping for each backend.

## 41 召回和排序 / Retrieval and ranking

```java
var hits = index.search("索引", 5, 50, 1.0, 1.5, List.of(), Retrieval.phraseBoost(0.2));
var lexicalOnly = index.search("索引", 5, 50, 0, 1, List.of(), null);
var bm25 = new Bm25(passages);
var matches = bm25.retrieve("索引", 20);
```

向量权重为零时查询不调用模型。BM25 使用 NFKC、汉字一元与二元词、字母数字词，可替换分词器。首次使用或写入后延迟重建。多路候选按 ID 去重，与活动集合求交，再按权重融合，最多 16 路、每路窗口 1000。归一化 RRF 是相对排名，不能当作概率。自定义 Retrieval.Lane 返回排序 ID，Reranker 只接收授权候选。使用 HttpReranker 会把候选原文发送到外部，需明确授权。硅基流动 HTTP 精排已在合成输入上通过验收。

Set vector weight to zero for model-free queries. Bm25 can also run independently on passages with a custom analyzer. The lazy lexical index rebuilds after mutations. Add ranked ID lanes via Retrieval.Lane. Each lane contributes weight × 61 / (60 + rank) once per active ID, divided by total weight. RRF is relative rank, not confidence. Slots are limited to 16 lanes and 1,000 candidates per lane. Rerankers must return one bounded score per authorized candidate. HttpReranker sends text to POST rerank and requires indexed relevance_score values. A live SiliconFlow test verified the ranking of two synthetic candidates. Send only text approved for the external service.

单次合成测试 / Single synthetic smoke run on Windows JDK 25, 10,000 short documents, 100 warmups and 500 queries containing a unique chapter token. Build 133.59 ms, top-1 500/500, P50 2.177 ms, P95 3.802 ms. This is an in-process BM25 check only. Reproduce after test compilation with `java -cp "modules/docindex-rag/target/classes;modules/docindex-rag/target/test-classes" dev.docindex.rag.Bm25Benchmark` (use a colon as classpath separator on Unix).

## 42 应用接入 / Application integration

```java
SearchPort port = (q, k) -> index.search(q, k, Math.max(k, 50), 1, 1, List.of(), null);
var lang = new LangChainRetriever(port, 5);
var spring = new SpringRetriever(port, 5);
server.createContext("/retrieval", new DifyKnowledge("manual", System.getenv("DIFY_KEY"), port, 4));
```

[宿主模块](../../integrations/ai-retrievers/pom.xml)独立构建。先在仓库根目录运行 `./mvnw -pl modules/docindex-rag-adapters -am install`，再运行 `./mvnw -f integrations/ai-retrievers/pom.xml install`。按需提供对应框架。检索适配器位于 dev.docindex.integration 包，分别实现 ContentRetriever 和 DocumentRetriever。每个 SearchPort 绑定已授权租户。参考[运行验证](../../integrations/ai-retrievers/src/test/java/dev/docindex/integration/FrameworkIT.java)。

The optional host artifact has provided framework dependencies. Supply the framework you use. The core, parent and BOM remain Spring-free. Real LangChain4j 1.0.1 and Spring AI 1.0.0 JVM checks compared returned text, ID and score. Build commands are above. Wire the port to one authorized collection.

Dify 端登记 HTTPS 根 URL、密钥和知识库 ID manual。服务端使用宿主 JDK HttpServer 与带超时、限流和 TLS 的反向代理，独立配置随机密钥。仅开放 POST /retrieval，top_k 1–100，阈值 0–1。未实现的 metadata_condition 直接拒绝。只对接可公开来源名的集合。禁止把本地绝对路径当作标题。

Register the HTTPS base URL, token and knowledge ID in Dify. Protect the JDK server with TLS, read deadlines and rate limits. Use public-safe source titles. Unsupported filters fail closed. [API specification](https://docs.dify.ai/en/cloud/use-dify/knowledge/external-knowledge-api). The HTTP test uses a real local index and server.

## 原任务链路 / Managed jobs

已有数据库无需更改表结构。旧版 Ollama 配置与身份哈希保持有效。新 provider 写入 embedding_profile 并参与缓存隔离。原有 doctor 的 ollama 字段为兼容而保留，同时报告 embeddingProvider。下列环境变量应用于 doctor、建集合、检索、worker 和 serve。一个调度数据库中的 worker 请保持一致配置，避免不兼容的 worker 领取任务。

No DDL change is required. Existing native hashes remain valid. Provider identity is part of the profile and cache key. Keep workers on a shared queue configured alike. Configure the following for collection creation, doctor, worker, serve and search. Use a new collection and reingest on model, endpoint or revision changes. Finish queued work before switching. Preserve the previous collection and config for rollback.

| 环境变量 / Environment | 用途 / Meaning |
| --- | --- |
| DOCINDEX_EMBEDDING_PROVIDER | ollama 默认 / default, local 离线二元组 / offline bigrams, openai 兼容接口 / compatible endpoint |
| DOCINDEX_EMBEDDING_URL | 兼容 API 根 / base including /v1/ |
| DOCINDEX_EMBEDDING_MODEL | 模型名 / deployed name |
| DOCINDEX_EMBEDDING_REVISION | 固定部署版本 / immutable deployment revision |
| DOCINDEX_EMBEDDING_DIMENSIONS | 实际输出维度 / exact output dimensions |
| DOCINDEX_EMBEDDING_KEY | 可选 Bearer 密钥 / optional secret |

```powershell
$env:DOCINDEX_EMBEDDING_PROVIDER='openai'
$env:DOCINDEX_EMBEDDING_URL='http://127.0.0.1:11434/v1/'
$env:DOCINDEX_EMBEDDING_MODEL='all-minilm:22m'
$env:DOCINDEX_EMBEDDING_REVISION='deployment-1'
$env:DOCINDEX_EMBEDDING_DIMENSIONS='384'
```

SDK 自定义模型使用 `JDocIndex.openWithModel(config, db, model)` 和 `JDocIndex.workerWithModel(config, db, model)`。显式注入时 Config.ollama 仅为兼容保留，不会访问。该入口使用 custom 身份，与 CLI 的 openai 集合隔离。应用负责关闭模型所借用的客户端。兼容 API 按配置校验，不推断供应商的上下文长度和逐条 token 数。

Use the two SDK factories together for custom models. Config.ollama is ignored for injected encoders. Their custom identity is isolated from CLI openai collections. The host closes borrowed resources. Compatible providers use configured dimensions and revision, without inventing token counts or model limits.

## 失败恢复 / Operational recovery

目录写入可能已完成部分远端请求。先检查 stats().pending()，短暂故障解决后调用 recover()。若待写内容永久无法编码，在原实例执行 rollbackPending()，或用 RagIndex.open 最后的 Recovery.ROLLBACK 参数打开。回滚仅撤销未发布的版本，会重投旧版本并移除新 ID，旧模型和后端必须可用。回滚意图在补偿前落盘，中断后自动继续。目录单来源上限 1600 万 UTF-16 单元，模型另有限制。stats() 的批次、提交、回滚计数从本次打开开始累计，不记录原文。

For transient failures retry recover(). For rejected input call rollbackPending() or open with RagIndex.Recovery.ROLLBACK. This only undoes a pending revision. The previous model and store must remain available. The persisted rollback decision survives another interruption. One source is capped at 16 million UTF-16 units. stats() exposes source, tombstone, passage and process-local operation counts without text.

## 限流和超时 / Endpoint budgets

JsonEndpoint 第六个参数是每秒请求数。CLI 兼容模型使用 DOCINDEX_EMBEDDING_RPS，默认 0 表示只限制并发。计量范围是共享端点实例。总超时包含等待并发额度、请求间隔、重试和响应体传输。超过剩余预算会提前失败。stats() 返回请求尝试、重试和准入拒绝数，不含密钥、输入和响应。建议将多个调用方绑定同一实例。跨进程共享配额应在网关配置。

Pass requests per second as the sixth JsonEndpoint argument or set DOCINDEX_EMBEDDING_RPS for the compatible CLI provider. Zero disables pacing. Share an instance to share limits. The deadline covers admission, spacing, retries and response transfer. stats() exposes attempts, retries and rejected admissions. For distributed quotas use a gateway.

## 可运行示例 / Executable example

[发行包使用步骤](p4-release.md)与 [RagConsumer.java](../../examples/consumer/RagConsumer.java) 覆盖解析、父子分块、离线建库、向量与 BM25 融合、词组精排和可选 Dify 接口。解压 Windows x64 发行包后已验证原文数值及修订号。该示例使用文件名作为来源键，面对来自不同目录的同名文件时请由宿主分配稳定 ID。

Follow the distribution guide to run the example against a sample file. The packaged Windows x64 consumer returned the expected value and revision over authenticated HTTP. Provide stable source IDs when filenames are not unique.

## Dify 注册验证 / Registration checks

对照 [Dify 网关源码](https://github.com/langgenius/dify/blob/main/api/services/knowledge/external/adapters.py)（blob 75245aac75）和 [1.6.0 客户端](https://github.com/langgenius/dify/blob/1.6.0/api/services/external_knowledge_service.py)，注册时兼容已鉴权的空 POST 和空 ID、空查询的标准探测。均返回空 records，错误密钥仍然拒绝。真实查询的知识库与过滤校验不变。

To check the deployed gateway, start the packaged example on the supplied example.txt with revision 1 and an empty private work directory. Configure a dedicated HTTPS base endpoint permitted by the Dify network policy. In the Dify API Python environment with the API package root on PYTHONPATH, set JDOCINDEX_DIFY_ENDPOINT and a dedicated DIFY_KEY and run [check_gateway.py](../../integrations/dify/check_gateway.py). This imports the upstream gateway with its original transport, requiring the services.knowledge.external layout. Never use production credentials for fixture checks.

Dify 1.21.0 API、PostgreSQL 16 和 Redis 7 的独立 Docker 实例已通过外部知识库注册和检索。未覆盖工作流、网页界面或生产反向代理。

## 真实后端验收 / Service gates

在有 Linux Docker 引擎、Compose、Python 和 JDK 25 的主机上，从仓库根目录执行 `python scripts/check/check-vector-services.py`，默认优先使用已有 Maven。只跑一个后端可加 `--store qdrant`、`--store milvus` 或 `--store elastic`。使用独立随机 Compose 项目，结束后只清理该项目和临时卷。验收期间不要同时在同一工作区运行其他 Maven 测试。

[The runner](../../scripts/check/check-vector-services.py) checks each disposable backend sequentially, waits for readiness, runs RemoteStoreIT, rejects missing or skipped results and removes its isolated Compose project. Use --wrapper to force the project wrapper. --validate checks configuration only. CI runs each service in its own checkout. Do not point these checks at a production Docker engine.

## Dify 数据集对照 / Dify dataset comparison

本地 Docker Desktop、JDK 25 和已构建的 Windows ZIP 可运行：

```powershell
python scripts/release/check-platform.py windows-x64 --dify-instance
```

仅在可信的本地测试机使用。脚本启动发行包样本，创建随机 Compose 项目和凭据，启动 PostgreSQL 16、Redis 7、Dify API 1.21.0，初始化账号，注册接口和数据集，核对控制台和通用 API 检索结果，最后删除临时项目和卷。容器通过 host.docker.internal 访问宿主回环服务。默认使用 redis:7-alpine，可用 JDI_REDIS_IMAGE 指定可信缓存镜像。无需提供生产凭据。

Use the command above on a trusted local Docker Desktop host with the Windows ZIP and JDK 25. The test creates a fresh Dify API installation, registers the external provider and dataset, compares the returned evidence and tears down its project. It requires host.docker.internal access to the loopback fixture. JDI_REDIS_IMAGE can select a cached Redis 7 Alpine image. No production credentials are required.

[部署对照脚本](../../integrations/dify/check_deployment.py)使用 Python 3.10+ 标准库，直接查询 Java 接口，再通过 Dify 已绑定的外部知识库查询同一份样本。对比块 UUID、正文、UTF-16 范围、修订号、标题及分数。只测试专用样本，Dify 可能记录测试查询。请勿将凭据提交到仓库。

Start the packaged RagConsumer with the supplied example.txt, a fresh directory, revision 1 and a loopback port. Register it as manual through an authorized HTTPS proxy. Set the following in the test environment and run `python integrations/dify/check_deployment.py`. The two keys serve different purposes. The script refuses redirects and requires TLS outside loopback.

| 变量 / Variable | 含义 / Value |
| --- | --- |
| JDOCINDEX_DIFY_ENDPOINT | Java 服务根地址，不含 /retrieval / Java base URL |
| DIFY_KEY | Java 接口专用随机密钥 / dedicated provider token |
| DIFY_DATASET_API_BASE | Dify API 根地址，含 /v1 / dataset service root including /v1 |
| DIFY_DATASET_ID | Dify 分配的数据集 UUID / Dify dataset UUID, distinct from manual |
| DIFY_DATASET_API_KEY | Dify 知识库 API 密钥 / Dify knowledge API token |

基线为官方 langgenius/dify-api:1.21.0。临时实例通过登录 Cookie 和 CSRF 头完成注册与控制台验证，再单独签发知识库密钥请求 /v1/datasets/{id}/retrieve。两个响应均与 Java 直连结果逐项核对。1.9.1 的外部数据集通用检索不在支持范围内。

The unmodified 1.21.0 API image passed registration, console external hit testing and dataset-key retrieval against the same Java evidence. No controller files are mounted or patched.

## 本地 JDK / Test JDK

服务脚本在启动测试前依次查找 JAVA_HOME、CI 配置、PATH 以及 Windows 标准 Java 安装目录的 JDK 25。只改变测试进程环境。如果默认 javac 是其他版本，仍优先使用找到的 JDK 25。未找到时应把 JAVA_HOME 指向已安装的 JDK 25。

The service runner selects JDK 25 for child processes without changing system settings. Qdrant 1.13.4 passed the actual RemoteStoreIT.remoteLifecycle method against a disposable collection on loopback. This was an independent invocation of the compiled test, separate from the previously skipped Failsafe report.

## 使用本地发行包验收 / Test a local ZIP

```powershell
python scripts/check/check-vector-services.py --release .build/release/JDocIndex-0.1.0-SNAPSHOT-windows-x64.zip
```

此模式只执行受信任的本机发行包。保留同目录的 .zip.sha256。脚本校验摘要后从 ZIP 读取 RAG 和 Jackson JAR，用 JDK 25 直接编译并运行与 JUnit 共享的 [RemoteLifecycle](../../modules/docindex-rag-adapters/src/test/java/dev/docindex/rag/adapters/RemoteLifecycle.java)。无需调用 Maven。Docker 仍需已缓存或可拉取的服务镜像。追加 --validate 只检查配置、ZIP 和编译，不会将其计入通过的服务。

Use a trusted local archive and its adjacent SHA-256 sidecar. This mode compiles the shared service contract against the packaged libraries without invoking Maven. It still needs Docker images for live checks. Add --validate to check the Compose file, archive and compilation without starting services.

## 诊断 / Diagnostics

每次运行在 `.build/evidence/rag-services` 下按独立项目创建 JSONL，记录启动、就绪、测试和清理阶段。检测失败会在清理前尝试读取容器状态与退出码，Docker 不可用时可能为空。脚本不会保存环境变量、完整 Compose 输出或凭证。只有出现 remoteLifecycle passed 才表示对应的读写流程通过，cleaned 只表示临时项目清理成功。

Each run logs stage transitions in its own JSONL file. Failure diagnostics collect only service name, state and numeric exit code where available. A cleanup event alone does not establish retrieval success. The diagnostics formatter and packaged compilation have been tested separately from live backend startup.

2026-12-13 · Qdrant 1.13.4 and Elasticsearch 8.17.3 passed the Windows ZIP gate. After one acknowledged remote batch the test interrupts local encoding, reopens with rollback, then repeats with replay. It checks both remote cardinality and active revisions. This tests client recovery, not server crash durability.

Milvus 2.5.4 以单机模式通过同一验收。容器使用内嵌 etcd 和本地存储，测试结束后删除。另见下方的单机分布式故障测试。

Milvus 2.5.4 passed the same gate in standalone mode with embedded etcd and local storage. The disposable test does not cover distributed operation or external object storage.

### Native Linux gate

Linux x64 的发行包需带 ONNX 或由宿主提供动态库。已在 Docker Desktop 的 WSL2 Linux 内核、Debian glibc 2.36 上断网实跑，使用实际 JAR 与校验锁检查精简结果。

Build with `python scripts/release/package-release.py --platform linux-x64 --bundle-onnx`. On the target Linux host run `python scripts/release/check-platform.py linux-x64` from the build checkout. The runtime inventory must point to the original Xberg JAR on that host. The native checks passed with JDK 25.0.5.1. ARM64 and macOS require their own runners.

### Milvus cluster recovery

运行 `python scripts/check/check-milvus-cluster.py .build/release/JDocIndex-0.1.0-SNAPSHOT-windows-x64.zip`。仅限独立 Linux Docker 测试引擎，动态回环端口，随机项目，结束删除测试卷。Milvus 2.5.4 使用独立代理、协调器、数据节点、索引节点、两个查询节点、Kafka、etcd、MinIO。两个查询节点分别强杀后，新 JVM 读回修订 2。整个项目 SIGKILL 后从持久卷重启并再次验证，未重投影。首次实测两个节点离线时的读回等待分别约 1.8 和 30.2 秒。此值包含探针启动和重试，不是 SLA。

The single-host distributed gate verifies the real release contract, individual query node loss and simultaneous process termination followed by recovery from persistent volumes. The cold read timer starts after readiness. It does not simulate physical power loss, multi-host network partitions, storage loss or quorum failover. Kafka, etcd and object storage each run a single instance.

## JDBC disk index

多写入者可以使用单独的 JdbcRagIndex。宿主提供 H2 2.4.240 文件库的 DataSource，显式建表，驱动仅在本项目测试作用域使用。示例中 authenticatedTenant 来自已经验证的身份，allowedSources 是宿主签发的不可变来源集合。不要直接接受请求中的租户、权限或数据源。一个实例只绑定一个授权上下文。策略必须线程安全、快速且无需远程访问。

```java
JdbcRagIndex.install(db); // provisioning only
var index = new JdbcRagIndex(db, authenticatedTenant, "manuals", model,
    (tenant, collection, source, action) -> switch (action) {
        case QUERY -> !allowedSources.isEmpty();
        case SEARCH -> allowedSources.contains(source);
        case PUT, DELETE -> false;
    });
var result = index.search("pump pressure", 5);
```

写端需单独授权 PUT 和 DELETE。先在事务外编码，再按来源加行锁，事务提交正文、范围与向量。重复修订且正文和范围不变时返回 false，旧修订或冲突内容被拒绝。删除保留墓碑。模型身份和维度参与隔离，切换模型需要重新建库。库中含明文，使用受限目录、最小权限和加密备份。调用方拥有连接池。

This independent SearchPort uses versioned tables jdi_source_v1 and jdi_chunk_v1. H2 was tested on disk. No driver is required by the core. It scans cosine distances exactly in bounded pages under a serializable transaction and fetches source bodies for the top results. Scores are (cosine + 1) / 2. A returned Passage includes its entire authorized source. Memory depends on the winning documents, driver buffers and in-flight writes. Per write limits are 16 million UTF-16 units and 16 million vector components. This is a linear scan, intended for bounded collections. Use the existing ANN adapters for approximate search. No automatic migration, workflow lease, approval or outbox is implied. Keep original catalogs unchanged and reingest from verified sources when switching.

## Scoped API keys

RagApiKeys 在宿主进程内签发随机凭据，只保存摘要、授权策略和过期时间。管理员单独保管签发器。用 issue(tenant, collection, access, expiry) 生成专用密钥，安全交付一次，禁止日志记录 token()。用 revoke(id) 立即阻止后续认证与授权检查。定期调用 purgeExpired()。重启后全部失效，已开始的操作不会自动取消。

```java
var keys = new RagApiKeys(db, model, java.time.Clock.systemUTC());
var issued = keys.issue("tenant-a", "manuals", (t, c, source, action) ->
    action == JdbcRagIndex.Action.QUERY ||
    action == JdbcRagIndex.Action.SEARCH && source.equals("pump"),
    java.time.Instant.now().plusSeconds(3600));
server.createContext("/retrieval", new DifyKnowledge("manual", keys, 8));
```

The public knowledge ID is a route alias. Only the bearer credential selects the tenant and collection. The host owns the issuer, passes a trusted authorization policy and protects the HTTP endpoint with TLS and deadlines. For multiple replicas use centralized authorization and revocation. This API does not change the single-token workflow HTTP example.

## SiliconFlow live check

`scripts/check/SiliconFlowCheck.java` 使用 JDK 25 和发行包 lib/*。只在允许计费与外发合成文本时执行。交互输入密钥或使用 SILICONFLOW_API_KEY，避免把密钥直接放进命令行。验收使用 https://api.siliconflow.cn/v1/，英文问题和两条合成候选。Qwen/Qwen3-VL-Embedding-8B 返回 4096 维，相关与无关余弦相似度分别为 0.66301、0.46303。Qwen/Qwen3-VL-Reranker-8B 得分 0.57067、0.00060。

Run only with billing authorization. Use the release library directory and JDK 25. The live gate checks vector shape, candidate order and relevance, with no local business documents. This is an interoperability check, not a corpus quality benchmark.

```sh
java --source 25 -cp "lib/*" /path/to/scripts/check/SiliconFlowCheck.java
```

### 精确候选与诊断

RagIndex.search(SearchPlan, ...) 的 filter 接收 Passage，可用 revision、source 或按 UUID 查询宿主元数据，组合范围和集合条件。传入的工厂必须只使用收到的分块。每条查询保留原词，可加最多 7 个扩展。trace 记录归一化 RRF，hit.score 为最终分。MMR 使用词项 Jaccard 相似度。过滤不能替代授权，父块和原文只适用于整篇可见的文档。每次构造候选需扫描快照，避免在大库高并发路径直接使用。

每个租户和模型实例单独创建 EmbeddingCache 并传入 model()。它复用驻留向量。存储层的修订差异处理独立于此缓存。缓存含原文，撤权后调用 invalidate 并释放实例。scripts/benchmark/ranking.py 接收 JSON 数组，每行提供 relevant、ranked、cited 三个出处 ID 列表，命令行传 k，未引用按零分。

### 修订与向量写入 · Revision deltas

| 入口 | 复用范围 | 仍需写入 |
|---|---|---|
| RagIndex.put | 同一来源的相同分块按原文一对一匹配，包括重复内容和移动 | 新块向量、淘汰 ID、完整来源文件和恢复日志 |
| JdbcRagIndex.put | 从当前数据库读取同一范围、同一来源的向量，推理在事务外执行 | 来源修订、变化的序号行和集合版本标记 |
| LiveLuceneIndex | 仅刷新有变化的来源 | 该来源的 Lucene 文档 |

向量 ID 在目录中可以跨修订保持不变。引用身份需包含来源、修订与位置。旧版本的 .source 文件可直接打开，首次变更后写入 ID 映射。升级前备份，旧读端不能可靠解释新格式。失败时使用 recover 或 rollbackPending，不要手工删除恢复日志。

直接构造的 JdbcRagIndex 在精确扫描时按数据库 generation 缓存向量与位置。每个实例仅保留一个快照，估算预算 64 MiB，超出后走原始数据库扫描。首次读取、版本变化时仍需全量扫描。缓存不保存正文，命中仍逐行授权。通过 JdbcRagKeys 绑定数据库凭据的检索实例不启用该缓存。请使用库提供的写入路径，绕开版本标记直接改表会破坏一致性。

Directory updates reuse vector IDs for identical text within a source. JDBC updates retain unchanged ordinal rows and avoid re-embedding moved text. Documents still publish atomically by revision. These optimizations target standalone retrieval stores. The reviewed task pipeline continues to publish versioned artifacts.
