# Runnable examples

| Goal | Entry point |
| --- | --- |
| Submit a local document with the Java SDK | [Consumer.java](consumer/Consumer.java) · [sample text](consumer/example.txt) |
| Process a document in stages | [Stages.java](consumer/Stages.java) |
| Use the retrieval API | [RagConsumer.java](consumer/RagConsumer.java) |
| Embed in a Maven application | [Consumer POM](maven-host/pom.xml) |

Use JDK 25 for embedded examples. Follow the [quickstart](../docs/quickstart.md) for environment setup and the [guide](../docs/guide.md) for invocation details.

## Find an exact value across languages

From the repository root, run the [source search](consumer/SourceSearch.java) without external services.

```sh
mvn -pl modules/docindex-rag -am compile
java -cp modules/docindex-rag/target/classes examples/consumer/SourceSearch.java
```

Expected output is `pump.txt@7 额定压力 001.50 bar`. The example fails if the original value, source, parent passage or matching expansion changes.
