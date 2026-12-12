# JDocIndex ：独立版实现方案（Xberg 主解析）

> 版本：v1.0  
> 核实日期：2026-12-11  
> 定位：独立 Java SDK + CLI + 可选 HTTP 服务；不依赖 Spring、Spring Boot、Spring Batch 或 Spring AI。  
> 主要解析引擎：Xberg 1.5.4，Java 25。项目名称、包名和 Maven 坐标为工作名，发布前核查。  
> 本文是待实施方案。JDocIndex 的类、命令、表结构和配置属于拟实现契约；第三方 API 与关键源码已核查，完整项目尚未构建或实测。

**阅读顺序：**第 1–5 节确定产品和接入；第 6–10 节实现文档处理核心；第 11–15 节实现可靠索引；第 16–20 节用于运行和交付；第 21–25 节指导分批开发与验收。第 26 节列官方依据。

## 1. 项目定位与最终技术路线

**使用 Java 开发一个通用的离线文档索引项目，以 Xberg 统一完成多格式解析，自己实现质量控制、稳定分块和可恢复的索引生命周期。**

“离线索引”表示在问答之前处理文档、建立索引；如果还要求运行期间断网，需要另行预置解析/OCR模型、向量模型和运行时，并通过断网验收。

### 1.1 交付形态

| 形态 | 使用方式 | 定位 |
|---|---|---|
| Java SDK | 普通 Maven JAR、显式构造对象、调用 Java API | 可嵌入普通 Java 程序；宿主使用什么 Web 框架不影响 SDK 契约 |
| CLI | 解析、导入、运行 worker、查询任务、删除、迁移 | 本地使用、批处理和运维入口 |
| HTTP 示例 | 独立 main 启动，上传文件和管理任务 | 给其他语言调用；采用 JDK HttpServer 的受控内网示例 |

主流程：**输入快照 → Xberg 解析 → 统一 IR → 清洗与质量检查 → 分块 → 向量化 → 暂存新版本 → 原子发布 → 检索回源。**

### 1.2 选型结论

| 部分 | 首版方案 |
|---|---|
| 语言与构建 | Java 25、Maven Wrapper、多模块普通 JAR |
| 主解析 | Xberg 1.5.4 官方 Java 绑定 |
| 精确 Office 补充 | 按需启用 POI；首个用途是 Excel 原单元格/公式/合并范围定位 |
| 复杂 PDF/OCR 增强 | 可选 MinerU 本地 CLI，按质量策略触发 |
| 事实数据 | 自有 ParsedDocument IR，保留 Xberg 原始结构化结果 |
| 模型调用 | 自有 EmbeddingProvider，首个实现用 JDK HttpClient 调用 Ollama |
| 数据库 | PostgreSQL 17 + pgvector 0.8.7 |
| 数据访问 | 标准 JDBC / DataSource + pgvector-java |
| 持久任务 | db-scheduler 核心库；业务 outbox 保证可靠投递 |
| 配置与装配 | Java builder / record、应用层 JSON 配置、显式依赖注入 |
| CLI / HTTP | picocli / JDK HttpServer |
| 首版部署 | 单活 worker、受控并发、共享持久产物目录 |

### 1.3 为什么把 Xberg 放在主路径

用户的目标是复用已有成熟解析能力。Xberg 已提供 Java 绑定，以及正文、文档树、表格、页面、图片、公式和处理警告等结构化输出。本方案直接适配这些结果，减少分别封装多套格式提取器的工作。[S1][S2]

之前选择 Java 21 和基础 JVM 库优先，是方案默认值；本项目没有旧 JDK 兼容约束，因此独立版采用 Java 25，使用 Xberg 官方绑定。不需要开发者会写 Rust，也不需要把 Rust 内核改写成 Java。

选择 Xberg 不等于承诺任意文档都能完美恢复结构。正式支持范围以真实样本、实际字段和出处精度为准；无法达到质量门禁时进入复核或调用可选增强器。首版不把“最快”“准确率最高”等项目自述当作独立评测结论。

### 1.4 无 Spring 的明确含义

本项目运行依赖中不包含 Spring 系列组件；不提供 Starter、不启动 ApplicationContext、不依赖 Bean 扫描，不使用 @Transactional 或 Spring AI 类型。

配置、DataSource、模型适配器、解析器和 worker 都通过普通 Java API 组合。SDK 构造不启动后台任务，不扫描目录，不升级数据库，不下载模型。独立应用的 main 明确决定启动与停止顺序。

## 2. 功能范围与责任边界

### 2.1 首版必须提供

| 能力 | 要求 |
|---|---|
| 输入 | 本地文件、上传流、目录批量导入 |
| 主格式 | TXT、Markdown、CSV、HTML、DOCX、XLSX、PPTX、数字 PDF |
| OCR 场景 | 配好本地 OCR 的扫描/混合 PDF、PNG/JPEG |
| 解析产物 | 结构树、内容块、表格、图片引用、元数据、来源与警告 |
| 清洗分块 | 保守清洗、变化记录、标题感知分块、表格行组、模型长度约束 |
| 索引 | 真实向量、暂存 generation、文档级完整发布 |
| 生命周期 | 幂等、更新、删除、取消、人工复核、失败恢复 |
| 导出 | 原始结果、ParsedDocument JSON、Markdown、chunks JSONL、质量报告 |
| 使用方式 | 独立 SDK、CLI、HTTP 示例 |
| 观测 | 可查询的业务状态、阶段、耗时、错误原因、解析和模型版本 |

Xberg 支持的格式多于以上清单；JDocIndex 不自动继承其所有格式承诺。归档递归、URL抓取、音视频、代码仓库、NER、自动翻译等不纳入首版。

### 2.2 项目自行实现的部分

- 稳定文档身份、输入快照和业务元数据。
- Xberg 结果向稳定 IR 的映射及出处精度声明。
- 领域清洗、质量门禁、冻结分块、模型输入模板。
- 请求幂等、持久任务衔接、检查点、索引版本发布和删除传播。
- 可用的 SDK、CLI、诊断和可复现验收。

Xberg 也有分块和 embedding 等能力，但首版只把它作为解析边界。已有分块可通过 Chunker 适配器试验；只有能满足来源映射、确定性ID、模型长度和冻结契约时才替换默认策略，不对同一文本连续重复分块。

### 2.3 上层应用承担的部分

聊天 UI、Query 改写、重排、回答生成、Agent 编排由上层应用负责。JDocIndex 提供最小受控检索用于验证索引，以及清晰的读取/扩展接口。

namespace 是数据作用域，不是完整认证授权系统。嵌入应用从认证上下文确定 namespace；HTTP 示例不得让客户端任意选择他人的作用域。

## 3. 版本基线与无 Spring 依赖约束

### 3.1 固定的开发基线

