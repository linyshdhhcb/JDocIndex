# JDocIndex

**中文** · [English](README.en.md)　|　[快速入门](docs/quickstart.md) · [架构图](docs/architecture.md) · [使用指南](docs/guide.md) · [变更记录](CHANGELOG.md)

**Java 25 文档索引与 RAG 检索库。** 将 PDF、Word 和 Excel 文档转成可搜索的文本块，保留原句和来源。可嵌入 Java 应用，也可通过 CLI 或 HTTP 使用，核心模块无需 Spring。

- **本地处理**　用 Xberg 提取正文，清洗并导出 Markdown 和 JSONL，无需数据库或模型服务。
- **可追溯索引**　用 H2 或 PostgreSQL 管理任务、复核和版本发布。证据充分时可定位到页码或单元格。
- **组合检索**　按需选择 BM25、向量召回、RRF 融合和重排，接入自定义模型与存储。

## 运行一次检索

准备 Python 3.9+ 和支持 `--wait` 的 Docker Compose v2，使用 x86-64 Linux 容器。首次运行需要联网。

```bash
git clone https://github.com/linyshdhhcb/JDocIndex.git
cd JDocIndex
python scripts/demo.py
```

脚本提交一段设备手册，核对质量报告并批准发布。搜索 `pressure` 可以看到来源 `pump` 和原文中的数值、单位。

```text
[4/4] PUBLISHED. Search: pressure -> pump -> Pump pressure is 001.50 bar.
```

示例结束后清理临时数据。[保留数据](docs/development/compose-quickstart.md) · [不用 Docker，直接运行 Java](docs/quickstart.md#java-25)

## 继续使用

| 目标 | 文档与示例 |
| --- | --- |
| 集成应用 | [Java SDK](docs/guide.md#接入现有-java-项目) · [OpenAPI](docindex-task-sdk/src/main/resources/http/openapi.json) · [Python](sdk/python/jdocindex.py) · [Go](sdk/go/client.go) |
| 配置检索 | [RAG 与适配器](docs/development/rag.md) · [Lucene 加速](integrations/lucene/README.md) · [语料评测](docs/rag-evaluation.md) |
| 部署与维护 | [后端与迁移](docs/jdbc-jobs.md) · [集中授权](docs/shared-authorization.md) · [离线部署](docs/development/offline-kit.md) |

当前为 `0.1.0-SNAPSHOT` 开发版，API 和存储结构仍可能调整。[已知问题](docs/ISSUES.md) · [贡献指南](CONTRIBUTING.md) · [安全报告](SECURITY.md)

自有代码采用 [MIT 许可证](LICENSE)。[第三方依赖](distribution/licenses.tsv)及模型遵循各自许可。
