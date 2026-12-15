
# JDBC 任务后端 / JDBC job backend

## 先试一份文档 · Try a document

安装 JDK 25，解压后进入包含 `bin` 和 `lib` 的目录。选择与你的系统对应的命令。这个示例不需要数据库或模型服务。

Install JDK 25 and open the extracted directory containing `bin` and `lib`. Run the command for your platform. The sample works without a database or model server.

```powershell
.\bin\docindex.cmd process examples/consumer/example.txt --out output
```

```sh
./bin/docindex process examples/consumer/example.txt --out output
```

打开终端显示的目录，检查 `document.md`、`chunks.jsonl` 和 `quality-report.json`。正文应包含 `001.50 bar`。

Open the directory printed by the command. Check the text, chunks and quality report. The extracted text should include `001.50 bar`.

## H2 配置 · H2 configuration

使用原 JDocIndex API 即可切换后端。H2 发行包使用 JDK 25 和 H2 2.4.240。执行 migrate 时建表或升级结构，构造函数不创建表或线程。已有 H2 库升级前先离线备份，再执行 migrate。新发布的检索结果包含完整出处对象；旧 H2 数据未记录的质量结论与推理统计不会补造。

```java
var db = new org.h2.jdbcx.JdbcDataSource();
db.setURL("jdbc:h2:file:" + root.resolve("jobs").toAbsolutePath() + ";AUTO_SERVER=TRUE");
db.setUser("docindex");
db.setPassword(System.getenv("DOCINDEX_JDBC_PASSWORD"));
JDocIndex.migrate(db);
var config = new JDocIndex.Config("local", root.resolve("data"), URI.create("http://127.0.0.1:11434"),
        "char-bigram-v1", JDocIndex.Options.defaults());
var model = EmbeddingModel.characterNgrams(512);
try (var index = JDocIndex.openWithModel(config, db, model);
     var worker = JDocIndex.workerWithModel(config, db, model)) {
    index.createCollection("manuals");
    var id = index.submit("manuals", "pump", "import-01", file).jobId();
    worker.start();
    // A reviewer must inspect the report and submit the decision via a separate client.
    try (var sub = index.subscribe(id, event -> System.out.println(event.status()))) {
        sub.completion().toCompletableFuture().get(30, java.util.concurrent.TimeUnit.MINUTES);
    }
}
```

Keep the same provider, namespace, managed directory and pipeline configuration on every worker. The local encoder uses the same profile as the CLI local provider. The URI in the example is unused by openWithModel. H2 uses a durable job row for dispatch. PostgreSQL retains its transactional outbox. Inspect status before approving a quality report. For remote PostgreSQL deployments use the full package. Use a separate H2 database for each deployment, not a shared network filesystem.

### 低层任务控制

如需自行轮询，可使用以下低层接口。由宿主提供专用 DataSource、受保护的数据目录和调用 runNext 的执行器。

```java
JDocIndex.migrateJobs(db);
var jobs = JDocIndex.jobs(db, root, "tenant", "manuals", JDocIndex.Options.defaults(),
        EmbeddingModel.characterNgrams(512));
var id = jobs.submit("pump", "import-001", file);
while (jobs.runNext()) { /* drain ready work */ }
var status = jobs.status(id);
```

复核员核对 artifacts 目录下 status.artifact() 的原文、分块和质量报告。仅在明确批准后执行 jobs.review(id, status.qualityHash(), actor, true)，再调用 runNext。拒绝传 false。jobs.search(query, limit) 只读取已发布版本，返回原始 DocumentChunk 和出处。失败时先查明原因，再用 retry(id)。cancel(id) 取消未发布任务。delete(source, request) 清除活动指针并保留历史。

受理时先保存持久快照，来源修订和工作队列行同事务写入。相同请求号只接受相同输入。任务行承担持久投递职责。按来源串行切换生效版本，旧工作者的令牌不能覆盖新结果。解析期间每秒确认所有权，向量化每批至多 16 条，批次和游标同事务提交。租约五分钟，模型调用应短于租约。进程退出后其他工作者可重领过期任务。失败、复核、取消和拒绝状态不自动重试。上游快照、清单、复核哈希或版本变化会阻止发布。

The H2 path shares the supervised Xberg parser and frozen evidence checks with the PostgreSQL processor. Provision the database separately, keep the same pipeline and model identity across workers, and schedule runNext in the host. A false return means no dispatch was acquired on that poll. Use a dedicated account and protect the directory. Do not trust caller-provided tenant or reviewer names. For migration, garbage collection and backups, use the original SDK or CLI documented below. Back up the database and artifacts together while idle.

The [portable test](../scripts/check/PortableJobs.java) requires the SDK, H2 and JDK 25 with preview and native access. Exclude the PostgreSQL store, JDBC driver, Flyway, db-scheduler and scheduler adapter from the runtime classpath. The test rejects a classpath containing the original store or scheduler.

客户端通过 [jobs.authorized(token)](shared-authorization.md) 使用集中授权。原始 jobs 对象仅用于可信宿主和后台工作者。

