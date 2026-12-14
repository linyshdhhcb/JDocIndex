# Changelog · 变更记录

## Unreleased · 未发布

`0.1.0-SNAPSHOT` is a development build. The entries below describe the current source tree.
当前为开发快照，以下内容尚未正式发布。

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

- [Compose demo](scripts/quickstart/demo.py) now streams build output and preserves the original failure when logs contain characters unsupported by Windows GBK. 构建进度实时可见，日志中的特殊字符不再掩盖原始错误。

### Known limitations · 已知限制

See the [tracking list](docs/ISSUES.md). The Lucene benchmark covers 100,000 chunks. 十万分块的检索结果不能推算十万份文档的导入耗时。
