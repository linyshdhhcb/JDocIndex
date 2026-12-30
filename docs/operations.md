# HTTP 与任务运维

以下为服务进程的环境变量。显式环境值覆盖默认值，越界导致启动失败。共享授权使用服务配置的命名空间和校验通过的集合名，同一主库上的多个副本共用集合计数。管理员令牌同样受集合预算限制。SDK 和 CLI 使用相同的集合环境变量。

| DOCINDEX_ 后缀 | 默认 | 范围 |
|---|---:|---|
| HTTP_CONCURRENCY | 8 | 1–1024 |
| HTTP_JSON_BYTES | 65536 | 256–16777216 |
| HTTP_RESPONSE_BYTES | 16777216 | 256–268435456 |
| HTTP_TIMEOUT_SECONDS | 60 | 1–3600 |
| COLLECTION_CONCURRENCY | 0 | 0–1024 |
| COLLECTION_RPM | 0 | 0–1000000 |

集合限额默认关闭。RPM 按首次通过时起算固定 60 秒。升级时先执行任务库迁移，PostgreSQL 和 H2 均支持。对所有调用端授权预算表和租约表读写权限，授权凭据表仍可只读。各副本环境默认值应一致。管理员通过 index.jobKeys("docs").configureQuota(namespace, "docs", 4, 120) 统一覆盖默认值，两个参数分别为并发和每分钟请求数。超过限额 SDK 抛出 JDocIndex.CollectionLimit，CLI 退出码 75，HTTP 返回 429，数据库故障返回 503。并发租约 90 秒过期，每 30 秒续租。网络分区时已运行的外部操作不保证即时终止。其他配置见[指南](guide.md)。

| HTTP 错误 | 触发与处置 |
|---|---|
| 400 INVALID_REQUEST | 参数或 JSON 不合法，修改后再发 |
| 401 UNAUTHORIZED / 403 FORBIDDEN | 核对集合、密钥有效期和动作授权 |
| 409 SNAPSHOT_MISMATCH | 严格检索的来源清单或版本已变化。丢弃本轮结果，重新授权后从第一批开始 |
| 413 BODY_TOO_LARGE | 缩小输入 |
| 429 BUSY / COLLECTION_LIMIT | 并发或分钟预算用尽，退避并保留原幂等键 |
| 500 RESPONSE_TOO_LARGE | 降低返回数量 |
| 503 SERVICE_UNAVAILABLE | 核对存储与上游状态，先查任务再重试 |
| 503 VECTOR_UNAVAILABLE | 查询向量端点明确暂不可用。仅在原授权和完整来源仍有效时，调用方可独立选择纯词法检索。其他 503、权限错误、超时和断链均不能据此降级 |

运行 `python scripts/check/diagnostics.py` 只输出配置存在性。指定 `--classpath "<解压目录>/lib/*"` 会实际运行 doctor，连接配置的数据库与模型，检查 JDK、目录、迁移、解析器与 OCR 语言。探测可能消耗模型额度。输出为固定布尔字段，失败时退出 1。JdbcJobs 的 DEBUG 日志按 parse 和 index 输出纳秒耗时和异常标记。管理员在任务数据库中按命名空间绑定参数查询当前积压与失败数。历史失败重试后状态会变化。

```sql
SELECT j.stage, COUNT(*) AS jobs
FROM jdi_job_v1 j JOIN jdi_catalog_v1 c ON c.scope_id = j.scope_id
WHERE c.ns = ? AND j.stage IN ('READY','RUNNING','REVIEW_REQUIRED','FAILED')
GROUP BY j.stage
```

## 从已发布文档检索

将下面的 UTF-8 JSON 保存为 `plan.json`，运行 `docindex search --plan plan.json`。CLI 限制为 64 KiB。HTTP 客户端使用相同 JSON 请求 `POST /v1/search/advanced`，同时发送部署要求的授权头。示例只查询来源键为 `pump` 的文档，使用自己的来源键或去掉 `sources` 才能扩大范围。

```json
{
  "collection": "docs",
  "query": "压力",
  "expansions": ["pressure"],
  "sources": ["pump"],
  "minimumGeneration": 1,
  "limit": 5,
  "window": 50,
  "lexical": 1,
  "vector": 1,
  "neighbors": 1
}
```

