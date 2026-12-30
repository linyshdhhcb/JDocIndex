# RAG 集成测试与故障诊断 · RAG integration tests

使用 SDK 请从 [RAG 接入指南](../rag.md)开始。这里记录可复现的验收步骤。以下测试只使用隔离环境，执行前请确认测试数据和服务权限。

For application code, use the [RAG SDK guide](../rag.md). Run the checks below only against isolated test services with approved samples.

[检索质量](../rag-evaluation.md) · [实测结果](../benchmarks.md) · [已知限制](../ISSUES.md)

## 真实后端验收 / Service gates

在有 Linux Docker 引擎、Compose、Python 和 JDK 25 的主机上，从仓库根目录执行 `python scripts/check/check-vector-services.py`，默认优先使用已有 Maven。只跑一个后端可加 `--store qdrant`、`--store milvus` 或 `--store elastic`。使用独立随机 Compose 项目，结束后只清理该项目和临时卷。验收期间不要同时在同一工作区运行其他 Maven 测试。

[The runner](../../scripts/check/check-vector-services.py) checks each disposable backend sequentially, waits for readiness, runs RemoteStoreIT, rejects missing or skipped results and removes its isolated Compose project. Use --wrapper to force the project wrapper. --validate checks configuration only. CI runs each service in its own checkout. Do not point these checks at a production Docker engine.

### 单独验证一个后端 · Test one backend

[Compose](../../scripts/check/rag-services.yaml) · [CI](../../.github/workflows/rag-services.yml)

建议使用上方自动生成项目名的脚本。手动执行时请确保 `jdi-rag-tests` 是新的临时项目。下面的 `down -v` 会删除该项目的数据卷。

Prefer the isolated runner above. For a manual run, reserve a fresh `jdi-rag-tests` project. The final command removes its volumes.

```sh
docker compose -p jdi-rag-tests -f scripts/check/rag-services.yaml up -d qdrant
export DOCINDEX_TEST_STORE=qdrant DOCINDEX_TEST_STORE_URL=http://127.0.0.1:16333
./mvnw -pl modules/docindex-rag-adapters -am verify
docker compose -p jdi-rag-tests -f scripts/check/rag-services.yaml down -v
```

Other service/port pairs are milvus/19531 and elastic/19200. Wait for readiness as in CI. ProtocolTest injects failures only. RemoteStoreIT must run without skipping for each backend.

## 本地 JDK / Test JDK

服务脚本在启动测试前依次查找 JAVA_HOME、CI 配置、PATH 以及 Windows 标准 Java 安装目录的 JDK 25。只改变测试进程环境。如果默认 javac 是其他版本，仍优先使用找到的 JDK 25。未找到时应把 JAVA_HOME 指向已安装的 JDK 25。

The service runner selects JDK 25 for child processes without changing system settings. Qdrant 1.13.4 passed the actual RemoteStoreIT.remoteLifecycle method against a disposable collection on loopback. This was an independent invocation of the compiled test, separate from the previously skipped Failsafe report.

## 使用本地发行包验收 / Test a local ZIP

