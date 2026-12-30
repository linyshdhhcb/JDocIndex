# 文档处理与索引指南

[文档首页](README.md) · [快速入门](quickstart.md) · [部署服务](deployment.md) · [从源码构建](development/build.md)

本页按处理顺序介绍可单独使用的步骤。只需要正文和分块，可以在第一节结束。需要长期维护文档版本时，请继续看[任务与复核](#提交复核与发布)。

| 阶段 | 常用设置 |
| --- | --- |
| 解析文件 | [混合 PDF 与扫描件](#混合-pdf-与扫描件) · [Excel 表头与坐标](#多行表头) · [纯文本](#纯文本快速路径) |
| 生成索引 | [Java 集成](#接入现有-java-项目) · [任务存储](jdbc-jobs.md) · [检索策略](#选择检索方式) |
| 运行服务 | [并发与内存](#并发与资源限制) · [输入大小](#输入大小与解析预算) · [HTTP 限额](operations.md) |

## 只提取 Markdown，或单独清洗、分块

在解压后的发行包目录运行。Windows PowerShell 可直接使用下列命令，Linux 将 `.\bin\docindex.cmd` 换成 `./bin/docindex`。每次输出一个新目录路径，无需数据库或模型。

```powershell
.\bin\docindex.cmd parse examples/consumer/example.txt --out preview
.\bin\docindex.cmd clean examples/consumer/example.txt --out cleaning
.\bin\docindex.cmd chunk examples/consumer/example.txt --out chunks
```

- `parse` 返回目录中的 `document.md` 是解析出的 Markdown，不执行清洗和分块。
- `clean` 读取 UTF-8 Markdown 或纯文本，生成带变更记录的 `cleaned.json`。
- `chunk` 直接按输入文本分块，输出 `chunks.jsonl`。若希望先清洗再分块，使用 `process`。

独立调用见 [Java 示例](../examples/consumer/Stages.java)和[运行手册](development/p4-release.md#按需运行一个阶段)。

## 分块大小

`DOCINDEX_CHUNK_MAX_CODE_POINTS` 控制每个分块的 Unicode 代码点上限，默认 2048。标题和重复表头计入预算。提交端和 worker 使用相同设置。若任务返回 `EMBEDDING_INPUT_TOO_LONG`，可调小预算并使用新的幂等键重新提交同一文件，系统会建立新的 generation。代码点预算与模型 token 上限分别计量。

## 混合 PDF 与扫描件

启用中文 OCR 时，将 `DOCINDEX_OCR_TESSDATA_DIR` 指向已准备好的 Tesseract 语言数据目录。`DOCINDEX_OCR_LANGUAGES` 默认使用 `chi_sim+eng`。`parse`、`process` 和 `worker` 使用该配置，`ingest` 会把语言及训练数据哈希写入处理指纹。提交端与 worker 使用相同配置，语言数据变更后的文档需要重新提交。

使用默认 Xberg 处理混合 PDF 时，同时加载 pdf-evidence 和本地 OCR 语言包。首轮页数完整且已有可靠文字范围时，系统仅对未确认的空页渲染识别。确认的空白页不重试。报告中查看 xberg-local 警告和页码，核对恢复内容后再批准。没有可靠锚点的扫描件仍走原整篇 OCR。恢复文档保留原 Markdown 及重新定位的页码，不沿用原结构树。升级时让旧 worker 处理完在途任务，再同步切换提交端和 worker 的解析版本。

处理扫描件时通过 `DOCINDEX_OCR_TESSDATA_DIR` 指定本机 Tesseract 语言包目录。可用 `-Ppdf-evidence` 构建空白页核验模块，加入运行类路径后，PDFBox 3.0.5 核对页树及页面字典，也会在每行均与原字形匹配时校验简单双栏的阅读顺序。仅在原页缺少内容流、注释及交互动作且主解析也无正文时确认空白。缺页、只有图片占位符或含未识别内容的页会限制批准。

## 多行表头

当 XLSX 前几行共同描述列名或单位时，设置 `DOCINDEX_XLSX_HEADER_ROWS=2`。默认 1，可选 1–32，计数不包括 Markdown 分隔线。对已核验、超过单块预算且有足够数据行的工作表，分块时分别保留表头与数据行的出处。启用 `DOCINDEX_XLSX_CELLS=true` 并核对成功时还能返回单元格范围。

该设置应用于本部署的所有工作表。请按工作簿结构分组处理，不要将正文误设为表头。未能核验的表格仍走常规分块。表头已耗尽预算时需提高分块预算或减少表头行数。变更配置后用新幂等键提交。

如需 Excel 原始坐标，构建时加 `-Poffice` 并将 `docindex-parser-office` 及其运行依赖放入应用类路径。在解析、入库和 worker 终端统一设置 `DOCINDEX_XLSX_CELLS=true`。默认关闭。用 `parsed.json` 的 `xlsxSheets[].evidence` 查看原始地址、格式、显示值、公式、文件中的缓存结果与合并范围。显示格式使用 `Locale.US`，结果随文件保存，可能过期。质量报告里的 `cellRangesVerified` 表示是否能将原表逐行对应到 Markdown。只有完整匹配的数据行或表头会在检索出处中带 `xlsxCellRange`，如 `D4:E5`。

## 纯文本快速路径

设置 `DOCINDEX_DIRECT_UTF8=true`，让内置处理链直接读取不超过 1 MiB 的 UTF-8 TXT 与 Markdown，省去为每份文本启动解析 JVM 的时间。仅移除开头 BOM。快照哈希、清洗、分块与人工复核照常执行。二进制控制字符、无效 UTF-8、空白、超限输入和其他格式仍走隔离解析。外部 Python 后端不使用此优化。

默认关闭。直读保留原始 Markdown，Xberg 的格式转换可能产生不同分块。设置影响任务指纹，提交端与执行端请保持一致，切换后重新索引。复测可在仓库根目录运行 `python integrations/parsers/corpus.py --classpath "发行包绝对路径/lib/*" --root "测试目录" --suffix txt`，分别设置环境变量为 false 和 true。

## 独立的结构化文本模板

新建隔离的本地索引时，可在提交端与工作器同时设置以下环境变量。默认 `legacy` 沿用现有处理链。
使用独立数据库、集合和产物目录。不要在已使用的集合中切换模板。
回退时停止新工作器，恢复旧配置和旧集合即可读取历史产物。

```dotenv
DOCINDEX_EVIDENCE_PROFILE=structured-v1
DOCINDEX_EMBEDDING_PROVIDER=local
DOCINDEX_REVIEW_POLICY=MANUAL
```

新模板要求内置文本解析器与本地字符向量。允许另配只处理 PDF 的布局后端。
仅对严格 UTF-8、至多 1 MiB 的 TXT 和 Markdown 启用。仅移除开头 BOM。
无效编码、二进制控制字符或超限字节会停止解析。超过一万行会标记质量失败。
其他格式保留已有解析与页码精度。模板标识进入任务版本、文本的解析配置与指纹。

TXT 的普通段落按非空行分别取证。Markdown 段内软换行保留，代码示例不当作表格处理。
表格需要明确的表头、分隔行和列数一致的数据行。每组长表数据都保留原表头和单位。
续表按独立表格处理，文本里的页标不产生 PDF 页码。列数冲突、表头歧义或单行超过预算时，
保留原文与问题位置，整份报告标为 `FAILED`，拒绝该修订发布。报告至多列出 64 个待查位置。

在 `quality-report.json` 读取 `evidence.profile`、`embeddingFields`、`issues` 与 `documentSha256`。
核验报告本身的已登记摘要后，再校验 `document.md`、`chunks.jsonl` 的完整字节摘要。
二者分别位于 `evidence.documentSha256` 和 `chunks.sha256`。问题和块的原文范围使用
`markdownStart` 与 `markdownEnd` 表示 UTF-16 半开区间。表内行号从 1 开始，首行是表头，分隔行不计入。
`manifest.json` 保留每段正文、出处范围和实际向量输入的摘要。质量审核只允许本地建索引，不授予外发许可。

## 接入现有 Java 项目

使用已发布的 Maven 依赖时，先按 [Java 和 Spring Boot 指南](../integrations/spring-boot-starter/README.md)选择 SDK 或 HTTP 客户端。下面演示直接调用解压包中的 JAR。

要先验证 SDK，可将以下示例保存为解压目录下的 `IndexExample.java`，使用 JDK 25 在该目录运行。Windows PowerShell 命令如下。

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

```powershell
javac -cp "lib/*" IndexExample.java
java -cp ".;lib/*" IndexExample examples/consumer/example.txt output
```

程序打印本次处理的产物目录。打开其中的 `document.md` 查看正文，逐行读取 `chunks.jsonl` 查看分块。Linux 下将类路径改为 `".:lib/*"`，并先按[运行手册](development/p4-release.md)准备原生库。

如果从源码构建的项目已有 Jackson 或 POI，可导入 [docindex-bom](../modules/docindex-bom/pom.xml) 统一版本。参见[独立 Maven 示例](../examples/maven-host/pom.xml)与[冲突排查步骤](development/p4-release.md#排查-jackson-与-poi-冲突)。发行包附带 `check-dependencies.py`，可检查宿主运行类路径中的版本差异和重复 JAR。

使用 `JDocIndex.open(config, dataSource, httpClient)` 提交和查询。后台索引可通过 `JDocIndex.worker(config, dataSource, httpClient, executor)` 复用宿主线程池。SDK 关闭时保留宿主资源。见[生命周期与线程池配置](development/p4-release.md#复用宿主连接池和线程池)和 [Consumer.java](../examples/consumer/Consumer.java)。

需要显示索引进度时，使用 `index.subscribe(jobId, progress -> ...)` 接收当前状态、处理阶段和分块进度。支持跨进程观察，关闭订阅不会取消任务。参见[订阅索引进度](development/p4-release.md#订阅索引进度)。

## 提交、复核与发布

先按[独立部署指南](deployment.md)准备数据库、模型和产物目录。以下 `docindex` 指解压目录下的 `.\bin\docindex.cmd`（Windows）或 `./bin/docindex`（Linux）。如果已经使用 `serve --worker`，无需再启动 worker。

`docindex ingest FILE --collection NAME --source-key KEY --idempotency-key REQUEST_ID` 保存输入快照和入库请求。`DOCINDEX_DATA_DIR` 默认是 `.local/docindex`，提交端与执行端需要使用共享的产物目录。`docindex job get ID` 返回业务状态和投递状态。`ACCEPTED` 表示请求已持久化，检索结果要等 worker 发布该 generation 后才可见。

单独运行 worker 时，在配置相同的终端启动 `docindex worker`。当 `job get` 返回 `REVIEW_REQUIRED`，从 `DOCINDEX_DATA_DIR/artifacts/<artifactRef>/quality-report.json` 查看报告，并与同目录的 Markdown 和原文核对。确认可索引后，运行 `docindex review approve ID --report-hash HASH`，其中 `HASH` 使用 `job get` 返回的 `qualityReportSha256`。worker 分批写入向量，`job get` 显示 `PUBLISHED` 后即可使用 `search` 查询。

若核对不通过，使用 `docindex review reject ID --report-hash HASH --reason TEXT`，再通过 `docindex review get ID` 查看决定。默认策略 `MANUAL` 等待人工确认。可用 `DOCINDEX_REVIEW_POLICY` 在提交和执行两端统一设置 `VERIFIED` 或 `ALLOW_UNPAGED`，详见 [P2 验收](development/p2-acceptance.md)。

### PostgreSQL 与 Ollama

本地 PostgreSQL 启动后，在应用的运行类路径中调用 `dev.docindex.cli.DocIndexMain migrate` 执行业务表、调度表和向量表迁移。命令从 `DOCINDEX_JDBC_PASSWORD` 读取密码，默认连接 `jdbc:postgresql://127.0.0.1:15432/docindex`，用户名为 `docindex`。可以用 `DOCINDEX_JDBC_URL` 和 `DOCINDEX_JDBC_USER` 覆盖默认值。数据库需已安装 pgvector，迁移账号需要创建项目 schema 的权限。

`docindex collection create NAME` 探测并冻结 Ollama 模型。`docindex search --collection NAME --query TEXT` 使用该 collection 的模型和已发布版本检索。可设置 `DOCINDEX_NAMESPACE`、`DOCINDEX_OLLAMA_URL`、`DOCINDEX_OLLAMA_MODEL`，默认分别为 `local`、`http://127.0.0.1:11434`、`embeddinggemma:300m`。`DOCINDEX_OLLAMA_MODEL` 用于创建 collection 和 `doctor` 探测。

`docindex doctor` 输出 Java、产物目录、PostgreSQL、pgvector、迁移和 Ollama 模型的检查结果。运行时组件缺失或探测失败时返回非零状态。其中 `parser` 字段记录子 JVM 的 Xberg 原生探测、OCR 语言和增强器状态。可配置[独立 Docling、PaddleOCR 或 MinerU 解析环境](../integrations/parsers/README.md)，默认不启用。

### H2 的兼容向量服务与断网重启

`DOCINDEX_EMBEDDING_PROVIDER=openai` 表示协议。可设置 `DOCINDEX_EMBEDDING_BATCH` 为 1–16。
先用合成请求逐级验证批量，单条探测只能验证当次输出形状。
已有 H2 兼容服务或内置 512 维 `char-bigram-v1` 集合可运行 `docindex collection check NAME`，只比对本地模型、维数、摘要、命名空间和集合配置。
再次执行同名 `collection create` 也会先比对现有配置，拒绝不匹配的配置，不向上游重复探测。

指定 `Qwen/Qwen3-VL-Embedding-8B` 时仅允许固定中国站，并绑定可追溯修订、解析和分块版本、
浮点编码、模板、维数、估算及截断规则。密钥轮换不改变索引指纹。只使用独立 H2 实例、`legacy` 模板和合成清单。
`structured-v1` 仍限本地字符向量。严禁直接对既有业务资料做云端重建。

1. 先在获准的隔离环境执行[受控合成探测](development/rag.md#受控合成探测)取得维数。
   在服务端填入 `DOCINDEX_EMBEDDING_REVISION`、`DOCINDEX_EMBEDDING_DIMENSIONS`，另行签发新的
   `DOCINDEX_EMBEDDING_PERMIT_ID`。默认批量为 1。
2. 首次创建使用 `docindex collection create NAME --probe`。仅允许固定合成输入。
   未获许可或实测维数与配置不符时不创建集合。保存输出中的 `profileHash`，供离线复核。
3. 经确认后设置 `DOCINDEX_EMBEDDING_PROFILE_HASH` 和 `DOCINDEX_EMBEDDING_COLLECTION=NAME`。
   关闭 `DOCINDEX_SILICONFLOW_ENABLED`，撤下上游密钥和许可，保留配置、服务端索引令牌及 H2 凭据。
   先运行 `docindex collection check NAME`，再运行 `docindex serve --port 18081`。
   此路径只读，不启动工作器。不能用 `doctor` 替代离线集合核对。
4. 通过 `POST /v1/search/advanced` 在原授权来源中指定 `lexical=1`、`vector=0` 进行纯词法查询。
   真实业务问题的向量化与文档的云端写入保持关闭。单独授权探测不能用于业务检索。
   对其他已启用的兼容服务，只在查询向量端点明确返回 502、503 或 504 时，
   检索接口才返回 `503 VECTOR_UNAVAILABLE`。超时、断链、凭据失效、响应格式错误与存储故障均不得据此自动降级。

## 选择检索方式

| 使用场景 | 入口 | 依赖与边界 |
| --- | --- | --- |
| 只做分块、向量化或召回 | `docindex-rag` | JDK 25，支持自定义模型、父子分块、BM25、RRF 和重排 |
| 多写入者磁盘索引 | [JdbcRagIndex](rag.md#jdbc-disk-index) | 宿主提供 DataSource 和授权策略，支持来源级事务、按版本更新、精确向量检索。H2 文件库实测，独立 H2 包包含驱动 |
| 本地索引或远程向量库 | `docindex-rag-adapters` | 单写目录支持重放和回滚，可用内存或 pgvector。Qdrant 1.13.4、Milvus 2.5.4、Elasticsearch 8.17.3 已通过含中断恢复的[真实服务验收](../scripts/check/check-vector-services.py)，另有[分布式故障验收](../scripts/check/check-milvus-cluster.py) |
| 嵌入式任务队列 | [JDocIndex.jobs](jdbc-jobs.md) | H2 文件库，持久快照、复核、续传和发布。可不加载 PostgreSQL、Flyway 和 db-scheduler |
| 审核、任务恢复、证据追溯 | `docindex-app` | PostgreSQL + pgvector 或 H2，可切换 Ollama、本地特征、支持限流的兼容 API 或 SDK 编码器 |
| 应用集成 | [宿主适配器](../integrations/ai-retrievers/pom.xml) 与 `DifyKnowledge` | LangChain4j、Spring AI 实测，Dify 1.21.0 官方镜像已验证控制台和 /v1 检索，支持[临时实例验收](development/rag.md#dify-数据集对照--dify-dataset-comparison) |

[可选 Lucene HNSW 加速](../integrations/lucene/README.md)适用于读多写少的 JdbcRagIndex 和 H2 任务 DocumentIndexer。十万分块实测、授权回退和升级步骤见链接。

[多副本集中授权](shared-authorization.md)使用共享 JDBC 库，支持独立设置任务提交、复核和检索权限。

[真实文档检索与并发实测](rag-evaluation.md)包含 14 个证据问题、128 个客户端的双租户读写、未命中项和复跑方法。

[运行混合检索示例](rag.md#run) · [RAG SDK 接入](rag.md#maven) · [源码调研与架构决策](development/rag-plan.md) · [验收状态](ISSUES.md)

## 使用 Python 或 Go 调用 HTTP 服务

第一次调用请跟随[单机 HTTP 示例](deployment.md#2-提交一份文档)。[OpenAPI 契约](../apps/docindex-server/src/main/resources/http/openapi.json)列出请求格式和状态码。

Java、Python 和 Go HTTP 客户端对每个成功响应默认限制为 16 MiB，分别通过 Java 构造器第 4 个参数、Python max_response_bytes、Go NewWithResponseLimit 设为 1 字节至 256 MiB。服务端 DOCINDEX_HTTP_RESPONSE_BYTES 默认 16 MiB，超过后返回 HTTP 500 RESPONSE_TOO_LARGE。DOCINDEX_HTTP_JSON_BYTES 默认 65536（不含文档上传），DOCINDEX_HTTP_TIMEOUT_SECONDS 默认 60，DOCINDEX_HTTP_CONCURRENCY 默认 8。遇到响应过大时可减少检索 limit。

发行包和源码目录均提供 [Python 客户端](../clients/python/jdocindex.py)和 [Go 客户端](../clients/go/client.go)，覆盖全部 9 个接口。见[使用示例和方法对照表](development/p4-release.md#python-和-go-客户端)。已按[本机 Demo](development/demo.md) 准备好服务依赖时，可在源码根目录运行 `python scripts/quickstart/check-http-sdks.py <解压目录>`，使用独立临时库验证两个客户端。

## 并发与资源限制

CLI 的 `worker`、`serve --worker` 和 SDK 的 `worker.start()` 使用以下部署参数。SDK 可直接使用 `worker.start(2)` 覆盖本实例的任务并发。任务存储 SPI 的 start 方法新增 parallelism 参数。PostgreSQL 使用一个调度器和 N 个执行线程，H2 使用 N 个可并发认领的循环。自定义模型和宿主资源须支持并发。

| 参数 | 默认值 | 范围与作用 |
| --- | ---: | --- |
| DOCINDEX_WORKER_THREADS | 1 | 1–64，每个 worker 实例的并发任务数 |
| DOCINDEX_PARSER_PROCESSES | 2 | 1–64，同一类加载器共享的解析子进程槽位 |
| DOCINDEX_PARSER_HEAP_MIB | 512 | 128–4096，每个 Xberg 子 JVM 的最大 Java 堆，另计原生内存 |
| DOCINDEX_PARSER_TIMEOUT_SECONDS | 120 | 1–240，单个解析进程的超时秒数，不含排队时间 |

建议从两个任务、两个解析进程开始测量。按进程数乘以单个工作进程的实测峰值预留内存，另给宿主与数据库留余量。外部 Python 进程不受 JVM 堆限制。多副本的上限相加。宿主线程池、数据库连接池和模型服务的吞吐也会限制实际并发。

## 输入大小与解析预算

SDK、CLI、HTTP、目录扫描和两种任务后端使用同一进程环境变量 `DOCINDEX_MAX_INPUT_BYTES`。默认 52,428,800 字节。可设为 1 至 2,147,483,647 的十进制字节数，例如 PowerShell 使用 `$env:DOCINDEX_MAX_INPUT_BYTES = "104857600"` 后再启动服务。提交端和 worker 使用一致配置。HTTP 会预检 Content-Length，实际读取仍按流计数。

上限仅控制输入快照，不保证能处理接近 2 GiB 的文档。原生解析保留图片和原始结果各自的 64 MiB 预算，超限报 `PARSER_RESOURCE_LIMIT`。请拆分文档或压缩图片。默认两分钟进程超时、2000 页上限及结果 JSON 大小限制仍有效。

[大文件复测](../scripts/benchmark/check-large-pdf.py)使用合成 64 页灰度图 PDF。使用默认 Xberg 配置运行 `python scripts/benchmark/check-large-pdf.py --classpath "发行包绝对路径/lib/*"`，覆盖默认拒绝、边界、完整页数和图片超限。

## 构建独立发行包

查看[构建命令与平台选项](development/build.md#构建独立发行包)。直接使用 [GitHub Releases](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.1) 的用户可以跳过构建。

## 本机 Maven 构建

Wrapper 下载失败或需要离线构建时，参见[本机 Maven 与依赖缓存](development/build.md#本机-maven-构建)。

## 开发环境

[环境检查](development/build.md#开发环境) · [开发与验收资料](development/README.md) · [贡献指南](../CONTRIBUTING.md)
