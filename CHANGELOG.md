# Changelog · 变更记录

## [0.1.1](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.1) · [Maven Central](https://central.sonatype.com/artifact/io.github.linyshdhhcb/jdocindex-sdk/0.1.1) · 2026-12-15

Fixed an intermittent Windows startup failure in the RAG example. The parser now waits for the Windows console host to close within the existing timeout. It still rejects leaked child processes. Upgrading from 0.1.0 requires no index migration or configuration change.

修复 Windows 上 RAG 示例偶发的启动失败。解析完成后，程序会在原有超时期限内等待系统控制台关闭，避免把仍在收尾的控制台宿主误判为泄漏的子进程。从 0.1.0 升级无需迁移索引或修改配置。

## [0.1.0](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.0) · [Maven Central](https://central.sonatype.com/artifact/io.github.linyshdhhcb/jdocindex-sdk/0.1.0) · 2026-12-15

[GitHub Releases](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.0) provides ZIPs and SHA-256 checksums for Windows x64 and Linux x64 (glibc 2.28+). Each platform has a standard PostgreSQL distribution and an H2 distribution. Both require JDK 25. Linux packages include ONNX Runtime.

[正式发行包](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.0)提供 Windows x64 和 Linux x64（glibc 2.28+）的标准版与 H2 单机版，均需 JDK 25。每个 ZIP 附带 SHA-256 校验文件。Linux 包已内置 ONNX Runtime。

