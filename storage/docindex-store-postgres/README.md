# docindex-store-postgres

storage · [Architecture](../../README.md)

Public types include PostgresCollections, PostgresEmbeddingCache, PostgresHashes, PostgresIndexWork, PostgresIngestRequests, PostgresMaintenance, PostgresOutbox, PostgresScan. See the local [POM](pom.xml) for scopes and optional dependencies.

Build from the repository root with JDK 25.

```sh
mvn -Poffice,pdf-evidence -pl storage/docindex-store-postgres -am test
```

Related artifacts include docindex-api.