```powershell
python scripts/check/check-vector-services.py --release .build/release/JDocIndex-0.1.1-windows-x64.zip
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

运行 `python scripts/check/check-milvus-cluster.py .build/release/JDocIndex-0.1.1-windows-x64.zip`。仅限独立 Linux Docker 测试引擎，动态回环端口，随机项目，结束删除测试卷。Milvus 2.5.4 使用独立代理、协调器、数据节点、索引节点、两个查询节点、Kafka、etcd、MinIO。两个查询节点分别强杀后，新 JVM 读回修订 2。整个项目 SIGKILL 后从持久卷重启并再次验证，未重投影。首次实测两个节点离线时的读回等待分别约 1.8 和 30.2 秒。此值包含探针启动和重试，不是 SLA。

The single-host distributed gate verifies the real release contract, individual query node loss and simultaneous process termination followed by recovery from persistent volumes. The cold read timer starts after readiness. It does not simulate physical power loss, multi-host network partitions, storage loss or quorum failover. Kafka, etcd and object storage each run a single instance.

## Dify 注册验证 / Registration checks

对照 [Dify 网关源码](https://github.com/langgenius/dify/blob/main/api/services/knowledge/external/adapters.py)（blob 75245aac75）和 [1.6.0 客户端](https://github.com/langgenius/dify/blob/1.6.0/api/services/external_knowledge_service.py)，注册时兼容已鉴权的空 POST 和空 ID、空查询的标准探测。均返回空 records，错误密钥仍然拒绝。真实查询的知识库与过滤校验不变。

To check the deployed gateway, start the packaged example on the supplied example.txt with revision 1 and an empty private work directory. Configure a dedicated HTTPS base endpoint permitted by the Dify network policy. In the Dify API Python environment with the API package root on PYTHONPATH, set JDOCINDEX_DIFY_ENDPOINT and a dedicated DIFY_KEY and run [check_gateway.py](../../integrations/dify/check_gateway.py). This imports the upstream gateway with its original transport, requiring the services.knowledge.external layout. Never use production credentials for fixture checks.

Dify 1.21.0 API、PostgreSQL 16 和 Redis 7 的独立 Docker 实例已通过外部知识库注册和检索。未覆盖工作流、网页界面或生产反向代理。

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

## SiliconFlow live check

新版默认关闭。通用 `JsonEndpoint` 不接受硅基流动中国站，两个目标模型也不能用普通兼容适配器直接出站。
历史英文合成测试曾观测 4096 维、相关与干扰样本余弦相似度 0.66301 和 0.46303，重排分 0.57067 和 0.00060。
这些数字仅描述当时的接口互操作，当前凭据、中文批量和新适配器仍需独立付费验收。

### 本地验证

在独立构建目录执行以下命令。测试只使用合成输入及回环服务器上的两组录制路径，不读取真实密钥。

```sh
./mvnw -o -B -pl modules/docindex-rag-adapters -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=SiliconFlowTest,ProtocolTest test
```

### 许可和报文

`dev.docindex.http.json.SiliconFlow` 仅绑定一次有截止时间的操作。由宿主注入关闭重定向、无 Cookie 和自动认证、
连接超时不超过 5 秒的 HttpClient。传入绝对截止时间，所有批次及其重试共享不超过 20 秒的窗口。
`OpenAiModels.siliconFlow` 接入经验证维数与批量，`HttpReranker.siliconFlow` 按候选顺序返回打分。
普通离线路径无需此配置。当前 CLI 不把未登记的索引任务、检索及重排自动切换到云端。

默认许可客户端只对 `https://backend:8443/api/v1/internal/rag/` 发送独立服务 Bearer 身份。
部署需正常验证该服务证书。每次调用由宿主提供已登记的许可 UUID，关联主体、用途、允许字段和内容清单。
`POST reservations` 传 requestId、attemptId、role、model、bodySha256、deadlineEpochMs、credentialGroup、credentialVersion。
许可服务核准内容摘要、当前授权、密钥版本和账户预算后原子核销，返回 attemptId、expiresAtEpochMs。
任何服务故障、拒绝、超期及错误回执都不能放行。宿主实现 `SiliconFlow.Permits` 时也须执行同样的核销和复核。

`POST settlements` 传 requestId、attemptId、outcome、httpStatus、totalTokens。
严格解析通过才报 SUCCESS。用量未知送 null，无法确认 HTTP 状态时送 0。回执必须匹配 attemptId。
SUCCESS 还需要 usable 为 true，撤权后不返回在途结果。FAILURE 保留原错误类别，费用不明时由许可服务保留预留。
仅 429 可在时间充足且有第二张新许可时再试一次。其他响应、超时和断链均不重放。

目标始终为 `https://api.siliconflow.cn/v1/`。向量请求只含 model、input、encoding_format。
重新打分只含 model、query、documents、top_n、return_documents。每次授权均绑定实际 UTF-8 字节摘要。
只能将已获批准的字段传给适配器。未经批准的正文、用户文件、私照或原始会话不得进入发送清单。

### 受控合成探测

示例不含密钥，默认保持停用。供应商密钥可以同组轮换，服务身份和索引令牌必须独立。

