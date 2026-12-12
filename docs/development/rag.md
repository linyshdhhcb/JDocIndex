# RAG SDK

## 38–39 模型 / Models

JDK 25，使用项目 BOM 的 dev.docindex:docindex-rag。内核无运行依赖。按需加入 docindex-rag-adapters（Jackson）或 docindex-embedding-ollama。版本与仓库一致。以下示例使用 java.util、java.net、java.net.http、java.time、dev.docindex.rag 及 dev.docindex.rag.adapters。

Use the BOM with dev.docindex:docindex-rag on JDK 25. Add the Jackson adapters or native Ollama module only when needed. The host owns the HTTP client. Embeddings are ordered, finite, nonzero and dimension checked.

```java
var local = EmbeddingModel.characterNgrams(512);
var vectors = local.embed(List.of("索引", "retrieval"));
try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
    var endpoint = new JsonEndpoint(URI.create("http://127.0.0.1:11434/v1/"),
            http, System.getenv("MODEL_KEY"), Duration.ofSeconds(30), 2);
    var model = OpenAiModels.open(endpoint, "all-minilm:22m", "deployment-1", 384, 16);
    var batch = model.embed(List.of("索引", "retrieval"));
}
```

字符二元组是离线词面基线，不具备神经语义能力。自定义编码器用 `new EmbeddingModel(identity, dimensions, batch, encoder)`，encoder 接收一批文本并按原顺序返回 List<List<Float>>。原生 Ollama 使用 dev.docindex.embedding.ollama.OllamaModels.open(client, name, batch)。兼容端点必须固定模型版本，模型别名指向改变时轮换 revision 并重建索引。仅向可信端点发送获准文本。禁用重定向，非本机要求 HTTPS。请求和响应各限 16 MiB，429/502/503/504 最多重试两次，可能增加推理费用。

Character bigrams are lexical features. Provide a batch encoder for custom inference. Native Ollama checks the model digest. Pin compatible deployments and rotate the revision on changes. Send permitted text only to trusted endpoints. Use TLS outside loopback, disable redirects, and size batches below 16 MiB. Up to two retries on 429/502/503/504 can incur additional cost. ModelIT compares both APIs on a real local model, without calling a hosted provider.
