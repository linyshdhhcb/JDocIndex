# docindex-core

modules · [Architecture](../../README.md)

Public types include DocumentCleaner, ForkedTextParser, FrozenIndexDocument, HeadingChunker, LocalDocumentProcessor, LocalInputSnapshotStore, MarkdownIrParser, ParserFiles, ParserProcessRunner, ParserTimeoutException. See the local [POM](pom.xml) for scopes and optional dependencies.

Build from the repository root with JDK 25.

```sh
mvn -Poffice,pdf-evidence -pl modules/docindex-core -am test
```

Related artifacts include docindex-api.
