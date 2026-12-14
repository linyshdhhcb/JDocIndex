# JDBC 向量检索加速 / Lucene HNSW

在 JDK 25 下执行 `mvn -Plucene -pl integrations/lucene -am verify`。仅启用该 profile 时构建 docindex-lucene。宿主显式依赖此模块，默认 SDK、CLI 和 JDBC 精确检索均无需 Lucene。

## 自动增量更新 / Live projection

```java
try (var live = LiveLuceneIndex.tasks(db, config.namespace(), "docs", privatePath);
     var sdk = JDocIndex.openWithModel(config, db, model)) {
    sdk.projection("docs", live);
    var hits = sdk.search("docs", "pressure", 10);
}
try (var live = LiveLuceneIndex.rag(db, catalog, otherPrivatePath)) {
    var hits = catalog.accelerated(live).search("pressure", 10);
}
```

首次查询触发后台建图。建图期间版本不匹配时使用精确检索。之后查询检测版本，只向 Lucene 提交变化的来源。任务表使用已发布任务 UUID，JdbcRagIndex 使用来源修订号与指纹。删除和替换使用来源字段删除旧向量。来源清单与索引原子提交，重启可直接复用。查询端读锁允许并发检索，写锁用于切换读取器和关闭。使用专属目录，不与静态快照混用。每个副本用自己的本地目录，宿主关闭前等待在途查询结束。

The first query after publication schedules a background refresh. Queries use exact search until a matching reader is available. Call refresh() to warm it before serving traffic. The builder requires read access to the entire scope. SQL checks current permissions and versions before returning evidence. The manifest scales with the number of sources. Lucene may merge segments internally. A virtual thread handles each coalesced refresh. Close the index after draining requests.

## 静态投影 / Immutable snapshot

原任务表使用 `LuceneProjection.buildTasks(db, namespace, collection, path)` 和 `DocumentIndexer.projection(collection, snapshot)`。[构建示例与性能边界](../../docs/jdbc-jobs.md)包括 10 万合成分块验收方法。任务库升级前停写，运行迁移建立 jdi_task_generation_v1，授予读端查询权限与写端读写权限。

## JdbcRagIndex

升级时停止旧写端，使用管理员账号重跑 `JdbcRagIndex.install(db)`，授予写端对 jdi_generation_v1 的读写权限，读端只读。保留原始数据。旧库在首次真实变更前没有版本标记，继续使用精确检索。禁止直接改表或混用旧写端。构建账户须能读取该范围全部向量，快照按敏感数据保护，目录不可由请求方指定。

```java
// Build once during a quiet period. Choose a new, nonexistent directory each time.
LuceneProjection.build(adminDb, catalog.scopeId(), newDirectory);
try (var projection = new LuceneProjection(newDirectory)) {
    var authorized = keys.authenticate(token);
    var hits = authorized.accelerated(projection).search(query, 10);
}
```

Reuse one reader across requests for the same catalog. Publish only completed builds, swap readers in the host and close the previous reader after requests drain. Discard failed build directories. A write changes a random generation tag in the same transaction as the rows. A concurrent change during construction rejects the build. A stale tag, missing candidate, insufficient candidates or denied candidate triggers exact search. A different scope fails binding. Reader I/O failures propagate. Monitor build freshness and query latency. Rebuild after writes to restore acceleration. This is an immutable snapshot for read-heavy collections, limited to 1024 dimensions. Larger models should use exact search or a compatible vector store. Do not truncate embeddings.

## 2026-12-13 本机测量

Windows x64，JDK 25，H2 文件库，100 份文档共 100,000 个分块，64 维固定种子随机向量。30 个未入库查询交替走 JDBC 精确扫描和 HNSW，逐项比较前十条证据与分数。并发测试另用 8 个线程执行 240 次查询。延迟单位为毫秒。

| 运行 | 精确 P50 / P95 | 加速 P50 / P95 | Recall@10 | 并发 QPS / P95 |
| --- | --- | --- | --- | --- |
| 独立 JVM，768 MiB 堆上限 | 308.11 / 527.78 | 16.14 / 41.15 | 296/300 | 389.6 / 28.98 |
| 全量 mvn -Plucene verify | 143.88 / 151.31 | 11.29 / 17.73 | 296/300 | 537.6 / 24.00 |
| Maven ScaleTest | 252.85 / 348.02 | 17.94 / 34.09 | 296/300 | 338.8 / 32.64 |

These measurements include local encoding and catalog access. They exclude remote inference, network database latency and snapshot build time. The graph explores at least 512 neighbors and returns up to twice the requested count for JDBC checks. Approximate retrieval can miss evidence. Use the default exact path when completeness matters. Source isolation, cross-tenant rejection and post-build insertion and deletion are asserted separately. This test does not measure ingestion of 100,000 files or relevance on natural language queries.

## PostgreSQL 17

PostgresCheck.java uses the SDK runtime classpath plus integrations/lucene/target/classes and lucene-core 9.12.3. Set DOCINDEX_TEST_JDBC_URL, DOCINDEX_TEST_JDBC_USER and DOCINDEX_TEST_JDBC_PASSWORD for a disposable test database with CREATE SCHEMA permission. Run `java --enable-preview --enable-native-access=ALL-UNNAMED --source 25 -cp "$cp" integrations/lucene/PostgresCheck.java` from the project root. The check creates a random schema, submits a real Xberg job through a scoped grant, approves and publishes it, builds a separate multi-page vector snapshot, replaces its source, checks revocation on both handles and drops the schema. This verifies interoperability, not PostgreSQL throughput.

## 原任务文件库实测 / File-backed task benchmark

```sh
./mvnw -Plucene -pl integrations/lucene -am -Dtest=TaskScaleTest,TaskProjectionTest -Dsurefire.failIfNoSpecifiedTests=false -Dtask.scale.file=true test
```

2026-12-14，在 Windows x64、JDK 25、H2 2.4.240 文件库和 Lucene 9.12.3 上运行。构建目录中没有 PostgreSQL 模块。100 个已发布任务按 SQL 批量装入 100,000 个合成分块，向量为 64 维。启用自动增量模式，数据装载 0.87 秒，建图 33.08 秒。30 次查询以 SDK 精确余弦结果作为对照。

| DocumentIndexer.search | P50 ms | P95 ms | 与精确前十重合 |
| --- | ---: | ---: | ---: |
| 精确 | 93.98 | 175.72 | 300/300 |
| Lucene + SQL | 10.34 | 11.95 | 297/300 |

另测 8 线程 240 次查询，757.6 QPS，P95 13.28 毫秒。结果只描述本次运行，受文件缓存、并发负载和图构建影响。未计入远程模型延时。TaskProjectionTest 独立使用真实解析器、文件库和 worker，覆盖待审、换版、新来源和删除。

完整模块化后的独立源码构建复跑同一文件库测试，精确 P95 251.82 ms，加速 P95 24.05 ms，8 线程 463.5 QPS。全量回归使用内存库，分别为 314.59 ms、30.30 ms、221.5 QPS。三次重合均为 297/300。运行期间存在其他工作负载，不能据此推断存储介质之间的性能差异。