PostgreSQL 17 也通过了 [同一 JDBC 任务后端的冒烟测试](../integrations/lucene/README.md)。新任务表和原 PostgreSQL 调度表彼此独立，切换 API 不会自动转移任务。

## 原 SDK / Existing SDK

JDocIndex.migrate、open、openWithModel、worker、workerWithModel 自动识别 H2 与 PostgreSQL。H2 先执行 migrate，再在 DocumentIndexer.createCollection 注册模型。已有同名 JdbcJobs 需使用相同模型注册。原 PostgreSQL 默认保留 Flyway、outbox 与 db-scheduler。构造时不连接数据库。UnifiedIT 使用 H2 文件库验证订阅、重启、重复复核、发布、删除。SDK 的集合、任务、复核和检索返回类型均为 dev.docindex.task.TaskStore 的公共记录。

## CLI 与 HTTP

独立 H2 发行包已包含 H2 2.4.240 驱动与兼容类型。完整发行包需要将该驱动加入运行时 classpath，跨库迁移请使用完整发行包。设置 DOCINDEX_JDBC_URL 为 jdbc:h2:file:/absolute/path/index;AUTO_SERVER=TRUE，设置 DOCINDEX_JDBC_USER、DOCINDEX_JDBC_PASSWORD、DOCINDEX_DATA_DIR 与 DOCINDEX_EMBEDDING_PROVIDER=local。数据库放在数据目录外。多进程使用完全相同的配置。在原命令上依次执行 migrate、collection create docs、serve --worker。也可独立运行 worker。ingest、job、review、search 和 source delete 与 HTTP 共用 DocumentIndexer 和同一队列。PostgreSQL URL 保持原语义。不要接受请求提供的 JDBC URL。

## PostgreSQL 17 → H2 离线迁移 / Offline cutover

1. 备份并停写源库，停所有调度器、扫描与维护，等待正在处理的任务及取消请求结束。保持源数据目录只读。源库须已升级至 v10。运行账号需有读取与 SHARE 锁权限。
2. 在独立 H2 库及新数据目录设置原命名空间、模型身份和管线选项，执行 migrate。迁移时同时加载 PostgreSQL 与 H2 驱动。设置 DOCINDEX_SOURCE_JDBC_URL、DOCINDEX_SOURCE_JDBC_USER、DOCINDEX_SOURCE_JDBC_PASSWORD、DOCINDEX_SOURCE_DATA_DIR，执行 migrate --from-postgres COLLECTION。自定义模型可调用 JDocIndex.importPostgres。
3. 检查 job get、review get、search 与来源 ID。重签授权，验证后再切流。回滚时先停新端，切回原配置。切流后新写入不会回传旧库。不要同时启用两边的 worker。

迁移前先升级两端任务表。导入保留集合并发与分钟配额及当前窗口计数，不迁移运行中租约。目标已有预算行时拒绝覆盖。导入保留源和任务 UUID、活动版本、快照、冻结产物、向量、复核与恢复记录及请求重放映射。按批验证向量维度、内容和块标识。故障时不发布部分集合。已复制但未登记的文件可能保留，修复后用干净目录重试。已有目标集合拒绝覆盖。旧队列租约、历史投递记录、缓存、扫描清单、密钥和已回收的文件不会迁移。导入后新请求按目标集合检查幂等键。此操作不支持在线双写。

原 scan 和 gc 命令共用 DocumentIndexer.scan、gc。H2 通过共享目录锁串行扫描同一根目录，完成二次清单核对才清理缺失文件。首次迁移后须重新扫描建立清单。gc 先预览，--apply 才清理。活动版本与可重试失败任务保留，已标记 PURGING 的任务可重跑清理。保留期按退休时间或任务创建时间计算。

## H2 backup and restore

使用独占的 H2 本地文件数据库。停写并停止 worker、GC 与扫描后执行 backup --out NEW_DIR。备份包含整个数据库及已登记任务引用的快照和冻结文件，包含敏感内容，必须保护。使用相同版本 H2、相同用户名和密码，指定全新绝对 jdbc:h2:file: 路径以及独立的新数据目录，执行 restore --from DIR。仅从可信来源恢复。校验清单与冻结产物，撤销备份中的授权，再发布数据库文件。恢复完成后重新签发密钥。目标已存在时拒绝覆盖。失败可能留下未登记的数据目录。仅验收普通未加密文件库。

