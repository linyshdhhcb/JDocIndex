# JDocIndex 开源 Issue 跟踪表

[52 项工程审查及验收状态](acceptance.md)和本表使用独立编号。

截至 2026-12-14，共整理 50 个潜在问题和功能建议。已完成 **47 项**，未完成 **3 项**。编号沿用开源前评审清单，与 GitHub 实际 Issue 编号无关。

| 优先级 | 总数 | 已完成 | 未完成 |
| --- | ---: | ---: | ---: |
| 🔴 P0 | 19 | 17 | 2 |
| 🟠 P1 | 28 | 27 | 1 |
| 🟡 P2 | 3 | 3 | 0 |

36–43 的源码调研、设计决策及分阶段验收见[架构计划](development/rag-plan.md)。

**是否完成**按标题所问的范围判断。已交付可复现的操作步骤或通过对应验收时填“是”。涉及平台兼容性或具体故障时，需在目标环境验证后才能填“是”。例如，05 跟踪一键启动入口，20 跟踪实际容器端口转发。统计只反映本清单的处理进度。

**优先级**沿用开源前评审建议。🔴 P0 建议正式开源前处理，🟠 P1 建议首个迭代处理，🟡 P2 用于后续增强，🟢 P3 根据社区反馈决定。这里的优先级与开发阶段 P0–P4 分开使用。

更新时保留编号，同时修改“当前情况”和“是否完成”，补充对应的测试、文档或发布记录，并同步更新顶部统计。

## 能力成熟度与验收范围

每个编号按主要证据归类。复测时应记录版本、环境和失败样例，再调整对应分组。

| 验收层次 | 编号 | 已有证据与适用边界 |
| --- | --- | --- |
| 待外部验收 | 04、08、09、11 | 公开发行、目标机器原生运行或中央仓库发布仍需单独确认。 |
| 已提供使用路径 | 01–03、05、07、10、12–17、19、38、43、46–48、50 | 见[快速入门](quickstart.md)及各行说明。配置示例仅覆盖所列环境与依赖。 |
| 组件与流程验证 | 06、18、20、36、37、39、40、42、49 | 见[架构计划](development/rag-plan.md)和[恢复测试](development/audit/05.md)。后端、模型与服务版本按实际用例认定，未做多机断电验收。 |
| 样本验证 | 21–35 | 见[附件评测](development/document-benchmark.md)及[文本保真回归](development/audit/03.md)。复杂排版、图表和识别结果仍需按业务样本核对。 |
| 基准验证 | 41、44、45 | 见[基准](benchmarks.md)、[检索评测](rag-evaluation.md)及[万来源实验](development/audit/06.md)。区分原始文件数、来源数与分块数，不能据此推算生产吞吐承诺。 |

## 安装与部署