检查结果中的 `hit.sourceKey`、`hit.generation`、`trace` 和 `context`。空结果先检查文档是否已发布、来源授权与代际过滤。高级检索会在授权快照上计算各路得分。若只需向量检索，H2 宿主可加载 `docindex-lucene`、`lucene-core` 后设置 `DOCINDEX_LUCENE_DIR`，也可调用 `enableProjections(path)`。每个进程使用独立目录。首次查询需要建图，刷新期间可能回到精确查询。参考[双租户示例](../examples/README.md)。

独立目录和任务目录的精确扫描缓存分别使用 `-Ddocindex.scan.mib`、`-Ddocindex.task.scan.mib`，每个实例默认估算 64 MiB。Lucene 单段、无删除、归一化投影可在每个读取器上另存向量，`-Ddocindex.lucene.resident.mib` 默认 32 MiB，超限回到普通 Lucene 查询。三者分别设置为 0 可禁用对应缓存。建图时写入缓冲刷新阈值 96 MiB。按并行建图数和刷新时新旧读取器共存预留堆内存，这些阈值不限制进程总内存。授权与代际仍逐次校验。

JDK 25 完整运行时可选用 `--add-modules=jdk.incubator.vector` 加速上述常驻向量点积。该模块仍在孵化，默认无需启用。候选排序可能受浮点舍入影响，返回结果用数据库原始向量重算。

新建 Lucene 图使用 32 个最大连接和构建宽度 100。图文件与初建成本可能增加。原有图沿用旧搜索宽度。若需切换，保留旧目录，指定独立空目录重建，核对检索后再切换路径。

## PDF 页缓存与数据边界

启用 Xberg 本地 OCR 后，将 `DOCINDEX_PDF_CACHE_DIR` 指向预先建立、仅当前服务账户可写的私有目录。缓存包含明文，每个信任域单独部署，配置磁盘限额和保留期。停写后可清除缓存，后续请求会重做 OCR。变更 PDF、解析配置或图像都会导致对应条目失效。未识别页仍由质量门禁拦截。

Windows 本地 RagIndex 通过 Win32 强制刷新目录元数据。模块启动时添加 `--enable-native-access=docindex.rag.adapters`，类路径使用 `--enable-native-access=ALL-UNNAMED`。目录无法刷新时写入报错，请先重新打开并核对状态。

## 向量核对和恢复

在独占目录和专属向量集合上先调用 `RagIndex.verifyVectors(false)`，核对缺失、方向异常和孤立向量。该操作会重新计算嵌入，远程模型可能收费。备份后才使用 `verifyVectors(true)`，它会清理孤立点。修复后再次核对，并以实际查询验证来源与代际。

跨库迁移前停写，备份数据库、快照、产物和模型身份。在隔离目标恢复后核对任务状态、配额、撤销和查询结果。先运行 migrate 升级两端结构。PostgreSQL → H2 使用 `migrate --from-postgres COLLECTION` 导入空目标，包含待复核任务。H2 → PostgreSQL 使用包含 H2 驱动和 PostgreSQL 扩展的 CLI 执行 `migrate --from-h2 COLLECTION`，或使用 `JDocIndex.syncH2`。源端使用 DOCINDEX_SOURCE_JDBC_URL、DOCINDEX_SOURCE_JDBC_USER、DOCINDEX_SOURCE_JDBC_PASSWORD、DOCINDEX_SOURCE_DATA_DIR，目标使用常规配置。使用不同数据目录。目标集合需提前创建并与源端模型指纹相同。

反向同步只复制当前已发布修订、删除标记、关联审核和配额。先排空两端队列并停写，在同一专用目标可重复执行，仅传输变更修订。目标自行写入、待审或配额不一致时拒绝同步。失败时目标事务回滚，已复制但未引用的文件可供下次校验复用。校验通过前保留旧库只读。目标开放写入后，请先停写并导入新的空 H2 库，验证后切回。历史请求别名、全部审计历史及访问令牌不属于镜像范围，重新签发并验证权限。
