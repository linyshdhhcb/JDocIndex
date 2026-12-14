# HTTP 与任务运维

以下为服务进程的环境变量。显式环境值覆盖默认值，越界导致启动失败。共享授权使用服务配置的命名空间和校验通过的集合名，各副本独立计数。管理员令牌仍受全局限制。多副本全局限额需在入口统一实施。

| DOCINDEX_ 后缀 | 默认 | 范围 |
|---|---:|---|
| HTTP_CONCURRENCY | 8 | 1–1024 |
| HTTP_JSON_BYTES | 65536 | 256–16777216 |
| HTTP_RESPONSE_BYTES | 16777216 | 256–268435456 |
| HTTP_TIMEOUT_SECONDS | 60 | 1–3600 |
| COLLECTION_CONCURRENCY | 0 | 0–1024 |
| COLLECTION_RPM | 0 | 0–1000000 |

集合限额默认关闭。RPM 按首次通过时起算固定 60 秒。单实例最多维护 4096 个活跃桶，满时拒绝新增。其他配置见[指南](guide.md)。

| HTTP 错误 | 触发与处置 |
|---|---|
| 400 INVALID_REQUEST | 参数或 JSON 不合法，修改后再发 |
| 401 UNAUTHORIZED / 403 FORBIDDEN | 核对集合、密钥有效期和动作授权 |
| 413 BODY_TOO_LARGE | 缩小输入 |
| 429 BUSY / COLLECTION_LIMIT | 并发或分钟预算用尽，退避并保留原幂等键 |
| 500 RESPONSE_TOO_LARGE | 降低返回数量 |
| 503 SERVICE_UNAVAILABLE | 核对存储与上游状态，先查任务再重试 |

运行 python scripts/check/diagnostics.py 仅导出配置存在性。JdbcJobs 的 DEBUG 日志按 parse 和 index 输出纳秒耗时和异常标记。管理员在任务数据库中按命名空间绑定参数查询当前积压与失败数。历史失败重试后状态会变化。

```sql
SELECT j.stage, COUNT(*) AS jobs
FROM jdi_job_v1 j JOIN jdi_catalog_v1 c ON c.scope_id = j.scope_id
WHERE c.ns = ? AND j.stage IN ('READY','RUNNING','REVIEW_REQUIRED','FAILED')
GROUP BY j.stage
```
