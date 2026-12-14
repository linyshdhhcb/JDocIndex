# docindex-cli

apps · [Architecture](../../README.md)

Public types include DocIndexMain, IndexCommands. See the local [POM](pom.xml) for scopes and optional dependencies.

Build from the repository root with JDK 25.

```sh
mvn -Poffice,pdf-evidence -pl apps/docindex-cli -am test
```

Related artifacts include docindex-task-sdk, docindex-server, docindex-worker, docindex-embedding-openai.
