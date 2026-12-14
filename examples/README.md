# Runnable examples

| Goal | Entry point |
| --- | --- |
| Submit a local document with the Java SDK | [Consumer.java](consumer/Consumer.java) · [sample text](consumer/example.txt) |
| Process a document in stages | [Stages.java](consumer/Stages.java) |
| Reopen two tenants and verify authorized Lucene and advanced search | [TenantSearch.java](TenantSearch.java) |
| Use the retrieval API | [RagConsumer.java](consumer/RagConsumer.java) |
| Start with the public Maven preview | [Spring Boot example](spring-boot/pom.xml) · [Embedded and HTTP guide](../integrations/spring-boot-starter/README.md) |
| Test locally installed reactor modules | [Consumer POM](maven-host/pom.xml) |

Use JDK 25 for embedded examples. Follow the [quickstart](../docs/quickstart.md) for environment setup and the [guide](../docs/guide.md) for invocation details.

## Find an exact value across languages

From the repository root, run the [source search](consumer/SourceSearch.java) without external services.

```sh
mvn -pl modules/docindex-rag -am compile
java -cp modules/docindex-rag/target/classes examples/consumer/SourceSearch.java
```

Expected output is `pump.txt@7 额定压力 001.50 bar`. The example fails if the original value, source, parent passage or matching expansion changes.

## Two tenants, one H2 task database

Use JDK 25 and the extracted H2 development ZIP. From the repository root, compile the optional integration with `mvn -Plucene -pl integrations/lucene -am compile`. Set `JDI_HOME` to the extracted H2 directory.

PowerShell

```powershell
java -cp "$env:JDI_HOME/lib/*;integrations/lucene/target/classes;$HOME/.m2/repository/org/apache/lucene/lucene-core/9.12.3/lucene-core-9.12.3.jar" examples/TenantSearch.java
```

Linux

```sh
java -cp "$JDI_HOME/lib/*:integrations/lucene/target/classes:$HOME/.m2/repository/org/apache/lucene/lucene-core/9.12.3/lucene-core-9.12.3.jar" examples/TenantSearch.java
```

The example creates a fresh temporary directory and prints its path. It publishes two generated documents under the same source key, closes the database, reopens it, attaches Lucene, checks a filtered hybrid query and revokes each grant. Expect `north verified` and `south verified` in either order. The generated data stays in the printed directory for inspection. Only generated fixtures are auto-approved. Never reuse the approval loop on untrusted inputs.
