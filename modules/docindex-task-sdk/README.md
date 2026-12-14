# docindex-task-sdk

modules · [Architecture](../../README.md)

Public types include ArchiveFiles, DatabaseExtension, H2Archive, IndexDatabase, JDocIndex, OllamaJobs, ProgressSubscription, XbergWorkerMain. See the local [POM](pom.xml) for scopes and optional dependencies.

Build from the repository root with JDK 25.

```sh
mvn -Poffice,pdf-evidence -pl modules/docindex-task-sdk -am test
```

Related artifacts include docindex-task-jdbc, docindex-embedding-ollama, docindex-parser-xberg.

## 无数据库的文本修订队列

```java
try (var queue = new FileRevisionQueue(spool, store, Splitters.recursive(512));
     var worker = JDocIndex.worker(queue)) {
    queue.put("manual", 1, text);
    worker.start();
    // 在宿主服务存活期间保留 worker，关闭后尚未处理的文件会在下次启动时重放。
    serveUntilShutdown();
}
```

宿主提供独占目录和绑定单个集合的 RevisionStore。请固定分块配置，先关闭 Worker，再关闭队列和存储。每个来源只允许一个待确认的修订，序列化后最多 8 MiB。以同一版本重放相同内容必须幂等。任务文件包含明文，请限制目录访问。文件损坏时保留现场，停写后从可信备份恢复。需要原文件解析、人工审批或共享授权的场景沿用数据库任务链路。
