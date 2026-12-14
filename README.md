# ![JDocIndex · Java 文档检索，搜索 pressure 找回 pump.txt 中的原句](docs/assets/jdocindex.svg)

<div align="center">

**中文** · [English](README.en.md) · [快速入门](docs/quickstart.md) · [功能模块](#功能模块) · [实测报告](docs/benchmarks.md) · [文档导航](docs/README.md)

</div>

**JDocIndex 是一个用 Java 写的文档索引工具。** 支持 PDF、Word、Excel 和 PowerPoint，可通过 Java SDK、CLI 或 HTTP API 接入。

## 为什么把 RAG 的离线索引单独拿出来做？

你问泵的压力是多少，模型说手册里没写。可你翻开手册，明明就写着 `001.50 bar`。是检索没找到那段话，还是那一页压根就没读进来？

这就是我们做 JDocIndex 的初衷。把**离线索引**从问答流程里拆出来，发布前就能看清哪些页读出来了，段落切得合不合理，每一段又出自哪里。

[![RAG 流程图。JDocIndex 在离线阶段解析、清洗、分块、复核并发布索引。在线应用根据问题检索已发布的原文，再交给模型回答。](docs/assets/rag-zh.svg)](docs/architecture.md)

核对新版手册时，读者仍能搜索当前版本。已有向量库和问答应用？也可以只导出分好的段落和出处。

## 先试试自己的文档

找一份手边的 PDF，用 JDK 25 就能在本地把它转成 Markdown。无需启动 Spring、数据库或模型服务。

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
python scripts/quickstart/demo.py
```

脚本提交示例手册、检查报告、批准发布并执行查询。最后一行应为

```text
[4/4] PUBLISHED. Search: pressure -> pump -> Pump pressure is 001.50 bar.
```

退出时自动清理临时容器和卷。[保留服务和数据](docs/development/compose-quickstart.md)

</details>

## 功能模块

已有向量库？可以只用解析和分块。已有文本？可以直接用 `docindex-rag` 做检索。需要管理文档更新和审核时，再接入任务库。

| 模块 | 能做什么 |
| --- | --- |
| [文档解析](integrations/parsers/README.md) | 默认使用 Xberg。按需启用[混合 PDF 局部 OCR](docs/guide.md)、扫描件 OCR、跨页表格提取、PDF 分栏和 PPTX 图表解析。 |
| [清洗与导出](docs/development/p2-acceptance.md) | 按位置排除已复核的页眉、页脚、水印和目录，导出 Markdown、JSONL 和质量报告。 |
| [分块与定位](examples/consumer/RagConsumer.java) | 支持结构化、递归、语义、父子和自定义分块。保留原文区间，用小段匹配问题，回查上层段落。 |
| [混合检索](docs/development/rag.md) | 用 BM25 匹配编号，用向量召回相关表述，按权重融合多路排名，再按需重排。支持自定义存储和模型。 |
| [索引加速](integrations/lucene/README.md) | 可选 Lucene HNSW，随已发布版本增量更新，保留精确检索路径。 |
| [任务与发布](docs/jdbc-jobs.md) | H2 或 PostgreSQL 管理快照、增量扫描、重试、复核和发布。新版发布前，读者仍能搜索当前版本。 |
| [权限与运维](docs/shared-authorization.md) | 集中管理访问凭据和来源权限，支持备份恢复、[Prometheus 指标和链路追踪](integrations/observability/README.md)。 |

<details>
<summary><strong>开发者索引 · 13 个默认 Maven 模块，3 个可选模块</strong></summary>

[查看架构图](docs/architecture.md) · [Maven 接入示例](examples/maven-host/pom.xml)

| 源码模块 | 职责与构建选项 |
| --- | --- |
| [`docindex-api`](modules/docindex-api) · [`docindex-core`](modules/docindex-core) · [`docindex-parser-xberg`](parsers/docindex-parser-xberg) | 文档契约、清洗与 Xberg 解析 |
| [`docindex-rag`](modules/docindex-rag) | 独立分块、检索与存储 SPI，无第三方运行时依赖 |
| [`docindex-rag-jdbc`](modules/docindex-rag-jdbc) | [分块增量更新](docs/development/rag.md)、访问控制与[SDK、CLI、HTTP 共享配额](docs/shared-authorization.md) |
| [模型供应商](providers) · [`docindex-rag-adapters`](modules/docindex-rag-adapters) | 嵌入、HTTP 重排和独立 RAG 目录 |
| [向量适配器](storage) | Qdrant · Milvus · Elasticsearch · pgvector |
| [`docindex-task-api`](modules/docindex-task-api) · [`docindex-task-jdbc`](modules/docindex-task-jdbc) | 任务契约、JDBC 流程与 H2 后端 |
| [`docindex-task-sdk`](modules/docindex-task-sdk) | 嵌入式 Java SDK |
| [CLI](apps/docindex-cli) · [HTTP](apps/docindex-server) · [Worker](apps/docindex-worker) | 命令行、HTTP 服务和后台任务进程 |
| [`docindex-store-postgres`](storage/docindex-store-postgres) · [`docindex-job-dbscheduler`](apps/docindex-job-dbscheduler) · [`docindex-app`](apps/docindex-app) | PostgreSQL 存储、持久化调度与应用组装 |
| [`docindex-bom`](modules/docindex-bom) | 统一 Maven 依赖版本 |
| [`docindex-parser-office`](parsers/docindex-parser-office) | Excel 单元格证据与公式缓存检查 · `-Poffice` |
| [`docindex-pdf-evidence`](parsers/docindex-pdf-evidence) | PDF 空白页检查、分栏与高亮坐标 · `-Ppdf-evidence` |
| [`docindex-lucene`](integrations/lucene) | 增量 HNSW 索引 · `-Plucene` |

</details>

## 十万分块，检索快了多少？

在 10 万个合成分块上，对同一组 30 条查询取前 10 条结果。[Lucene HNSW](integrations/lucene/README.md) 把 P95 延迟从 **136.72 ms 降到 16.18 ms**，与精确检索的结果重合 297/300。

[![精确检索与 Lucene 的延迟及 Top 10 重合率](docs/assets/benchmark-latency.svg)](docs/benchmarks.md)

真实文件也有单独的验收记录。GDPval-CN 的 4 份演示文稿共 118 页，全部能定位到分块。12 份 Word 文档里，9 份进入复核，2 份被拒绝，1 份因页面覆盖不足而失败。

[五种检索策略对照](docs/benchmarks.md#retrieval-quality) · [十万份文本写入与恢复](docs/development/document-benchmark.md) · [全部实测与限制](docs/benchmarks.md)

## 接入现有系统

| 场景 | 可选组件与示例 |
| --- | --- |
| 应用开发 | [Java SDK](examples/consumer/Consumer.java) · [Java 17+ HTTP 客户端](clients/java/README.md) · [OpenAPI](apps/docindex-server/src/main/resources/http/openapi.json) · [Python](clients/python/jdocindex.py) · [Go](clients/go/client.go) |
| 模型与向量存储 | [本地字符向量、Ollama、OpenAI 兼容嵌入与 HTTP 重排](docs/development/rag.md) · [Qdrant、Milvus、Elasticsearch 适配器](modules/docindex-rag-adapters) |
| AI 框架 | [LangChain4j 与 Spring AI](integrations/ai-retrievers) · [Spring Boot Starter](integrations/spring-boot-starter/README.md) · [Dify 外部知识库](integrations/dify) |
| 部署与运维 | [H2 与 PostgreSQL 任务库及迁移](docs/jdbc-jobs.md) · [集中授权](docs/shared-authorization.md) · [监控与追踪](integrations/observability/README.md) · [离线部署](docs/development/offline-kit.md) |

当前为 `0.1.0-SNAPSHOT` 开发版，API 和存储结构仍可能调整。[变更记录](CHANGELOG.md) · [已知问题](docs/ISSUES.md) · [贡献指南](CONTRIBUTING.md) · [安全报告](SECURITY.md)

自有代码采用 [MIT 许可证](LICENSE)。[第三方依赖](distribution/licenses.tsv)和模型遵循各自许可。

[路线图](ROADMAP.md) · [兼容矩阵](docs/compatibility.md) · [运维手册](docs/operations.md) · [验收状态](docs/acceptance.md)
