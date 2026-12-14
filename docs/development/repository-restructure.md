# JDocIndex 开源目录重构执行单

基线为 3deee3e。按下表顺序实施。每批同步改写调用方、说明与校验，验收后单独提交。保持现有 Maven 坐标、运行参数、数据布局和发行包内的路径。尚未公开发布的实现包可随 JPMS 边界调整，必须列出迁移方式。

| 批次 | 工作 | 通过条件 |
| --- | --- | --- |
| 1 | 将核心及任务库归入 modules，解析器归入 parsers，存储归入 storage，模型归入 providers，应用归入 apps。更新父 POM、CI、容器和资源路径 | 全反应堆编译、链接检查 |
| 2 | 按受众整理文档、评测、工具和示例。保留根目录的快速启动入口 | 脚本入口、文档链接、示例路径可用 |
| 3 | 分离远端向量实现和公共协议。任务存储与向量 SPI 分开 | 各适配器独立编译，协议与目录测试通过 |
| 4 | 分离 OpenAI 兼容模型和 HTTP 重排，复用公共传输层 | 模型调用契约和检索测试通过 |
| 5 | 分离嵌入式 SDK、客户端、应用入口及调度职责，梳理依赖方向 | 核心 SDK 可单独构建，CLI、HTTP 和 worker 运行验证 |
| 6 | 核验发行包、Docker、GitHub 工作流和全量回归 | 实测结果、未测环境和升级说明齐全 |

## 仓库导航

