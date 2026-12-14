# docindex-parser-office

parsers · [Architecture](../../README.md)

Public types include FormulaAudit, PoiWorkbookEvidenceReader. See the local [POM](pom.xml) for scopes and optional dependencies.

Build from the repository root with JDK 25.

```sh
mvn -Poffice,pdf-evidence -pl parsers/docindex-parser-office -am test
```

Related artifacts include docindex-api.
