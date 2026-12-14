# docindex-task-jdbc

modules · [Architecture](../../README.md)

Public types include H2Tasks, IndexPipeline, JdbcCatalog, JdbcJobs, JdbcScan, JobArtifacts, JobEmbeddings, ManagedFiles, OcrProfile, PythonParser. See the local [POM](pom.xml) for scopes and optional dependencies.

Build from the repository root with JDK 25.

```sh
mvn -Poffice,pdf-evidence -pl modules/docindex-task-jdbc -am test
```

Related artifacts include docindex-task-api, docindex-core, docindex-rag-jdbc.