| 编号 | 预计 Issue 标题 | 当前情况 | 优先级 | 是否完成 |
| --- | --- | --- | --- | --- |
| 01 | 为什么必须使用 JDK 25？能否支持 JDK 17/21？ | [Java HTTP 客户端](../clients/java/README.md)支持 JDK 17 和 21，已用两个 JDK 实测。进程内 Xberg 与服务端仍要求 JDK 25。 | 🔴 P0 | 是 |
| 02 | 启动出现 Preview features are not enabled | 当前源码和发行脚本已移除预览标志。使用 JDK 25 干净重建，避免混用旧 JAR。见[兼容矩阵](compatibility.md)。 | 🔴 P0 | 是 |
| 03 | Maven Wrapper 首次下载失败，如何使用本机 Maven 构建？ | [本机 Maven 构建](guide.md#本机-maven-构建)已实测 Windows PowerShell、Maven 3.9.6、JDK 25.0.2，复用缓存离线完成 office 与 pdf-evidence 多模块打包和 runtime.list 生成，不依赖 Wrapper。 | 🔴 P0 | 是 |
| 04 | 有没有可以直接下载运行的 Release？ | 本地已有完整版和四个精简版。[跨平台工作流](../.github/workflows/platform-packages.yml)配置为测试通过后上传构建产物，指定 ZIP 和独立摘要的 Windows 原生验收已通过，尚无已核实的公开 Release。 | 🔴 P0 | 否 |
| 05 | 能否提供 Docker Compose 一键启动？ | 已提供[一键启动](development/compose-quickstart.md)命令，自动准备模型、迁移数据库并启动 API 和 worker。Docker Desktop Linux x64 容器已实测启动、复核、发布、重建与检索。 | 🔴 P0 | 是 |
| 06 | Linux 环境启动出现 NATIVE_LOAD_FAILED | [Linux 运行手册](development/p4-release.md)的内置 ONNX 发行包在 Linux x64、glibc 2.36、JDK 25 的断网 Docker 容器内通过 check-host 和实际文档处理。仅覆盖 WSL2 Linux x64，不包含 ARM64 或 musl。 | 🔴 P0 | 是 |
| 07 | 为什么发行包接近 300 MB？ | [分平台打包](guide.md#构建独立发行包)已将 311.23 MB 的完整版缩减至 73.29–80.69 MB。四个精简包均通过[文件与哈希校验](../scripts/release/check-platform.py)，Windows x64 还通过了 CLI、SDK 和异常测试。Linux 实测大小不含 ONNX Runtime。 | 🟠 P1 | 是 |
| 08 | 能否支持 macOS Apple Silicon？ | 已核对 Mach-O ARM64 文件与上游一致，最低 macOS 15，需原生 ARM64 JDK 25。包内提供[离线自检](development/p4-release.md#解压后首次运行)，待核实 [Apple Silicon 验收报告](../.github/workflows/platform-packages.yml)。 | 🟠 P1 | 否 |
| 09 | 能否支持 Linux ARM64、国产服务器？ | 已核对 Linux x64、ARM64 的 ELF 架构与索引指纹。要求 glibc 2.28+ 和对应架构的 ONNX Runtime。[GitHub 原生 ARM64 验收](https://github.com/linyshdhhcb/JDocIndex/actions/runs/49321580151/job/151766050670)已通过打包、主机检查、CLI 和 SDK。部署前运行 `python3 check-host.py`，不承诺覆盖所有国产机型，暂不支持 LoongArch、SW64。 | 🟠 P1 | 是 |
| 10 | 内网环境如何一次性准备所有依赖和模型？ | [内网包](development/offline-kit.md)已在 [Linux amd64 和 ARM64](https://github.com/linyshdhhcb/JDocIndex/actions/runs/49317837872) 实测导出、删除临时镜像、导入、禁止拉取启动、提交、复核、发布及重建后检索。ARM64 另见 #09。 | 🟠 P1 | 是 |

## Java SDK 与开发者接入

| 编号 | 预计 Issue 标题 | 当前情况 | 优先级 | 是否完成 |
| --- | --- | --- | --- | --- |
| 11 | Maven Central 搜不到 JDocIndex，如何引入？ | [Java HTTP 客户端](../clients/java/README.md)本地可构建二进制、源码和 Javadoc 三个包，尚无已验证的 Maven Central 正式版坐标。 | 🔴 P0 | 否 |
| 12 | 有没有 Spring Boot Starter？ | [独立 Spring Boot Starter](../integrations/spring-boot-starter/README.md)提供 Java HTTP 客户端自动配置，Boot 3.5.14 和 JDK 17 真实服务验证通过。核心无 Spring 依赖。 | 🟠 P1 | 是 |
| 13 | 能否提供一个 5 分钟运行的完整 Demo？ | [完整 Demo](development/demo.md)支持 Compose、内网包或本机发行包。Windows 在数据库和模型就绪后，从解压到建库、索引、复核、检索及清理实测 11.61 秒。首次联网构建与下载耗时另计。 | 🔴 P0 | 是 |
| 14 | 只想提取 Markdown，为什么要配置数据库？ | 使用 `docindex parse FILE --out preview`，在返回目录读取 `document.md`。已验证不连接数据库或模型，也不生成清洗和分块产物。[SDK 示例](../examples/consumer/Stages.java) | 🔴 P0 | 是 |
| 15 | 如何只使用解析、清洗、分块中的某个模块？ | 可分别使用 `parse`、`clean`、`chunk`。[Java 示例](../examples/consumer/Stages.java)和[命令](development/p4-release.md#按需运行一个阶段)已通过 Windows 验证，后两项处理 Markdown 时无需 Xberg。 | 🟠 P1 | 是 |
| 16 | 能否接入现有项目的 DataSource 和线程池？ | [Java SDK](development/p4-release.md#复用宿主连接池和线程池) 可借用 DataSource、HttpClient 和 Executor。已用真实 PostgreSQL 和 Ollama 验证宿主单线程池完成索引，关闭 worker 后三种资源均可继续使用。[接入示例](../examples/consumer/Consumer.java) | 🟠 P1 | 是 |
| 17 | 引入后与项目已有 Jackson、POI 版本冲突怎么办？ | 提供 [Maven BOM](../modules/docindex-bom/pom.xml)、[宿主示例](../examples/maven-host/pom.xml)和[冲突排查步骤](development/p4-release.md#排查-jackson-与-poi-冲突)。已复现 Jackson Core、POI、Commons IO 三种冲突，验证版本对齐和独立 CLI。发行包附带依赖检查脚本。 | 🟠 P1 | 是 |
| 18 | SDK 能否提供处理进度和事件回调？ | [SDK 进度订阅](development/p4-release.md#订阅索引进度)支持状态、阶段、分块进度和错误码回调。已验证跨 JVM 发布 65 个分块、复核、停止订阅和异常隔离。按间隔读取已提交快照，短暂变化可能合并。[示例](../examples/consumer/Consumer.java) | 🟠 P1 | 是 |
| 19 | 有没有 OpenAPI、Swagger 和其他语言 SDK？ | 已提供 [OpenAPI 3.0.3](../apps/docindex-server/src/main/resources/http/openapi.json)、[离线 Swagger UI](development/p4-release.md#回环-http-示例)和 [Python、Go 客户端](development/p4-release.md#python-和-go-客户端)。两套客户端覆盖 9 个接口，已用真实服务验证跨语言提交、复核、检索和删除。 | 🟠 P1 | 是 |
| 20 | Docker 映射了端口，为什么外部无法访问 API？ | [Compose 配置](../compose.quickstart.yaml)在容器内监听 `0.0.0.0`，仅向宿主机发布 `127.0.0.1:8080`，默认不开放远程访问。[容器端口转发验收](../scripts/quickstart/check-quickstart.py)通过，宿主机经随机回环端口完成鉴权、提交、复核和重建后检索。 | 🔴 P0 | 是 |

## 文档解析与准确率

| 编号 | 预计 Issue 标题 | 当前情况 | 优先级 | 是否完成 |
| --- | --- | --- | --- | --- |
| 21 | 中文扫描 PDF 存在错别字、漏字 | 使用 [PaddleOCR 本地中文模型](../integrations/parsers/README.md)重跑中文扫描与混合 PDF。两份样例去除空白后的全文、额定压力、001.50bar 和页码通过[逐字验收](../integrations/parsers/check.py)。默认 Tesseract 仍可能误识别，生产文档需复核。 | 🔴 P0 | 是 |
| 22 | 复杂双栏、三栏 PDF 阅读顺序混乱 | PDFBox v2 支持对齐栏。[pdf-tables](../integrations/parsers/README.md)支持错行、不等高、跨栏标题分隔的多段双栏和三栏，须复核。 | 🟠 P1 | 是 |
| 23 | PDF 表格合并单元格和跨页表格丢失 | [pdf-tables](../integrations/parsers/README.md)输出可核验的合并区间、行列和值。支持同表头跨页续表，并保留实际页码。真实 7 表、合成正反例通过。 | 🔴 P0 | 是 |
| 24 | 数学公式、化学公式能否输出 LaTeX？ | [MinerU 公式模式](../integrations/parsers/README.md)输出数学 LaTeX，按页补充文本层中含明确反应箭头的简单化学方程式。高斯积分和水合成反应经真实 CLI 分块、页码验证。 | 🟠 P1 | 是 |
| 25 | Word 文档为什么无法准确返回原始页码？ | [指定 Word 渲染](../integrations/office/README.md)冻结 PDF 和页码证据，实测 Word 16.0。版式与本机字体、打印环境相关，不将 DOCX 提示当作原始打印页。 | 🟠 P1 | 是 |
| 26 | Excel 多级表头解析后上下文丢失 | [多级表头](guide.md#多行表头)可显式设置，实测 36 行数据分块后每块都保留两行表头及行号，正文行无重无漏。只适用于已核验的工作表矩形表格。 | 🟠 P1 | 是 |
| 27 | Excel 公式计算结果错误或为空 | [可选 POI 公式校验与重算](development/p2-acceptance.md)独立检查常用本地数值公式。过期或无法核验时阻止发布，可重算到新文件。不支持完整 Excel 函数集。 | 🟠 P1 | 是 |
| 28 | PPT 中的 SmartArt、图表、备注如何处理？ | [PaddleOCR PPTX](../integrations/parsers/README.md)按页提取图表缓存、SmartArt 节点和父子关系，备注单列，纯图片页做 OCR。4 份实测 118/118 页分块可定位，须复核。 | 🟡 P2 | 是 |
| 29 | 能否支持旧版 DOC、XLS、PPT？ | [离线转换](../integrations/office/README.md)支持 DOC、XLS、PPT 二进制输入。实测 LibreOffice 7.4.7.2 转 OOXML 后处理，PPT 使用 PaddleOCR，需对照原件复核。 | 🟠 P1 | 是 |
| 30 | 能否支持 EPUB、WPS、OFD、EML、ZIP？ | [bundle](../integrations/parsers/README.md)支持 EPUB、OFD、EML、ZIP 文本和 WPS OOXML 子集。[隔离转换](../integrations/office/README.md)实测两份中文 WPS Office 原件，派生 DOCX 通过审核、发布、检索和删除。 | 🟡 P2 | 是 |
| 31 | 手机拍照、阴影、弯曲文档识别效果差 | [paddleocr-photo](../integrations/parsers/README.md)提供方向修正、光照归一化、文本基线曲率估算和双路 OCR 选择。两张真实 iPhone 书页和两张阴影文档经 CLI 复核门禁验证。 | 🟠 P1 | 是 |
| 32 | 能否提取图片内容、图表含义和流程图语义？ | [paddleocr-diagram](../integrations/parsers/README.md) 提取横条数值、并行节点、纵向分组和泳道列头。ChartQA 4 题及中文流程图 3 题可由证据复核，非通用视觉问答。 | 🟠 P1 | 是 |
| 33 | 能否接入 MinerU、PaddleOCR、Docling？ | [本地进程适配器](../integrations/parsers/README.md)支持 SDK 和任务入口。Docling 2.48.0、PaddleOCR 2.9.1、MinerU 2.5.4（公式开、关）通过真实 CLI 样例，输出须复核。 | 🟠 P1 | 是 |
| 34 | 能否保留原始坐标 Bounding Box 用于高亮？ | [PDF 高亮 SDK](development/p2-acceptance.md)按快照与分块出处定位唯一文字，返回页码及 CropBox 相对矩形。重复、旋转、扫描图不猜坐标。 | 🟠 P1 | 是 |
| 35 | 页眉、页脚、水印、目录重复进入索引怎么办？ | [PDF 复核清单](development/p2-acceptance.md)按文档、页码、区间、块号与原文摘要排除页眉、页脚、水印、目录。真实 6 份 PDF 对照无误删，临时副本 12/12 个指定块被排除。 | 🟠 P1 | 是 |

## RAG 与技术栈扩展

| 编号 | 预计 Issue 标题 | 当前情况 | 优先级 | 是否完成 |
| --- | --- | --- | --- | --- |
| 36 | 为什么只能使用 PostgreSQL / pgvector？ | 原任务公共契约、JDBC 后端与 SDK 可脱离 PostgreSQL 源码独立构建。 独立 RagIndex 支持内存、本地目录重放、失败回滚、pgvector 和自定义 VectorStore。JdbcRagIndex 可用 H2 多写入者磁盘索引。[原任务链路](jdbc-jobs.md)可选择 PostgreSQL 或 H2，已验证跨库迁移、SDK、CLI、HTTP、调度、扫描、GC 和备份恢复。 [指南](rag.md#存储--storage) | 🟠 P1 | 是 |
| 37 | 能否支持 Milvus、Qdrant、Elasticsearch？ | Qdrant 1.13.4、Milvus 2.5.4、Elasticsearch 8.17.3 已通过真实写入、检索、更新、删除、重放和回滚。 [指南](rag.md#远程投影--remote-projections) | 🟠 P1 | 是 |
| 38 | 为什么必须安装 Ollama？能否直接调用 API？ | 独立 SDK、原任务 worker、CLI 和 HTTP 服务都支持替代模型。local 无需模型服务，自定义编码器可直接注入。 [指南](rag.md#模型--models) | 🔴 P0 | 是 |
| 39 | 能否支持 OpenAI Compatible Embedding API？ | 已支持兼容嵌入、批处理、维度校验、限流、总超时和重试。本机兼容端点经 Xberg、PG 发布和查询通过，硅基流动 Qwen3-VL-Embedding-8B 实测 4096 维。 [指南](rag.md#任务配置--managed-jobs) | 🔴 P0 | 是 |
| 40 | 如何自定义分块策略、语义分块、父子分块？ | 支持 Markdown 结构、递归分隔、语义断点、父子组合及自定义策略。 [指南](rag.md#分块--splitting-and-export) | 🟠 P1 | 是 |
| 41 | 能否支持 BM25、混合检索和 Rerank？ | [原任务 SDK](jdbc-jobs.md) 支持 Lucene 候选召回与 SQL 精确重排，自动增量模式十万合成分块文件库实测命中 297/300。 支持 [JDBC + Lucene 加速](../integrations/lucene/README.md)、向量、BM25、自定义召回、加权 RRF、词组重排与自定义精排。硅基流动 Qwen3-VL-Reranker-8B 实测通过。 [指南](rag.md#召回和排序--retrieval-and-ranking) | 🟡 P2 | 是 |
| 42 | 能否集成 LangChain4j、Spring AI、Dify？ | LangChain4j、Spring AI 实测通过。未修改的 Dify 1.21.0 实例通过知识库注册、控制台与 /v1/datasets/{id}/retrieve 检索对照。 [指南](rag.md#应用接入--application-integration) | 🟠 P1 | 是 |
| 43 | 能否只输出标准化 JSON、Markdown 和 Chunk，不负责入库？ | 原 process 继续输出 parsed.json、document.md、chunks.jsonl。独立分块支持额外的范围 JSONL。 [指南](rag.md#分块--splitting-and-export) | 🟠 P1 | 是 |

## 性能、可靠性与生产运维

| 编号 | 预计 Issue 标题 | 当前情况 | 优先级 | 是否完成 |
| --- | --- | --- | --- | --- |
| 44 | 为什么处理一个简单文档也需要几秒钟？ | [UTF-8 直接处理](guide.md#纯文本快速路径)支持小型 TXT 和 Markdown。16 份本地附件 CLI 中位数从 10.57 秒降至 1.86 秒，直读结果逐字校验通过。其他格式仍使用隔离进程。 | 🔴 P0 | 是 |
| 45 | 批量导入 10 万份文档需要多久？ | [10 万文档基准](development/document-benchmark.md)实测 H2 同步写入及中途进程重启，最终 100,000 份独立文本、299,990 块。耗时仅适用于该工作负载。 | 🔴 P0 | 是 |
| 46 | 50 MB 文件限制如何调整？能否处理超大 PDF？ | [部署输入限制](guide.md#输入大小与解析预算)支持 DOCINDEX_MAX_INPUT_BYTES。实测 64 页、67,141,824 字节 PDF 正好等于限制时通过，少一字节时拒绝，高噪声版本触发独立资源保护。 | 🟠 P1 | 是 |
| 47 | 如何配置并发数、Worker 数量和资源限制？ | [并发与资源限制](guide.md#并发与资源限制)统一 H2 与 PostgreSQL worker 并行数、进程槽位、超时及解析 JVM 堆。H2 两个并发租约、PostgreSQL SDK 与宿主线程池测试通过。 | 🔴 P0 | 是 |
| 48 | 能否提供 Prometheus、Grafana 和链路追踪？ | [HTTP 监控示例](../integrations/observability/README.md)已实测独立鉴权、Prometheus 抓取、Grafana 查询和 Jaeger 父子追踪。 | 🟠 P1 | 是 |
| 49 | 如何实现多租户、API Key 权限和数据隔离？ | JdbcRagKeys 支持跨 JVM 集中签发和撤销，JdbcJobs.authorized 覆盖任务及来源权限，[双进程与租户隔离验收](shared-authorization.md)通过。原 SDK 和 HTTP 均支持共享授权、来源过滤与撤销。旧单令牌模式兼容保留。 | 🔴 P0 | 是 |
| 50 | 项目采用什么开源协议？能否商业使用？ | 自有代码采用 [MIT](../LICENSE)，允许商用，分发时保留版权和许可声明。依赖和模型遵循各自许可。 | 🔴 P0 | 是 |