打包命令为 python scripts/release/package-release.py --platform windows-x64 --h2-driver PATH_TO_H2_JAR。独立包使用 JDK 25 classpath lib/*，支持原 SDK 的任务接口。保持原返回类型的二进制名称，不提供直接调用 PostgreSQL 存储实现的能力。仅适用于 H2。

## 发行验收 / Distribution checks

运行 `python scripts/release/check-h2-release.py PATH_TO_ZIP`。只使用解压包的 lib/* 编译原客户端和 UnifiedConsumer，验证 SDK 受理、HTTP worker、CLI 复核、跨进程授权撤销及恢复前后的证据。Linux x64 已在 Docker 断网容器中验收。AUTO_SERVER 需要主机名可解析，断网测试设置 --hostname localhost 与 JAVA_TOOL_OPTIONS=-Dh2.bindAddress=127.0.0.1，仅供同主机访问。单 JVM 可省略 AUTO_SERVER。H2 文件库不用于跨主机共享文件调度。

## 独立源码构建 / Independent build

`./mvnw -pl modules/docindex-task-sdk -am verify` builds the SDK, CLI, HTTP server and H2 worker without the PostgreSQL store, driver, Flyway or db-scheduler. Add H2 2.4.240 to the runtime classpath. Recompile pre-release clients against dev.docindex.task.TaskStore records. The SQL schema and HTTP payloads are unchanged.

- 新调用方使用 `dev.docindex.task.TaskStore`。公共记录、任务操作和 `TaskProvider` 位于 docindex-task-api。
- docindex-task-jdbc 提供 `TaskBackend`、H2 持久队列、文件扫描和维护。为 JDBC 产品实现 `TaskBackend` 后，在 META-INF/services/dev.docindex.app.jdbc.TaskBackend 注册提供者。产品名匹配必须唯一。启动调度器的调用方负责关闭它，连接池和外部线程池仍由宿主关闭。
- docindex-task-sdk 保留原入口与返回类型，连接配置和备份命令支持 H2 与完整发行版的 PostgreSQL 扩展。第三方后端需要自行提供 DataSource 和运维工具。跨库导入需要完整发行版、H2 驱动及独立目标库。
- 升级旧 H2 库须停写并重跑 migrate。发布、删除和扫描清理与 jdi_task_generation_v1 集合版本同事务提交。禁止绕开任务链路原地改写分块。

## 原任务 Lucene 检索 / Task retrieval

[自动增量模式](../integrations/lucene/README.md)使用 LiveLuceneIndex.tasks，首次查询后台建图，发布后只更新变化来源。以下为可选静态快照模式。

Build with `./mvnw -Plucene -pl integrations/lucene -am package`. Add docindex-lucene and Lucene Core 9.12.3 to the SDK classpath. Use a new, private directory on each build. The caller owns each projection and must keep it open until all readers finish.

```java
LuceneProjection.buildTasks(db, config.namespace(), "docs", newPath);
try (var projection = new LuceneProjection(newPath);
     var index = JDocIndex.openWithModel(config, db, model)) {
    index.projection("docs", projection);
    var hits = index.search("docs", "pressure", 10);
    index.projection("docs", null);
}
```

HNSW returns candidates for cosine rescoring. Every query verifies the active generation and reads authorized results from SQL. Stale generations or insufficient visible candidates trigger exact search. Rebuild static projections after publishing or deleting tasks. Live projections refresh asynchronously. Stop old writers and run migrate before upgrading. Generation checks use a scope key lookup after migration. PostgreSQL uses its native retrieval. Only the Java API opts in to this projection.

`TaskScaleTest` uses 100 synthetic published jobs and 100,000 deterministic 64-dimensional vectors in H2 memory by default. See the [10,000-source run](development/audit/06.md) for the mixed workload. Set `-Dtask.scale.file=true` for the [file-backed run](../integrations/lucene/README.md). It times retrieval via the original DocumentIndexer, with 30 exact comparisons and 240 requests across eight threads. Bulk SQL fixtures exclude parsing, inference services and ingest throughput. Its recall measures agreement with exact cosine ranking, not relevance on a labeled corpus.

## JPMS

主构建、Office、PDF 和 Lucene 模块均提供显式 module-info.java。Java 包分别由各自模块拥有。使用 `requires docindex.task.sdk;`，直接使用任务契约时用 `requires docindex.task.api;`。JDBC 的公开类型位于 dev.docindex.app.jdbc，PostgreSQL 提供者位于 dev.docindex.app.pg。部分第三方依赖仍使用自动模块，如 Xberg 和 pgvector。发行打包会检查每个项目 JAR 的 module-info.class，并运行 java --validate-modules。独立 H2 包可运行

```sh
java --module-path lib --add-modules ALL-MODULE-PATH -m docindex.cli/dev.docindex.cli.DocIndexMain migrate
```

`python scripts/release/check-h2-release.py PATH_TO_ZIP --module-path` 验证模块解析、SDK、CLI、HTTP、解析子进程、授权与备份恢复。

The full distribution discovers PostgreSQL through JPMS providers. Use the same module-path command with the full library directory and the PostgreSQL environment. For an offline import add the H2 driver to the module path. Flyway uses a class loader to read db/migration resources. The application module opens this resource path. Build the optional Lucene module with -Plucene and use `requires docindex.lucene;` in a modular Java host.

The app and Ollama white-box tests use the classpath to share package-private fixtures and test-only dependencies. Release tests additionally run the H2 SDK, CLI, HTTP worker, grants, backup and restore on the module path.
