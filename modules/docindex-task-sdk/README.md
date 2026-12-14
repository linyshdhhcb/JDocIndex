# docindex-task-sdk

modules · [Architecture](../../README.md)

Public types include ArchiveFiles, DatabaseExtension, H2Archive, IndexDatabase, JDocIndex, OllamaJobs, ProgressSubscription, XbergWorkerMain. See the local [POM](pom.xml) for scopes and optional dependencies.

Build from the repository root with JDK 25.

```sh
mvn -Poffice,pdf-evidence -pl modules/docindex-task-sdk -am test
```

Related artifacts include docindex-task-jdbc, docindex-embedding-ollama, docindex-parser-xberg.
