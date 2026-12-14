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
| 413 BODY_TOO_LARGE | 缩小输入 |
| 429 BUSY / COLLECTION_LIMIT | 并发或分钟预算用尽，退避并保留原幂等键 |
| 500 RESPONSE_TOO_LARGE | 降低返回数量 |
| 503 SERVICE_UNAVAILABLE | 核对存储与上游状态，先查任务再重试 |

运行 `python scripts/check/diagnostics.py` 只输出配置存在性。指定 `--classpath "<解压目录>/lib/*"` 会实际运行 doctor，连接配置的数据库与模型，检查 JDK、目录、迁移、解析器与 OCR 语言。探测可能消耗模型额度。输出为固定布尔字段，失败时退出 1。JdbcJobs 的 DEBUG 日志按 parse 和 index 输出纳秒耗时和异常标记。管理员在任务数据库中按命名空间绑定参数查询当前积压与失败数。历史失败重试后状态会变化。

```sql
SELECT j.stage, COUNT(*) AS jobs
FROM jdi_job_v1 j JOIN jdi_catalog_v1 c ON c.scope_id = j.scope_id
WHERE c.ns = ? AND j.stage IN ('READY','RUNNING','REVIEW_REQUIRED','FAILED')
GROUP BY j.stage
```
