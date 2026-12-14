
# 共享授权 / Shared grants

由管理员在同一个可信数据库执行 JdbcRagIndex.install(db) 和 JdbcRagKeys.install(db)。各副本使用相同模型身份、同一个可读写主库，不连接有复制延迟的读库。数据库时间决定过期。生产部署限制授权表写权限，仅签发端可写，查询端只读。使用 TLS、受保护的连接池与独立部署身份。

```java
var issuer = new JdbcRagKeys(adminDb, model);
var policy = new JdbcRagKeys.Policy(Set.of(JdbcRagIndex.Action.QUERY),
    Map.of("pump", Set.of(JdbcRagIndex.Action.SEARCH)));
var issued = issuer.issue("tenant-a", "books", policy, Instant.now().plusSeconds(900));
var verifier = new JdbcRagKeys(replicaDb, model);
server.createContext("/retrieval", new DifyKnowledge("books", verifier, 32));
// After the key has been delivered securely and used
issuer.revoke(issued.id());
```

QUERY 允许发起查询，SEARCH 决定来源能否进入候选，PUT 和 DELETE 独立授权。来源覆盖集合替换默认权限。修改权限时撤销旧密钥并重新签发。数据库只保存随机令牌摘要、作用域、策略和时间。撤销保留审计时间。鉴权失败不回退至本地授权。撤销提交前已经开始的事务可能完成。

Each replica rechecks the shared grant before inference and within the index transaction. No per-row remote lookup or TTL cache is used. A previously bound handle cannot initiate another operation after revocation. SharedGrantTest uses two JVMs and H2 TCP on loopback. This is the standalone retrieval endpoint, separate from the workflow HTTP example.

## JDBC 任务 / Job clients

在任务数据库上执行 JdbcRagKeys.install。先升级所有读取策略的进程，再签发包含 JOB_* 的密钥。旧版枚举无法解析新动作。任务和 RAG 授权相互独立，即使两者使用相同的模型和集合。将宿主的原始 JdbcJobs 留在可信服务内部，给请求绑定 jobs.authorized(token)。在提交前把上传文件保存到宿主管理的目录，严禁直接使用调用方指定的服务器文件路径。

```java
var policy = new JdbcRagKeys.Policy(Set.of(JOB_QUERY),
        Map.of("pump", Set.of(JOB_SEARCH, JOB_STATUS)));
var issued = issuer.issue("tenant", "manual", policy, Instant.now().plusSeconds(600));
var client = jobs.authorized(issued.token());
var evidence = client.search("pressure", 5);
```

Use static imports from JdbcRagIndex.Action. JOB_QUERY gates inference, JOB_SEARCH filters rows before scoring. Grant JOB_SUBMIT, JOB_DELETE, JOB_STATUS, JOB_REVIEW, JOB_CANCEL and JOB_RETRY separately per source. Review stores the issuing credential UUID and ignores the caller's actor label. Client handles cannot dispatch jobs or rebind. Revocation blocks subsequent operations on existing handles but does not cancel accepted work. Use a dedicated host identity to run workers. Unbound SDK handles and HTTP in static-token mode remain privileged. Never publish them as a multi-tenant endpoint.

## 原任务 API / Original task clients

可信管理员显式调用 JdbcRagKeys.install(db)，通过 index.jobKeys("docs").issue(namespace, "docs", policy, expiry) 签发，使用 jobKeys 的 revoke(id) 撤销。Java 请求用 index.authorized("docs", token)，请求结束后关闭该句柄。原 PostgreSQL 和 H2 均支持。禁用共享凭据创建集合或再次签发密钥。

服务端显式设置 DOCINDEX_HTTP_AUTH=jdbc。每个业务请求带 Authorization: Bearer 与 X-Collection，使用 JOB_* 权限。该模式不会回退到 DOCINDEX_HTTP_TOKEN。默认 static 模式保留旧单令牌行为。部署在 TLS 终止代理之后。命令行和原始 SDK 对象作为可信管理员使用。已获准的在途操作可能在撤销后完成。PostgreSQL 在查询 LIMIT 前应用来源权限。

Python 使用 `Client(url, token, collection="docs")`，Go 使用 `bound, err := client.WithCollection("docs")`。用绑定后的客户端读取任务状态、审核、取消和重试。搜索与提交也必须使用同一集合。

## 跨副本请求预算 · Shared HTTP quotas

升级所有节点前，先在同一任务主库重复执行 JdbcRagKeys.install(db) 以创建 jdi_budget_v1 与 jdi_permit_v1。运行 HTTP 的数据库角色需要这两张表的读写权限，授权表只需读取。所有副本必须使用同一主库与一致的集合名称。不同令牌共享同一命名空间和集合的请求预算。

```java
var keys = index.jobKeys("docs");
keys.configureQuota(namespace, "docs", 4, 120);
```

以上由受信任的管理员执行。设置两个零会显式取消限制。额度变更不会取消已进入的请求。集合限流作用于共享 HTTP 模式，单管理员令牌、CLI、直接 SDK 调用不自动消耗配额。自建 HTTP 网关可对已授权 DocumentIndexer 调用 reserveRequest 并用 try-with-resources 释放。返回 null 时拒绝请求；处理长请求应定期续租。详见[运维手册](operations.md)。

All shared HTTP replicas must use the same writable primary database. A shared lease limits concurrent requests per namespace and collection. Re-run schema installation before upgrading and configure quotas centrally. The process-wide HTTP limit remains local.
