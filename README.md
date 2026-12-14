# JDocIndex

**中文** · [English](README.en.md)　｜　[快速入门](docs/quickstart.md) · [架构图](docs/architecture.md) · [实测报告](docs/benchmarks.md) · [使用指南](docs/guide.md)

**面向 Java 的文档索引与 RAG 检索库。** 从 PDF、Word、Excel 和 PowerPoint 中提取原文，构建可追溯的知识库。搜索结果保留来源和原始数值，证据充分时可定位到页码、幻灯片或单元格。

通过 **Java SDK、CLI 或 HTTP** 使用。核心运行于 JDK 25，无需 Spring。只做解析、清洗和分块时，无需数据库或模型服务。

## 从原件到搜索结果

| 你要解决的问题 | JDocIndex 如何处理 |
| --- | --- |
| 扫描页没有文字，表格跨页，图文混排 | 默认用 Xberg 提取正文。按需启用 [OCR、版面与表格解析](integrations/parsers/README.md)，导出 Markdown、JSONL 和质量报告。 |
| 命中了关键词，却缺少上下文 | 支持按结构、递归、语义或自定义规则分块。[父子分块](examples/consumer/RagConsumer.java)让小段参与召回，同时保留上层上下文。 |
| 文档缺页，或者新旧版本混在一起 | [任务链路](docs/jdbc-jobs.md)保存输入快照，记录缺页、截断和 OCR 失败。复核通过后发布新版本，查询只读当前生效版本。 |
| 编号要精确匹配，提问又常用自然语言 | [混合检索](docs/development/rag.md)组合 BM25 和向量召回，用 RRF 融合排名，按需重排。大规模任务索引可启用 [Lucene HNSW 增量更新](integrations/lucene/README.md)。 |

## 跑通一次检索

准备 Python 3.9+ 和支持 `--wait` 的 Docker Compose v2，使用 x86-64 Linux 容器。首次运行会下载镜像、依赖和模型，宿主机无需安装 Java。

```bash
git clone https://github.com/linyshdhhcb/JDocIndex.git
cd JDocIndex
python scripts/demo.py
```

脚本提交一段设备手册，核对质量报告并批准发布。搜索 `pressure`，可以看到来源键 `pump`，以及保留前导零、小数位和单位的原文。

```text
[4/4] PUBLISHED. Search: pressure -> pump -> Pump pressure is 001.50 bar.
```

示例退出后清理临时数据。[保留服务与数据](docs/development/compose-quickstart.md) · [不用 Docker，直接运行 Java](docs/quickstart.md#java-25)

## 实测结果

在 10 万个合成分块上，对同一组 30 条查询取前 10 条结果。启用 Lucene 后，**P95 从 136.72 ms 降至 16.18 ms**，与精确检索重合 297/300。这个比例衡量近似检索与精确检索的一致性。

[![任务检索延迟对比，P50 从 105.01 降至 11.47 毫秒，P95 从 136.72 降至 16.18 毫秒](docs/assets/benchmark-latency.svg)](docs/benchmarks.md)

- **真实附件** · GDPval-CN 的 4 份 PPTX 共 118 页，每页均能追溯到分块。6 份 PDF 在没有匹配排除规则时，283 个块和 277 处来源保持不变。
- **中文检索** · 14 道项目文档问题中，BM25 命中 11 道。用同一批问题调优中英术语词表后命中 14 道。[查看五种检索配置的对照图](docs/benchmarks.md#retrieval-quality)
- **故障恢复** · H2 同步写入 5 万份合成文本后强制结束 JVM，重启后全部恢复。幂等重放并继续写入，最终共 10 万份文本、299,990 个分块。[写入与恢复报告](docs/development/document-benchmark.md)

## 接入现有系统

| 场景 | 可选组件与示例 |
| --- | --- |
| 应用开发 | [Java SDK](examples/consumer/Consumer.java) · [Java 17+ HTTP 客户端](sdk/java/README.md) · [OpenAPI](docindex-task-sdk/src/main/resources/http/openapi.json) · [Python](sdk/python/jdocindex.py) · [Go](sdk/go/client.go) |
| 模型与向量存储 | [本地字符向量、Ollama、OpenAI 兼容嵌入与 HTTP 重排](docs/development/rag.md) · [Qdrant、Milvus、Elasticsearch 适配器](docindex-rag-adapters) |
| AI 框架 | [LangChain4j 与 Spring AI](integrations/ai-retrievers) · [Spring Boot Starter](integrations/spring-boot-starter/README.md) · [Dify 外部知识库](integrations/dify) |
| 部署与运维 | [H2 与 PostgreSQL 任务库及迁移](docs/jdbc-jobs.md) · [集中授权](docs/shared-authorization.md) · [监控与追踪](integrations/observability/README.md) · [离线部署](docs/development/offline-kit.md) |

当前为 `0.1.0-SNAPSHOT` 开发版，API 和存储结构仍可能调整。[变更记录](CHANGELOG.md) · [已知问题](docs/ISSUES.md) · [贡献指南](CONTRIBUTING.md) · [安全报告](SECURITY.md)

自有代码采用 [MIT 许可证](LICENSE)。[第三方依赖](distribution/licenses.tsv)和模型遵循各自许可。