```dotenv
DOCINDEX_SILICONFLOW_ENABLED=false
DOCINDEX_EMBEDDING_URL=https://api.siliconflow.cn/v1
DOCINDEX_EMBEDDING_MODEL=Qwen/Qwen3-VL-Embedding-8B
DOCINDEX_EMBEDDING_CREDENTIAL_GROUP=lab
DOCINDEX_EMBEDDING_CREDENTIAL_VERSION=1
DOCINDEX_RERANK_URL=https://api.siliconflow.cn/v1
DOCINDEX_RERANK_MODEL=Qwen/Qwen3-VL-Reranker-8B
DOCINDEX_RERANK_CREDENTIAL_GROUP=lab
DOCINDEX_RERANK_CREDENTIAL_VERSION=1
```

获得计费和外发授权后，在隔离服务端通过秘密管理注入 `RAG_SERVICE_TOKEN`、`DOCINDEX_EMBEDDING_KEY`、
`DOCINDEX_RERANK_KEY`。为 `DOCINDEX_EMBEDDING_PERMIT_ID` 和 `DOCINDEX_RERANK_PERMIT_ID` 分别登记不同的合成许可。
仅需允许 429 重试时再注入各自的 `_RETRY_PERMIT_ID`。所有许可仅用一次。
固定中文向量探测 1 条，不预指定维数，正文 SHA-256 为 `9330084a3f66cd52651314979edc91b864943aa364b49902e6a0c22100199667`。
固定中文重排对 2 个候选打分，正文 SHA-256 为 `c38ec8f2e2cb1567f16c8079972a65e191c64184d534d2779be571365d7cad40`。
先确保授权和预算服务可用，再显式启用开关并用包含新适配器的 JDK 25 发行目录运行。
关闭开关、撤下临时凭据与剩余许可即可停用，不会替换既有索引。

```sh
java --source 25 -cp "lib/*" /path/to/scripts/check/SiliconFlowCheck.java
```

## BM25

单次合成测试 / Single synthetic smoke run on Windows JDK 25, 10,000 short documents, 100 warmups and 500 queries containing a unique chapter token. Build 133.59 ms, top-1 500/500, P50 2.177 ms, P95 3.802 ms. This is an in-process BM25 check only. Reproduce after test compilation with `java -cp "modules/docindex-rag/target/classes;modules/docindex-rag/target/test-classes" dev.docindex.rag.Bm25Benchmark` (use a colon as classpath separator on Unix).

## H2 受限内存检索

`advanced` 在授权范围内按活跃作业和分块序号每页读 32 条。查询向量在取得快照前生成，精排在释放连接后执行。
核对授权和修订时以活跃作业的代次为准。身份、可见来源或代次变化时应重新发起查询。
纯词法请求不读取向量，也不调用编码器。BM25 在本次查询中只保留相关词的倒排记录，
平均段长仍包含所有获准的片段。向量通道按每条查询的窗口保留最高分，沿用原先的 UUID 同分次序。
各通道候选与同一代次的邻段按需回读，再交给原有的 RRF、精排和去重流程。

- 每次检索最多 100000 段，工作集沿用 128 MiB 的估算预算，含查询和分页缓冲、位置表、倒排记录、
  候选正文、出处以及融合窗口的词项估算。查询词倒排最多 524288 条。单块 JSON 上限 262144 字符，
  候选出处上限 1048576 字符。超限、缺段、向量损坏均报错，禁止作为完整结果返回。
- 每个请求单独持有工作集。部署时按堆容量配置 `DOCINDEX_COLLECTION_CONCURRENCY`。
  此路径不使用原精确查询的全库缓存，修改 `docindex.task.scan.mib` 不改变此路径的预算。
- 2026-12-30，Windows 11、JDK 25.0.2 和 H2 2.4.240 文件库。旧版 `ed99f04` 以 5000 条
  4096 维内联向量复现 `Search snapshot too large`。下表为在 `c7cebc1` 上应用分页检索后的复测。
  [AdvancedScanTest](../../modules/docindex-task-sdk/src/test/java/dev/docindex/app/AdvancedScanTest.java)
  直接写入合成已发布行，覆盖内联和共享向量。数据库缓存设为 4096 KiB，测试 JVM 设为 `-Xmx128m`。