The first Central release includes the [embedded SDK](https://central.sonatype.com/artifact/io.github.linyshdhhcb/jdocindex-sdk/0.1.0), the [Spring Boot starter](https://central.sonatype.com/artifact/io.github.linyshdhhcb/jdocindex-spring-boot-starter/0.1.0), the [HTTP-only starter](https://central.sonatype.com/artifact/io.github.linyshdhhcb/jdocindex-http-spring-boot-starter/0.1.0) and the [Java HTTP client](https://central.sonatype.com/artifact/io.github.linyshdhhcb/jdocindex-client/0.1.0). Set the version to `0.1.0` and remove the GitHub preview repository. [Example project](examples/spring-boot/pom.xml) · [Source](https://github.com/linyshdhhcb/JDocIndex/tree/4691cb649778fd0abf4a7ecc6df5b966bfdbedb2)

首个 Maven Central 正式版包含嵌入式 SDK、双模式 Spring Boot Starter、轻量 HTTP Starter 和 Java HTTP 客户端。将依赖版本改为 `0.1.0`，移除 GitHub 预览仓库配置即可。[接入指南](integrations/spring-boot-starter/README.md) · [发布公钥](https://keyserver.ubuntu.com/pks/lookup?op=get&search=0x27E839AD5EC8D5011B23DBFE0663B715FF5E1E09)

## [0.1.0-preview.2 · Maven](https://github.com/linyshdhhcb/JDocIndex/tree/maven-repo/io/github/linyshdhhcb) · 2026-12-15

The [GitHub Maven preview](integrations/spring-boot-starter/README.md) adds a JDK 25 embedded SDK and a Spring Boot 3.5 starter with local and HTTP modes. Java 17+ applications can use the smaller HTTP starter or standalone client. This preview did not change the ZIP release.

新增 JDK 25 嵌入式 SDK 和支持本地处理、远程 HTTP 的 Spring Boot 3.5 Starter。Java 17 及以上版本可选轻量 HTTP Starter 或独立客户端。该预览版只更新了 GitHub Maven 仓库，ZIP 发行包保持不变。

## [0.1.0-preview.1](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.0-preview.1) · 2026-12-15

First GitHub preview of `0.1.0-SNAPSHOT`. Windows x64 and glibc Linux x64 archives require JDK 25. Choose the standard package for PostgreSQL or the H2 package for local jobs. Each archive includes a CycloneDX inventory and has a separate SHA-256 checksum.

首个 GitHub 预览版，构建版本为 `0.1.0-SNAPSHOT`。Windows x64 和 Linux x64（glibc）均需 JDK 25。使用 PostgreSQL 请选择标准包，单机任务可选 H2 包。每个压缩包内含 CycloneDX 组件清单，另附 SHA-256 校验文件。

### Added · 新增

- [Incremental storage](docs/development/rag.md) preserves unchanged JDBC rows and moved directory vectors. 独立 JDBC 检索按数据库版本复用精确扫描。
- [Shared request quotas](docs/shared-authorization.md) coordinate HTTP replicas through renewable permits. 共享授权部署升级前先执行 JdbcRagKeys.install。
- [Selective PDF recovery](integrations/parsers/README.md) processes image-only pages through local OCR in reviewed jobs. 可选 pdf-recover 模式保留可用页与原始页号。

- [Search plans](examples/consumer/SourceSearch.java) with query expansion, RRF traces, MMR and parent context. 可按元数据过滤候选，按租户实例复用嵌入。
- [HTTP budgets and collection limits](docs/operations.md), remote vector reconciliation and [cached Compose startup](docs/quickstart.md). 支持按集合限流、检查缺失投影与复用只读模型。
- [Release rehearsal](docs/compatibility.md) with CycloneDX inventory and detached test signatures. 新增发行物清单与演练验签。

- [Transactional indexing](docs/jdbc-jobs.md) with H2 or PostgreSQL, review gates, retries and versioned publication. 支持两种任务后端、复核、重试与版本发布。
- [Standalone processing](examples/consumer/Stages.java) and [composable retrieval](docs/development/rag.md) with BM25, vector search, fusion and reranking. 支持独立文档处理、混合召回与精排。
- [Shared authorization](docs/shared-authorization.md) and [incremental Lucene indexes](integrations/lucene/README.md). 支持集中授权与按查询增量刷新的 Lucene 索引。
- [MIT licensing](LICENSE), [quickstart](docs/quickstart.md) and [security policy](SECURITY.md). 补齐许可、快速入门和安全报告流程。

### Breaking changes · 不兼容变更

- Run task migrations before upgrading. SDK, CLI and HTTP collection operations now share [one quota](docs/shared-authorization.md). Remove manual reservations around SDK calls. 先迁移任务库，移除调用方重复预留。
- Drain old OCR jobs before switching parser profiles. Xberg can recover missing pages using local Tesseract and pdf-evidence. 先排空旧 OCR 任务再升级，单页识别失败会保留质量报告并阻止发布。

- JDBC retrieval and grant classes moved to [docindex-rag-jdbc](modules/docindex-rag-jdbc). Replace the adapters package with `dev.docindex.rag.jdbc` for these types. Native Ollama binding now uses `OllamaJobs.nativeClient` in the task SDK. 更新导入并重编译，旧 H2 任务库先执行 migrate。

- [Module migration](docs/development/repository-restructure.md) separates CLI, HTTP, worker, model providers and vector drivers. Update adapter imports and Maven project paths. Go clients now import `github.com/linyshdhhcb/JDocIndex/clients/go`. 嵌入入口 JDocIndex 与发行包启动命令保持不变，直接运行主类、编译驱动或使用 Go 模块时请按迁移表更新。

- The SDK now returns `dev.docindex.task.TaskStore` records. The pre-release `docindex-job-contracts` bridge was removed. Update imports and recompile against the [task API](modules/docindex-task-api). 请替换旧类型并重新编译。
- The [Dify integration](docs/development/rag.md) targets stock Dify 1.21.0. The 1.9.1 patch is no longer shipped. Dify 验收基线已升级，旧补丁已移除。

### Fixed · 修复

- Pinned Apache Commons Lang 3.18.0 in the parent POM, SDK BOM and runtime lock for [GHSA-j288-q9x7-2f5v](https://github.com/advisories/GHSA-j288-q9x7-2f5v). 发行包与 SDK 统一使用 Commons Lang 3.18.0。

- [Compose demo](scripts/quickstart/demo.py) now streams build output and preserves the original failure when logs contain characters unsupported by Windows GBK. 构建进度实时可见，日志中的特殊字符不再掩盖原始错误。

### Known limitations · 已知限制

See the [tracking list](docs/ISSUES.md). The Lucene benchmark covers 100,000 chunks. 十万分块的检索结果不能推算十万份文档的导入耗时。
