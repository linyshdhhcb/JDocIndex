# docindex-rag-adapters

modules · [Architecture](../../README.md)

Public types include ChunkExport, DifyKnowledge, RagIndex. See the local [POM](pom.xml) for scopes and optional dependencies.

Build from the repository root with JDK 25.

```sh
mvn -Poffice,pdf-evidence -pl modules/docindex-rag-adapters -am test
```

Related artifacts include docindex-rag-jdbc, docindex-embedding-openai, docindex-rerank-http, docindex-vector-pgvector, docindex-vector-qdrant, docindex-vector-milvus, docindex-vector-elasticsearch, docindex-http-json.
