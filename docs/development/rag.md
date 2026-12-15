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

`scripts/check/SiliconFlowCheck.java` 使用 JDK 25 和发行包 lib/*。只在允许计费与外发合成文本时执行。交互输入密钥或使用 SILICONFLOW_API_KEY，避免把密钥直接放进命令行。验收使用 https://api.siliconflow.cn/v1/，英文问题和两条合成候选。Qwen/Qwen3-VL-Embedding-8B 返回 4096 维，相关与无关余弦相似度分别为 0.66301、0.46303。Qwen/Qwen3-VL-Reranker-8B 得分 0.57067、0.00060。

Run only with billing authorization. Use the release library directory and JDK 25. The live gate checks vector shape, candidate order and relevance, with no local business documents. This is an interoperability check, not a corpus quality benchmark.

```sh
java --source 25 -cp "lib/*" /path/to/scripts/check/SiliconFlowCheck.java
```

## BM25

单次合成测试 / Single synthetic smoke run on Windows JDK 25, 10,000 short documents, 100 warmups and 500 queries containing a unique chapter token. Build 133.59 ms, top-1 500/500, P50 2.177 ms, P95 3.802 ms. This is an in-process BM25 check only. Reproduce after test compilation with `java -cp "modules/docindex-rag/target/classes;modules/docindex-rag/target/test-classes" dev.docindex.rag.Bm25Benchmark` (use a colon as classpath separator on Unix).

## JDBC disk index

[JDBC 接入与授权 / JDBC configuration and access](../rag.md#jdbc-disk-index)
