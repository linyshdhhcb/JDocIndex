
# JDBC 任务后端 / JDBC job backend

在 Java SDK 中可用 H2 2.4.240 文件库运行任务。由宿主提供驱动、专用 DataSource、受保护的共享数据目录和定期调用 runNext 的执行器。构造函数不创建表或线程。保持默认 PostgreSQL 和 CLI 入口不变。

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

The H2 path shares the supervised Xberg parser and frozen evidence checks with the PostgreSQL processor. Provision the database separately, keep the same pipeline and model identity across workers, and schedule runNext in the host. A false return means no dispatch was acquired on that poll. Use a dedicated account and protect the directory. Do not trust caller-provided tenant or reviewer names. This path does not migrate existing PostgreSQL data, provide the PostgreSQL maintenance CLI, or garbage-collect old generations. Back up the database and artifacts together while idle.

The [portable test](../scripts/PortableJobs.java) requires the SDK, H2 and JDK 25 with preview and native access. Exclude the PostgreSQL store, JDBC driver, Flyway, db-scheduler and scheduler adapter from the runtime classpath. The test rejects a classpath containing the original store or scheduler.

客户端通过 [jobs.authorized(token)](shared-authorization.md) 使用集中授权。原始 jobs 对象仅用于可信宿主和后台工作者。

PostgreSQL 17 也通过了 [同一 JDBC 任务后端的冒烟测试](../integrations/lucene/README.md)。新任务表和原 PostgreSQL 调度表彼此独立，切换 API 不会自动转移任务。

## 原 SDK / Existing SDK

JDocIndex.migrate、open、openWithModel、worker、workerWithModel 自动识别 H2 与 PostgreSQL。H2 先执行 migrate，再在 DocumentIndexer.createCollection 注册模型。已有同名 JdbcJobs 需使用相同模型注册。原 PostgreSQL 默认保留 Flyway、outbox 与 db-scheduler。构造时不连接数据库。UnifiedIT 使用 H2 文件库验证订阅、重启、重复复核、发布、删除。为兼容原 Java 方法签名，返回类型仍在 store-postgres JAR 中。

## CLI 与 HTTP

将 H2 2.4.240 的驱动 JAR 加入运行时 classpath。设置 DOCINDEX_JDBC_URL 为 jdbc:h2:file:/absolute/path/index;AUTO_SERVER=TRUE，设置 DOCINDEX_JDBC_USER、DOCINDEX_JDBC_PASSWORD、DOCINDEX_DATA_DIR 与 DOCINDEX_EMBEDDING_PROVIDER=local。数据库放在数据目录外。多进程使用完全相同的配置。在原命令上依次执行 migrate、collection create docs、serve --worker。也可独立运行 worker。ingest、job、review、search 和 source delete 与 HTTP 共用 DocumentIndexer 和同一队列。PostgreSQL URL 保持原语义。不要接受请求提供的 JDBC URL。