| 累计段数 | 首次耗时 ms | 暖态 P50 / P95 ms | JVM 已用堆采样高点 MiB | 编码调用 / 查询 |
| ---: | ---: | ---: | ---: | ---: |
| 100 | 7.1 | 8.0 / 11.5 | 84.2 | 21 / 21 |
| 1000 | 35.0 | 17.9 / 32.9 | 98.4 | 21 / 21 |
| 5000 | 303.5 | 173.3 / 238.0 | 118.4 | 21 / 21 |

同一 JVM 将数据库逐级扩充，每档测首次请求和 20 次暖态请求，按最近秩统计。
使用固定短中文文本和确定性 4096 维向量，混合查询窗口 50，返回 12 条。约每 1 ms 采样一次
`Runtime.totalMemory() - freeMemory()`，含程序及数据库缓存，可能遗漏短时峰值。
首个请求包含本轮扩容的影响，独立冷启动和进程 RSS 尚待测量。
另以 100 段双来源对照旧 `Snapshot`，词法、向量、混合三组的前 12 项结果、贡献明细和邻块完全相等，
返回分数最大差值为 0。并发检查由两个独立身份各查 2500 段，均只返回本人可读来源。
这些结果只覆盖本地合成检索，未测实际模型、全量语料和 PostgreSQL 容量。

```powershell
.\mvnw.cmd -B -o '-Dtest=AdvancedScanTest,StandaloneSdkTest,*Retrieval*Test,*Bm25*Test,*SearchPlan*Test' `
  '-Dit.test=StructuredJobsIT,JdbcJobsIT,UnifiedIT,RagPgIT' '-Dsurefire.failIfNoSpecifiedTests=false' `
  '-Dfailsafe.failIfNoSpecifiedTests=false' '-DargLine=-Xmx128m' '-Dadvanced.runs=20' verify
```

## H2 严格来源检索

`POST /v1/search/advanced` 在无 `mode` 时仍接受旧请求，按原有规则返回数组。
业务服务可显式发送 `strict-v1`，参数与响应见 [OpenAPI](../../apps/docindex-server/src/main/resources/http/openapi.json)。
以下为字段示意。实际请求须使用已登记的集合配置指纹和本次授权版本。

```json
{
  "mode": "strict-v1",
  "scan": "BATCH",
  "collection": "docs",
  "query": "观察表",
  "sources": [{"sourceKey": "synthetic-a", "generation": 1}],
  "profileHash": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
  "authorizationVersion": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
  "requestId": "00000000-0000-4000-8000-000000000001",
  "batchCount": 1,
  "batchNo": 1,
  "limit": 24,
  "window": 50,
  "lexical": 1,
  "vector": 1
}
```

- 每轮使用新的 UUID。来源键按 Java 字符串顺序严格递增，代次为正整数。空列表、重复或缺字段均返回 400。
  `BATCH` 每批 1–100 个来源，最多 24 批，从 1 编号。某句的名额少于来源批数时，应改用 `GLOBAL`。
  全局请求的批号和总批数均为 1，接受 1–4096 个来源。仍按 100 键一组读取，同一事务内核对整个清单，
  用全局词法统计和全局余弦窗口一次融合。默认 HTTP JSON 限额仍为 64 KiB。
  在隔离实例按实测体积配置 `DOCINDEX_HTTP_JSON_BYTES`。超限时返回 413，不得截去剩余来源。
- `authorizationVersion` 由业务服务传递和复核，只用于绑定本次授权范围。索引服务在查询编码前、
  读取内容的同一快照及返回前均独立核验当前权限、激活修订、配置和处理链版本。未命中的来源同样必须有效。
  无权限拒绝访问，范围或代次冲突返回 `409 SNAPSHOT_MISMATCH`，不返回部分依据。
- `receipt` 回显模式、扫描类型、配置指纹、授权版本、请求号及批次信息。
  `verifiedCount` 为本次核实的来源数。`manifestSha256` 按顺序交替取来源键和十进制代次，
  每个字符串先写入 4 字节大端 UTF-8 字节数，再写正文。对拼接结果求 SHA-256，输出小写十六进制。
  `results` 沿用原命中、RRF 贡献与上下文结构，仅按同一来源、代次和位置去重。