主程序与解析 worker 统一采用 **Java 25**。Xberg 1.5.4 的 Java POM 明确以 Java 25 编译，并使用 FFM 调用原生引擎；这决定了本版不再沿用 Java 21 基线。构建与运行固定同一受维护 JDK 25 发行版及补丁版本，镜像同时记录摘要。[Xberg 固定版本 POM](https://github.com/xberg-io/xberg/blob/v1.5.4/packages/java/pom.xml)

| 组件 | 本版基线 | 用途 / 边界 |
|---|---|---|
| JDK | 25，补丁与发行商在 P0 固定 | 主程序、SDK 与解析子 JVM |
| Maven | 3.10.3，通过 Wrapper 固定 | 多模块构建，不使用 Spring Boot parent |
| Xberg | `io.xberg:xberg:1.5.4` | 主解析引擎，固定正式发布标签 |
| POI（可选） | `org.apache.poi:poi-ooxml:6.0.0` | 只用于明确的Office精确来源补充 |
| MinerU（可选） | 4.4.3，DocVortex固定0.8.6 | 独立Python运行环境；增强路径启用时验证 |
| Jackson | 2.23.0，对齐 Xberg 的 databind / jdk8 依赖 | 自有 JSON 协议与解析结果转换 |
| pgJDBC | `org.postgresql:postgresql:42.7.15` | JDBC 驱动 |
| pgvector Java | `com.pgvector:pgvector:0.1.6` | JDBC 向量类型与读写 |
| PostgreSQL / pgvector 扩展 | 17 / 0.8.7 | 业务、任务与向量同库 |
| db-scheduler | `com.github.kagkarlsson:db-scheduler:16.12.0` | 持久任务核心；不引入 starter |
| HikariCP | `com.zaxxer:HikariCP:7.1.0` | 仅由 app 创建默认连接池 |
| picocli | `info.picocli:picocli:4.7.7` | CLI 参数、帮助和退出码 |
| Flyway OSS | `org.flywaydb:flyway-core:13.13.0`，PostgreSQL 模块同版 | 显式迁移命令 |
| Maven Enforcer / Dependency Plugin | 3.7.0 / 3.11.0 | 依赖约束与依赖树检查 |
| HTTP client / 示例 server | JDK `java.net.http` / `jdk.httpserver` | 模型调用 / 可选内网接口 |

版本表是实施基线，不能理解为该组合已经完成构建或性能验证。P0 必须保存可复现的 effective POM、完整依赖树与构建结果。可选 MinerU、POI adapter 在启用时单独固定版本；默认依赖中不加入全量 Tika 或整个 AI 框架。

2026-12-12 核查 Maven Central 时，`io.xberg:xberg:1.5.5` 的 POM 和 JAR 均无法解析，Central 元数据列出的最新 Java 版本为 1.5.4。项目锁定已发布的 1.5.4 Java 制品，保留 Java 25 和 Jackson 2.23.0，并将 Xberg 与 db-scheduler 共用的 JSpecify 统一为 1.0.1。解析器版本计入 pipeline 指纹，工作进程只执行与当前指纹匹配的请求。 [Central 元数据](https://repo.maven.apache.org/maven2/io/xberg/xberg/maven-metadata.xml) · [Xberg 1.5.4 Java POM](https://github.com/xberg-io/xberg/blob/v1.5.4/packages/java/pom.xml)

其余基线来源：[Maven](https://maven.apache.org/download.cgi)、[pgJDBC](https://jdbc.postgresql.org/)、[pgvector Java](https://github.com/pgvector/pgvector-java)、[db-scheduler POM](https://github.com/kagkarlsson/db-scheduler/blob/v16.12.0/db-scheduler/pom.xml)、[HikariCP](https://github.com/brettwooldridge/HikariCP)、[picocli](https://picocli.info/)、[Flyway Java API](https://documentation.red-gate.com/flyway/reference/usage/api-java)。

### 3.2 “不依赖 Spring Boot”的验收定义

本版 SDK、CLI、worker、HTTP 示例均不依赖 Spring Framework、Spring Boot、Spring Batch、Spring AI。配置通过普通对象、文件、环境变量与显式构造传入；不包含自动装配、组件扫描、ApplicationContext 或 Bean 生命周期。

父 POM 由本项目管理，`docindex-bom` 只管理自身与选定第三方版本。Maven Enforcer 使用 `bannedDependencies`，开启传递依赖检查，禁止 `org.springframework*:*`；同时执行依赖收敛检查。只检查源码 import 不够，parent、BOM 和传递依赖也属于验收范围。

```bash
./mvnw verify
./mvnw dependency:tree "-Dincludes=org.springframework*:*"
./mvnw help:effective-pom
```

Windows 使用 `mvnw.cmd`。独立 consumer 示例必须只引入 JDocIndex 所需模块即可运行。第三方仓库自身的 test-scope Spring 示例不等于会传递到本项目；以实际解析后的生产依赖树为准。[Enforcer 规则](https://maven.apache.org/enforcer/enforcer-rules/bannedDependencies.html)、[dependency:tree](https://maven.apache.org/plugins/maven-dependency-plugin/tree-mojo.html)

## 4. 模块架构与职责

```mermaid
flowchart TD
    A["SDK / CLI / HTTP"] --> B["请求与 outbox"]
    B --> C[("PostgreSQL")]
    B --> D["持久 worker"]
    D --> E["Xberg 解析子 JVM"]
    D --> F["检查点与恢复"]
    F --> C
    E --> G["IR / 清洗 / 分块"]
    G --> H["Embedding"]
    H --> I["完整校验与版本发布"]
    I --> C
    J["受控检索"] --> C
```

图中的请求投递通过outbox重试衔接；数据库保存业务事实，文件卷保存输入和不可变处理产物。发布事务只原子提交本项目业务状态，队列随后收尾。

### 4.1 Maven 模块

以下模块名为拟实现命名，正式 Maven groupId 在发布前核查。

| 模块 | 职责 | 依赖方向 |
|---|---|---|
| `docindex-api` | 请求、结果、IR、领域错误与扩展接口 | 不暴露 Xberg、Jackson、数据库或框架类型 |
| `docindex-core` | 管线、清洗、分块、质量、生命周期协调 | 只面向 api 与抽象接口 |
| `docindex-parser-xberg` | Xberg 调用、输出校验、IR 与 provenance 映射 | api + Xberg；为默认解析 adapter |
| `docindex-parser-mineru` | 特定复杂文档的增强解析 | 可选；CLI 与输出协议单独锁定 |
| `docindex-parser-office` | Excel 精确单元格等专项补充 | 可选；有实际定位需求才加入 |
| `docindex-embedding-ollama` | JDK HttpClient 调用本地 embedding endpoint | api + JSON，不依赖 Spring AI |
| `docindex-store-postgres` | JDBC、业务事务、向量与生效版本查询 | api + pgJDBC + pgvector |
| `docindex-job-dbscheduler` | 调度器适配、outbox 投递、任务执行与恢复 | core + store + db-scheduler core |
| `docindex-app` | CLI、worker 入口、迁移与可选 HTTP 示例 | 组合需要的 adapter，持有 HikariCP |
| `docindex-bom` | 统一模块与依赖版本 | Maven dependencyManagement |

首版不为每个类再拆独立 module，也不把 app 的 CLI、Web 和连接池实现反向引入 core。Xberg 内置的分块或向量能力不会自动替代本项目的冻结 manifest、模型 profile 和索引生命周期契约。

### 4.2 运行与资源所有权

SDK 显式接收 `javax.sql.DataSource`、模型 provider、解析器与执行配置。默认借用宿主注入的 DataSource、HttpClient、Executor；SDK 关闭时不关闭这些借用资源。app 自己创建的连接池与线程池由 app 统一关闭。

构造 Client 不自动启动 worker、扫描目录、迁移数据库、打开端口、下载模型或安装全局 shutdown hook。生命周期通过明确的 start / stop / close 操作控制；SDK 不调用 `System.exit`，CLI main 才负责进程退出码。

| 模式 | 解析执行 | 明确要求 |
|---|---|---|
| 默认 CLI / standalone worker | 独立 Java 子进程加载 Xberg | app 显式配置 JDK、classpath、内存与超时 |
| SDK 进程内模式 | 宿主 JVM 直接调用 Xberg | 宿主使用 JDK 25 与对应 native 参数，承担原生调用的进程内故障边界 |
| SDK 子 worker 模式 | 使用调用方提供的解析 worker 配置 | 明确可执行文件、classpath、工作目录与资源限制；core 不自行寻找或拉起未知程序 |

解析同步 API 不要求数据库或模型服务；提交持久索引请求才要求完整存储和 worker。HTTP 请求返回后关闭的输入流，必须在接受成功前转为持久输入快照。

## 5. Java API 与资源生命周期

### 5.1 两个入口

| 入口 | 功能 | 所需依赖 |
|---|---|---|
| DocumentProcessor | 同步解析、清洗、分块、导出 | 解析器、处理配置、产物目录 |
| DocumentIndexer | 提交索引、查任务、取消、删除、查询 | DataSource、产物存储、任务适配；执行/查询按需使用模型 |

同步处理不要求 PostgreSQL、任务调度器或 embedding 服务。提交成功表示请求和 outbox 已持久化，不代表文档已经发布；CLI 的 --wait 只是等待业务结果。

拟实现的公共接口：

```java
public interface DocumentProcessor extends AutoCloseable {
    ProcessResult process(SourceInput source, ProcessOptions options);
}

public interface DocumentIndexer extends AutoCloseable {
    Submission submit(IndexRequest request);
    JobView getJob(JobId jobId);
    CancelReceipt cancel(JobId jobId, String idempotencyKey);
    DeleteReceipt delete(SourceRef source, String idempotencyKey);
    SearchResult search(SearchRequest request);
}

public interface WorkerRuntime extends AutoCloseable {
    void start();
    void stop(Duration gracePeriod);
}

public interface DocumentParser {
    ParserDescriptor descriptor();
    ParsedDocument parse(InputSnapshot input, ParseContext context);
}

public interface EmbeddingProvider {
    EmbeddingProfile profile();
    EmbeddingBatch embed(EmbeddingRequest request);
}
```

以上是 JDocIndex 设计接口，不是第三方现有 SDK。公共 DTO 不暴露 Xberg 类型、Jackson JsonNode、HikariDataSource 或调度器内部对象。

### 5.2 接入示意

```java
// 拟实现 API；dataSource、embedder、parserRegistry 均由普通 Java 代码构造。
var dependencies = IndexDependencies.builder()
        .dataSource(dataSource)              // 借用，SDK 不关闭宿主资源
        .embeddingProvider(embedder)
        .parsers(parserRegistry)
        .artifactStore(artifactStore)
        .build();

try (DocumentIndexer indexer = JDocIndex.open(config, dependencies);
     WorkerRuntime worker = JDocIndex.worker(config, dependencies)) {
    worker.start();                         // 显式启动
    Submission receipt = indexer.submit(
        IndexRequest.forFile(Path.of("manual.docx"))
            .namespace("demo")
            .collection("manuals")
            .sourceKey("product-42/manual")
            .idempotencyKey("import-20261211-001")
            .build());
    System.out.println(receipt.jobId());
    // 示例省略业务等待逻辑；结束时先停止 worker，再关闭应用自己创建的资源。
}
```

客户端和 worker 可以位于同一进程，也可以是共享数据库和产物卷的两个进程。两个入口都不能隐式再创建一个独立索引库。

### 5.3 所有权、取消和异常

- SDK 创建的资源由 SDK 关闭；宿主注入的 DataSource、HttpClient、ExecutorService 默认借用。
- SDK 不调用 System.exit，不安装全局 shutdown hook，不调整宿主全局日志设置。
- CLI/main 可以管理自身的 shutdown hook、线程池、连接池及退出码。
- SourceInput 的流必须在 submit 返回 ACCEPTED 前完整落盘、计算哈希；异步任务不持有会随请求关闭的 InputStream。
- 流是否由 SDK 关闭通过 SourceInput 契约明确，默认使用受控 supplier 并在消费后关闭；Path 输入只读取，不修改原文件。
- 用户取消请求先保存数据库意图，再尝试 interrupt/终止解析进程。HTTP 连接断开不自动取消已接受的持久任务。
- 领域异常提供 errorCode、retryable、source/job/stage；避免调用方靠异常字符串匹配判断恢复策略。

## 6. 统一文档模型与来源精度

### 6.1 以结构化文档作为清洗和索引输入

Xberg 的结果先映射到本项目版本化的 `ParsedDocument`，随后生成 Markdown、分块和质量报告。Java 业务模块只依赖本项目 IR，不向外暴露 Xberg record 或 native 内存对象。原始解析结果独立保存，便于复核和升级比较。

| 对象 | 首版必需内容 |
|---|---|
| ParsedDocument | schemaVersion、sourceID、generation、原文件引用、inputHash、parserFingerprint、capabilities、blocks、assets、pageCoverage、warnings |
| Block | blockID、type、order、parentID、headingPath、rawContent、cleanedContent、provenance |
| TableBlock | 行列数、单元格原文、row/col、rowSpan/colSpan、表头、单位与脚注；缺失属性保持未知 |
| Asset | 内部资源路径、媒体类型、大小、sha256、原始关联块 |
| QualityReport | 页面/工作表覆盖、失败与截断、关键内容缺失、门禁结论、规则版本 |

Xberg 1.5.4 的 `ExtractedDocument` 已提供 `content`、`metadata`、`tables`、`pages`、`elements`、`document`、`images`、`formulas`、`processingWarnings` 和 `ocrPageFailures` 等字段。`document` 中的节点具有父子关系、内容类型、可选页码、bbox及注释，可用于恢复层级；这些字段有些允许为空，适配器必须根据实际返回数据声明能力。[S2][S2]

**表格优先读取 `document` 树中的 `NodeContent.Table.grid`。** `TableGrid` 包含行列数与 `GridCell`；后者有 row、col、rowSpan、colSpan、isHeader 等信息。顶层 `Table.cells` 是二维字符串视图，单独使用它会丢失合并关系。树中未填充的属性不能靠文本形状猜出来；两种表格视图之间没有可靠关联时保留各自原始引用，避免按列表序号强行配对。[S4]

清洗后的文本与原始内容分别保存。数值默认保留字符串，避免改变前导零、精度、负号、百分号和单位。表格导出 Markdown 无法表达的结构可使用 HTML table，同时保留完整 IR。

### 6.2 来源定位按格式承诺

| 格式 | 首版来源 | 精度边界 |
|---|---|---|
| PDF | 原文件、页码；实际返回且验证过的区域 | bbox必须记录单位、原点、旋转与坐标系；无法转换时只承诺页级 |
| DOCX | 原文件、标题路径、解析树节点；实际得到的锚点 | Xberg页信息来自显式分页和缓存分页提示，作为SOURCE_PAGE_HINT，不承诺当前Word排版页 |
| PPTX | 原文件、原slide序号、节点；备注与正文分层 | 不从输出节点ID猜原shape ID；空白/隐藏slide需验证编号不漂移 |
| XLSX | 原文件、sheetName、解析表格与表内行列 | 表内row=0/col=0不能直接标成Excel A1；精确单元格由可选POI补充 |
| TXT/MD/HTML/CSV | 原文件、解析节点；实际可得的源码范围 | 源码offset需记录编码及单位，不能把渲染后Markdown偏移当原文偏移 |
| 图片 | 原图、实际检测区域 | 不虚构文档页码或文字框 |

Xberg DOCX解析器读取 `w:br` 与 `w:lastRenderedPageBreak`，并对表格内分页作延后处理；它没有执行Word完整排版。Excel统一输出逐sheet提供页面和sheetName，但当前表格输出路径没有完整承诺原Excel范围起点。因此默认允许BLOCK/SHEET等较粗精度；来源不足应降低精度并报告，不应补造精确位置。[S4][S4]

当前 PPTX 实现以原始播放列表与常规编号部件的对应关系校验 Xberg 1.5.4 的输出顺序。原生页内容与 Markdown 字节区间匹配后，按原始幻灯片编号记录 `pptxSlide`。默认索引包含隐藏页，隐藏状态写入逐页报告。演讲者备注单独保存在解析产物中。逐页正文和来源一一对应时按原始播放列表重排，保留原生顺序的解析产物。对应关系有歧义、重排会遗失文本或逐页正文覆盖不足时阻止发布。验收样本与协议版本见[当前交接](development/handoff.md)。

所有定位都绑定原文件哈希与generation。文档更新后，旧块位置仍指向旧快照。节点ID只在该次解析与固定版本内使用，业务sourceID不由上游节点ID生成。

### 6.3 覆盖情况与降级

PDF逐页记录 `PROCESSED_NONEMPTY`、`PROCESSED_EMPTY_CONFIRMED`、`EMPTY_OR_UNEXTRACTED`、`FAILED`、`NOT_PROCESSED`。Xberg的 `isBlank` 是输入证据之一；空字符串、缺页或没有OCR结果不能自行推导为合法空白。结合预期页数、实际页集合、`processingWarnings` 与 `ocrPageFailures`核对，发现截断或漏页进入复核或失败。

当前 XLSX 路径按原工作簿的表名、顺序与可见性核对逐表 Markdown。通过核对的工作表以 `xlsxSheet` 出现在分块来源区段，表级信息保存在解析产物和质量报告中。单表的二维单元格与 Markdown 行逐项匹配后，分块区段可带 `xlsxTableRows`（从 1 开始，含表头），用于定位抽取表内的行。原始 Excel 坐标须另有证据。Xberg 标为空表时，只有源部件能证实表体为空才允许略过，含未缓存公式的整表缺失会阻止发布。同样对有正文的工作表逐单元格扫描公式和缓存：源单元格缺少缓存值或持有 Excel 错误结果时，质量诊断带原始表名和 XML 声明的地址并阻止批准。

工作表与slide也保留预期序号、实际覆盖和隐藏标记的来源。合法空表/空slide与解析失败分开。未知覆盖不能计入“完整成功”。

## 7. Xberg 主解析器与按需增强

### 7.1 固定依赖和输出配置

首版锁定 `io.xberg:xberg:1.5.4`，Java25。官方Java包使用FFM，带平台native库，其POM使用Jackson2.23.0；运行组合按固定版本要求配置native access与preview参数，再在P0构建验证。不要采用main分支已经变化的版本号或示例作为1.5.4合同。[S1]

真实API的最小形态如下；文件快照、超时和结果验证由外层负责：

```java
ExtractionConfig config = ExtractionConfig.builder()
    .withIncludeDocumentStructure(true)
    .withPages(PageConfig.builder().withExtractPages(true).build())
    .build();

ExtractInput input = ExtractInput.builder()
    .withKind(ExtractInputKind.URI)
    .withUri(snapshotPath.toAbsolutePath().toString())
    .build();

ExtractionResult output = Xberg.extract(input, config);
```

调用方逐项验证 `output.results()`，不能在空结果时直接 `.get(0)`。本项目单文件接口预期一份主文档；嵌入附件默认不递归建库，若返回子内容则记录数量和处理策略，不能暗中扩大输入范围。文件URI由可信本地快照生成，上传者不能提供任意网络URL交给解析器。

解析profile显式设置输出形式、文档树、分页、图片、OCR、内容过滤和资源上限。上游分块、向量化、摘要、翻译、脱敏、LLM结构提取等功能不进入默认解析profile；本项目在Java流水线中实施清洗与分块。配置必须区分“关闭”“默认”“未支持”，不能因为遗漏字段而悄悄启用远程能力。[S2]

### 7.2 确定路由

| 输入/结果 | 首版路径 |
|---|---|
| DOCX、XLSX、PPTX、TXT、MD、HTML、CSV | Xberg统一解析 |
| 普通PDF | Xberg原生提取；按固定profile启用本地OCR回退 |
| 扫描PDF、图片 | Xberg已安装的本地OCR backend，模型与语言包预先准备 |
| PDF/图片复杂布局或质量门禁不通过 | 启用增强profile时，MinerU standard全文件重解析一次 |
| 需要原Excel单元格、格式或合并区域 | 可选POI补充适配器，按原文件读取并校验来源映射 |
| 上游明确不支持、损坏或依赖缺失 | 明确失败/复核，保留原因与已有产物 |

Xberg本身覆盖Office、PDF和图片，提供结构、表格和OCR扩展。选择它作为主解析器是复用范围与接入成本的决定，不代表已证明其在全部中文扫描件或复杂表格上质量最优。[S1]

MinerU增强生成另一套独立候选结果。选定合格候选后再冻结统一IR；首版不自动把两引擎的部分段落拼起来，避免页码、重复内容与阅读顺序失配。增强失败保留原候选和失败原因，不把不合格结果自动发布。Office调用MinerU时仅允许其支持的flash路径；PDF/图片standard不能推广到Office。[S13]

POI只补充有明确需求的原文件字段。若无法可靠匹配Xberg节点，应输出独立定位记录或采用完整POI表格候选，不能按相似文本强制合并。首版不默认引入全量Tika、POI和PDFBox解析链。

### 7.3 内容选择必须可解释

DOCX的批注、修订、页眉页脚、隐藏文字、文本框，PPTX的备注与隐藏slide，XLSX的隐藏sheet、公式与缓存值均写入profile契约。能通过固定版本实现并验证的策略才声明支持；若业务要求的包含/排除策略无法确认，应报告 `UNSUPPORTED_CONTENT_POLICY` 或转人工复核，不能无声忽略。

公式保留实际LaTeX/原始内容与来源，缺失时不调用LLM补写事实。Excel公式、缓存计算结果与数学公式列表分别处理。截断、未处理附件、OCR失败和不支持内容必须穿透到质量报告。

### 7.4 可选补充适配器的最低合同

POI适配器保存sheet、真实cell/range、原值、显示值、格式、公式与缓存值，显式固定locale。默认不重新求值，不访问外部工作簿；缓存可能过期，报告其来源，不能伪造不存在的计算结果。[S14]

MinerU固定调用示意：

```bash
mineru-kit parse input.pdf -o result.zip --format zip --tier standard --ocr-mode auto
```

输入快照若保存为source.bin，调用前在私有目录建立经过MIME/容器验证的input.pdf等规范文件名，并核对内容哈希。该版本按扩展名校验，不直接把.bin传入CLI。消费ZIP中的middle_json.json、structured_content.json和images；前者按docvortex.middle/2.0协议验证，后者不能套用同样的schema字段要求。保存原始Markdown作诊断，统一Markdown仍由IR导出。[S13]

首版关闭MinerU长页自动分页，避免处理页号混作原页号；模型和语言资源预置，完全离线profile拒绝远程VLM地址。增强器未启用时不要求安装其Python运行环境。

## 8. 解析执行隔离与冻结产物

### 8.1 两种运行方式

独立worker默认由Java父进程启动短生命周期parser子JVM，子JVM加载Xberg native库并写结果文件。这样native崩溃或失控解析可以终止子进程并恢复主worker。SDK允许调用方显式选择进程内解析或外部worker路径，不在构造函数中自动启动进程。

进程内模式适合可信输入和已验证运行组合；Java线程取消或 `Future.cancel(true)` 不证明native执行已经结束。硬超时与强制回收使用进程边界，不能在SDK中强制退出宿主JVM。子JVM参数、平台库、模型目录及Java版本都属于部署清单。[S1]

父进程使用 `ProcessBuilder` 参数列表，独立消费stdout/stderr并设置日志上限。请求和结果通过任务私有目录中的JSON文件传递；stdout用于有界日志。目录按generation和attemptToken隔离，终止时处理进程树，确认退出后才允许清理。输入复制或只读打开，调用前后核对哈希。

Java清洗、质量检查和分块在返回后显式执行，不依赖FFI postprocessor回调。这样结果可持久化复用，也能把解析异常与后处理异常分别定位。

解析并发设为独立配额，不能把虚拟线程数量当作可同时运行的OCR任务数。父进程限制文件大小、页数、输出资源数量与总字节；子JVM设置堆上限，容器或进程监督再约束native内存与临时磁盘。native内存不计入Java堆，只有`-Xmx`不能覆盖整个解析进程的资源占用。

完全离线profile在启动前检查OCR backend、中文/英文语言包、布局模型和动态库是否齐备，记录文件摘要。缺少资源时doctor给出准备清单，处理阶段不得自动切到远程VLM或下载模型。选定运行组合要在断网条件下完成真实Office、PDF和图片样例；“设置了本地路径”本身不作为断网运行的验收证据。

### 8.2 输出合同

每次成功解析至少生成原始结果、`parsed.json`、资源清单和质量报告；清洗分块阶段再生成`cleaned.json`、`document.md`、`chunks.jsonl`。结果必须在进程成功退出后验证：JSON可读、schema匹配、主文档存在、资源路径不越界、引用文件存在、数量与大小受限、页覆盖和警告已处理。仅退出码0不能代表解析合格。

解析指纹包含输入sha256、Xberg版本/native构建、profile规范化JSON、OCR模型与语言包摘要、IR映射规则版本；增强时增加实际MinerU版本与模型摘要。线程数、日志级别和密钥不放入语义指纹。冻结产物使用不可覆盖路径，登记sha256；后续重试只能复用校验通过的同指纹产物。

保存所选Java绑定能导出的完整结果，IR映射使用明确版本；绑定未暴露的信息不能宣称已经原样保留。若后续加入原始JSON接口，再按其契约透传未知字段。升级依赖不得悄悄复用旧缓存。清洗、分块、模型或内容策略改变时创建新generation，已经冻结的chunk内容与ID不原地改写。


## 9. 清洗、分块与质量门禁

### 9.1 清洗在 Java IR 层执行

Xberg 输出先映射 IR，再执行领域清洗；保留 rawContent、cleanedContent 和变更记录。不依赖原生 FFI postprocessor 回调承担唯一清洗逻辑。

| 规则 | 默认策略 |
|---|---|
| 换行/空白 | 保守统一；代码、公式、表格独立处理 |
| 页眉页脚 | 依据位置和跨页重复证据处理，保留删除理由 |
| 重复内容 | 默认标记，避免删除不同章节的同义条款 |
| 导航噪声 | 按规则标记 HTML 导航，保留原来源 |
| 断行/断词 | 只有证据充分时合并，避免跨标题和表格 |
| 数字与单位 | 保留前导零、小数位、百分号、负号、币种、上下标 |
| 编码异常 | 记录替换字符与解码信息，不能静默吞掉乱码 |

不默认改写、翻译、摘要替换或纠正原文事实。每次变更记录 ruleId/version、blockId、原范围、原因和变更摘要。影响文本的配置加入 pipeline fingerprint。

### 9.2 默认分块策略

默认 targetTokens=512、overlapTokens=64，仅作为待验证起点；maxInputTokens 来自固定 embedding profile。实际输入包括标题前缀、表头和模板，不能只统计正文。

1. 按标题树和内容块建立候选组。
2. 合并短小且连续的段落，保留所有来源关联。
3. 长段落按句子/文本边界切分；需要时局部重叠。
4. 表格按连续行组拆分，重复必要表头和单位，保存 tableId 与行范围。当前已核实的单表 XLSX 长表按连续数据行成组，表头与数据分别保留原始 Markdown 区间和表内行号。
5. 代码保留缩进、语言和块关系；公式与解释相邻保留。
6. 生成展示文本、实际 embedding 输入与来源列表。
7. 冻结 chunks manifest，固定顺序、内容、哈希和 chunkId。

chunkId 由 namespace/collection/source/generation/ordinal 等字段确定，不能仅用正文哈希。相同内容在不同位置出现，仍是两个有不同出处的 chunk。

模型没有可用 tokenizer 时，只能标记经过目标语料验证的 estimatedTokens。单个冻结 chunk 仍超出模型限制时，本 generation 不发布；调整分块策略后新建 generation。不得在一次重试中悄悄改变冻结文本、截列或删公式。

### 9.3 质量结论

| 结论 | 行为 |
|---|---|
| PASS | 按正常索引步骤继续 |
| PASS_WITH_WARNINGS | 在策略明确允许的条件下继续，并对查询返回限制 |
| REVIEW_REQUIRED | 保存产物和报告，保留旧 active，暂停业务处理 |
| FAILED | 返回具体原因，不写空索引、不伪造成功 |

检查包括：预期页面覆盖、OCR失败页、结构丢失、关键数字/表格完整性、来源可用性、文本异常和输入限制。上游有 qualityScore 字段不等于它适用于所有格式或已经校准，不能只用单一分数自动判定。

人工批准必须绑定 generation 与质量报告哈希；批准后重新执行门禁检查。不能批准缺页、数据损坏或超模型硬上限等无法形成有效索引的问题。是否允许定位降级等软问题，由明确策略决定并保留审批记录。

## 10. Embedding 与完全离线配置

### 10.1 首个真实适配器

首版使用 JDK HttpClient 调用 Ollama 的 POST /api/embed。提交文本数组，并显式设置 truncate=false；该接口默认允许截断，省略配置可能使索引文本与真正送入模型的内容不一致。[S8]

```json
{
  "model": "embeddinggemma:300m",
  "input": ["标题：安装说明\n正文：……"],
  "truncate": false
}
```

示例模型是用于跑通链路的起点，不宣称其对所有中文领域最优。P0 创建 collection 时实际探测并记录维度、模型摘要和输入限制，不在方案中虚构固定 digest。

复用 HttpClient，设置连接超时、请求超时、响应大小和并发上限；连接失败、429、临时5xx等按明确策略重试，配置错误与维度错误直接失败。使用请求幂等和向量缓存减少重复计算，但不假设远程推理调用本身恰好一次。

### 10.2 Collection 固定向量空间

保存 provider、modelId、modelDigest/revision、profileVersion、dimensions、maxInputTokens、tokenizer、normalization、distanceMetric、documentTemplateVersion、queryTemplateVersion。

首版使用 cosine。文档输入与查询输入模板分别保存；模型、维度或不兼容的模板变更时创建新 collection 并重建。即使维度相同，也不能混用不同模型的向量。

模型服务使用可变 tag 时，在创建时解析并固定映射；运行中发现模型漂移则拒绝混写。只把字符串模型名写入配置不足以保证空间稳定。

### 10.3 缓存与结果校验

缓存键包含 namespace/作用域、完整 profile 指纹、用途 DOCUMENT/QUERY 和实际输入哈希。默认不跨作用域共享正文缓存。

校验向量数量、返回顺序、维度、有限数值和非零范数；不产生随机向量、全零兜底或失败后的空成功。模型调用在数据库事务外，缓存与 chunk 批量写入在短事务内。

### 10.4 完全断网

提前准备 Ollama及模型、Xberg启用的OCR/布局模型和原生库，明确缓存和语言数据路径，关闭云端能力并验证实际网络行为。Ollama 可配置 OLLAMA_NO_CLOUD=1，但仍必须做断网验收。[S8]

Xberg 本地库能加载，不代表OCR模型已经下载；MinerU如果启用，也必须单独准备其运行时与模型。运行期不因缺模型自动下载或切换远程服务。

## 11. 数据与产物存储设计

### 11.1 默认数据库边界

业务元数据、任务投递记录、检查点、向量和 db-scheduler 表放在同一个 PostgreSQL，分别使用受控业务 schema 和队列 schema。首版不要求 Redis、Kafka或外部向量库。

各业务 DAO 在一项事务中共享同一个 java.sql.Connection。相同 DataSource 下多次 getConnection 不等于同一事务；scheduler 的连接也不能假定自动加入业务事务。

共享连接池保留正常auto-commit默认值。业务代码在借出的连接上明确开始/提交/回滚事务，归还前恢复连接状态；不能把整个DataSource设为autoCommit=false后交给scheduler而遗漏提交。

### 11.2 表结构契约

| 表 | 核心字段/用途 |
|---|---|
| di_collection | namespace、name、embedding_profile、profile_hash、dimensions |
| di_source | collection_id、source_key、revision、active_generation、deleted_at、业务元数据 |
| di_generation | source_id、generation、input_hash、metadata_hash、pipeline_hash、state、manifest_hash、published_at、retired_at |
| di_request | namespace、operation、idempotency_key、request_hash、result、expires_at |
| di_job | source_id、generation、dispatch_seq、active_task_instance、active_attempt_token、active_claim_version、active_picked_by、business_status、cancel_requested、错误与时间 |
| di_outbox | job_id、dispatch_seq、task_instance、投递状态、delivery_token、claim_until、重试时间/次数与最后错误 |
| di_checkpoint | job_id、generation、stage、artifact_ref/hash、cursor、schema/profile版本 |
| di_chunk | collection_id、source_id、generation、ordinal、content、provenance、embedding、dimensions、profile_hash |
| di_artifact | source_id、generation、kind、uri、sha256、size、schema_version |
| di_review | generation、report_hash、decision、actor、request_key、created_at |
| di_embedding_cache | scope、profile_hash、purpose、input_hash、vector |
| scheduled_tasks | 采用固定版本 db-scheduler 官方 DDL，不自行仿造调度状态机 |

关键约束：collection内sourceKey唯一；source+generation唯一；namespace+operation+幂等键唯一；job+dispatch_seq的outbox唯一；generation+chunk ordinal唯一。chunk/source/generation/collection归属用外键或复合约束保证。

source.revision 是最新接受意图的单调版本。取消和删除也可以推进它；generation只对应一次索引构建，编号允许存在空隙。队列历史清理不删除业务结果。

### 11.3 JDBC 与向量

固定 pgvector-java JDBC 适配，借出连接后完成类型注册，再用 PreparedStatement 绑定 new PGvector(float[])。类型注册与连接相关，不能只注册池中的一条连接。迁移/doctor 用无需先存在vector类型的bootstrap连接。[S9]

```java
PGvector.registerTypes(connection);
try (PreparedStatement statement = connection.prepareStatement(sql)) {
    statement.setObject(1, new PGvector(values));
    statement.executeUpdate();
}
```

示例仅说明向量参数绑定；实际SQL还包含source/generation/ordinal等约束。vector列保存不同collection的维度时使用明确dimensions字段和 vector_dims 检查；首版精确检索，不建立跨不同维度的通用ANN索引。

### 11.4 文件产物

每个不可变 generation 保存输入快照、source metadata、parser原始结果、parsed.json、cleaned.json、document.md、chunks.jsonl、quality-report.json及assets。输出目录用内部ID组织，不直接使用不可信原始文件名。

源文件只读；临时工作目录按 generation+invocation UUID 隔离；冻结产物采用不可覆盖路径和内容哈希。先写入并校验文件，再事务登记引用。事务回滚留下的文件是可清理孤立产物，不算有效检查点。

worker与提交端分离时必须共享产物卷及路径映射。同一个数据库不会让两台机器的本地路径自动可见；跨主机首版通过HTTP上传，或部署时显式配置共享持久卷。

数据库与产物卷配套备份。GC只清理已退役/放弃、没有当前引用且没有活跃解析子进程使用的版本；不能仅因“不是active”就删除正在构建的新版本。

## 12. 请求幂等与 outbox 投递

### 12.1 分清文档、版本与投递身份

| 身份 | 定义 |
|---|---|
| sourceID / sourceKey | 稳定业务文档；更新内容不更换身份 |
| inputHash | 输入快照字节哈希，不充当永久文档身份 |
| generation | 本次冻结的索引版本，对应接受时的 source revision |
| businessJobID | 一次索引请求的业务任务 |
| dispatchSeq | 该业务任务的投递代次；人工批准或显式恢复时增加 |
| taskInstanceID | 由 businessJobID + dispatchSeq 确定，重发同一 outbox 时不变 |

普通框架重试沿用当前 task instance；显式重新投递使用新代次。不要删除后复用旧 instance ID 来表示另一轮业务执行。

### 12.2 业务幂等

`di_request` 保存 namespace、idempotencyKey、operation、规范化 requestHash 和原始结果。在相同namespace与operation内，相同key/相同payload返回原结果；相同key/不同payload返回冲突。UNCHANGED、删除和人工审批也保存结果，不能因为没有创建任务就跳过幂等记录。

内容去重只比较当前生效版本和当前有效的进行中意图。如果 active=A、B 正在构建，此时再提交 A，需要新 revision 取代 B；只看 active 内容相同而返回 UNCHANGED，会让用户已经撤回的 B 随后发布。相关元数据、解析 / 清洗 / 分块配置和向量 profile 改变，也可能需要新 generation。

### 12.3 接受请求的事务

先保存不可变输入快照、计算哈希，再开始 JDBC 短事务。按稳定顺序锁定 source，决定复用或增加 revision，写入 generation、di_job、di_request 和待投递 outbox，最后提交。**这些 DAO 使用同一个 `Connection`**；不能分别从 DataSource 取连接，却认为它们属于同一事务。

事务失败时业务记录和 outbox 一起回滚；已落盘但未被引用的文件作为孤立产物清理。提交响应丢失时按幂等键核对数据库，不盲目创建另一份请求。

db-scheduler 16.12.0 的公开 SchedulerClient 从 DataSource 获取连接，没有接收现有 Connection 的 schedule 重载。因此本方案不承诺业务提交与调度表插入同事务，也不引入 Spring 事务代理。[S5]

### 12.4 dispatcher 的最小协议

1. 短事务领取到期 outbox，写入投递 token 和有界领取期限后提交。
2. 读取业务事实；请求已终态或该 dispatch 已失效，则关闭这条 outbox，不恢复业务状态。
3. 在业务事务之外调用 `scheduleIfNotExists(taskInstance, executionTime)`，同一记录始终使用同一 instance ID。
4. 成功创建或确认对应 instance 已存在后，用投递 token 条件更新 outbox 为已投递。
5. 调用失败、结果不确定或 ACK 前退出，领取期限届满后重发同一记录；采用有界退避并暴露失败原因。

dispatcher 可使用固定延迟线程；启动扫描数据库即可恢复，不依靠内存通知作为唯一投递途径。领取期限只保护 outbox 投递，不另建一套文档执行租约和重试引擎。

投递与业务终态可能并发：即使终态检查后又插入了多余队列行，worker 也只能读取终态并收尾，不能把 PUBLISHED、FAILED、CANCELLED 或 REVIEW_REQUIRED 改回运行中。调度记录存在期间的去重不能替代长期业务幂等；one-time 成功后调度行会被删除。整体保证是至少一次投递、幂等业务处理，不宣称恰好一次。

### 12.5 人工批准与显式恢复

审批请求带幂等键，决定绑定 generation 和冻结质量报告哈希。在 source → di_job 的持锁事务中确认该请求未被更新取代、删除或取消；保存决定，增加 dispatchSeq，写入新 taskInstanceID 和 outbox，清空旧 invocation token及claim绑定，将businessStatus由REVIEW_REQUIRED改为ACCEPTED，再提交。合法的失败恢复也要显式记录恢复决定和预算，把允许继续的业务状态改为ACCEPTED；不能保留终态后期待新worker自行复活它。

重复审批返回同一次已接受投递。新投递复用冻结解析与 chunk 产物，但重新检查门禁；审批不能修改 manifest，也不能批准另一个版本。队列记录意外缺失而业务未完成时，先核对原因和重试预算，经明确恢复决定创建新 dispatch；不能周期性把全部失败、等待复核任务自动复活。

## 13. 持久执行、检查点与异常收尾

### 13.1 框架职责与任务数据

使用 `db-scheduler` 核心库，不引入其 Spring Starter。一个索引任务定义为 `OneTimeTask<Void>`；instance ID 只编码 businessJobID 和 dispatchSeq，业务参数从数据库读取，输入内容从不可变快照读取。`task_data` 保持 null。固定版本的默认 JavaSerializer 对 null 直接返回，不执行对象反序列化；本项目可进一步使用只接受 null、拒绝非空数据的 Serializer。[S7]

Scheduler 显式构造、`start()`、`stop()`。SDK 不自行注册 JVM shutdown hook；独立 CLI 负责进程生命周期。首版一个活跃 worker 进程、有限线程和分阶段资源配额，采用 PostgreSQL lock-and-fetch，预取上限不超过可运行线程规模。心跳、超时与停止宽限在配置中明确。[S5]

### 13.2 队列归属与业务资格分别判断

| 校验 | 条件 | 不满足时 |
|---|---|---|
| 自己的队列行归属 | task_name/task_instance、picked、picked_by、version与本次领取一致 | 不再写业务数据，不拿新claim执行收尾 |
| 当前业务执行绑定 | 当前dispatch匹配，且已绑定的invocation token一致 | 被新dispatch取代、拥有不同旧instance的调用只收尾自己的队列行，不修改新di_job；相同instance的token不匹配则不能终结新调用 |
| 索引写入资格 | revision 对应本 generation，未删除 / 取消，业务状态允许处理 | 若仍拥有当前业务调用，可保存旧请求终态并正常结束自己的任务 |

已经被新请求取代的任务无需重试到耗尽预算。反之，真正丢失归属的旧调用不能修改新调用的状态。队列收尾要求归属有效，不能被“必须是最新 revision”的发布条件阻止。

### 13.3 领取身份与写入保护

handler 从 `ExecutionContext.getExecution()` 获取 task instance、pickedBy 和 version。固定版本的 PostgreSQL lock-and-fetch 原子设置 picked=true、领取者与心跳，同时增加 version；日常 heartbeat 不增加 version。[S6]

进入 handler，在不可跳过的入口事务中按 **source → di_job → scheduled_tasks** 锁序，依次处理：

1. 验证task_name/task_instance属于本次调用，picked=true，picked_by/version与领取快照一致。
2. 若本次是被新dispatch取代的不同旧instance，直接结束旧handler；只收尾自己的队列行，不修改新di_job的状态或token。
3. 对本invocation已经建立过绑定的重复检查，必须验证token；不匹配不能正常返回去终结同instance的新执行。首次领取尚未绑定时，不把上一次claim的旧token误判为当前调用失效。
4. 入口立即检查generation.published_at与业务终态；已经发布、失败、取消或等待复核，只结束本次队列处理，不再解析、向量化或切换指针。
5. 当前业务调用仍有效但source意图已失效时，保存对应取消/取代终态并退出。
6. 其余合法新claim登记随机invocation token及其claim关联；同一claim若已绑定另一invocation，不能覆盖token。

提交后才执行耗时操作。每次登记产物、保存检查点、写入 chunks 或发布，都在短事务中重新锁行，重复 claim / 当前 dispatch / token 检查，并核对最新业务意图。旧子进程的临时目录按 invocation token 隔离；它结束得晚也不能覆盖已冻结产物。

队列表读取封装为绑定 16.12.0 的适配器，升级前验证字段与语义。只查询 / 加锁，不自行 UPDATE 调度状态。version 不是跨删除重建的全局令牌，因此仍需独立 dispatch 身份和业务 token。

### 13.4 阶段检查点

| 阶段 | 持久结果 |
|---|---|
| 输入检查 | 输入哈希、限制和快照引用 |
| 解析 | IR、解析器原始结果、资源清单 |
| 清洗分块 | 清洗审计、冻结 chunk manifest |
| 质量门禁 | 质量报告、通过结论或复核决定 |
| 向量化与暂存 | 向量缓存、已写批次 / 游标 |
| 发布 | 完整性结果和业务发布事实 |

在 `di_checkpoint` 保存 stage、artifactRef、哈希、schema、pipelineFingerprint 和游标。检查点与对应业务写入使用同一个 Connection 提交，提交成功才算阶段完成。外部解析、模型 HTTP、文件写入均在事务之外；先完成文件落盘和校验，再短事务登记不可变引用。

恢复时重新读取检查点并检查文件、哈希和版本，不依赖上次进程的内存变量。冻结 chunk manifest 不在重试中重新分块；单 chunk 超过模型限制应明确失败，再由新 generation 使用新配置重建。缓存按实际输入和完整模型 profile 匹配。

### 13.5 正常终态与失败处理

质量未过时，在归属有效的业务事务中保存 REVIEW_REQUIRED 和报告引用；提交后退出整个 handler，让 one-time task 正常收尾，不能继续向量化或发布。配置错误和明确永久失败也先保存业务终态，再结束队列执行。临时错误抛出，由框架有界退避重试。

重试耗尽采用自定义 FailureHandler：先以归属检查持久化 FAILED，提交后通过官方 ExecutionOperations 移除任务。**不要把唯一的 FAILED 持久化放到 `thenRemove(listener)` 的 listener 中**，该便利 API 先移除队列、再调用 listener，存在进程中断窗口。业务持久化失败就不移除队列。[S7]

丢失归属抛出专门异常，由受控 FailureHandler 识别；它不改业务状态，也不以当前数据库最新 claim 调用移除 / 重排。固定版本的框架移除和重排带原 version 条件，旧 version 不匹配会失败；不得捕获后改用新 version 再试。错误处理本身的失败要可观测，不能返回索引成功。[S6]

### 13.6 心跳失效与进程停止

框架会检测失去心跳的 execution，默认重新调度；这不证明旧线程或子进程已经停止。前述事务保护仍然必需。Java interrupt 不保证中断所有原生调用；独立 worker 使用有界阶段超时、子进程清理和进程监督，SDK 报告不可取消故障而不擅自退出宿主 JVM。

停止时先停止接受 / 派发新任务，再等待当前步骤在宽限内结束。无法结束时由独立进程监督器处理；恢复通过数据库事实与冻结产物进行。每个阶段使用短事务，避免业务锁阻塞心跳超过阈值。

## 14. 原子业务发布与 reader 查询

### 14.1 生效版本切换

构建新 generation 时保留旧 active。只有 manifest、chunk 数量与身份、来源信息、向量维度 / profile、质量门禁都验证通过，才允许发布。

在同一 JDBC 事务中：

1. 按 source → di_job → scheduled_tasks 锁序验证当前调用归属。
2. 若目标已有 published_at，只读取历史结果并结束本次处理，不重新写 chunks 或切换指针；历史版本后来被取代也不得重新激活。
3. 检查 revision、删除 / 取消状态、当前 dispatch，重新确认质量通过或与当前报告哈希匹配的批准记录。
4. 将目标标记 PUBLISHED，保存 published_at；仅当旧 active 不同于目标时，将旧版本标记 RETIRED。
5. 切换 source.active_generation，保存业务任务 PUBLISHED，一起提交。

handler 成功返回后，由 db-scheduler 完成自己的队列收尾。**业务发布与调度表删除是两个提交，不承诺同事务。** 如果发布后、队列删除前崩溃，重入识别 published_at，只结束队列处理。提交结果不确定时先查询业务事实，不能盲目撤销或创建新版本。

业务 PUBLISHED 是历史发布事实；是否当前生效由 active 指针决定。调度行消失可能表示正常完成、失败收尾或人工管理，不能作为成功证明。

### 14.2 单语句限制可见版本

所有索引读取统一经过 reader。SQL 示意，使用 PreparedStatement 绑定参数：

```sql
WITH visible AS MATERIALIZED (
    SELECT c.id, c.content, c.provenance, c.embedding
    FROM docindex.di_chunk c
    JOIN docindex.di_source s
      ON s.id = c.source_id AND s.collection_id = c.collection_id
    JOIN docindex.di_collection k ON k.id = c.collection_id
    WHERE k.namespace = ?
      AND k.id = ?
      AND c.profile_hash = ?
      AND c.dimensions = ?
      AND s.deleted_at IS NULL
      AND s.active_generation = c.generation
)
SELECT id, content, provenance,
       embedding <=> CAST(? AS vector) AS distance
FROM visible
ORDER BY distance, id
LIMIT ?;
```

不同 collection 可能有不同维度，先以 MATERIALIZED CTE 隔离合法 collection / profile / dimensions 候选，再计算距离。调用前验证查询向量与 collection 维度相同。首版精确查询建立基线，ANN 后置。

每次查询使用独立的新 READ COMMITTED 快照，不继承宿主长时间 REPEATABLE READ 事务。已经开始的查询可能看到自己的旧快照；删除提交后新开始的查询应排除该 source。更新 / 删除与发布都锁同一 source 行，按事务顺序决定结果，不许后台任务绕过 reader 暴露暂存版本。


## 15. 更新、删除、取消与目录同步

### 15.1 更新与重复内容

sourceKey代表业务文档身份，内容哈希代表一次输入字节。文件名和内容哈希不直接充当文档唯一身份。新内容、影响索引的元数据或pipeline配置变化，创建新generation。

仅对当前有效的意图做UNCHANGED判断。若active是A，B正在构建，此时又提交A，必须接受新的revision取代B；不能返回UNCHANGED后让B覆盖用户最后的选择。

### 15.2 删除

在持锁业务事务中推进source.revision，保存deleted_at，清空active_generation，并把原active标为退役；同事务保存DELETE幂等结果。随后取消待处理投递、尝试停止执行以减少计算。

删除的可见性来自业务事务，而不是等待物理向量或队列清理。旧worker每次写入/发布检查意图后，不能使已删除文档复活。恢复文档通过新的导入意图；重放旧删除key只返回旧结果。

### 15.3 取消与重试

取消最新构建时使其发布资格失效，保留旧active。取消过时job不能推进revision而误伤后来接受的新构建。

临时错误由db-scheduler做有界重试。明确永久失败和质量复核先保存业务事实，再结束队列执行。人工继续或修复后的重投生成新的dispatch_seq/task_instance，并清除旧invocation token。

同一冻结generation可复用输入、解析、分块和已验证的向量缓存。改变解析配置、文本、chunker或模型不能称作“原任务简单重试”，应创建新generation，必要时新collection。

### 15.4 目录同步

首版通过显式scan批次，记录扫描根、scope、sourceKey规则、开始/结束和每个文件结果。只有完整成功扫描的批次才允许执行pruneMissing；中断、权限不足、目录暂时不可达时不批量删除未见文件。

pruneMissing默认关闭。路径规范化要处理大小写、符号链接和Windows路径差异，重命名是否代表同一文档由sourceKey策略决定，不能随意猜测。

## 16. CLI 与 HTTP 接口

以下命令是拟实现的JDocIndex接口，不是Xberg CLI原生命令。

| 命令 | 作用 |
|---|---|
| docindex doctor --config ... | 检查版本、native加载、目录、模型、数据库与schema |
| docindex migrate --config ... | 显式迁移本项目业务和队列表 |
| docindex parse FILE --out DIR | 解析并导出IR/Markdown，不要求数据库或向量模型 |
| docindex process FILE --out DIR | 解析、清洗、分块与质量报告，不写索引 |
| docindex collection create NAME | 探测并冻结embedding profile |
| docindex ingest FILE --collection NAME --source-key KEY | 保存快照并接受持久索引请求 |
| docindex worker | 显式运行outbox投递与持久worker |
| docindex job get ID | 读取业务结果、阶段、质量与队列快照 |
| docindex job cancel ID | 提交取消意图 |
| docindex job retry ID | 合法恢复或修复后的显式重新投递 |
| docindex review approve ID --report-hash HASH | 有幂等键的人工批准 |
| docindex source delete KEY | 删除索引可见性，后续清理物理数据 |
| docindex search --collection NAME --query TEXT | 使用受控reader验证检索和出处 |
| docindex scan DIR | 显式目录批次，缺失删除需另外开启 |
| docindex serve | 启动可选HTTP示例；worker是否同进程由配置明确 |

成功输出支持JSON，日志写stderr；持久任务返回ACCEPTED与jobId。--wait设置上限并轮询业务状态，超时只停止等待，不自动撤销任务。

### 16.1 最小 HTTP 契约

| 方法/路径 | 语义 |
|---|---|
| POST /v1/collections | 创建并冻结模型profile |
| POST /v1/index-jobs | 上传并接受索引请求，返回202和jobId |
| GET /v1/jobs/{id} | 返回businessStatus、stage、queueSnapshot、结果与错误 |
| POST /v1/jobs/{id}/cancel | 幂等取消 |
| POST /v1/jobs/{id}/retry | 合法显式重投 |
| POST /v1/jobs/{id}/review | 保存绑定报告的批准/拒绝决定 |
| DELETE /v1/sources/{id} | 逻辑删除并返回持久结果 |
| POST /v1/search | 带作用域的最小检索 |
| GET /health | 示例进程健康状态 |

JDK HttpServer示例首版采用原始二进制body上传，Content-Type和必要元数据放受控header/query，避免自行实现复杂multipart解析。输入受大小、时限、并发和文件数限制；不接受任意服务器路径代替上传。[S10]

HTTP handler只完成上传落盘和提交，不在请求线程完成整个OCR/索引。鉴权由示例配置或上层应用提供；面向公网时由宿主Web层负责正式入口，SDK保持普通Java接口。

## 17. 配置与启动校验

### 17.1 拟实现配置示例

下列字段是 JDocIndex 自有配置契约，由 adapter 映射为底层参数；不是可以直接交给 Xberg 或 db-scheduler 的原生配置。数值是首版保护上限，不是吞吐量或支持规模承诺。

```json
{
  "schemaVersion": 1,
  "dataDirectory": "./data/docindex",
  "database": {
    "jdbcUrl": "jdbc:postgresql://127.0.0.1:5432/docindex",
    "usernameEnv": "DOCINDEX_DB_USER",
    "passwordEnv": "DOCINDEX_DB_PASSWORD",
    "businessSchema": "docindex",
    "schedulerTable": "docindex_queue.scheduled_tasks",
    "maximumPoolSize": 10
  },
  "parser": {
    "engine": "xberg",
    "version": "1.5.4",
    "mode": "child-jvm",
    "javaExecutable": "/opt/java/bin/java",
    "classpathEntries": ["./lib/*"],
    "workerMainClass": "dev.docindex.app.ParserWorkerMain",
    "nativeTemporaryDirectory": "./data/docindex/native-tmp",
    "modelDirectory": "./models/xberg",
    "allowRuntimeModelDownload": false,
    "includeDocumentStructure": true,
    "extractPages": true,
    "ocr": {
      "backend": "tesseract",
      "languages": ["chi_sim", "eng"],
      "tessdataDirectory": "./models/xberg/tessdata",
      "forceOcr": false
    },
    "maxConcurrentProcesses": 1,
    "timeoutSeconds": 300,
    "heapMegabytes": 1024,
    "maxLogBytes": 5242880
  },
  "limits": {
    "maxInputBytes": 52428800,
    "maxPdfPages": 200,
    "maxExtractedBytes": 536870912,
    "maxExtractedEntries": 10000,
    "maxParserOutputBytes": 268435456
  },
  "embedding": {
    "provider": "ollama",
    "baseUrl": "http://127.0.0.1:11434",
    "model": "embeddinggemma:300m",
    "batchSize": 16,
    "maxConcurrentRequests": 2,
    "requestTimeoutSeconds": 60,
    "truncate": false
  },
  "jobs": {
    "workerThreads": 2,
    "pollIntervalSeconds": 5,
    "heartbeatIntervalSeconds": 30,
    "missedHeartbeatsLimit": 6,
    "attemptTimeoutSeconds": 900,
    "maxAttempts": 3,
    "shutdownGraceSeconds": 30,
    "outboxPollSeconds": 1,
    "outboxClaimSeconds": 30
  },
  "http": {
    "enabled": false,
    "bindAddress": "127.0.0.1",
    "port": 8090
  }
}
```

示例以 Linux 分发包为背景。Windows 显式配置本机 `java.exe`；所有相对路径相对已确定的应用目录解析，并在启动后保存为规范绝对路径。app 使用 `ProcessBuilder` 参数列表启动子进程，不拼接 shell 字符串。

示例先固定Tesseract中文/英文OCR路径，并预置相应语言数据；其他布局或OCRbackend通过新profile启用并验收。这里的ocr字段是JDocIndex配置，适配器需映射到固定Xberg版本的实际参数，不能把整个配置对象直接传给Xberg。

### 17.2 按能力校验

- 基础配置构造：校验字段、范围、路径和组件组合，不自动发起网络调用。
- `doctor`：显式探测 JDK、Xberg 与 native ABI、工作目录、模型 / OCR 资源、数据库与 embedding endpoint；分别显示通过、缺失、不适用。
- `parse`：只校验本次格式需要的解析环境，不要求数据库、向量模型或任务表。
- `migrate`：只要求 JDBC 与迁移权限，不依赖业务表已存在。
- `worker` / `index`：检查迁移版本、输入产物卷、调度器配置、解析资源和 collection 的模型 profile。

JDBC 向量类型按实际取得的连接初始化，可使用 `PGvector.registerTypes(connection)`；不能只注册一条连接就认为整个池完成初始化。迁移先使用普通连接完成扩展和表准备，再执行向量写入 / 读回检查。[pgvector Java JDBC](https://github.com/pgvector/pgvector-java)

`allowRuntimeModelDownload=false` 是项目承诺，需要通过已配置模型缓存、上游行为约束和断网验收实现。仅增加这个 JSON 字段而没有拦截缺失模型后的下载路径，不算实现。模型摘要、实际维度和文档 / query 模板在 collection 创建时探测并冻结；示例不硬编码猜测的维度。

严格断网部署同时限制解析子进程出站网络；模型预检用于提前给出可理解的错误，不能替代网络边界。任务超时由JDocIndex的执行预算实现，不将它误认为db-scheduler原生硬中断参数。missedHeartbeatsLimit按固定版本要求校验（至少4）；heartbeat阈值和执行超时是不同概念。

### 17.3 配置生效规则

解析器、OCR 模型、结构映射、清洗、分块、tokenizer 或 embedding 配置发生语义改变时，更新 pipeline fingerprint，并创建新 generation 或新 collection。线程数、日志级别等运行参数不改变内容身份。密钥从环境变量读取，不写入 fingerprint、报告或日志。

## 18. 部署、平台与原生运行时

### 18.1 首版交付与启动

SDK 发布普通 JAR；standalone 分发包包含 `bin/` 启动脚本、`lib/` 原始依赖 JAR、配置模板和迁移资源。原生库默认保留在 Xberg JAR 的 `/natives/{RID}/`；如发布包显式解包到顶层 `natives/`，必须完整保留依赖闭包并使用确定路径加载。

默认解析子 JVM 的启动形态如下，实际路径由 app 以参数列表构造：

```bash
java --enable-preview --enable-native-access=ALL-UNNAMED \
  -Xmx1024m -Djava.io.tmpdir=/var/lib/docindex/native-tmp \
  -cp "lib/*" dev.docindex.app.ParserWorkerMain
```

上述类名是拟实现入口。参数依据固定 Xberg Java 绑定的 README / POM；不是因为 FFM 在所有 JDK 中都属于 preview。对该绑定使用 JDK 25 做构建与运行验收，不承诺带 preview 的 Java 25 构建物可以直接在 Java 26 / 27 上运行。

Xberg 会将选中的 native 目录解压到临时目录并加载，因此该目录要可写且允许动态库加载。只读镜像应挂载专门工作目录。也可配置 `-Dxberg_ffi.library.path` 或 `XBERG_FFI_LIB_PATH` 指向明确的动态库；Java 绑定与 native 必须来自匹配发布物。[NativeLib 源码](https://github.com/xberg-io/xberg/blob/v1.5.4/packages/java/io/xberg/NativeLib.java)

### 18.2 平台范围

| 平台 | 首版安排 |
|---|---|
| Windows x64 | 正式验收本地 CLI、中文路径、native 加载与进程清理 |
| Linux glibc x64 | 正式容器与服务器验收，优先 Debian / Ubuntu |
| Linux glibc arm64 | 独立验证对应原生资源和模型能力 |
| macOS | 后续单独验证，不由其他平台通过结果推导 |
| Alpine / musl | 后置；不默认承诺 JAR 自动识别成功 |

固定版本的平台表、native 构建与 Java 自动选择逻辑并非每处完全一致：平台表列出了 musl，发布流程也构建 musl，但该版 Java RID 选择未检测 libc；因此不能只看“支持平台”表就声明 Alpine 开箱即用。P0 必须在计划发行的平台上真实加载 native 并解析样例，覆盖缺库、错误架构、ABI 不匹配与不可加载临时目录。[平台表](https://github.com/xberg-io/xberg/blob/v1.5.4/PLATFORM_SUPPORT.md)、[发布流程](https://github.com/xberg-io/xberg/blob/v1.5.4/.github/workflows/publish.yaml)

### 18.3 完整离线部署

完整环境包括 JDK、应用、Xberg 原生资源、启用 OCR / 推理路径所需模型、embedding runtime 与模型、PostgreSQL / pgvector。使用预编译 Xberg Java 包不要求业务开发者编写 Rust；完整 OCR 能力也不能仅由“JAR 能加载”推断。

默认不新增对外解析服务：app 启动受控解析子 JVM。模型 endpoint 可以复用现有服务；完全断网时需本地运行时，镜像部署入口负责其生命周期。`127.0.0.1` 仅指当前网络命名空间，另一容器的模型服务要使用对应内部地址。

SDK / HTTP 提交端与 worker 分开运行时必须共享输入与产物卷，或通过 HTTP 上传由服务端落盘；共用数据库不等于共用本地文件。数据库备份与产物卷应采用一致的保留和恢复方案。

单独限制 Java heap、native RSS、子进程数量、临时磁盘与模型内存。`-Xmx` 不能限制所有原生内存；Java interrupt / `Future.cancel(true)` 也不能证明正在执行的 native 调用已经结束。超时需停止解析子进程、确认退出，并隔离该 attempt 的产物。

## 19. 数据库迁移、发行与升级

### 19.1 迁移职责

由 `docindex migrate` 使用 Flyway OSS 执行版本化 SQL。显式添加 `org.flywaydb:flyway-core`、同版 `flyway-database-postgresql` 以及 pgJDBC，不依赖 Spring 的自动迁移机制。只使用基本 migrate / validate / info，不把商业版 undo 等功能写入首版承诺。

业务 schema、调度器表和 outbox 的版本必须一起受控。db-scheduler 建表 SQL 以固定标签官方脚本为依据，转入本项目迁移时记录来源与对应版本；不能靠 SDK 启动时“发现缺表就临时建一份”。升级前验证应用兼容范围；默认禁用 destructive clean，不自动清空宿主数据库。

来源：[Flyway OSS Java API](https://documentation.red-gate.com/flyway/reference/usage/api-java)、[固定 core POM](https://github.com/flyway/flyway/blob/flyway-13.13.0/flyway-core/pom.xml)、[PostgreSQL 模块](https://github.com/flyway/flyway/blob/flyway-13.13.0/flyway-database/flyway-database-postgresql/pom.xml)。

### 19.2 发行产物

交付 SDK 源码与 JAR、CLI 分发包、Linux 镜像构建说明、Windows 启动说明、配置 / 迁移文档、模型准备清单、真实样例及质量报告。固定版本、构建摘要、依赖与模型使用条件随发行记录。

默认保留依赖原 JAR，避免破坏 Xberg native 资源和 Flyway ServiceLoader 发现。若额外提供 fat JAR，必须合并服务描述文件并验证 native loader 的 code-source 读取；不能用“成功打包”代替启动与真实解析验收。

Xberg本体采用MIT，发行包另带第三方本地组件，随实际制品保留其许可证和notice。可选MinerU4.4.3的LICENSE包含Apache2.0基础条款及额外商用规模、在线服务署名条件，不标成纯Apache2.0；模型权重也单列版本和使用条件。进程隔离不改变分发说明的责任。[S15]

### 19.3 升级要求

Xberg 升级先验证 API、输出字段、native ABI、OCR 资源和来源映射，再跑固定样例；db-scheduler 升级验证任务表、重试与恢复；embedding 权重 / 模板升级按 collection 规则处理。SDK 默认只报告不兼容，不擅自升级宿主环境。本文只定义实现与验收要求，尚未执行这些构建、迁移或平台测试。

## 20. 状态、日志与可观测性

### 20.1 以业务结果为事实

任务返回：jobId、sourceId、generation、businessStatus、stage、dispatchSeq、attempt信息、publishedAt、isCurrentlyActive、qualitySummary、artifactRefs、errorCode和retryable。

建议状态：ACCEPTED、PROCESSING、REVIEW_REQUIRED、PUBLISHED、FAILED、CANCELLED、SUPERSEDED。queueSnapshot单独表达待领取/已领取/已移除/未知；队列行不存在不能推断索引成功。

PUBLISHED是历史事实；后续版本替代后isCurrentlyActive=false，不把历史成功改成执行失败。状态可根据业务表与检查点恢复，不能只存在内存监听器。

### 20.2 观测内容

- 各格式处理数量、成功、复核和失败原因。
- 解析/清洗/分块/embedding/写入耗时。
- 主JVM heap、native RSS、解析子进程内存、临时及持久磁盘。
- outbox积压与最老未投递年龄、调度重试、心跳异常。
- 旧claim拒绝、重复投递收尾、发布次数。
- 向量调用数、缓存命中、输入超限和模型漂移。

SDK仅使用日志门面，不绑定宿主日志实现。独立app配置日志实现，避免同时安装多个SLF4J binding或相互循环的桥接器。正文、密钥和完整上传流不作为默认日志。

### 20.3 稳定错误码

UNSUPPORTED_FORMAT、NATIVE_LOAD_FAILED、PARSER_TIMEOUT、OCR_MODEL_MISSING、PARSE_INCOMPLETE、SOURCE_PRECISION_UNAVAILABLE、REVIEW_REQUIRED、EMBEDDING_INPUT_TOO_LONG、EMBEDDING_PROFILE_MISMATCH、IDEMPOTENCY_CONFLICT、ARTIFACT_CORRUPTED、OWNERSHIP_LOST、RECOVERY_REQUIRED。

错误码对应可理解的处理方式。JNI/FFM错误、数据库异常和模型错误保留cause供诊断，不原样成为稳定公共协议。

## 21. 分阶段实施计划

### 21.1 总体顺序

| 阶段 | 重点 | 必须交付 |
|---|---|---|
| P0 | 验证Xberg和真实索引闭环 | 原生加载、DOCX/PDF/图片解析、至少两份文档完成真实embedding与检索 |
| P1 | 主解析与结构映射 | 正式格式矩阵、IR、表格、图片、出处和覆盖报告 |
| P2 | 清洗分块与门禁 | 保守清洗、冻结manifest、模型长度、质量复核 |
| P3 | 增量与故障恢复 | outbox、检查点、claim保护、更新/删除/取消/批准竞态 |
| P4 | 独立SDK和发行 | 普通Java consumer、CLI、HTTP示例、部署包、模型与评测报告 |

每个阶段交付可运行行为。不要先创建整套空接口和目录，再把真实解析、模型及数据库留到最后。

### 21.2 P0：最小垂直闭环与风险前置

实现内容：

1. 固定Java25、Maven、Xberg1.5.4与平台native制品；普通classpath启动，禁止依赖main分支示例。
2. 先在Windows x64开发环境、目标Linux glibc镜像验证加载；检查临时目录、native symbols及动态库匹配。
3. 用一份DOCX、一份数字PDF和一张中文图片验证Java绑定、结构树和OCR配置；其中DOCX与PDF完成索引闭环。
4. 映射最小IR、标题/段落分块；真实Ollama embedding、PostgreSQL/pgvector写入及受控查询。
5. 加入最小业务表、outbox、db-scheduler task和generation发布。
6. 提供parse、ingest、worker、job get、search和最小doctor/migrate。

验收：

- 两份索引文件导出IR、Markdown、chunks和质量报告；图片实际得到OCR结果或明确的配置失败，不能假成功。
- 预先标注的六条问题在Top5中找到正确证据；出处精度如实返回。
- 事务回滚时业务请求与outbox均不可见；接受后退出仍可投递。
- schedule成功但outbox ACK前退出，可重放而不重复发布。
- 发布提交但队列收尾前退出，重入只收尾。
- 已发布版本重复执行不会退役自身或重新激活历史版本。
- mvn verify和普通Java consumer验证无Spring运行依赖；组合实际能构建。

P0不宣称生产可用。Xberg native加载失败或核心结构不可读，必须在此阶段解决或形成明确的兼容适配，不把问题推到发行时。

### 21.3 P1：解析能力与来源

- 通过Xberg完成首版格式，不重复建设一套默认Tika/POI/PDFBox主路径。
- 文档树、GridCell span、图片、公式、警告和OCR失败页映射。
- DOCX页提示、PPT slide、Excel sheet/表内坐标分别声明精度。
- 需要精确A1的Excel路径实现POI专项补充，保持与同一输入快照绑定。
- 子JVM执行、超时、进程树清理、输出边界和损坏结果处理。
- 可选MinerU适配器只在明确启用时进入支持矩阵；未启用时正常返回复核/配置要求。

验收：每种正式格式有必过样本；不虚构Word排版页和Excel原单元格；未处理页不能伪装空白；native或子进程崩溃不造成索引错误发布。

### 21.4 P2：清洗、分块与复核

- 清洗规则及审计、标题感知分块、长表格行组和特殊块策略。
- 实际/估算tokens区分，文档/查询模板固定。
- 冻结manifest、确定性chunkId和质量报告。
- REVIEW_REQUIRED、拒绝与批准记录。

验收：数字、单位、前导零和代码缩进按标注保留；每个chunk有真实来源；重试不改冻结文本；超限不隐式truncate；等待复核后不继续embedding/发布。

### 21.5 P3：增量与可靠性

- 请求幂等、UNCHANGED/DELETE结果回放、A→B→A。
- 持久检查点、向量缓存、阶段恢复、失效claim保护。
- 删除/取消/更新/批准并发，旧worker和子进程隔离。
- 投递失败退避、重试耗尽、业务结果与队列最终收敛。
- 目录扫描完整性、GC和备份恢复。

验收：更新失败旧索引可查；只读生效版本；批准创建新dispatch，重复批准复用；dead恢复后的旧handler不能写回或删除新队列版本；业务终态先持久化再移除任务；中断任意阶段可恢复或得到明确终态。

### 21.6 P4：接入、打包和发行

- SDK普通JAR、最小consumer项目、资源所有权示例。
- CLI全流程、可选HTTP示例、bin/lib分发和Linux镜像。
- 数据库迁移/升级、native加载诊断、模型准备、断网步骤。
- 质量/性能报告、正式支持矩阵、固定依赖及许可证清单。

验收：全新环境按说明可运行；SDK构造不自动起worker或迁移；同步process不要求数据库；runtime依赖树无Spring；启用的OCR与embedding模型在断网时完成指定样例。

### 21.7 范围控制

首条交付线是P0，能复用和维护的首版完成于P4。需要压缩开发周期时，减少正式格式或平台范围并同步修改声明；保留幂等、完整发布、删除传播与出处契约。

## 22. 样例、质量与检索评测

### 22.1 主样例集

| 类别 | 数量 | 内容 |
|---|---:|---|
| 数字PDF | 5 | 中文报告、双栏英文、合并表格、公式、图文混排 |
| 扫描/混合PDF | 5 | 中文扫描、旧英文扫描、倾斜扫描、混合页、含空白页 |
| DOCX | 3 | 标题列表、合并表格、图片/脚注/分页提示 |
| XLSX | 3 | 多sheet、多层表头、数字/公式/前导零 |
| PPTX | 2 | 阅读顺序、空白/隐藏slide及备注 |
| HTML | 2 | 导航正文、嵌套表格 |
| TXT/MD/CSV | 3 | 各一份，含中文、编码和跨行字段 |
| 图片 | 1 | 中文拍照文档，PNG/JPEG两个编码变体 |
| 异常 | 2 | 损坏文件、加密PDF |
| 合计 | 26 | 24份正常主样例、2份预期异常 |

预先划分20份必过、4份挑战、2份预期失败。挑战为双栏英文、旧英文扫描、倾斜扫描和复杂幻灯片阅读顺序。变体用于定位/编码契约测试，不重复计入主样例数量。

### 22.2 标注方法

为每份文件保存来源、使用许可、哈希、关键句、关键数值/单位、表格单元格、阅读顺序、预期出处精度和固定检索问题。先标注再运行，避免根据模型结果临时改标准。

必过样例要求内容事实、结构、定位和覆盖满足预设条件，能够成功发布，至少一个固定问题Top5命中正确证据。挑战可进入复核；不能把复核计成成功解析。必过失败时修复或正式缩减支持范围。

### 22.3 比较与性能

先评测Xberg主路径；只有某类失败具有可复现规律，再与MinerU/POI补充路径比较。相同输入、固定版本、相同资源条件，记录新增依赖和处理成本。不能仅用GitHub stars或维护者自测图证明实际场景更优。

报告保真、结构、来源、覆盖、Recall@K/证据命中，以及耗时、冷/热启动、峰值RSS、临时磁盘。将目标与实测分栏；方案阶段不填写未经测量的吞吐和准确率。

## 23. 必须通过的故障与并发验证

| 场景 | 必须观察的结果 |
|---|---|
| 无Spring普通Java启动 | SDK与示例完整运行，依赖树无Spring |
| native缺失/版本冲突/临时目录不可用 | 明确NATIVE_LOAD_FAILED，不接受伪解析成功 |
| Xberg退出/崩溃/结果缺字段 | 识别失败或降级，主进程与旧索引可用 |
| Word有分页提示 | 不声明当前Word精确打印页 |
| Excel表格从非A1开始 | 不把表内row0/col0冒充原A1 |
| 重放相同请求/不同payload | 复用原结果或幂等冲突 |
| active A、B处理中又提交A | 最新意图取代B |
| 入队事务回滚 | 业务记录和outbox同时回滚 |
| 提交后尚未投递即崩溃 | 重启后outbox继续投递 |
| schedule成功、ACK丢失 | 可重复投递，不重复发布 |
| 队列执行结束、outbox仍未ACK | 读取业务终态，不能重置为处理中 |
| chunk冻结后崩溃 | 恢复不改变内容/ID/顺序 |
| embedding部分失败 | 复用有效缓存，校验数量和维度 |
| 只暂存半份向量 | 旧active完整可见 |
| 发布事务回滚 | 指针与业务PUBLISHED均不生效 |
| 发布后队列收尾前崩溃 | 重入只完成队列收尾 |
| 已发布版本再运行 | 不把自身退役，不重新激活旧版本 |
| dead恢复后旧handler回写 | claim/version/token检查拒绝 |
| 旧handler最后返回 | 不能删除新版本的队列行 |
| 删除/取消/更新与发布竞争 | 按source事务顺序生效，无错误复活 |
| REVIEW_REQUIRED | 报告和业务状态先落库，停止后续步骤 |
| 人工批准重放/与删除竞争 | 一个合法新dispatch或过时审批失败 |
| 新dispatch创建后旧instance重放 | 只收尾旧队列行，不覆盖新任务状态/token，不无限重试 |
| 失败重试耗尽 | 先持久FAILED再移除队列，无终态丢失窗口 |
| 目录半途失败 | 不执行缺失文件批量删除 |
| GC遇到正在构建版本 | 不清理活跃输入/产物 |
| 同维度模型漂移 | 拒绝混入同一collection |
| 单chunk超模型上限 | 明确失败，不静默truncate |
| 完全断网且缺模型 | 明确配置错误，不自动下载或切云 |

数据库相关验证使用真实PostgreSQL/pgvector与实际调度器；H2或纯mock不能证明这些SQL、锁与队列语义。stub只用于可控错误路径，质量证据来自真实解析和模型。

## 24. 后续演进

| 优先顺序 | 方向 | 前置条件 |
|---|---|---|
| 优先 | 法律条款、说明书等领域规则 | 通用清洗/版本协议稳定 |
| 优先 | Xberg进程复用/预热 | 实测冷启动确为主要瓶颈 |
| 优先 | BM25或混合检索 | 有固定检索基线和出处评测 |
| 后续 | HNSW与大规模优化 | 验证过滤、版本可见性与召回 |
| 后续 | Xberg chunk/embedding适配 | 满足同一manifest/profile/来源契约 |
| 后续 | 对象存储、远程来源 | 身份、完整扫描与删除传播明确 |
| 后续 | 多worker/多机 | 共享产物、claim、恢复与资源隔离升级 |
| 后续 | 旧JDK宿主 | 独立JDK25解析worker或Xberg CLI桥接 |

不为首版同时维护两套默认解析内核、多个模型SDK、多个向量数据库和多种Web框架。扩展应由实际样本、性能或接入需求驱动。

## 25. 开发执行约定与完成标准

### 25.1 给实现者的约定

1. 从P0真实链路开始，按阶段提交可运行结果。
2. 业务代码使用Java；复用Xberg稳定发布制品，不要求重写Rust内核。
3. 不引入Spring系列依赖，不把普通main偷换成Boot应用。
4. 所有JDocIndex示意API需实现并通过consumer示例后，才能声明可用。
5. 版本、表结构、协议及语义配置改变时同步更新指纹和迁移。
6. 不用随机向量、空parser、吞异常或只建空接口代替核心能力。
7. 不从Markdown反推并虚构上游未提供的页码、单元格或坐标。
8. 业务请求/outbox、检查点/写入、发布/业务结果分别遵守明确事务边界。
9. 外部解析、文件大写入和模型调用不持有业务长事务。
10. 每阶段报告实际完成、验证方法和剩余限制。

### 25.2 首版完成清单

- [ ] Java25、Xberg和依赖版本固定，目标平台可以构建和加载。
- [ ] 普通Java consumer和runtime依赖树证明无Spring。
- [ ] 真实文档→真实embedding→PostgreSQL→检索回源通过。
- [ ] IR、Markdown、chunks和质量报告完整导出。
- [ ] 正式格式均有必过样例，出处精度和降级清楚。
- [ ] 解析超时/native崩溃受控，进程与资源能清理。
- [ ] 请求与outbox同事务，重复投递安全。
- [ ] 业务发布原子，队列完成可幂等收敛。
- [ ] 更新、删除、取消、复核、dead恢复通过关键验证。
- [ ] 已发布版本重入不改变历史事实和当前索引。
- [ ] SDK资源所有权清楚，构造无后台副作用。
- [ ] CLI、HTTP示例、迁移和新环境部署说明可用。
- [ ] 模型预置与实际断网验收通过。
- [ ] 支持矩阵、质量/性能报告与第三方制品清单齐全。

## 26. 官方依据、版本和核实范围

以下优先列固定发布标签。动态文档可能领先稳定版；开发时以固定制品、对应源码和实际契约测试为准。

| 编号 | 资料 | 用途 |
|---|---|---|
| S1 | [Xberg v1.5.4](https://github.com/xberg-io/xberg/releases/tag/v1.5.4)、[Java README](https://github.com/xberg-io/xberg/blob/v1.5.4/packages/java/README.md)、[Java POM](https://github.com/xberg-io/xberg/blob/v1.5.4/packages/java/pom.xml) | 稳定版本、Java25、FFM与Jackson基线 |
| S2 | [ExtractedDocument](https://github.com/xberg-io/xberg/blob/v1.5.4/packages/java/io/xberg/ExtractedDocument.java)、[ExtractionConfig](https://github.com/xberg-io/xberg/blob/v1.5.4/packages/java/io/xberg/ExtractionConfig.java)、[DocumentNode](https://github.com/xberg-io/xberg/blob/v1.5.4/packages/java/io/xberg/DocumentNode.java) | 结构化输出、配置和可空字段 |
| S3 | [NativeLib](https://github.com/xberg-io/xberg/blob/v1.5.4/packages/java/io/xberg/NativeLib.java)、[publish workflow](https://github.com/xberg-io/xberg/blob/v1.5.4/.github/workflows/publish.yaml)、[平台矩阵](https://github.com/xberg-io/xberg/blob/v1.5.4/PLATFORM_SUPPORT.md) | native加载与平台制品 |
| S4 | [DOCX解析](https://github.com/xberg-io/xberg/blob/v1.5.4/crates/xberg/src/extraction/docx/parser.rs)、[Excel输出](https://github.com/xberg-io/xberg/blob/v1.5.4/crates/xberg/src/extractors/excel.rs)、[PPTX输出](https://github.com/xberg-io/xberg/blob/v1.5.4/crates/xberg/src/extractors/pptx.rs)、[GridCell](https://github.com/xberg-io/xberg/blob/v1.5.4/packages/java/io/xberg/GridCell.java) | 页/工作表/表格来源边界 |
| S5 | [db-scheduler v16.12.0 README](https://github.com/kagkarlsson/db-scheduler/blob/v16.12.0/README.md)、[SchedulerClient](https://github.com/kagkarlsson/db-scheduler/blob/v16.12.0/db-scheduler/src/main/java/com/github/kagkarlsson/scheduler/SchedulerClient.java) | 独立Java启动、事务边界、投递API |
| S6 | [PostgreSQL领取实现](https://github.com/kagkarlsson/db-scheduler/blob/v16.12.0/db-scheduler/src/main/java/com/github/kagkarlsson/scheduler/jdbc/PostgreSqlJdbcCustomization.java)、[JdbcTaskRepository](https://github.com/kagkarlsson/db-scheduler/blob/v16.12.0/db-scheduler/src/main/java/com/github/kagkarlsson/scheduler/jdbc/JdbcTaskRepository.java)、[ExecutionUpdate](https://github.com/kagkarlsson/db-scheduler/blob/v16.12.0/db-scheduler/src/main/java/com/github/kagkarlsson/scheduler/jdbc/ExecutionUpdate.java) | version、心跳和完成条件 |
| S7 | [FailureHandler](https://github.com/kagkarlsson/db-scheduler/blob/v16.12.0/db-scheduler/src/main/java/com/github/kagkarlsson/scheduler/task/FailureHandler.java)、[CompletionHandler](https://github.com/kagkarlsson/db-scheduler/blob/v16.12.0/db-scheduler/src/main/java/com/github/kagkarlsson/scheduler/task/CompletionHandler.java)、[JavaSerializer](https://github.com/kagkarlsson/db-scheduler/blob/v16.12.0/db-scheduler/src/main/java/com/github/kagkarlsson/scheduler/serializer/JavaSerializer.java) | 终态顺序、任务清理与空payload |
| S8 | [Ollama embed API](https://docs.ollama.com/api/embed)、[FAQ](https://docs.ollama.com/faq)、[示例模型](https://ollama.com/library/embeddinggemma:300m) | 向量输入、truncate和本地运行 |
| S9 | [pgvector Java](https://github.com/pgvector/pgvector-java)、[pgJDBC](https://jdbc.postgresql.org/)、[pgvector 0.8.7](https://github.com/pgvector/pgvector/blob/v0.8.7/README.md) | JDBC向量绑定、驱动和扩展 |
| S10 | [JDK HttpServer](https://docs.oracle.com/en/java/javase/25/docs/api/jdk.httpserver/com/sun/net/httpserver/HttpServer.html)、[HttpClient](https://docs.oracle.com/en/java/javase/25/docs/api/java.net.http/java/net/http/HttpClient.html)、[picocli](https://picocli.info/) | 独立HTTP和CLI |
| S11 | [Maven](https://maven.apache.org/download.cgi)、[Enforcer bannedDependencies](https://maven.apache.org/enforcer/enforcer-rules/bannedDependencies.html)、[依赖树](https://maven.apache.org/plugins/maven-dependency-plugin/tree-mojo.html)、[Temurin支持](https://adoptium.net/support/) | 构建、无Spring验收与JDK基线 |
| S12 | [Flyway core 13.13.0](https://github.com/flyway/flyway/blob/flyway-13.13.0/flyway-core/pom.xml)、[PostgreSQL模块](https://github.com/flyway/flyway/blob/flyway-13.13.0/flyway-database/flyway-database-postgresql/pom.xml)、[HikariCP](https://github.com/brettwooldridge/HikariCP) | 独立迁移与app连接池 |
| S13 | [MinerU tiers](https://opendatalab.github.io/MinerU/usage/tiers/)、[输出协议](https://opendatalab.github.io/MinerU/reference/output_files/)、[固定依赖](https://github.com/opendatalab/MinerU/blob/mineru-4.4.3-released/pyproject.toml) | 可选增强器路由与协议 |
| S14 | [POI发布](https://poi.apache.org/download.html)、[DataFormatter 6.0](https://github.com/apache/poi/blob/REL_6_0_0/poi/src/main/java/org/apache/poi/ss/usermodel/DataFormatter.java) | 可选Excel精确来源与公式策略 |
| S15 | [Xberg LICENSE](https://github.com/xberg-io/xberg/blob/v1.5.4/LICENSE)、[第三方清单](https://github.com/xberg-io/xberg/blob/v1.5.4/THIRD_PARTY_LICENSES.md)、[MinerU固定LICENSE](https://github.com/opendatalab/MinerU/blob/mineru-4.4.3-released/LICENSE.md) | 发布制品和模型的分发说明 |
| S16 | [PostgreSQL17事务隔离](https://www.postgresql.org/docs/17/transaction-iso.html) | 读快照与删除可见性 |
| S17 | [Xberg issue 3801](https://github.com/xberg-io/xberg/issues/3801)、[issue 3854](https://github.com/xberg-io/xberg/issues/3854) | native加载与FFI后处理风险的针对性验收依据 |

**核实范围：**已读取官方说明、固定标签中的API/配置/类型与关键任务源码。没有创建JDocIndex实现仓库，没有运行完整Maven构建、Xberg解析、模型推理或故障注入；这些属于P0–P4的实际交付要求。本文不把维护者能力声明、单个issue或版本POM等同于本项目已经验证的质量与兼容性。

