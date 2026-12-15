# ![JDocIndex · Java 文档索引与检索](docs/assets/jdocindex.svg)

<div align="center">

**中文** · [English](README.en.md) · [快速入门](#快速入门) · [独立部署](docs/deployment.md) · [功能模块](#功能模块) · [性能测试](#性能测试) · [文档](docs/README.md)

</div>

**JDocIndex 把 PDF、Word、Excel 和 PowerPoint 文档变成可检索、能追溯原文的片段。** 你可以在 Java 应用里直接使用，也可以把它单独部署成 HTTP 服务。

一份产品手册可能一年只修订几次，却每天都有人查。我们希望在更新手册时，能先检查新版有没有漏页、表格是否完整，确认无误后再发布。整个过程中，读者仍然可以查阅旧版。

这是我们做 JDocIndex 的初衷。把 RAG 中的**离线索引**独立出来，文档就可以单独更新和审核。即使换了问答框架，原来的文档处理流程也能继续用。

[![水泵手册经过解析、分块、复核和向量化后发布为新版索引。查询泵压时，检索结果指向手册第 12 页的 001.50 bar。](docs/assets/workflow-zh.gif)](docs/architecture.md)

[静态 RAG 流程图](docs/assets/rag-zh.svg) · [架构说明](docs/architecture.md)

## 快速入门

| 你想做什么 | 从这里开始 |
| --- | --- |
| 先拿一份文档试试 | [下载发行包并提取正文](docs/quickstart.md#java-25)，只需 JDK 25 |
| 看看检索结果 | [运行 Docker 演示](docs/quickstart.md#docker-compose)，体验导入、复核、发布和检索 |
| 部署给其他应用调用 | [启动独立服务](docs/deployment.md)，用 H2 单机运行，或连接 PostgreSQL |
| 在项目里直接使用 | [Java SDK 和 Spring Boot](integrations/spring-boot-starter/README.md) · [HTTP 客户端](docs/README.md#调用服务) |

下载并解压后，在包含 `bin` 的目录执行对应命令。

```powershell
# Windows
.\bin\docindex.cmd process examples/consumer/example.txt --out output
```

```bash
# Linux
./bin/docindex process examples/consumer/example.txt --out output
```

打开命令打印的目录。你可以在 `document.md` 里找到 `001.50 bar`，也可以直接把 `chunks.jsonl` 中的片段导入自己的索引。发布前别忘了查看 `quality-report.json`。

[0.1.1 发行包](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.1) · [Maven Central](https://central.sonatype.com/artifact/io.github.linyshdhhcb/jdocindex-spring-boot-starter/0.1.1) · [可运行的 Spring Boot 示例](examples/spring-boot)

## 功能模块

各模块可以按需组合。比如，已有向量库的团队可以只用文档解析和分块功能，将处理好的文本导入自己的系统。

| 模块 | 主要功能 |
| --- | --- |
| [文档解析](integrations/parsers/README.md) | 默认使用 Xberg。可按需启用扫描件 OCR、[混合 PDF 局部识别](docs/guide.md#混合-pdf-与扫描件)、跨页表格提取和幻灯片图表解析。 |
| [清洗与导出](docs/quickstart.md#java-25) | 移除已确认的页眉、页脚和水印，导出正文、分块和质量报告。 |
| [分块与溯源](examples/consumer/RagConsumer.java) | 支持按文档结构或语义分块，也支持递归、父子和自定义分块。保留原文位置，便于查看上下文。 |
| [索引管理](docs/jdbc-jobs.md) | 用 H2 或 PostgreSQL 保存任务和版本，支持增量更新、失败重试、审核和发布。 |
| [混合检索](docs/development/rag.md) | 用 BM25 查找型号、编号等关键词，用向量检索语义相近的段落。支持多路召回、结果融合和重排。 |
| [检索加速](integrations/lucene/README.md) | 可选用 Lucene HNSW 加速向量检索，索引随已发布的文档版本增量更新。 |
| [权限与监控](docs/shared-authorization.md) | 按文档来源控制访问权限，支持跨实例限流、[Prometheus 指标和链路追踪](integrations/observability/README.md)。 |

用 [Ollama 或兼容 OpenAI 的接口](docs/development/rag.md)生成向量，接入 pgvector、Qdrant、Milvus 或 Elasticsearch。已有问答应用也可以通过 [LangChain4j、Spring AI](docs/development/rag.md#42-应用接入--application-integration) 或 [Dify](docs/development/rag.md#42-应用接入--application-integration) 查询。

## 性能测试

在 Windows x64、JDK 25 和 H2 环境下，我们用 10 万个分块和 64 维合成向量测试了 30 条查询。启用 Lucene HNSW 后，检索的 P95 延迟从 **136.72 ms 降至 16.18 ms**。

[![精确检索与 Lucene HNSW 的延迟及前十条结果重合率](docs/assets/benchmark-latency.svg)](docs/benchmarks.md)

两种方法对每个问题各返回 10 条结果。按问题逐一比对，300 条结果中有 297 条相同。

[完整测试报告](docs/benchmarks.md) · [检索质量评测](docs/benchmarks.md#retrieval-quality) · [十万份文档的写入与恢复](docs/development/document-benchmark.md)

## 项目与许可

[0.1.1](CHANGELOG.md) 修复了 Windows 上 RAG 示例首次启动时偶发的退出问题。Maven Central 和 GitHub Releases 均已更新。

API 和存储结构仍可能调整。项目代码采用 [MIT 许可证](LICENSE)，[第三方依赖](distribution/licenses.tsv)和模型遵循各自的许可条款。

[架构与源码](docs/architecture.md) · [路线图](ROADMAP.md) · [变更记录](CHANGELOG.md) · [已知问题](docs/ISSUES.md) · [贡献指南](CONTRIBUTING.md) · [报告安全问题](SECURITY.md)
