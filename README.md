# JDocIndex

**面向 Java 25 的文档索引与 RAG 检索库。** 把 PDF、Word、Excel 等文档转成可搜索的文本块，并在检索结果中保留来源。可以嵌入 Java 应用，也可以通过 CLI 或 HTTP 使用。核心模块无需 Spring。

[使用指南](docs/guide.md) · [Java 示例](examples/consumer/Consumer.java) · [HTTP API](docindex-task-sdk/src/main/resources/http/openapi.json) · [RAG 接入](docs/development/rag.md) · [MIT 许可](LICENSE)

## 从一份文档到一次检索

假设设备手册写着 `Pump pressure is 001.50 bar.`。搜索 `pressure` 时，应用可以拿到原句和来源标识 `pump`，保留原文中的数值格式与单位。对于能核验位置的文档，还可以返回页码或 Excel 单元格范围。各格式的定位精度见[格式支持与限制](docs/development/p1-acceptance.md)。

在 x86-64 主机上准备好 Python 3.9+ 和支持 `--wait` 的 Docker Compose v2，使用 Linux 容器执行以下命令。首次运行需要联网下载镜像和模型，宿主机无需安装 Java 或 Maven。

```bash
git clone https://github.com/linyshdhhcb/JDocIndex.git
cd JDocIndex
python scripts/demo.py
```

脚本提交示例文档，核对质量报告和正文，批准发布，再执行检索。成功时会看到这一行输出。

```text
[4/4] PUBLISHED. Search: pressure -> pump -> Pump pressure is 001.50 bar.
```

脚本结束时会清理临时容器和数据卷。要导入自己的文档并保留数据，请按[常驻服务指南](docs/development/compose-quickstart.md)启动。已有 PostgreSQL 和 Ollama 的用户可直接运行[本机示例](docs/development/demo.md)。

## 在 Java 中处理文档

只想提取正文、清洗和分块时，可以直接处理本地文件，无需数据库或模型服务。配置好 [Maven 依赖](examples/maven-host/pom.xml)后，将以下代码保存为 `IndexExample.java`。

```java
import dev.docindex.app.JDocIndex;
import java.nio.file.Path;

public class IndexExample {
    public static void main(String[] args) throws Exception {
        try (var processor = JDocIndex.processor(JDocIndex.Options.defaults())) {
            var result = processor.process(Path.of(args[0]), Path.of(args[1]));
            System.out.println(result);
        }
    }
}
```

运行时依次传入输入文件路径和输出目录，例如 `manual.pdf output`。

[完整 Java 示例](examples/consumer/Consumer.java) · [按阶段调用](examples/consumer/Stages.java) · [源码构建与发行包](docs/guide.md#构建独立发行包)

## 选择接入方式

| 目标 | 从哪里开始 |
| --- | --- |
| 单机离线索引 | [H2 文件库与本地特征模型](docs/jdbc-jobs.md)，无需独立数据库或模型服务 |
| 后台处理、人工复核和版本发布 | [任务与复核](docs/development/p2-acceptance.md) · [增量更新、重试与恢复](docs/development/p3-acceptance.md) |
| 自定义分块、向量模型和排序 | [可组合 RAG](docs/development/rag.md)，支持 BM25、向量召回、RRF 融合和重排 |
| 接入向量库或检索框架 | [适配器指南](docs/development/rag.md)覆盖 pgvector、Qdrant、Milvus、Elasticsearch、LangChain4j、Spring AI 和 Dify |
| 从其他语言调用 | [HTTP 服务](docs/development/compose-quickstart.md) · [Python](sdk/python/jdocindex.py) · [Go](sdk/go/client.go) |
| 内网或多副本部署 | [离线部署](docs/development/offline-kit.md) · [集中授权与租户隔离](docs/shared-authorization.md) |

## 评估与贡献

项目处于 **0.1.0-SNAPSHOT** 开发阶段，公开 API 和存储结构仍可能调整。选型时可参考[真实语料检索评测](docs/rag-evaluation.md)和 [Lucene 十万分块测试](integrations/lucene/README.md)。后者测量检索性能，尚未覆盖十万份文档的完整导入流程。

欢迎提交可复现的问题、检索用例和改进建议。开始开发前请阅读[贡献指南](CONTRIBUTING.md)和[已知问题清单](docs/ISSUES.md)。

## 许可证

JDocIndex 自有代码采用 [MIT 许可证](LICENSE)，允许商用、修改和分发。分发时请保留版权和许可声明。[第三方依赖](distribution/licenses.tsv)及所用模型遵循各自的许可条款。