- 当前混合模式只调用本地模型。只查词法时设置 `vector=0`。SDK 可将 `TaskSearch.QueryEncoding`
  绑定到单次授权请求，在不同来源批次之间共用编码。每个批次仍单独鉴权。关闭、过期、查询或主体变化、
  错代次与检索异常均阻止继续复用。使用者应在最后一批或请求放弃后立即关闭，最长有效期 20 秒。
- 独立 H2 短文本夹具在 512 MiB 堆、1 MiB JSON 限额下通过 1、100、101、801、2401、4096 来源的
  回环 HTTP 检查。每组只在末尾来源放置唯一匹配，六组均找到且纯词法模型调用为零。
  该结果不覆盖真实文档、云端模型、生产峰值负载或 PostgreSQL。

## H2 候选票据与评分

严格检索响应包含 `ticket` 和 `candidateIds`。后者与 `results` 一一对应，
摘要绑定来源、代次、分块 ID、原始序号、定位和片段内容。业务服务按批次轮转取候选，
保留空批次的票据。所有批次和评分请求须发往同一索引进程。

1. 同一身份和 `requestId` 只用于一条检索句，按 `batchNo` 从 1 递增发送。
   扫描方式、权重、批次数、窗口、限额、配置指纹和授权版本须一致。完成最后一批后释放查询向量。
2. 评分前由业务服务再次检查用户权限、发布状态和授权版本。
   `POST /v1/search/rerank` 只接受原 `collection`、`query`、`requestId`、`profileHash`、
   `authorizationVersion`，以及按批次排列的全部 `tickets` 和按合并顺序排列的 `candidateIds`。
   每组至少一个候选，上限为检索限额且不超过 24 个。重复 ID、未登记候选和额外字段均被拒绝。
3. 票据在首批受理后 20 秒失效。同一进程最多保留 512 个请求号及约 32 MiB 的候选和来源清单。
   评分前一次核销整组票据，评分前后重新核对全部来源，包括未命中来源。撤权或换代时整轮停止。
   超时、进程重启或丢失票据后须由业务服务重新确认权限，使用新请求号从头检索。
4. 默认 `DOCINDEX_RERANK_MODE=off`，请求评分返回 `503 RERANK_DISABLED`。
   显式配置 `local` 后，响应含原 `requestId`、`mode=LOCAL` 和同序的 `scores`。
   仅在本次候选池内计算 BM25，并按 `s / (1 + s)` 映射到 0–1。
   业务端须单列本地词法降级，不作为模型精排成绩。服务配置不开放外部模型调用。
   仅确认评分格式错误或超时时使用 `RERANK_INVALID`、`RERANK_TIMEOUT`。
   未知 503、鉴权错误和数据库异常不得按精排降级处理。

2026-12-30，Windows 11、JDK 25.0.2、H2 内存库和回环 HTTP。
[候选票据测试](../../apps/docindex-app/src/test/java/dev/docindex/server/CandidateTicketsIT.java)
中 20 个独立请求各取 3 批，末批无命中。每次将两个候选按 b、a 的顺序交给评分接口，
返回分数逐一回映，a 的词法分均高于 b。按最近秩测得本地评分请求 P50 为 7.41 ms，P95 为 11.85 ms，
不含前置检索。另用 `HttpReranker` 请求回环录制端 4 次，乱序结果正确回映一次，重复索引、缺项、
越界分数各被拒绝一次。本次没有调用真实供应商，未测线上模型的批量、成本或响应时间。

```powershell
.\mvnw.cmd -B -o '-Dtest=HttpDocumentationTest,ProtocolTest,SiliconFlowTest,ResponseBudgetTest' `
  '-Dit.test=CandidateTicketsIT,StrictSearchIT,HttpApiIT' '-Dsurefire.failIfNoSpecifiedTests=false' `
  '-Dfailsafe.failIfNoSpecifiedTests=false' '-Drerank.samples=20' verify
```

## JDBC disk index

[JDBC 接入与授权 / JDBC configuration and access](../rag.md#jdbc-disk-index)
