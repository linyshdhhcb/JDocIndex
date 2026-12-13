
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
