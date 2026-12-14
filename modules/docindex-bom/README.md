# docindex-bom

modules · [Architecture](../../README.md)

Dependency management for aligned artifacts. See the local [POM](pom.xml) for scopes and optional dependencies.

Build from the repository root with JDK 25.

```sh
mvn -Poffice,pdf-evidence -pl modules/docindex-bom -am test
```

Related artifacts include docindex-rag-jdbc, docindex-cli, docindex-worker, docindex-server, docindex-rerank-http, docindex-embedding-openai, docindex-vector-elasticsearch, docindex-vector-milvus.