顶层 Maven 项目从 15 个平铺目录迁入 5 个分组。含可选 profile 的反应堆共有 27 个子项目。构建时从根目录执行，按需使用 -pl 路径和 -am。详细入口见[源码导航](../architecture.md#source-map)。

| 分组 | 职责 |
| --- | --- |
| modules | 公共 API、核心处理、任务 SDK、检索、传输及 BOM |
| apps | CLI、HTTP、worker 进程、调度与完整应用装配 |
| parsers | Xberg、Office、PDF 证据 |
| providers | Ollama、OpenAI 兼容模型与 HTTP 重排 |
| storage | 任务 PostgreSQL 实现及各向量驱动 |
| integrations | 可选 Lucene、框架与外部工具 |
| clients、examples | HTTP 客户端与嵌入式消费示例 |
| benchmarks、scripts | 评测输入、构建检查、部署和验收工具 |

H2 实现仍与 JDBC 任务引擎同模块，内存向量与本地嵌入保留在无外部运行依赖的 RAG 模块。Lucene 保留在 integrations 中。未为这些已有入口添加仅转发调用的项目。

## 实施规则

- 仅搬迁现有实现，按独立消费价值划分 Maven 模块。单元测试与模块同行，跨服务测试使用隔离目录与临时容器。
- 保留 .local、.build 和个人工具目录，禁止提交密钥和生成物。需要回滚时按批次逆序使用 git revert，先核对未提交修改。
- 核验根构建及 office、pdf-evidence、lucene 可选组合。用独立的发行输出目录检查新产物，不能以原有发行包代替。
- 每批完成后在此记录验证结果。文档中的编号仅表示本轮重构。

## 实现类导入迁移

下列类原来位于 `dev.docindex.rag.adapters`。使用嵌入式 API 时按需添加对应 artifactId，版本由 docindex-bom 管理。任务后端仍通过 TaskBackend 加载，向量投影通过 VectorStore.Factory 创建。

| Maven 构件 | 新类名 |
| --- | --- |
| docindex-rag-jdbc | dev.docindex.rag.jdbc.JdbcRagIndex, JdbcRagKeys, RagApiKeys |
| docindex-http-json | dev.docindex.http.json.JsonEndpoint |
| docindex-vector-http | dev.docindex.vector.http.RemoteVectors |
| docindex-vector-qdrant | dev.docindex.vector.qdrant.QdrantVectors |
| docindex-vector-milvus | dev.docindex.vector.milvus.MilvusVectors |
| docindex-vector-elasticsearch | dev.docindex.vector.elasticsearch.ElasticVectors |
| docindex-vector-pgvector | dev.docindex.vector.pgvector.PgVectors |
| docindex-embedding-openai | dev.docindex.embedding.openai.OpenAiModels |
| docindex-rerank-http | dev.docindex.rerank.http.HttpReranker |

## 应用迁移

- Java 嵌入入口仍为 dev.docindex.app.JDocIndex。CLI 主类改为 dev.docindex.cli.DocIndexMain，模块名 docindex.cli。发行包启动命令不变。
- HTTP 实现和 OpenAPI 资源归入 apps/docindex-server，worker 的阻塞运行与退出钩子位于 apps/docindex-worker。嵌入式 WorkerRuntime 仍由 SDK 管理。完整发行版的 PostgreSQL 扩展位于 apps/docindex-app。
- HTTP 客户端源代码从 sdk/ 移至 clients/，发行包内仍为 sdk/。Go 模块导入路径改为 github.com/linyshdhhcb/JDocIndex/clients/go。
- 从旧工作区升级时先运行 Maven clean，避免残留的 http 资源引发 JPMS 包冲突。

## 验收复跑

在仓库根目录使用 JDK 25、Python 3.11 以上及 Docker Compose。全量真实服务测试需先按[开发流程](workflow.md)配置独立测试服务。缺少服务环境时 Maven 可能跳过部分 IT，需查看跳过计数。

```powershell
python scripts/check/check-layout.py
python scripts/check/check-harness.py
./mvnw.cmd "-Poffice,pdf-evidence,lucene" clean verify
./mvnw.cmd "-Poffice,pdf-evidence" "-Dmaven.test.skip=true" package org.apache.maven.plugins:maven-dependency-plugin:3.11.0:list "-DincludeScope=runtime" "-DoutputFile=target/runtime.list" "-DoutputAbsoluteArtifactFilename=true"
python scripts/release/package-release.py --platform windows-x64
python scripts/release/check-platform.py windows-x64
python scripts/check/check-vector-services.py --release .build/release/JDocIndex-0.1.0-SNAPSHOT-windows-x64.zip
```

打包命令默认写入当前检出目录的 .build/release，存在同名产物时会替换。此次从 fc44386 导出独立源码目录，使用本地 Maven 与缓存，未覆盖原发行包。所有临时 Docker 服务只使用本次项目的网络与卷。

| 实测项 | 结果与范围 |
| --- | --- |
| Windows x64 | 原生 CLI、SDK、依赖清单及异常加载验证通过。另一个 H2 专用包通过 JPMS 下的 HTTP worker、授权、备份和恢复。 |
| Linux x64 | 在 Docker Desktop 的 Linux 容器中使用新 ZIP 和已有 ONNX 库，验证 CLI、SDK、原生库异常分支及 Dify 提供方。 |
| 远端驱动 | 同一 Windows ZIP 分别对 Qdrant 1.13.4、Milvus 2.5.4、Elasticsearch 8.17.3 执行 RemoteLifecycle，通过写入、重开、丢集合恢复、替换、删除和失败恢复。 |
| 外部消费 | 使用隔离 Maven 仓库安装和验证消费端，LangChain4j、Spring AI 取回的文本、ID 和分数符合预期。JDK 17 和 21 客户端均完成真实服务测试。 |
| Docker 与 CI | Compose 配置通过。BuildKit 使用快速启动的忽略规则导出上下文，在本机从导出文件编译并打包通用 ZIP。4 个工作流完成本地 YAML、脚本引用检查。 |
| 未覆盖 | 未完整重建快速启动多阶段镜像，未在 GitHub 运行 Actions、未使用完整 Dify 实例，未做 Linux ARM64 与 macOS 真机验证。 |

## 执行记录

| 批次 | 验收记录 |
| --- | --- |
| 1 | 15 个顶层项目迁入 5 个目录。JDK 25 离线 Maven 三个可选 profile 联合 test-compile 和文档校验通过。 |
| 2 | 脚本按 check、release、dev、benchmark、quickstart 分组，评测输入迁至 benchmarks/evaluation。新增文档和示例导航。17 个脚本测试、全部评测文件定位和链接校验通过。 |
| 3 | 6 个新增模块编译通过，ProtocolTest、CatalogTest、JdbcRagIndexTest 共 8 项通过。向量驱动只被完整应用和相应用例选择，未加入任务 SDK。 |
| 4 | 独立 embedding-openai 和 rerank-http。嵌入、协议、检索与独立 SDK 共 5 项测试通过。未调用付费服务。 |
| 5 | docindex-task-sdk 不再包含 HTTP 端点、命令实现、OpenAI 接线和 WebJar。独立 CLI、服务器及 worker 进程模块共享原任务引擎。7 项定向测试及 H2 临时库下的服务启动、审核、发布、Python 与 Go 授权查询通过。 |
| 6 | 2026-12-14 完成 JDK 25、office、pdf-evidence、lucene 联合 clean verify。115 项 Test 与 73 项 IT，合计 188 项，失败、错误、跳过均为 0，耗时 12 分 37 秒。27 个子项目结构检查及前述发行验证通过。 |
