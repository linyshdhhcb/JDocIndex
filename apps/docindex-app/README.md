# docindex-app

apps · [Architecture](../../README.md)

Public types include DirectoryScan, GenerationGc, HostJobExecutor, IndexBackup, IndexJobProcessor, PostgresDatabase, PostgresTasks. See the local [POM](pom.xml) for scopes and optional dependencies.

Build from the repository root with JDK 25.

```sh
mvn -Poffice,pdf-evidence -pl apps/docindex-app -am test
```

Related artifacts include docindex-cli, docindex-server, docindex-rerank-http, docindex-vector-pgvector, docindex-vector-qdrant, docindex-vector-milvus, docindex-vector-elasticsearch, docindex-api.
