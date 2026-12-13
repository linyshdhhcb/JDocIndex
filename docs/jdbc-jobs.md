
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

The H2 path shares the supervised Xberg parser and frozen evidence checks with the PostgreSQL processor. Provision the database separately, keep the same pipeline and model identity across workers, and schedule runNext in the host. A false return means no dispatch was acquired on that poll. Use a dedicated account and protect the directory. Do not trust caller-provided tenant or reviewer names. For migration, garbage collection and backups, use the original SDK or CLI documented below. Back up the database and artifacts together while idle.

The [portable test](../scripts/PortableJobs.java) requires the SDK, H2 and JDK 25 with preview and native access. Exclude the PostgreSQL store, JDBC driver, Flyway, db-scheduler and scheduler adapter from the runtime classpath. The test rejects a classpath containing the original store or scheduler.

客户端通过 [jobs.authorized(token)](shared-authorization.md) 使用集中授权。原始 jobs 对象仅用于可信宿主和后台工作者。

PostgreSQL 17 也通过了 [同一 JDBC 任务后端的冒烟测试](../integrations/lucene/README.md)。新任务表和原 PostgreSQL 调度表彼此独立，切换 API 不会自动转移任务。

## 原 SDK / Existing SDK

JDocIndex.migrate、open、openWithModel、worker、workerWithModel 自动识别 H2 与 PostgreSQL。H2 先执行 migrate，再在 DocumentIndexer.createCollection 注册模型。已有同名 JdbcJobs 需使用相同模型注册。原 PostgreSQL 默认保留 Flyway、outbox 与 db-scheduler。构造时不连接数据库。UnifiedIT 使用 H2 文件库验证订阅、重启、重复复核、发布、删除。为兼容原 Java 方法签名，H2 独立发行包从原源码提取旧返回类型。不要同时加载 job-contracts 与 store-postgres。

## CLI 与 HTTP

独立 H2 发行包已包含 H2 2.4.240 驱动与兼容类型。完整发行包需要将该驱动加入运行时 classpath，跨库迁移请使用完整发行包。设置 DOCINDEX_JDBC_URL 为 jdbc:h2:file:/absolute/path/index;AUTO_SERVER=TRUE，设置 DOCINDEX_JDBC_USER、DOCINDEX_JDBC_PASSWORD、DOCINDEX_DATA_DIR 与 DOCINDEX_EMBEDDING_PROVIDER=local。数据库放在数据目录外。多进程使用完全相同的配置。在原命令上依次执行 migrate、collection create docs、serve --worker。也可独立运行 worker。ingest、job、review、search 和 source delete 与 HTTP 共用 DocumentIndexer 和同一队列。PostgreSQL URL 保持原语义。不要接受请求提供的 JDBC URL。

## PostgreSQL 17 → H2 离线迁移 / Offline cutover

1. 备份并停写源库，停所有调度器、扫描与维护，等待正在处理的任务及取消请求结束。保持源数据目录只读。源库须已升级至 v10。运行账号需有读取与 SHARE 锁权限。
2. 在独立 H2 库及新数据目录设置原命名空间、模型身份和管线选项，执行 migrate。迁移时同时加载 PostgreSQL 与 H2 驱动。设置 DOCINDEX_SOURCE_JDBC_URL、DOCINDEX_SOURCE_JDBC_USER、DOCINDEX_SOURCE_JDBC_PASSWORD、DOCINDEX_SOURCE_DATA_DIR，执行 migrate --from-postgres COLLECTION。自定义模型可调用 JDocIndex.importPostgres。
3. 检查 job get、review get、search 与来源 ID。重签授权，验证后再切流。回滚时先停新端，切回原配置。切流后新写入不会回传旧库。不要同时启用两边的 worker。

导入保留源和任务 UUID、活动版本、快照、冻结产物、向量、复核与恢复记录及请求重放映射。按批验证向量维度、内容和块标识。故障时不发布部分集合。已复制但未登记的文件可能保留，修复后用干净目录重试。已有目标集合拒绝覆盖。旧队列租约、历史投递记录、缓存、扫描清单、密钥和已回收的文件不会迁移。导入后新请求按目标集合检查幂等键。此操作不支持在线双写。

原 scan 和 gc 命令共用 DocumentIndexer.scan、gc。H2 通过共享目录锁串行扫描同一根目录，完成二次清单核对才清理缺失文件。首次迁移后须重新扫描建立清单。gc 先预览，--apply 才清理。活动版本与可重试失败任务保留，已标记 PURGING 的任务可重跑清理。保留期按退休时间或任务创建时间计算。

## H2 backup and restore

使用独占的 H2 本地文件数据库。停写并停止 worker、GC 与扫描后执行 backup --out NEW_DIR。备份包含整个数据库及已登记任务引用的快照和冻结文件，包含敏感内容，必须保护。使用相同版本 H2、相同用户名和密码，指定全新绝对 jdbc:h2:file: 路径以及独立的新数据目录，执行 restore --from DIR。仅从可信来源恢复。校验清单与冻结产物，撤销备份中的授权，再发布数据库文件。恢复完成后重新签发密钥。目标已存在时拒绝覆盖。失败可能留下未登记的数据目录。仅验收普通未加密文件库。

打包命令为 python scripts/package-release.py --platform windows-x64 --h2-driver PATH_TO_H2_JAR。独立包使用 JDK 25 classpath lib/*，支持原 SDK 的任务接口。保持原返回类型的二进制名称，不提供直接调用 PostgreSQL 存储实现的能力。仅适用于 H2。
