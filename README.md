# ![JDocIndex · Java 文档检索，搜索 pressure 找回 pump.txt 中的原句](docs/assets/jdocindex.svg)

<div align="center">

**中文** · [English](README.en.md) · [快速入门](docs/quickstart.md) · [架构](docs/architecture.md) · [实测报告](docs/benchmarks.md)

</div>

**给 Java 应用加上能回查原文的文档搜索。** JDocIndex 支持 PDF、Word、Excel 和 PowerPoint，可通过 Java SDK、CLI 或 HTTP API 接入。

在示例手册里搜索 `pressure`，你会看到来源键 `pump` 和手册原句。数值仍是 `001.50 bar`，前导零、小数位和单位都在。文件提供足够的定位信息时，还能查到页码、幻灯片或单元格。

## 先试试自己的文档

如果你已经有向量库，或者只想把文件转成 Markdown，用 JDK 25 就能在本地处理。无需启动 Spring、数据库或模型服务。

```java
import dev.docindex.app.JDocIndex;
import java.nio.file.Path;

void main() throws Exception {
    var options = JDocIndex.Options.defaults();
    try (var processor = JDocIndex.processor(options)) {
        var file = Path.of("manual.pdf");
        var output = processor.process(file, Path.of("output"));
        IO.println(output.resolve("document.md"));
    }
}
```

按[本地指南](docs/quickstart.md#java-25)准备发行包。将代码保存为 `Read.java`，与 `manual.pdf` 放在解压目录下，运行 `java -cp "lib/*" Read.java`。输出目录里还有 `chunks.jsonl` 和 `quality-report.json`，可以先检查哪些段落被提取、哪些页面需要复核。

<details>
<summary><strong>想直接体验搜索？用 Docker 跑完整示例</strong></summary>

准备 Python 3.9+、支持 `--wait` 的 Docker Compose v2 和 x86-64 Linux 容器。首次运行会下载镜像、依赖和模型，宿主机无需安装 Java。

```bash
git clone https://github.com/linyshdhhcb/JDocIndex.git
cd JDocIndex
python scripts/demo.py
```

脚本提交示例手册、检查报告、批准发布并执行查询。最后一行应为

```text
[4/4] PUBLISHED. Search: pressure -> pump -> Pump pressure is 001.50 bar.
```

退出时自动清理临时容器和卷。[保留服务和数据](docs/development/compose-quickstart.md)

</details>

## 从一份文件到持续更新的知识库

**扫描页和复杂表格怎么读？** 默认用 Xberg 提取正文。遇到纯图片幻灯片、跨页表格或双栏 PDF，可选用 [OCR 和版面解析](integrations/parsers/README.md)。对页眉、水印等重复内容，可以[按页和位置排除](docs/development/p2-acceptance.md)，保留正文里的同名文字。

**搜到一句话，怎样保留上下文？** [父子分块](examples/consumer/RagConsumer.java)用小段匹配问题，再关联到更完整的段落。也可以按结构、递归或语义切分。产品编号适合 BM25，自然语言问题可以加入向量召回，用 [RRF 融合和重排](docs/development/rag.md)调整结果顺序。

**手册更新，读者会搜到半份新版吗？** [任务链路](docs/jdbc-jobs.md)先冻结输入，记录缺页、截断和 OCR 失败。新版通过检查并发布前，读者仍然检索已生效的版本。

## 十万分块，检索快了多少？

在 10 万个合成分块上，对同一组 30 条查询取前 10 条结果。[Lucene HNSW](integrations/lucene/README.md) 把 P95 延迟从 **136.72 ms 降到 16.18 ms**，与精确检索的结果重合 297/300。

[![精确检索与 Lucene 的延迟及 Top 10 重合率](docs/assets/benchmark-latency.svg)](docs/benchmarks.md)

真实文件也有单独的验收记录。GDPval-CN 的 4 份演示文稿共 118 页，全部能定位到分块。12 份 Word 文档里，9 份进入复核，2 份被拒绝，1 份因页面覆盖不足而失败。

[五种检索策略对照](docs/benchmarks.md#retrieval-quality) · [十万份文本写入与恢复](docs/development/document-benchmark.md) · [全部实测与限制](docs/benchmarks.md)

## 接入现有系统

| 场景 | 可选组件与示例 |
| --- | --- |
| 应用开发 | [Java SDK](examples/consumer/Consumer.java) · [Java 17+ HTTP 客户端](sdk/java/README.md) · [OpenAPI](docindex-task-sdk/src/main/resources/http/openapi.json) · [Python](sdk/python/jdocindex.py) · [Go](sdk/go/client.go) |
| 模型与向量存储 | [本地字符向量、Ollama、OpenAI 兼容嵌入与 HTTP 重排](docs/development/rag.md) · [Qdrant、Milvus、Elasticsearch 适配器](docindex-rag-adapters) |
| AI 框架 | [LangChain4j 与 Spring AI](integrations/ai-retrievers) · [Spring Boot Starter](integrations/spring-boot-starter/README.md) · [Dify 外部知识库](integrations/dify) |
| 部署与运维 | [H2 与 PostgreSQL 任务库及迁移](docs/jdbc-jobs.md) · [集中授权](docs/shared-authorization.md) · [监控与追踪](integrations/observability/README.md) · [离线部署](docs/development/offline-kit.md) |

当前为 `0.1.0-SNAPSHOT` 开发版，API 和存储结构仍可能调整。[变更记录](CHANGELOG.md) · [已知问题](docs/ISSUES.md) · [贡献指南](CONTRIBUTING.md) · [安全报告](SECURITY.md)

自有代码采用 [MIT 许可证](LICENSE)。[第三方依赖](distribution/licenses.tsv)和模型遵循各自许可。
