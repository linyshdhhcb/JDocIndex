# JDocIndex 使用指南

[返回首页](../README.md) · [Java 接入](#接入现有-java-项目) · [独立处理](#只提取-markdown或单独清洗分块) · [构建发行包](#构建独立发行包) · [开发环境](#开发环境)

除特别说明外，源码命令均在仓库根目录执行。

## 任务后端 / Task backends

使用 `./mvnw -pl modules/docindex-task-sdk -am verify` 可独立构建Java SDK、CLI、HTTP 和 H2 任务调度，无需 PostgreSQL 模块。SDK 直接返回 docindex-task-api 中的 TaskStore 记录。项目提供 JPMS 模块描述符。任务检索支持可选的 Lucene HNSW 自动增量索引和静态快照，[构建、兼容性和检索示例](jdbc-jobs.md)列出启用方式与回退条件。

Java SDK、CLI、HTTP 和 worker 现在可以共用 H2 文件库或 PostgreSQL 17。单机可直接使用带 `-h2.zip` 后缀的发行包，使用本地特征模型时不需要外部数据库或模型服务。两个发行包请分别解压，避免混用 JAR。

```powershell
# 在 H2 发行包根目录执行。通过部署环境提供 DOCINDEX_JDBC_PASSWORD。
$env:DOCINDEX_JDBC_URL = "jdbc:h2:file:$PWD/store/tasks;AUTO_SERVER=TRUE"
$env:DOCINDEX_DATA_DIR = "$PWD/data"
$env:DOCINDEX_EMBEDDING_PROVIDER = "local"
./bin/docindex.cmd migrate
./bin/docindex.cmd collection create manuals
./bin/docindex.cmd worker
```

[原入口、迁移与备份恢复](jdbc-jobs.md) · [HTTP 集中授权](shared-authorization.md) · [跨进程发行包验收](../scripts/release/check-h2-release.py)

The H2 distribution runs the existing Java task API, command line, HTTP routes and worker without a PostgreSQL driver, pgvector, Flyway or db-scheduler. Use the full distribution with both drivers for offline migration. Keep the source database intact until cutover checks pass.

## 可组合 RAG / Composable RAG

[可选 Lucene HNSW 加速](../integrations/lucene/README.md)适用于读多写少的 JdbcRagIndex 和 H2 任务 DocumentIndexer。十万分块实测、授权回退和升级步骤见链接。

[多副本集中授权](shared-authorization.md)使用共享 JDBC 库，支持独立设置任务提交、复核和检索权限。

[真实文档检索与并发实测](rag-evaluation.md)包含 14 个证据问题、128 个客户端的双租户读写、未命中项和复跑方法。

[中英文接入指南 / Integration guide](development/rag.md) · [源码调研与架构决策](development/rag-plan.md) · [验收状态](ISSUES.md)

| 使用场景 | 入口 | 依赖与边界 |
| --- | --- | --- |
| 只做分块、向量化或召回 | `docindex-rag` | JDK 25，支持自定义模型、父子分块、BM25、RRF 和重排 |
| 多写入者磁盘索引 | [JdbcRagIndex](development/rag.md#jdbc-disk-index) | 宿主提供 DataSource 和授权策略，支持来源级事务、按版本更新、精确向量检索。H2 文件库实测，独立 H2 包包含驱动 |
| 本地索引或远程向量库 | `docindex-rag-adapters` | 单写目录支持重放和回滚，可用内存或 pgvector。Qdrant 1.13.4、Milvus 2.5.4、Elasticsearch 8.17.3 已通过含中断恢复的[真实服务验收](../scripts/check/check-vector-services.py)，另有[分布式故障验收](../scripts/check/check-milvus-cluster.py) |
| 嵌入式任务队列 | [JDocIndex.jobs](jdbc-jobs.md) | H2 文件库，持久快照、复核、续传和发布。可不加载 PostgreSQL、Flyway 和 db-scheduler |
| 审核、任务恢复、证据追溯 | `docindex-app` | PostgreSQL + pgvector 或 H2，可切换 Ollama、本地特征、支持限流的兼容 API 或 SDK 编码器 |
| 应用集成 | [宿主适配器](../integrations/ai-retrievers/pom.xml) 与 `DifyKnowledge` | LangChain4j、Spring AI 实测，Dify 1.21.0 官方镜像已验证控制台和 /v1 检索，支持[临时实例验收](development/rag.md#dify-数据集对照--dify-dataset-comparison) |

## 设计与验收资料

| 入口 | 用途 |
| --- | --- |
| [设计蓝图](DocIndex-Java-Standalone-Xberg-Implementation-Plan-v1.0.md) | 架构、模块、运行环境及 P0–P4 验收契约 |
| [Agent 开发约定](../AGENTS.md) | Codex 进入项目时读取的规则 |
| [开发工作流](development/workflow.md) | Coding 规范、Agent 和技能、MCP、Hooks、CI 与交接 |
| [P0 开工清单](development/p0-kickoff.md) | 开工顺序、每批的完成标准和环境证据 |
| [P2 清洗、分块与复核](development/p2-acceptance.md) | 产物核对、长度限制、批准与拒绝、自动策略 |
| [P3 增量与恢复](development/p3-acceptance.md) | 更新与删除、重试、目录同步、回收、备份和恢复 |
| [P4 SDK、CLI、HTTP 与运维手册](development/p4-release.md) | 解压启动、迁移升级、模型准备、资源所有权与故障定位 |
| [P4 评测与支持矩阵](development/p4-report.md) | [固定样例](../benchmarks/evaluation/cases.json)、[逐项得分](development/p4-results.json)、证据命中、运行成本和已知限制 |
| [开源 Issue 跟踪表](ISSUES.md) | 50 个潜在问题和功能建议的当前情况、优先级与完成状态 |
| [当前交接](development/handoff.md) | 当前状态与下一步 |

## 运行索引示例

在仓库根目录使用 Python 3.9+ 和 Docker Compose v2 运行。

```bash
python scripts/quickstart/demo.py
```

脚本提交内置样例，核对质量报告和正文后批准入库，用 `pressure` 搜索，打印命中的 `001.50 bar`，最后清理临时环境。首次构建和模型下载可能超过五分钟。已有 PostgreSQL 和 Ollama 时可直接使用解压后的发行包，见[本机运行与内网运行](development/demo.md)。

## 只提取 Markdown，或单独清洗、分块

在解压后的发行包目录运行。Windows PowerShell 可直接使用下列命令，Linux 和 macOS 将 `.\bin\docindex.cmd` 换成 `./bin/docindex`。每次输出一个新目录路径，无需数据库或模型。

```powershell
.\bin\docindex.cmd parse examples/consumer/example.txt --out preview
.\bin\docindex.cmd clean examples/consumer/example.txt --out cleaning
.\bin\docindex.cmd chunk examples/consumer/example.txt --out chunks
```

- `parse` 返回目录中的 `document.md` 是解析出的 Markdown，不执行清洗和分块。
- `clean` 读取 UTF-8 Markdown 或纯文本，生成带变更记录的 `cleaned.json`。
- `chunk` 直接按输入文本分块，输出 `chunks.jsonl`。若希望先清洗再分块，使用 `process`。

独立调用见 [Java 示例](../examples/consumer/Stages.java)和[运行手册](development/p4-release.md#按需运行一个阶段)。

## 接入现有 Java 项目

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

已有 Jackson 或 POI 的项目可导入 [docindex-bom](../modules/docindex-bom/pom.xml) 统一版本。参见[独立 Maven 示例](../examples/maven-host/pom.xml)与[冲突排查步骤](development/p4-release.md#排查-jackson-与-poi-冲突)。发行包附带 `check-dependencies.py`，可检查宿主运行类路径中的版本差异和重复 JAR。

使用 `JDocIndex.open(config, dataSource, httpClient)` 提交和查询。后台索引可通过 `JDocIndex.worker(config, dataSource, httpClient, executor)` 复用宿主线程池。SDK 关闭时保留宿主资源。见[生命周期与线程池配置](development/p4-release.md#复用宿主连接池和线程池)和 [Consumer.java](../examples/consumer/Consumer.java)。

需要显示索引进度时，使用 `index.subscribe(jobId, progress -> ...)` 接收当前状态、处理阶段和分块进度。支持跨进程观察，关闭订阅不会取消任务。参见[订阅索引进度](development/p4-release.md#订阅索引进度)。

## Docker Compose 一键启动

在仓库根目录运行以下命令。使用 Docker Compose v2 和 Linux 容器（目标为 x86-64），宿主机无需安装 JDK、Maven、PostgreSQL 或 Ollama。

```bash
docker compose -f compose.quickstart.yaml up -d --build --wait
```

成功后访问 [健康检查](http://127.0.0.1:8080/health)，预期返回 `{"status":"UP"}`。[Swagger UI](http://127.0.0.1:8080/swagger-ui/) 可直接调试 9 个接口，[OpenAPI 契约](../apps/docindex-server/src/main/resources/http/openapi.json)可用于生成客户端。首次构建和模型下载需要联网。数据库、模型和文档使用独立卷，不会占用开发库的 15432 端口。详见[获取令牌、提交文档和重启](development/compose-quickstart.md)。

## 使用 Python 或 Go 调用 HTTP 服务

Java、Python 和 Go HTTP 客户端对每个成功响应默认限制为 16 MiB，分别通过 Java 构造器第 4 个参数、Python max_response_bytes、Go NewWithResponseLimit 设为 1 字节至 256 MiB。服务端 DOCINDEX_HTTP_RESPONSE_BYTES 默认 16 MiB，超过后返回 HTTP 500 RESPONSE_TOO_LARGE。DOCINDEX_HTTP_JSON_BYTES 默认 65536（不含文档上传），DOCINDEX_HTTP_TIMEOUT_SECONDS 默认 60，DOCINDEX_HTTP_CONCURRENCY 默认 8。遇到响应过大时可减少检索 limit。

发行包和源码目录均提供 [Python 客户端](../clients/python/jdocindex.py)和 [Go 客户端](../clients/go/client.go)，覆盖全部 9 个接口。见[使用示例和方法对照表](development/p4-release.md#python-和-go-客户端)。已按[本机 Demo](development/demo.md) 准备好服务依赖时，可在源码根目录运行 `python scripts/quickstart/check-http-sdks.py <解压目录>`，使用独立临时库验证两个客户端。

## 内网部署

在有网络和 Docker Buildx 的准备机上，按目标 Docker 引擎架构执行一次打包。下例面向 Linux x64，ARM64 改用 `--platform linux/arm64`。

```bash
python scripts/quickstart/prepare-offline.py --platform linux/amd64 --out .build/offline-amd64
```

将整个输出目录传入内网并核对摘要，在该目录执行 `python install.py`。内网端只需 Python 3.9+、Docker Linux 引擎和 Compose v2。镜像包含 JDK 25、应用及运行依赖、PostgreSQL / pgvector、Ollama、向量模型和中英文 OCR 数据。详见[内网部署及验收](development/offline-kit.md)。

## 本机 Maven 构建

Wrapper 首次下载失败时，先运行 `mvn -version`，核对 Maven 3.9.6 和 Java 25。以下命令直接使用本机 Maven，不下载 Wrapper。PowerShell 与 Bash 都应为含逗号的 profile 参数加引号。

```bash
mvn -B -ntp "-Poffice,pdf-evidence" -DskipTests package org.apache.maven.plugins:maven-dependency-plugin:3.11.0:list "-DincludeScope=runtime" "-DoutputFile=target/runtime.list" "-DoutputAbsoluteArtifactFilename=true"
python scripts/release/package-release.py --platform windows-x64
```

Linux x64 改为 `--platform linux-x64 --bundle-onnx`。产物在 `.build/release/`。上述命令跳过测试，单独运行 `mvn -pl modules/docindex-task-sdk -am verify` 验证独立 SDK。缓存完整时在 `mvn` 后加 `-o`。如果提示离线缺少插件或依赖，先在联网环境用相同的 settings 和仓库标识完成一次在线构建。指定镜像用 `-s /path/to/settings.xml`，不要把凭据提交到仓库。Linux ONNX 下载不受 Maven 离线选项控制。

## 构建独立发行包

在 JDK 25 和 Python 3.11+ 下运行，Windows 将 ./mvnw 换成 .\mvnw.cmd，并在 PowerShell 中用单引号括起每个 -D 参数及含逗号的 -P 参数。

```bash
./mvnw -B -ntp -Poffice,pdf-evidence -DskipTests package org.apache.maven.plugins:maven-dependency-plugin:3.11.0:list -DincludeScope=runtime -DoutputFile=target/runtime.list -DoutputAbsoluteArtifactFilename=true
python scripts/release/package-release.py
```

默认只生成保留原始依赖的完整版。完成 Maven 构建后，可运行下列命令，输出到 `.build/release/`。

```bash
python scripts/release/package-release.py --platform all
python scripts/release/check-platform.py windows-x64
```

第一条命令一次生成完整版和四个精简版，各附 `.sha256`。也可以将 `all` 换成表中的单个平台。第二条命令在目标系统上运行 CLI 和 SDK，验证解析结果与异常处理。跨系统检查可在末尾加 `--inspect-only`，只核对 ZIP、依赖、许可证、原生库及 Java 类的字节内容。

| 平台参数 | 适用环境 | 本地 ZIP 大小 |
| --- | --- | ---: |
| `windows-x64` | Windows x64 | 80.7 MB |
| `macos-arm64` | Apple Silicon，ARM64 JDK | 77.2 MB |
| `linux-x64` | glibc，x86-64 | 76.8 MB |
| `linux-arm64` | glibc，AArch64 | 73.3 MB |
| `universal` | 保留 Xberg 原始多平台 JAR | 311.2 MB |

表中是 0.1.0-SNAPSHOT 的本地构建参考值，不含 JDK 和 Linux ONNX Runtime。[正式版 0.1.0](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.0) 提供 Windows x64 与 Linux x64 的标准包和 H2 包，大小分别约为 81.3 MB 和 85.9 MB。Linux 正式包包含 ONNX Runtime。制作可离线运行的 Linux 包时，在联网构建机执行 `python scripts/release/package-release.py --platform all --bundle-onnx`。脚本下载对应架构的 ONNX Runtime 1.24.2，校验 SHA-256，连同许可证一起打包。已生成的 Linux 包可按[运行手册](development/p4-release.md)补齐依赖。当前精简包不覆盖 Intel Mac 或 musl Linux。

解压后可用 `python check-host.py --report host.json` 做离线自检。Apple Silicon 需要 macOS 15+ 和原生 ARM64 JDK 25，Linux 需要 glibc 2.28+ 和 ONNX Runtime。国产服务器先核对实际架构，详见[运行手册](development/p4-release.md)。自检包含真实解析，无需数据库。

[Platform packages](../.github/workflows/platform-packages.yml) 由维护者手动触发，默认构建 Windows x64、Linux x64 和 Linux ARM64，可选 macOS ARM64。在目标系统启动 CLI 和 SDK，通过后保存各自的 ZIP 和校验文件。Linux 任务带 `--bundle-onnx`，因此比表中稍大。精简版只裁剪 Xberg 的其他平台原生库，`platform.json` 记录原 JAR、派生 JAR 及保留原生库的哈希。使用时解压到新目录，不要覆盖旧版 lib。

解压 .build/release 下的 ZIP。脚本校验 [运行依赖锁](../distribution/runtime.lock) 和 Spring 类，在包内生成 dependencies.tsv、许可证文本、运行 JAR、源码、SHA256SUMS 和操作手册。仅在审核过新增依赖的许可和哈希后使用 --update-lock。Linux x64 在干净的解压目录执行 `docker build -t jdocindex:local .`，可用 --build-arg BASE 指定已审核的 glibc JRE 25 镜像摘要。默认基础镜像标签可变。用 `docker run --rm --network none -v "$PWD/examples:/samples:ro" jdocindex:local process /samples/consumer/example.txt --out preview` 冒烟验证。正式运行要持久化 /var/lib/docindex，允许 UID 10001 写入，并为模型和数据库配置可达的内网地址。HTTP 默认监听回环地址。容器端口转发需要显式设置 `DOCINDEX_HTTP_BIND=0.0.0.0` 和随机的 `DOCINDEX_HTTP_TOKEN`，并限制宿主机发布地址为 `127.0.0.1`。

启用 PostgreSQL 集成测试时，DOCINDEX_TEST_JDBC_URL 指向管理连接。测试账号需要 CREATEDB 权限，每个测试 JVM 创建随机数据库，测试计划正常结束时只删除本轮创建的库，避免不同 worker 消费彼此的调度任务。

## 多行表头

当 XLSX 前几行共同描述列名或单位时，设置 `DOCINDEX_XLSX_HEADER_ROWS=2`。默认 1，可选 1–32，计数不包括 Markdown 分隔线。对已核验、超过单块预算且有足够数据行的工作表，分块时分别保留表头与数据行的出处。启用 `DOCINDEX_XLSX_CELLS=true` 并核对成功时还能返回单元格范围。

该设置应用于本部署的所有工作表。请按工作簿结构分组处理，不要将正文误设为表头。未能核验的表格仍走常规分块。表头已耗尽预算时需提高分块预算或减少表头行数。变更配置后用新幂等键提交。

## 纯文本快速路径

设置 `DOCINDEX_DIRECT_UTF8=true`，让内置处理链直接读取不超过 1 MiB 的 UTF-8 TXT 与 Markdown，省去为每份文本启动解析 JVM 的时间。仅移除开头 BOM。快照哈希、清洗、分块与人工复核照常执行。二进制控制字符、无效 UTF-8、空白、超限输入和其他格式仍走隔离解析。外部 Python 后端不使用此优化。

默认关闭。直读保留原始 Markdown，Xberg 的格式转换可能产生不同分块。设置影响任务指纹，提交端与执行端请保持一致，切换后重新索引。复测可在仓库根目录运行 `python integrations/parsers/corpus.py --classpath "发行包绝对路径/lib/*" --root "测试目录" --suffix txt`，分别设置环境变量为 false 和 true。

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

## 开发环境

在仓库根目录打开终端，检查本地环境与开发配置。PowerShell 7、Python 3.11+ 和 Node.js 用于这些准备工具。Java 运行只需遵循蓝图中的运行环境要求。

```powershell
pwsh -NoProfile -File scripts/dev/doctor.ps1
python scripts/check/check-harness.py
```

选择 JDK 25 后，在仓库根目录运行 `pwsh -NoProfile -File scripts/dev/verify-p0a.ps1`，也可以传入 `-JdkHome` 指定安装路径。验收脚本运行 Maven `verify`，并记录实际工具链、构建日志、有效 POM 及依赖树。

本地 PostgreSQL 启动后，在应用的运行类路径中调用 `dev.docindex.cli.DocIndexMain migrate` 执行业务表、调度表和向量表迁移。命令从 `DOCINDEX_JDBC_PASSWORD` 读取密码，默认连接 `jdbc:postgresql://127.0.0.1:15432/docindex`，用户名为 `docindex`。可以用 `DOCINDEX_JDBC_URL` 和 `DOCINDEX_JDBC_USER` 覆盖默认值。数据库需已安装 pgvector，迁移账号需要创建项目 schema 的权限。

`docindex collection create NAME` 探测并冻结 Ollama 模型。`docindex search --collection NAME --query TEXT` 使用该 collection 的模型和已发布版本检索。可设置 `DOCINDEX_NAMESPACE`、`DOCINDEX_OLLAMA_URL`、`DOCINDEX_OLLAMA_MODEL`，默认分别为 `local`、`http://127.0.0.1:11434`、`embeddinggemma:300m`。`DOCINDEX_OLLAMA_MODEL` 用于创建 collection 和 `doctor` 探测。

`docindex doctor` 输出 Java、产物目录、PostgreSQL、pgvector、迁移和 Ollama 模型的检查结果。运行时组件缺失或探测失败时返回非零状态。其中 `parser` 字段记录子 JVM 的 Xberg 原生探测、OCR 语言和增强器状态。可配置[独立 Docling、PaddleOCR 或 MinerU 解析环境](../integrations/parsers/README.md)，默认不启用。

启用中文 OCR 时，将 `DOCINDEX_OCR_TESSDATA_DIR` 指向已准备好的 Tesseract 语言数据目录。`DOCINDEX_OCR_LANGUAGES` 默认使用 `chi_sim+eng`。`parse`、`process` 和 `worker` 使用该配置，`ingest` 会把语言及训练数据哈希写入处理指纹。提交端与 worker 使用相同配置，语言数据变更后的文档需要重新提交。 [P0 样本和验证](development/p0-kickoff.md#本地解析与处理)

`docindex ingest FILE --collection NAME --source-key KEY --idempotency-key REQUEST_ID` 保存输入快照和入库请求。`DOCINDEX_DATA_DIR` 默认是 `.local/docindex`，提交端与执行端需要使用共享的产物目录。`docindex job get ID` 返回业务状态和投递状态。`ACCEPTED` 表示请求已持久化，检索结果要等 worker 发布该 generation 后才可见。

`DOCINDEX_CHUNK_MAX_CODE_POINTS` 控制每个分块的 Unicode 代码点上限，默认 2048。标题和重复表头计入预算。提交端和 worker 使用相同设置。若任务返回 `EMBEDDING_INPUT_TOO_LONG`，可调小预算并使用新的幂等键重新提交同一文件，系统会建立新的 generation。代码点预算与模型 token 上限分别计量。

使用默认 Xberg 处理混合 PDF 时，同时加载 pdf-evidence 和本地 OCR 语言包。首轮页数完整且已有可靠文字范围时，系统仅对未确认的空页渲染识别。确认的空白页不重试。报告中查看 xberg-local 警告和页码，核对恢复内容后再批准。没有可靠锚点的扫描件仍走原整篇 OCR。恢复文档保留原 Markdown 及重新定位的页码，不沿用原结构树。升级时让旧 worker 处理完在途任务，再同步切换提交端和 worker 的解析版本。

处理扫描件时通过 `DOCINDEX_OCR_TESSDATA_DIR` 指定本机 Tesseract 语言包目录。可用 `-Ppdf-evidence` 构建空白页核验模块，加入运行类路径后，PDFBox 3.0.5 核对页树及页面字典，也会在每行均与原字形匹配时校验简单双栏的阅读顺序。仅在原页缺少内容流、注释及交互动作且主解析也无正文时确认空白。缺页、只有图片占位符或含未识别内容的页会限制批准。

如需 Excel 原始坐标，构建时加 `-Poffice` 并将 `docindex-parser-office` 及其运行依赖放入应用类路径。在解析、入库和 worker 终端统一设置 `DOCINDEX_XLSX_CELLS=true`。默认关闭。用 `parsed.json` 的 `xlsxSheets[].evidence` 查看原始地址、格式、显示值、公式、文件中的缓存结果与合并范围。显示格式使用 `Locale.US`，结果随文件保存，可能过期。质量报告里的 `cellRangesVerified` 表示是否能将原表逐行对应到 Markdown。只有完整匹配的数据行或表头会在检索出处中带 `xlsxCellRange`，如 `D4:E5`。

数据库升级到 V10 后，在独立终端启动 `docindex worker`。当 `job get` 返回 `REVIEW_REQUIRED`，从 `DOCINDEX_DATA_DIR/artifacts/<artifactRef>/quality-report.json` 查看报告，并与同目录的 Markdown 和原文核对。确认可索引后，运行 `docindex review approve ID --report-hash HASH`，其中 `HASH` 使用 `job get` 返回的 `qualityReportSha256`。worker 分批写入向量，`job get` 显示 `PUBLISHED` 后即可使用 `search` 查询。

若核对不通过，使用 `docindex review reject ID --report-hash HASH --reason TEXT`，再通过 `docindex review get ID` 查看决定。默认策略 `MANUAL` 等待人工确认。可用 `DOCINDEX_REVIEW_POLICY` 在提交和执行两端统一设置 `VERIFIED` 或 `ALLOW_UNPAGED`，详见 [P2 验收](development/p2-acceptance.md)。
