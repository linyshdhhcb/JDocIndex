# 当前交接

2026-12-30 · [H2 候选票据](rag.md#h2-候选票据与评分) 仅接受同一授权轮次的候选标识，评分默认关闭。
本地词法评分需设置 `DOCINDEX_RERANK_MODE=local`。定向 Maven 检查 28 项通过，依赖 PostgreSQL
和 Ollama 的 HttpApiIT 跳过。公开 API 核对 3143 项。外部模型仅做回环协议测试。

2026-12-30 · [H2 严格来源检索](rag.md#h2-严格来源检索) 在同一读快照核对授权清单，保留未命中来源的代次核验。
本地合成回环检查覆盖 1 至 4096 个来源、错代和撤权、相同词项不同位置、合法清单末尾的唯一依据。
101 来源分两批共享同一个请求编码，错误、换查询及释放后的复用均被拒绝。公开 API 保留 3140 项声明。
旧接口不要求切换。混合检索只启用本地向量，云端费用和真实语料效果未测。

2026-12-30 · [H2 兼容服务的启动与停用](../guide.md#h2-的兼容向量服务与断网重启) 区分显式合成探测和本地配置核验。
独立副本在 H2 分页检索基础上运行 `./mvnw -o -B verify`，JDK 25.0.2 单测 168 项、集成 47 项通过，
外部依赖未就绪的 37 项跳过。`python scripts/check/check-api.py` 核对 3103 项公开声明。
回环模拟覆盖向量服务 503 分类、配置不符、断网重启、禁写与纯词法查询。独立启动 CLI 确认无上游密钥时可复核同一配置。
未调用真实计费服务。目标模型保持合成探测和离线读取范围，正式入库及问题编码仍需获批的逐次业务许可。

2026-12-30 · [H2 受限内存检索](rag.md#h2-受限内存检索) 已覆盖 4096 维合成向量和并发授权范围。
JDK 25.0.2 隔离副本按链接中的 Maven 命令验证，34 项通过，RagPgIT 的 7 项因缺少外部依赖跳过。
`python scripts/check/check-api.py` 核对 3096 项公开声明。生产语料和真实远端向量未测。

2026-12-30 · [结构化文本模板](../guide.md#独立的结构化文本模板) 默认关闭。TXT/Markdown 仅支持严格 UTF-8 小文件、
单行表头和可确证的连续表行。保留原文与独立区间，错列、超宽、歧义会阻止该修订发布。
`quality-report.json` 新增按版本启用的 `evidence`，绑定 `document.md` 摘要，旧清单仍可读取。

JDK 25.0.2 独立源码副本按下列命令复验。43 项单测和 7 项 H2 集成通过，包含审核后篡改、错列拒绝、
旧版本仍可检索和外部探测拒绝。公开接口检查保留 3089 项声明。旧模板同快照 7 项产物逐字节相等。
在无外网 Linux 临时容器中使用本地字符向量，以合成资料执行提交、人工复核、发布和限定来源查询。
1 份 1352 字符的分页标记 TXT 返回 5 块，两份双段 TXT 各返回 2 块，末行包含表头与单位。
这些样本仅验证结构与出处，不能用于推断跨页 PDF、DOCX 或扫描数字的正确率。
后续以获准的本地原件验证表格边界和数字证据，不自动拼接续表，不开放云索引任务。

```sh
./mvnw -o -B -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false \
  -Dtest=StructuredTextTest,HeadingChunkerTest,IndexPipelineTest,MarkdownIrParserTest,LocalDocumentProcessorTest,ForkedTextParserTest \
  -Dit.test=StructuredJobsIT,JdbcJobsIT verify
```

2026-12-30 · [SiliconFlow 受控合成探测](rag.md#siliconflow-live-check) 默认关闭。
新增向量、重排的逐次许可、费用回执与严格协议检查。固定内网许可地址，拒绝无许可的目标站直连。
JDK 25.0.2 在独立副本执行 `./mvnw -o -B verify`，初版 196 项通过、37 项因依赖条件跳过。
细化凭据版本、过期拒绝和用量核验后，`./mvnw -o -B -pl modules/docindex-rag-adapters -am verify`
61 项通过、2 项外部集成跳过，包含 7 项新协议用例。公开接口检查保留 3089 项声明。
仅使用本地合成录制，未调用计费服务、真实许可服务、外部存储或生产语料。
下一步在获得独立预算、服务身份和合成许可后验证中文真实响应，再按版本化清单集成索引任务。

2026-12-29 · [pdf-layout-dual 离线交叉识别](../../integrations/parsers/README.md) 使用 PP-OCRv4
初读和锁定的 PP-OCRv5 Server 复读，保持人工审核。JDK 25 离线 Maven 依赖构建 75 项通过，
本机 Python 37 项、断网镜像 35 项通过。损坏权重及非人工审核配置均被拒绝。
独立物流双栏 PDF 和仓储术语样本已验证。两份原件在下游实际上传后，输入哈希、14 页范围、
页面正文、10 张表共 77 行的列数检查通过。文字件与最终镜像断网复跑一致。

扫描件 42 处低分标记保留 9 处，专业小节标题及抽查的漏字已恢复。第 3、4、10 页仍有手写图例、
竖排单位和刻度误读或漏识，含无标记漏项。下一步以独立标注图表评估区域检测召回率，
分别统计完整图例、纵轴和刻度，不以标记数代替字符准确率。

2026-12-29 · [pdf-layout 第五版](../../integrations/parsers/README.md) 已用同一批原件经下游页面复验。
本机 25 项、Linux 断网容器 23 项测试通过，包含真实 OCR 的英文短词双栏与封闭表格。
独立中文物流双栏扫描 PDF 也通过。两份下游正文与 Markdown 产物逐字一致，页覆盖 3/3 和 11/11。
斜线分区表头、章节编号、横画、脚注与百分比抽查通过。不同平台 PDFium 隐藏层的中文可用性不一致，
必须在部署镜像复验。扫描件仍有 42 处低置信度标记，第八页两个小节的专业词未准确识别。
下一步用含罕见字的独立标注集比较第二识别模型的字符错误率及误改率，保留人工复核。

2026-12-29 · [pdf-layout 第三版](../../integrations/parsers/README.md) 增加双栏排序、扫描表题复读、
封闭表框识别、字符级候选验证与数值交叉核对。Python 本机 18 项通过，断网容器版面测试 16 项通过。
独立生成的双栏物流扫描 PDF 在本机与 Linux 容器均通过，验证共享标题、左右各六行、散排表题和三列带框表。
下游重新上传原始 3 页和 11 页文件，原件摘要、14 页范围、页面正文和产物一致。扫描件 10 张表共 77 行
（含表头，不计 Markdown 分隔行）列数一致。仍有 42 处低置信度标记，包括图轴刻度与残缺数字。
下一步用逐字标注的图文混排、跨栏和合并表头样本评估字符错误率与单元格准确率，继续保留复核门禁。

2026-12-29 · JDBC 可选 [pdf-layout](../../integrations/parsers/README.md) 已验证。默认解析器未变。
JDK 25 离线构建 `-pl modules/docindex-task-jdbc -am package` 通过，本机 Python 解析器测试 10 项通过，
隔离 Linux 容器断网通过其中 8 项版面测试。下游通过真实上传重导 3 页文字 PDF 与 11 页扫描 PDF，
输入摘要与原件一致，14 页 UTF-16 范围均非空，扫描件 10 张有框表的各行列数一致。
两份均进入人工复核。扫描表头存在形近字错误，图中文字和百分比仍需对照原件。
下一步用独立标注的多栏、跨页和无框表样本检查阅读顺序和单元格准确率，不能用页覆盖替代。

2026-12-15 · [GitHub Releases v0.1.1](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.1) 与 [Maven Central 0.1.1](central.md) 已发布。标签指向 `60c1286`，[CI](https://github.com/linyshdhhcb/JDocIndex/actions/runs/49467487673) 通过。Windows 11 x64 和断网 Linux x64 容器分别验证标准版与 H2 版，覆盖 RAG、Dify 提供端、HTTP 任务、备份与恢复。隔离 PostgreSQL 17 和 pgvector 0.8.7 完成 13 项迁移及发布、检索、删除。四个 ZIP 和四份校验文件经匿名下载核对，内容与上传文件一致。四个包均已按 README 验证示例输出。

Windows 标准下载包在控制台延迟释放 3 秒的条件下通过 3/3 次 RAG 启动及检索。另有一次 Windows H2 下载包的 CLI `process` 报 `Parser process exited with a running descendant`，当时未记录进程身份。随后该包连续 10 次原样运行和 24 次附加跟踪运行均通过。无法据此确认该次 CLI 失败的原因。后续若再现，优先检查进程创建时间、归属和系统宿主路径可见性。证据保存在本机 `.build/rel011/` 和 `.build/rag-start/release011/`。

2026-12-15 · Windows RAG 冷启动修复（已包含在 0.1.1 中）。最初的发行验收只保留了外层错误，无法追溯当次的内部异常。从 GitHub 下载的 0.1.0 标准包在 30 次三路并行冷启动中有 1 次于 `RagConsumer.main` 解析阶段退出，退出码 1。Xberg 已写出结果，`ParserProcessRunner` 却报 `Parser process exited with a running descendant`，此时 HTTP 端口尚未开始监听。

用独立进程连接解析工作进程的 Windows 控制台，在工作进程结束后延迟 3 秒释放。跟踪确认超过 250 毫秒仍在运行的是 `System32\conhost.exe`。原版 4 次全部复现，只替换核心 JAR 后 5 次全部通过。修复只允许系统目录中的控制台宿主在剩余解析时限内自然退出，普通子进程仍受 250 毫秒限制。超时和中断仍清理进程树。验收脚本在临时目录清理前提取退出码、异常类型和源码行号，不输出原始日志。

复验环境为 Windows 11 x64、JDK 25.0.2。干净源码构建的标准包三路并行冷启动 30/30 通过，每轮使用独立目录和新 JVM，验证 Xberg 解析、命中 `001.50 bar` 和 Dify 提供端 HTTP 请求，未启动 Dify 应用。Maven 定向测试 25 项和 `python scripts/release/test-platform-host.py` 4 项通过。运行 `python scripts/release/check-platform.py windows-x64` 及 H2 包的 `check-h2-release.py --module-path` 通过。Windows 专项回归在 `ParserProcessRunnerTest`，覆盖控制台延迟释放与原解析期限。对照结果见本机 `.build/rag-start/results.json`，构建与验收日志见 `.build/rag-fixed/`。GitHub 和 Maven Central 的 0.1.0 未变更。

2026-12-15 · [GitHub Releases v0.1.0](https://github.com/linyshdhhcb/JDocIndex/releases/tag/v0.1.0) 已发布并标记为 Latest。标签指向 [adac2e0](https://github.com/linyshdhhcb/JDocIndex/commit/adac2e008a33765b761587f642a563b5e29e7a31)，[主分支 CI](https://github.com/linyshdhhcb/JDocIndex/actions/runs/49462694776) 通过。Windows x64 与 Linux x64（glibc）的标准包和 H2 包均从独立源码目录重新构建。4 个 ZIP 和 4 份 SHA-256 文件经 GitHub 匿名下载核对，字节一致。四个下载包均已运行 README 的 CLI 示例并核对正文、分块与质量报告。本机证据位于 `.build/gh-final/`。

Windows 11 与 Docker Desktop 的 Linux x64 离线容器通过标准包原生库校验、CLI、SDK、RAG 和 Dify 提供端测试，未启动完整 Dify 实例。H2 模块路径下的 HTTP 任务、授权和备份恢复通过。Windows 标准包与隔离的 PostgreSQL 17、pgvector 0.8.7 通过迁移、发布、检索和删除。Linux 无网络容器需让自身主机名解析到回环地址，否则 H2 的 `AUTO_SERVER` 初始化会报 `UnknownHostException`。

2026-12-15 · [Maven Central 0.1.0](central.md) 已发布，14 个模块均已下载并核对版本元数据。从 Central 下载的 56 份文件和 56 份签名均与原发布包一致，公钥独立验签通过。Windows 上使用 Maven 3.9.6、空 settings 和隔离的项目缓存，复用第三方依赖。4 个外部工程从 Central 解析了 13 对 POM 和 JAR（另一个模块为可选的 Ollama 适配器）。JDK 17、21 的客户端及 HTTP Starter 与 JDK 25 的双模式 Starter 通过独立 H2 服务验收。可执行 JAR 在 JDK 25 下处理文本和 PDF，示例检索命中 `001.50 bar`。本次没有更新 GitHub ZIP 发行包。本机证据位于 `.build/central15/central-live.log`、`.build/central15/stageFinal/`。

2026-12-15 · [Maven 预览版](../../integrations/spring-boot-starter/README.md)已在独立的 maven-repo 分支提供 `io.github.linyshdhhcb` 下 14 个模块，版本 `0.1.0-preview.2`。Windows 上从 GitHub 重新解析 4 种单依赖项目。JDK 17/21 的远程客户端和轻量 Starter、JDK 25 的双模式 Starter 均通过独立 H2 服务验收。可执行 JAR 已跑通文本和 PDF，本地索引能检索到 001.50 bar。主链路 179 项通过（含 21 项集成测试），另有 5 项 Starter 测试通过。临时密钥验签 56 个文件，校验 224 份摘要。未向 Central 上传，待维护者确认命名空间和签名身份，见[发布指南](central.md)。本机记录位于 `.build/central15/`。

2026-12-15 · [首个 GitHub 预览版](../../CHANGELOG.md)提供 Windows x64 和 Linux x64（glibc）标准包及 H2 包。构建版本为 0.1.0-SNAPSHOT。父 POM 与 SDK BOM 分别管理依赖，打包前用 runtime.list 和 distribution/runtime.lock 核对实际装入的 Commons Lang 3.18.0。独立构建与验证记录在本机 `.build/gh-preview15/`。

2026-12-15 · [自动检查与手动验收](workflow.md#github-actions)已分开。Dependabot 已关闭四个范围的常规升级 PR，保留安全修复。Windows JDK 25 对主分支所选测试运行 Maven verify，临时 PostgreSQL 17 与 pgvector 0.8.7 下 178 项通过，含 21 项集成测试。actionlint 及 2,951 项 API 声明检查通过。此前 f9ed90a 的托管任务因 GitHub 账户付款或支出上限未能启动，恢复后在 main 手动运行 CI 核验 Linux 环境。

当前以 [B09–B16 验收记录](../acceptance.md)为准。Xberg 解析配置为 v18，PostgreSQL 迁移至 V13。升级前排空任务并备份，停写迁移后重启。bea81f5 独立目录完整回归 233 项通过。544a304 的 5 组非发布工作流均通过，52 项中仍保留 08 实机容灾和 26 Windows 并发性能可重复性。复现配置及分项结果见验收记录。下文按历史批次保留。

2026-12-14 · 默认 Xberg 加本地 OCR 与 pdf-evidence 支持[混合 PDF 局部恢复](roadmap/B05.md)，不可识别页保留诊断并拒绝发布。升级先排空旧解析任务，迁移主库后同步更新客户端。原任务 DocumentIndexer 统一[跨副本配额](../shared-authorization.md)，移除宿主手工预留，CLI 超限退出 75。[全量回归与持续读写](roadmap/B06.md)共 213 项回归通过，另行长稳运行约 49 分钟后按要求停止，未验收 24 小时。以下为先前批次记录。

2026-12-14 · 生产边界回归。已完成[精确检索与性能复测](roadmap/B06.md)、[目录和 JDBC 差异写入](roadmap/B04.md)、[多 JVM 共享配额](roadmap/B07.md)、[PDF 局部恢复任务](roadmap/B05.md)。全量 210 项通过。Windows x64 与 H2 模块包均完成本地演练。共享授权先在主库运行 JdbcRagKeys.install。目录新修订会保留向量 ID，升级前备份。PDF 恢复使用 pdf-recover 加 MANUAL，默认 Xberg 流程不变。十分钟持续测试通过，未执行 24 小时长稳。macOS、正式发布、远程托管 CI、多台物理机故障演练未执行。

2026-12-14 · 以下为本轮修复前的八批历史记录，60 项已逐批执行。完整回归 208 测试通过，见 [B06 结果与性能](roadmap/B06.md)。[B03](roadmap/B03.md) 仅做本地发布预演。未使用正式发布身份、未发布 Central、未执行 GitHub 托管工作流。集合限流按进程，PDF 缺页复核是离线工具，缓存只复用驻留嵌入。实机多主机断电、Linux ARM64 仍待验证，macOS 暂缓。

[八批增强计划](roadmap/B01.md)覆盖本轮 60 项评审，各批记录实施和验证结果。

2026-12-14 · [开源目录重构](repository-restructure.md)六批完成。188 项全量回归通过。首次切换旧工作区请执行 Maven clean，直接调用主类、向量驱动及 Go 客户端的项目需更新导入路径。参见[源码导航](../architecture.md#source-map)。

2026-12-14 · [六批审计修复](audit/01.md)覆盖客户端契约、任务一致性、文本保真、检索、恢复和评测。升级 H2 需停写并执行 migrate。Lucene 查询触发后台刷新，延迟敏感部署可主动 refresh()。详见[万来源测试](audit/06.md)。

2026-12-14 · MinerU 2.5.4 CPU 无公式推理已完成实际 OCR、表格引擎加载和双样例 CLI 校验。新增空页原文本层补救及 REVIEW 警告，不把缺页直接算作空白页。

2026-12-14 · 真实附件发现两个含空表的 XLSX 误判正文缺失。仅放行无内容的 pageSetup 打印属性，嵌套元素、非空正文和数据行仍受检查。原 45 份通过，失败的两份修复后均进入人工复核。

2026-12-14 · 第 44 项真实授权语料 16 份 TXT，每文件一次新 CLI 进程，默认路径与直接 UTF-8 中位数分别为 10.57、1.86 秒，1949 与 1954 个分块。直读逐字比对原文，两个运行均有其他后台负载，非隔离吞吐基准。另用固定构建复测 Docling 12/12 DOCX 与 PaddleOCR 6/6 PDF（24 页），均产生分块，复核门禁为 REVIEW_REQUIRED。未评估语义准确率。

2026-12-14 · 第 47 项，H2 三任务并发峰值 2。一次 90 秒等待超时，增加失败状态诊断后两轮各三次未复现，根因未确认。最终定向回归包含 PostgreSQL SDK、H2、宿主线程池、解析协议，双线程和 384 MiB 子堆配置通过。

2026-12-14 · 第 46 项快照限制与原生资源错误分离。11 项定向测试及 Windows x64 实际 CLI 通过；67,141,824 字节 PDF 正好等于上限时 6.72 秒完成，另一份同尺寸高噪声样例返回 PARSER_RESOURCE_LIMIT。

2026-12-14 · 第 06 项验证已有 linux-x64 ZIP。Docker --network none，Linux 6.6.87.2 WSL2、glibc 2.36、JDK 25.0.5.1，解压后执行 `sh bin/docindex process examples/consumer/example.txt --out local`，Markdown 命中 001.50 bar，`python check-host.py` 报告 PASS。启动器自动加入包内 ONNX 路径。

2026-12-14 · 第 33 项新增[独立解析进程](../../integrations/parsers/README.md)。20 项 Java 测试通过，Docling DOCX 与 PaddleOCR 两份 PDF 已通过真实 CLI 处理、分块和复核门禁。已用本地权重通过 MinerU 完整模式与无公式模式，四种配置共 7 个 CLI 样例通过。PDF 检查同一分块的原文位置和目标词。

2026-12-14 · Docker Desktop Linux x64 + 独立 Compose v2.32.4。`python scripts/quickstart/demo.py` 实测 77.22 秒，`python scripts/quickstart/check-quickstart.py` 实测 68.06 秒，重建后通过新回环端口命中 `001.50 bar`。使用构建缓存，耗时不代表首次下载。修复构建输出被隐藏和 Windows GBK 重定向掩盖原始错误的问题。临时项目已清理。

2026-12-14 · [中](../../README.md) / [英](../../README.en.md)首页共用[快速入门](../quickstart.md)和[架构图](../architecture.md)。Windows x64 与 Linux x64 容器实跑 Consumer，确认 Markdown 原文和 JSONL 分块。本地临时 PostgreSQL 17、Ollama 与 Windows 发行包演示通过。两张 Mermaid 图已在本机浅色和深色主题渲染。社区入口见[变更记录](../../CHANGELOG.md)与[安全策略](../../SECURITY.md)。发布前检查 GitHub 私密报告设置。


2026-12-14 · GitHub 首页保留检索示例与接入导航。原详细操作移至[使用指南](../guide.md)。自有代码采用 [MIT](../../LICENSE)，发行包和两套 Docker 构建均纳入许可文件。

## 2026-12-14 开发版新基线（7839ad6）

- 取消旧 ABI。SDK 直接返回 TaskStore 记录，删除兼容 JAR 和旧签名转换。调用方重新编译。JDBC 位于 dev.docindex.app.jdbc，PostgreSQL 位于 dev.docindex.app.pg。主构建、Office、PDF、Lucene 均有显式 JPMS 描述符。完整发行包 14 个项目模块，H2 包 11 个，第三方仍有自动模块。Flyway 通过类加载器读取 db.migration，保留该资源包的 opens。
- .build/fullfinal14.log 记录 JDK 25、Maven 3.9.6 离线 -Plucene verify，10 分 53 秒，165 项通过，无跳过。此前测试模块缺少对 Jackson 的读取权限，已在 Lucene Surefire 配置中修复。应用和 Ollama 白盒测试使用 classpath，独立发行验收使用 module path。
- .build/win14.out、lin14.log、new-pg14.out 分别记录 Windows、断网 Linux 的 H2 模块路径验收，以及 PostgreSQL 17 到 H2 的模块路径 CLI 实迁。分块 ID、正文、出处、距离全部一致。五包 SHA-256 前缀为 Windows e4967fbf76cf、H2 f3faa567c57b、Linux 794dc8d1ca9c、H2 304ecbab0c20、通用 c64370a0b0ff。校验 CRC、SHA-256、模块描述符及重复项目类通过。
- LiveLuceneIndex.tasks 和 rag 在查询时自动刷新。来源清单与图原子提交，宿主管理目录与关闭。测试覆盖待审、发布、删除、新增、重启、无变化零重写。10 万合成分块，均为 297/300。任务文件库 .build/live3.log 精确与加速 P95 175.72/11.95 ms、757.6 QPS。隔离源码目录 .build/isolive.log 文件库 251.82/24.05 ms、463.5 QPS。全量回归内存库 314.59/30.30 ms、221.5 QPS。并发为 8 线程 240 请求，非生产容量承诺。
- .build/dify14.out 使用未修改的官方 1.21.0 API 镜像，注册、控制台、通用 /v1 检索和证据核对通过，移除 1.9.1 补丁。native14.log 记录 Linux x64 原生验收。vec14.log 三库通过。cluster14.log 验证同机 Milvus 查询节点分别强停和全进程冷启动恢复。用户确认没有多物理机和可断电硬件，保留实机缺口。macOS 暂缓。

## 历史记录

2026-12-14 开发阶段取消旧二进制兼容目标。移除 job-contracts、LegacyTypes 和旧版 ABI 验收。SDK 返回 TaskStore 记录，早期客户端需重编。以下历史验收按各自提交解释。

## 2026-12-14 独立任务 SDK 验收

- ff36431，JDK 25，Maven 3.9.6 离线 `-Plucene verify`，10 分 29 秒，165 项全部通过，零跳过。日志 .build/fullsdk.log。仅含 SDK 依赖源码的隔离目录通过 StandaloneSdkTest 和 Lucene 测试，见 .build/source-verify.log、.build/file-verify.log。
- 原任务 10 万分块，文件库精确 P95 124.07 ms，Lucene 15.48 ms，8 线程 695.2 QPS。内存库最后一次分别为 69.64 ms、9.25 ms 和 965.0 QPS。两次都命中 298/300，使用批量装载的合成数据。另有真实解析器处理文件换版与删除。独立 JdbcRagIndex 的 296/300 不计入任务成绩。
- .build/abi.log 记录 22 个旧类型的 202 个公开成员描述符检查和旧二进制运行。初始输入为 af66cdd 时保留的 .build/pre-task-spi.zip。Windows 与 Linux x64 的完整包和 H2 包分别通过原生和独立任务检查，见 .build/win-sdk.out、native-sdk.log、h2-abi.out、lhsdk.log。五个 ZIP（含通用包）均校验摘要、CRC 和重复项目类。Windows 完整与 H2 包 SHA-256 前缀 1df99016f6a9 和 ebcc510d6b03。
- .build/transfer-sdk.out 记录 CLI 跨库迁移，分块 ID、正文、出处、距离一致。.build/vec-sdk.out 三库通过，cluster-sdk.out 记录同机 Milvus 两查询节点依次强杀及整体冷启动读回，未覆盖多物理主机或实际断电。difysdk.out 的 Dify 1.9.1 双路径验证使用兼容补丁。macOS 暂缓。

任务链路已拆分为 docindex-task-api、docindex-task-jdbc、docindex-job-contracts 与 docindex-task-sdk。完整 docindex-app 负责 PostgreSQL 后端、调度、迁移和运维扩展。旧 SDK 在 classpath 下保留签名，完整应用排除 job-contracts，禁止手工同时加载两套同名类型。独立验证见 StandaloneSdkTest，后端选择见 TaskBackend。原任务检索压测使用 TaskScaleTest，独立目录索引的 ScaleTest 不能替代此项。

2026-12-13 最终验收（663656e）。JDK 25，mvn -Plucene verify 耗时 9 分 44 秒，162 项全通过，未跳过。报告 .build/full10.log。10 万分块 HNSW 命中精确前十的 296/300，8 并发 585.1 QPS。该性能数字不代表任务表搜索。

- 完整包 SHA-256 前缀，Windows x64 91bf566a4003、Linux x64 64e1010a1fdd、通用 de9d575d41a2、Linux ARM64 118d8f9fd8c5。ARM64 仅归档与原生字节检查。Windows 与断网 Linux x64 实跑。未执行 macOS。Qdrant、Milvus、Elasticsearch 生命周期以及 Dify 1.9.1 兼容模式双路径通过。日志 .build/dify10.out、linux10.log、arm10.log、vec10.out。
- 独立 H2 ZIP，Windows x64 ba30c46ecc83、Linux x64 675fee90c9a7。check-h2-release.py 通过，见 .build/wh10.out 和 .build/lh10final.log。AUTO_SERVER 服务使用直连 JdbcDataSource 时保留常驻连接，避免最后一条连接关闭令锁服务退出。宿主连接池自行管理最小连接数。Linux 断网测试容器使用 --hostname localhost 和 -Dh2.bindAddress=127.0.0.1。
- .build/legacy-final.log 记录 LegacyTaskClient 使用改造前发行包 a82f1c90e889 的 Java 库编译，换用最终 Windows H2 包执行。独立命令行通过 PostgreSQL 17 到 H2 实迁，分块 ID、正文、完整 provenance、余弦距离一致，见 .build/transfer-final.log。测试源库为独立容器，未迁移用户库。迁移窗口应提前停止写入并备份，旧版 H2 未持久化的警告字段无法追补。

2026-12-13 原任务 API 双后端。JDocIndex.migrate/open/worker、CLI、HTTP、scan、gc、backup、restore 已接入 H2。详见 docs/jdbc-jobs.md 与 docs/shared-authorization.md。DOCINDEX_HTTP_AUTH=jdbc 使用 X-Collection 和 JOB_* 共享授权。保留默认 PostgreSQL 配置与静态令牌。完整发行包加 H2 2.4.240 驱动执行 migrate --from-postgres COLLECTION，离线单向导入，切换前停写，授权需重签。独立 -h2.zip 仅保留兼容返回类型，不含 PostgreSQL 存储实现。不要混用两套 lib。

2026-12-13，18beab3 验收。独占构建目录执行 mvn -Plucene verify，159 项全部通过，零跳过，耗时 9 分 41 秒，见 .build/full7.log。并行重建同一批 JAR 曾导致 RagPgIT 类加载失败，单独执行后 3 项通过。PostgresCheck 在独立 schema 完成 PostgreSQL 17 任务、授权、快照替换和撤销。Windows x64 b9f906c7fbc3、Linux x64 90e150470192 和通用包 e34d0dba7867 均核对 SHA-256、CRC、JAR 内容及依赖隔离。前两者通过原生 CLI 和 SDK。Dify 1.9.1 兼容模式双路径、三种向量服务均通过。证据 .build/dify7.out、linux7.log、vec7.out、quality7.log。

JdbcRagIndex 写入前须重新 install 建立 jdi_generation_v1。禁止混用旧写端。可选 mvn -Plucene -pl integrations/lucene -am verify 含 10 万分块实测。变更后旧投影走精确检索，重建和替换由宿主执行。详见 integrations/lucene/README.md。

JDocIndex.jobs 及 migrateJobs 通过 H2 文件库验证。原 PG 和新 JDBC worker 共用 JobArtifacts。JdbcJobsIT 和移除 PostgreSQL、Flyway、调度器后的 PortableJobs 原生解析通过。

JdbcJobs.authorized 按 JOB_* 单独授权，复核记录密钥 UUID。JdbcRagKeys 和 DifyKnowledge 支持共享授权，SharedGrantTest 使用 H2 TCP、两套连接和两个 JVM 验证签发及撤销。

双语词表扩展保持原语料与判定不变，14/14 段落证据命中，详见 docs/rag-evaluation.md。

## 2026-12-13 生产边界复验

- JDK 25.0.2，Maven 3.9.6 离线 verify，155 项通过，0 失败、错误或跳过。包含真实 Qdrant、PostgreSQL 17、pgvector 0.8.7、pg_dump 17.12、OCR 中英文模型和本地 Ollama。日志 .build/full4.log。
- Windows x64 ZIP 9eefbf711f40 通过三库串行验收和带兼容补丁的 Dify 双路径对照。Linux x64 ZIP dc42cf0efaa1 通过断网 Linux 原生检查。Linux arm64 ZIP a82f1c90e889 通过归档及 ELF 检查，未实机运行。Linux 包包含校验过的 ONNX Runtime。通用包 13916cf8a332 通过 CRC、摘要和依赖隔离检查。证据 .build/stores4.out、.build/dify4.out、.build/native-linux4.log 与 .build/arm4-retry.log。
- 原目录仍为单写者。JdbcRagIndex 是独立的事务型磁盘索引，不自动迁移目录，也不替代原始 PostgreSQL 调度、审批与审计。RagApiKeys 为进程内实现，JdbcRagKeys 使用集中授权。Dify 原版 1.9.1 未修复，需显式启用兼容层。尚未验证多物理主机容灾和实际掉电。

CorpusLoad 通过 65,536 次 HTTP 查询和 512 次并发更新，见 .build/load64.log 和 docs/rag-evaluation.md。未扩展的 BM25 有 3 个未命中，启用双语词表后全部命中；不要把合成 BM25 结果当作真实语料上的表现。

SiliconFlowCheck 使用两个指定云模型，仅发送合成的英文问题与两条候选，2 次 HTTP 请求，4096 维和精排顺序通过。macOS 按用户要求暂缓。

RagApiKeys 与 DifyKnowledge 新构造器支持绑定租户的短期令牌。真实回环 HTTP 和 H2 双租户同名来源测试通过，覆盖撤销前已绑定的句柄。

JdbcRagIndex 使用宿主 JDBC 和可撤销来源权限，H2 2.4.240 文件库通过 64 个并发任务、分页、同版本竞争、事务回滚、墓碑与租户测试。见 .build/jdbc.log。

Milvus 分布式容器与查询节点、全进程强杀恢复通过，见 .build/fault.out。单机测试未模拟物理掉电。

Linux x64 已在断网容器运行 check-platform.py linux-x64，JDK 25.0.5.1、glibc 2.36、ONNX 1.24.2。CLI、SDK、Dify 直连和三项原生加载失败检查通过，见 .build/native-linux.log。macOS 按用户要求排除。

Dify 1.9.1 可选补丁通过真实控制台和 /v1 双路径对照，见 .build/dify191.out。原版行为未改变。

## 先前批次（以顶部复验为准）

2026-12-13 · 第 36–43 项按 [Issue 标题](../ISSUES.md) 的功能范围完成。参见[架构复核](rag-plan.md)和[使用指南](rag.md)。保留事务任务与独立目录的边界。Dify 1.9.1 通过控制台外部知识库路径，通用数据集 API 未通过。未覆盖分布式容灾、第三方云端精排、生产租户授权或 Dify 工作流。

- JDK 25.0.2、Maven 3.9.6 离线 verify，复用两个缓存。独立 PostgreSQL 17 + pgvector 0.8.7、Qdrant、Ollama all-minilm:22m、OCR 中英文模型。152 项中 151 通过，1 跳过。补设 DOCINDEX_TEST_PG_BIN 指向 pg_dump 17.12 所在目录后单跑 PostgresWorkerIT#restoresAConsistentDatabaseAndArtifactSnapshotIntoANewDatabase 通过。日志 .build/all-real.log、.build/backup-live.log。
- Windows ZIP 运行 scripts/check/check-vector-services.py --release 与 scripts/release/check-platform.py windows-x64 --dify-instance。三库及 Dify、CLI、SDK、负例均通过。Linux x64、Linux arm64、macOS arm64 只做 --inspect-only，通用 ZIP 核对 CRC 和 SHA-256。日志 .build/stores3.out、.build/instance.out、.build/rest.out。
- BM25 合成 10,000 篇，500 次查询，首位命中 500，P50 1.255 ms、P95 2.213 ms。日志 .build/benchmark3.log。未测真实语料召回率和多租户并发。
- 后续在升级 Dify 时重新核对通用检索路由，替换服务版本后复跑三库验收。历史记录按当时环境保留。

2026-12-13 · Windows ZIP SHA-256 前缀 8f553357bc4a。check-platform.py windows-x64 --dify-instance 通过，独立 Dify 实例已清理。三库串行发行包回归通过。框架使用缓存 JAR 直接编译运行 FrameworkIT，文本、ID、分数一致。

2026-12-13 · 第 42 项。Dify API 1.9.1、PostgreSQL 16、Redis 7 独立实例迁移、初始化、登录、注册和创建外部数据集通过。check_deployment.py --console 与 Windows ZIP 的真实返回一致。通用 /v1 路径在该版本走内部检索，返回 500/400，不能据此宣称通用 API 兼容。

2026-12-13 · RagIndex 删除按 128 个 ID 生成，更新活动映射时逐个移除。离线 Maven verify（-pl docindex-rag-adapters -am）通过，含 257 块替换为 128 块后删除。

2026-12-13 · 第 37 项通过。Milvus 2.5.4 使用内嵌 etcd 及本地存储，真实服务重放、回滚和清理通过。新版 Windows ZIP 的 check-platform 全部通过，Dify 仅直连。

2026-12-13 · Windows ZIP 的 SDK 导出出现 AccessDeniedException。原子发布遇拒绝时最多重试五次，累计等待 620 ms，保留中断。LocalDocumentProcessorTest 7 项和重打包后的 CLI、SDK 导出通过。

2026-12-13 · Windows ZIP 真实 Qdrant、Elasticsearch 验收通过，含部分写入后的重放及回滚。独立 docker-compose 可用，Milvus 原 MinIO 标签拉取被拒。

2026-12-13 · 容器验收故障诊断。服务启动、就绪、测试和清理分别写入诊断。Compose、发行包校验及脱敏事件检查通过，当前会话没有 Docker 引擎权限，实际异常容器采集待验。

2026-12-13 · 离线后端验收。Maven verify 16 项通过，未设置现场服务的 2 项跳过。Windows 发行包模式校验和、编译通过，错误摘要与不可达服务都被拒绝。

2026-12-13 · Qdrant 1.13.4 真实服务验收。确认本机 16333 为 Qdrant 1.13.4。直接以已编译测试类运行 RemoteStoreIT.remoteLifecycle，独立随机集合通过两次打开、重建、替换、召回、删除和清理。默认 PATH 为 JDK 21，脚本现可自动定位本机 JDK 25.0.2，仅设置子进程环境。

2026-12-13 · Dify 应用与直连对照检查。新版 Windows 包通过 CLI、SDK、Dify 直连注册和查询、负向原生库验证。五份 ZIP 与最新适配器校验一致，macOS/Linux 仅检查归档。中断补跑后各模块报告合计 151 通过、1 项跳过，0 失败。已清理中断遗留临时数据库。

2026-12-13 · 真实服务验收入口。Compose 配置校验成功，测试脚本拒绝了本机实际跳过的 Failsafe 报告。当前 Docker Linux 管道拒绝访问，未执行三个后端。

2026-12-13 · Dify 注册探测兼容性。本机经 Java HTTP 实测两种注册探测与非法请求。以 Dify 上游网关源码的请求构造和响应校验配合本地 HTTPX 传输，对真实 Java 服务完成探测、查询和校验。没有启动完整 Dify。

2026-12-13 · 发行包独立 RAG 示例。Windows x64 原生发行包脚本通过。实际解压编译 RagConsumer 并发起带鉴权的 HTTP 调用，取回 001.50 bar。Linux x64、ARM64 和 macOS ARM64 仅校验归档与原生库。

2026-12-13 · HTTP 调用预算。限流、重试计数、凭据错误脱敏、模型、真实 PG 发布等 14 项全部通过。

2026-12-13 · 目录回滚与观测。17 项通过，远程服务跳过。注入编码永久失败和回滚二次中断，验证重启恢复原文。

2026-12-13 · 任务链路模型解耦 / Managed embedding providers。原有 worker 回归 26 通过，缺少 OCR、备份环境的两项跳过。双 profile 验证 21 通过，覆盖实际 Xberg、PG、原生 Ollama、本地编码和兼容接口入库检索，以及缓存命中时身份不匹配。

2026-12-13 · 生态接入 / Framework adapters。真实 LangChain4j 1.0.1、Spring AI 1.0.0 JAR 编译运行并核对 ID、正文和分数。Dify 协议走真实回环 HTTP，未运行 Dify 应用。

2026-12-13 · 检索与重排 / Retrieval and reranking。verify 15 项通过，跳过远程服务。单次 JDK 25 合成基准一万条，500 次首位命中 500，P95 3.802 ms。

2026-12-13 · 远程向量后端 / Remote projections。本机 verify 13 通过，RemoteStoreIT 跳过。Compose 配置和 YAML 已检查。Docker Desktop 引擎管道拒绝访问，待三项真实服务验收。

2026-12-13 · 存储与恢复 / Storage and recovery。CatalogTest 和 RagPgIT 通过，独立 PostgreSQL 临时库验证真实 pgvector 更新、重开、删除及物理行数。

2026-12-13 · 分块与导出 / Splitting and export。verify 11 项通过，真实兼容模型断句与 JSONL 回读、不同预算、非 BMP 字符、非法自定义范围均覆盖。

2026-12-13 · 独立模型 / Embedding models。JDK 25 离线 Maven verify，8 项通过。真实 all-minilm:22m 对比两套接口，含分批与错误维度。

2026-12-13 · 36–43 [架构与验收计划](rag-plan.md)。完成源码走查和边界设计，按阶段记录实际验证

2026-12-13 · 19 [Python 和 Go 客户端](p4-release.md#python-和-go-客户端)。运行 `python -m unittest discover -s clients/python -v`、`go -C clients/go test ./...` 和 `python scripts/quickstart/test-demo.py` 均通过。已接入 CI。客户端使用标准库，不依赖外部包。

- Windows x64 发行包执行 `python scripts/quickstart/check-http-sdks.py <解压目录>`，使用 JDK 25、PostgreSQL 17、pgvector 和本机 Ollama all-minilm:22m。Python 验证鉴权、建集合、幂等提交、核对报告、复核和检索。Go 读取同一任务，验证未变更返回空任务 ID、不可重试任务的错误、取消和特殊来源键删除。Python 复查检索结果为空，临时数据库已清理。
- `python scripts/release/package-release.py --platform all` 重建 5 个 ZIP，已验证包内契约、Swagger WebJar、两套 SDK、测试与手册。Windows CLI、SDK、原生库异常测试均通过。Linux x64、ARM64 和 macOS ARM64 通过静态检查。证据见 `.build/evidence/system-maven/http-sdks.log` 和 `http-packages.log`。

2026-12-13 · 19 [OpenAPI 与 Swagger UI](p4-release.md#回环-http-示例)。服务匿名提供固定静态文档和健康检查，9 个接口中 8 个业务接口需要 Bearer。Swagger UI 5.27.1 来自已锁定的可选 WebJar。Windows x64、JDK 25、本地 Maven 3.9.6 双 profile 定向 verify 通过 14 个单测和 8 个集成测试。Chrome 阻止外部请求后加载了全部 9 个操作，通过 Try it out 调用 /health 返回 UP。源文件、Windows ZIP 和服务返回的契约字节一致。证据在 `.build/evidence/system-maven/http-contract-build.log` 和 `http-ui.log`。

2026-12-13 · 18 [订阅索引进度](p4-release.md#订阅索引进度)。`DocumentIndexer.subscribe` 按命名空间读取已提交的快照，同一订阅串行通知，快照不变时跳过。复核期间保持订阅，终态、关闭或异常时结束。不需要迁移数据库。短暂状态可能合并，重试后需重新订阅。

- Windows x64、JDK 25、PostgreSQL 17、pgvector、Ollama all-minilm:22m 和本地 Maven 3.9.6。离线运行 `mvn -o -Poffice,pdf-evidence -pl apps/docindex-app -am -Dtest=ProgressSubscriptionTest,HostJobExecutorTest,IndexPipelineTest -Dit.test=ProgressIT,SdkIT,HttpApiIT -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false verify`，13 个单测和 8 个集成测试通过，无跳过。覆盖独立客户端复核及发布、命名空间、取消、替代、回调异常、快照去重和关闭期间的查询。证据见 `.build/evidence/system-maven/progress-verify.log`。
- Windows x64 解压发行包，用独立 JVM 分别运行 SDK 订阅和 CLI worker。临时库、65 段合成文本、分块上限 128、ALLOW_UNPAGED，订阅间隔 50 毫秒。实测依次收到 16、32、48、64、65 个分块完成，随后收到 PUBLISHED。证据见 `.build/evidence/system-maven/progress-cross.log`。
- `python scripts/release/package-release.py --platform all` 重建五个 ZIP 并核对新接口、源码、示例与手册。Windows x64 的 CLI、SDK 和三项原生加载异常检查通过。Linux x64、Linux ARM64 和 macOS ARM64 通过 `--inspect-only` 静态检查，详见 `.build/evidence/system-maven/progress-packages.log`。

2026-12-13 · 17 [宿主依赖冲突](p4-release.md#排查-jackson-与-poi-冲突)。新增独立 [docindex-bom](../../modules/docindex-bom/pom.xml)、[宿主 POM](../../examples/maven-host/pom.xml) 和 [依赖检查](../../distribution/check-dependencies.py)。升级版本时同步核对 BOM、发行依赖锁和宿主测试。打包会核对版本和 JAR 摘要。

- Windows x64、JDK 25、Maven 3.9.6 离线运行双 profile 的 `install -DskipTests`、宿主 `compile` 和 `dependency:build-classpath`，再运行 `python scripts/check/check-maven-host.py`。Jackson 配置往返、POI 工作簿 A1 证据和四个负向检查通过。移除 Excel 依赖后确认 BOM 不引入 POI。
- 在同一已编译宿主的运行类路径中，每次仅将一个 JAR 替换为 jackson-core 2.13.5、poi 4.1.2 或 commons-io 2.8.0，三组分别复现方法或类缺失。检查脚本均给出对应坐标和文件。恢复 BOM 组合通过。三个旧 JAR 同时置于环境变量 CLASSPATH 时，Windows 发行包的独立 CLI 仍可正确提取样例。原始证据见 `.build/evidence/system-maven/deps-*.log`。
- `python scripts/release/package-release.py --platform all` 重建五个发行包，核对包内 BOM、检查脚本和手册。Windows x64 通过实际 CLI、SDK、原生加载异常测试。Linux x64、ARM64 和 macOS ARM64 通过 `--inspect-only` 静态检查。

2026-12-13 · 16 [复用宿主连接池和线程池](p4-release.md#复用宿主连接池和线程池)。新增 `JDocIndex.worker(config, db, http, executor)`，原三参数入口保持不变。宿主线程池执行索引作业，调度器等待执行结果再确认任务归属。拒绝或排队超过 30 秒交给调度器重试，调度中断只取消本次作业。

- Windows x64、JDK 25、Maven 3.9.6 离线运行 `mvn -o -Poffice,pdf-evidence -pl apps/docindex-app -am -Dtest=HostJobExecutorTest,IndexPipelineTest -Dit.test=SdkIT,HttpApiIT -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false verify`，9 个单元测试和 6 个集成测试通过，无跳过。真实 PostgreSQL 17、pgvector 和本地 Ollama all-minilm:22m 验证单线程池准备、发布、检索、删除，以及关闭后复用宿主资源。验收库已清理。
- `python scripts/release/package-release.py --platform all` 重建五个 ZIP，均核对了 SDK、源码、示例及手册。`python scripts/release/check-platform.py windows-x64` 通过 CLI、SDK 与异常验证。其余三个目标以 `--inspect-only` 核对包和原生文件。证据见 `.build/evidence/system-maven/host-pool-verify.log` 和 `host-pool-packages.log`。

2026-12-13 · 13 [五分钟索引 Demo](demo.md)。Windows x64 使用 JDK 25、PostgreSQL 17、pgvector 0.8.7 和已准备的 Ollama all-minilm:22m。两次从全新解压运行 `python scripts/quickstart/demo.py --local <发行包目录>`，分别用时 14.92 秒和 11.61 秒，均完成临时建库、迁移、提交、复核、发布和检索。清理后临时库均为 0。最近一次证据见 `.build/evidence/system-maven/demo-local.log`。

- `python scripts/quickstart/test-demo.py -v` 4 项和 `python scripts/quickstart/test-offline.py` 7 项通过。覆盖核验失败不批准、建库失败不删库、部署前选择 Compose 命令。
- 本机独立 Compose v2.32.4 通过随机端口配置校验。当前终端无法访问 Docker Desktop 引擎，容器冷启动、内网镜像导入和重建检索仍待 [CI](../../.github/workflows/harness.yml) 和 [Offline kit](../../.github/workflows/offline-kit.yml) 验收。

2026-12-13 · 14、15：[单独运行各阶段](p4-release.md#按需运行一个阶段)。Java 处理器新增 parse，CLI 新增独立 clean、chunk。保留 process 和索引原有的先清洗再分块语义。Windows x64、JDK 25、本地 Maven 3.9.6 离线双 profile 定向 verify 通过 20 项单测及 3 项集成测试。五个 ZIP 已重建，Windows CLI、Consumer 和 Stages 三种调用均通过。另在不可达数据库与模型地址下验证 parse，移开 Xberg JAR 后验证 clean 和 chunk。其余三个平台包通过静态核对。详见 `.build/evidence/system-maven/stages-*.log`。

2026-12-13 · [内网部署](offline-kit.md)。`python scripts/quickstart/prepare-offline.py --platform linux/amd64 --out .build/offline-amd64` 汇集三份镜像、固定模型、配置、清单及安装程序。项目内默认使用独立凭据卷和数据卷。另一目标是 linux/arm64。目标机执行 `python install.py`，禁用构建和拉取。

- Windows 上 `python scripts/quickstart/test-offline.py -v` 7 项通过（镜像与 Docker 调用使用测试替身）。另用本机真实 all-minilm:22m 缓存验证清单和 4 个文件，共 45,961,703 字节。Compose v2.32.4 验证生成配置，见 `.build/evidence/system-maven/offline-compose.json`。
- Docker Desktop 引擎管道仍拒绝当前会话，尚未生成真实镜像归档。下一步核实 [Offline kit](../../.github/workflows/offline-kit.yml) 两个架构的导入、发布与重建检索结果。可在已准备好套件的临时主机运行 `python scripts/quickstart/check-quickstart.py --offline <目录>`，该验收使用独立随机项目。

2026-12-13 · 平台自检。五个 ZIP 均附 [check-host.py](../../distribution/check-host.py)。Windows x64、JDK 25.0.2 通过原生解析、清理检查、CLI、SDK 与三个负向用例。另三包执行 `scripts/release/check-platform.py <平台> --inspect-only`，通过二进制架构与上游字节校验。`python scripts/release/test-platform-host.py` 两项通过。证据在 `.build/evidence/system-maven/host-*.log`。GitHub 连接器仍返回 404，CLI 未登录。下一步查阅 [平台任务](../../.github/workflows/platform-packages.yml) 产出的 host.json，再确认 08、09。

2026-12-13 · [分平台发行](../guide.md#构建独立发行包)。`python scripts/release/package-release.py --platform all` 保留原版并生成 Windows x64、Linux glibc x64 / ARM64 和 macOS ARM64 ZIP。上游依赖按原锁核对，每个精简包只保留一个目标库，来源、实际哈希和校验文件随包交付。Linux 精简包仅在存在专用标记且 glibc 库哈希匹配 Xberg 1.5.4 时使用原双库指纹，避免重新索引。

- Windows x64、JDK 25.0.2、本机 Maven 3.9.6 离线双 profile 定向 verify 通过 5 项 IndexPipelineTest 和 2 项 DocIndexNativeIT，含真实 DOCX / PDF 解析。Enforcer、依赖树和有效 POM 见 `.build/evidence/system-maven/platform-verify.log`、`platform-effective.xml`。
- `python scripts/release/check-platform.py windows-x64` 在解压目录验证 CLI、SDK、三个原生错误分支。其他三个包用 `--inspect-only` 校验每个保留条目，完整版的 Xberg 哈希与原锁一致。见同目录 `platform-package.log` 和各 `platform-<平台>.log`。
- 当前环境无法从 PyPI 下载 Linux ONNX Runtime 文件，本机 Linux ZIP 需按手册补齐。GitHub 连接器读仓库返回 404，CLI 未认证。下一步由推送触发 [Platform packages](../../.github/workflows/platform-packages.yml)，Linux 任务附带哈希固定的 ONNX Runtime。待三个非 Windows 任务完成才能确认实机运行。

2026-12-13 · 容器 HTTP 入口。默认回环，显式开启容器监听仍强制鉴权。Windows 本机 Maven 3.9.6 离线双 profile 定向 verify（HttpBindTest、HttpApiIT）共 3 项通过，覆盖两种绑定下真实 PostgreSQL 和 Ollama 的提交、复核与检索。见 `.build/evidence/system-maven/compose-verify.log`。

2026-12-13 · [Compose 本地启动](compose-quickstart.md)。源码构建、模型初始化、数据库迁移、`docs` 集合与 `serve --worker` 使用独立项目和持久卷。Linux glibc 的 Xberg 1.5.4 原生库依赖 `libonnxruntime.so.1`，ELF 符号版本为 `VERS_1.24.2`。两种镜像及 Linux CI 增加哈希固定的运行库准备步骤。

- Windows x64，Compose 2.32.4 的 `-f compose.quickstart.yaml config` 在默认、18080 和动态端口均通过，旧开发库配置也通过。见 `.build/evidence/system-maven/compose-config.json`。
- 双 profile 的有效 POM、依赖树、Enforcer、发行包及普通 Java consumer 验证通过。见同目录 `compose-effective.xml`、`compose-deps.log` 和 `compose-consumer.log`。执行 `python scripts/release/package-release.py` 后逐项核对 ZIP 清单。ONNX 校验与提取逻辑用本地合成包验证，未实际下载 Linux wheel。
- 在临时 PostgreSQL 库和本机 Ollama 上用发行 JAR 按启动顺序执行两次，迁移数 10 → 0。复用 `scripts/quickstart/check-quickstart.py` 的 HTTP 验收，令牌鉴权、提交、报告哈希核对、人工复核、重启后检索与保留报告均通过。见 `compose-smoke.log`。临时库已清理。
- Docker Desktop Linux 引擎管道返回 Access is denied，未实际构建或启动容器。下一步在 Linux 上执行 `python scripts/quickstart/check-quickstart.py` 或查看 quickstart CI 任务，确认冷启动和容器重建后再更新 Issue 05、20。

| 项目 | 状态 |
| --- | --- |
| 当前阶段 | [P0-C](p0-kickoff.md) 的 Windows 本机真实索引闭环与现有 P0-D 故障重放用例已通过。[P1 格式验收](p1-acceptance.md)覆盖主格式及本地 OCR，含原文证据、覆盖门禁与故障隔离。[P2 清洗、分块与复核](p2-acceptance.md)涵盖清洗审计、特殊块、模型预算、冻结清单与复核策略。[P3 增量与恢复](p3-acceptance.md)覆盖版本生命周期、缓存、恢复、扫描和维护。[P4 评测](p4-report.md)记录 SDK、CLI 与 HTTP 的 Windows 实测，Linux 镜像和容器断网验收仍待执行 |
| 设计依据 | [本地设计蓝图 v1.0](../DocIndex-Java-Standalone-Xberg-Implementation-Plan-v1.0.md) |
| 开发入口 | [项目规则](../../AGENTS.md)、[开发工作流](workflow.md) |
| 已落地 | `docindex-core` 持久化输入快照、监管解析子进程并读写版本化 JSON。父进程校验输入哈希、退出状态、产物大小、JSON 类型与结果归属。`docindex-app` 的 Xberg 子 JVM 入口使用固定 Java 绑定的 Markdown 输出选项 |
| IR v2 | CommonMark 0.28.0 提取标题层级、段落和其他块。每块保留 Markdown UTF-16 区间和原始字符串。PDF 原始页码来自 Xberg 提供的页字节区间和逐页文本，两者与 Markdown 对齐后才填充 `pdfPage` |
| 分块 | 段落按标题合并，长段落优先按句子边界切分。每块带 Markdown 区间、世代内稳定 ID 和实际输入哈希。PDF 页码按每个来源区段保存，覆盖多个段落的分块可以引用多个页码。分块同时限制估算 token 和 Unicode 代码点，代码、列表、引用、公式和表格保留来源 |
| 导出 | `docindex parse FILE --out DIR` 与 `docindex process FILE --out DIR` 启动解析 worker，导出 Markdown、IR、原生结果、资源清单、原始传输结果和质量报告。`process` 额外保存清洗审计并冻结 JSONL 分块和清单。PDF 质量报告记录预期页数、逐页证据和覆盖警告 |
| Ollama 适配 | 通过 `/api/tags` 和 `/api/embed` 探测模型摘要及向量维度。显式关闭截断，校验数量、维度、有限数值与非零范数，请求前后检测模型摘要漂移。Windows 的 Ollama 0.5.7 与 `all-minilm:22m` 通过真实 Java 适配器验收，生成 384 维向量。证据为 `.build/evidence/system-maven/verify-live-ollama.log` |
| 本地数据库 | `compose.yaml` 固定 PostgreSQL 17 / pgvector 0.8.7，Compose 配置已校验。按 [P0 启动方式](p0-kickoff.md#本地-postgresql-与-pgvector) 从宿主机终端运行 `scripts/dev/start-postgres.ps1`。脚本验证实际版本及余弦距离排序，默认地址为 `127.0.0.1:15432`，数据库为 `docindex` |
| 数据库迁移 | Flyway 在真实 PostgreSQL 17.12 / pgvector 0.8.7 应用 V1–V10 并通过重复启动检查。迁移建立业务请求、版本、outbox、向量表及独立 `docindex_queue` schema，队列表结构来自 db-scheduler v16.12.0 |
| Collection 与查询 | `collection create` 探测并保存模型摘要、维度和 profile 哈希。`search` 使用已保存的模型，按 namespace、collection 和 active generation 隔离候选，返回余弦距离和出处。真实 DOCX 和 PDF 复核发布后，6 条预设查询全部在 Top 5 命中正确证据。同一 PPTX 重排前后查询隐藏页校验值，分别返回对应生效版本的第 2 张和第 3 张 |
| 入库请求 | `ingest` 先捕获不可变输入。事务内锁定幂等键及 source，再写 generation、业务 job、请求结果和 outbox。重放返回原结果，相同内容只复用当前有效意图或生效版本。`job get` 读取 namespace 内的业务及投递状态。数据库集成测试使用专用 `DOCINDEX_TEST_JDBC_URL`，覆盖回滚、幂等、重新提交旧内容和已发布版本查询 |
| Outbox 投递 | `worker` 将待投递记录交给 db-scheduler 16.12.0 的 `scheduleIfNotExists`。任务仅携带稳定的 instance ID，同一领取版本绑定一个业务 token。重试耗尽时先保存业务失败，再清理队列 |
| 复核与发布 | worker 从已接受的快照解析，冻结分块和报告，默认保持 `REVIEW_REQUIRED` 直至人工按哈希批准或拒绝，显式策略可对允许的情况自动批准。审查通过后按批提交向量与游标，完整后在同一事务切换 active generation，发布后重入仅收尾 |
| 运行诊断 | `docindex doctor` 检查 JDK、产物目录、PostgreSQL/pgvector 版本、迁移和默认 Ollama 模型。子 JVM 探测 Xberg 格式及启用的 OCR 后端，另用实际文档验证解析 |
| CI 门禁 | GitHub Actions 增加 Windows/Linux 的 JDK 25.0.2 和 Maven Wrapper 验证，Linux 启动固定 PostgreSQL/pgvector 服务执行数据库和调度用例。工作流尚待远程运行 |
| 早期全量验收 | Windows x64 使用本机 Maven 3.9.6 与 Oracle JDK 25.0.2 执行 `mvn -o verify`。8 个模块成功，63 项通过，0 失败、0 错误、0 跳过，包含 4 项真实数据库集成测试。退出码为 0，日志为 `.build/evidence/system-maven/verify-p1-xlsx-table-rows.log` |
| 早期增量验收 | 混合公式表的单元测试、原生 CLI 与真实 PostgreSQL/Ollama 集成测试共 3 项通过，0 跳过。离线定向日志为 `.build/evidence/system-maven/verify-p1-mixed-formula-targeted.log`。只读 SQL 核对 `budget.xlsx` 第 1 版仍为生效的 PUBLISHED，第 2 版为 FAILED / DOCUMENT_QUALITY_FAILED，证据为 `inspect-p1-mixed-formula.log`。该批次全量曾因外部遥测连接中止，后续采用本地回环服务和离线 Maven 复验。 |
| 中断恢复验收 | 真实 PostgreSQL 验证入库回滚与请求幂等、outbox ACK 丢失后重投、向量首批提交后按游标续写、未发布 generation 隔离及发布后重放收尾 |
| 验收样本 | Windows 使用 Xberg 子 JVM 验证 DOCX、数字 PDF 和中文 PNG。Tesseract fast 4.1.0 配置 `chi_sim+eng` 后，CLI 识别 `原生文档解析验证` 并保留 `001.50 bar`。DOCX 和 PDF 的已发布分块各保存 384 维向量，PDF 出处含原始页码 1 |
| P1 最新全量 | Windows x64、Oracle JDK 25.0.2、本机 Maven 3.9.6 离线执行 `mvn -o -Poffice,pdf-evidence verify`，同时启用 Excel 原始坐标与 chi_sim+eng OCR。10 个模块成功，87 项通过，0 失败、0 错误、0 跳过。证据为 `.build/evidence/system-maven/verify-p1-final.log`。日志中可选模块的 Log4j 和调度器的 SLF4J 提示未配置日志提供者。 |
| P1 发布核对 | PostgreSQL 17.12 / pgvector 0.8.7、Ollama all-minilm:22m，独立只读 SQL 核对 22 条测试版本记录。7 个预期失败版本全部为 ABANDONED 且分块数为 0，旧版继续生效。扫描、混合 PDF 和 PNG、JPEG 已发布。队列剩余 0 条。见 `inspect-p1-final.json`。 |
| P2 最新全量 | Windows x64 上 10 个模块构建成功，单元测试 63 项和集成测试 37 项全部通过。 |
| P4 最新全量 | Windows x64，双 profile verify，71 项单元测试、48 项集成测试全部通过，0 跳过。发行包和启动步骤见 [P4 运行手册](p4-release.md) |
| 当前待验收 | Maven Wrapper 3.10.3、目标 Linux 的原生构建与远程 CI |
| 下一条验证 | 在目标 Linux 环境启动 PostgreSQL 17/pgvector 0.8.7 和 Ollama，设置测试数据库与模型变量后，用 JDK 25 运行 `pwsh -NoProfile -File scripts/dev/verify-p0a.ps1`。参见 [P0 验收](p0-kickoff.md#运行索引集成验收) |

## P1 PDF 定位与覆盖

- 解析协议升级至 v2，流水线指纹同步更新。原有 JSONL 缺少 `pdfPage` 时仍可读取，已接受的旧指纹任务仍遵循原有的流水线匹配规则。
- 页边界为 Xberg 的 UTF-8 字节范围，逐页验证内容后转换为 Markdown 的 UTF-16 范围。跨页或未对齐的块保留 Markdown 坐标。原 PDF 页码按 1 起始，页与页之间的缺口保留。页信息未知、缺页、疑似空白和 OCR 失败进入不可批准的覆盖复核。
- 显式配置 OCR 时只使用本地 Tesseract。实测 Xberg 1.5.4 的默认 OCR 流水线遇到疑似空白页会尝试 PaddleOCR，显式单阶段配置后中文 PNG 仍可提取 `原生文档解析验证` 和 `001.50 bar`。
- 合成定位样本 `p1-pdf-pages.pdf` 保留带重音字符的两页，验证页码 1 和 2 以及 UTF-16 切片。SHA-256 为 `e3c1e18decaf1f1472b92ab59f90d922ac6d716733523cac88af1fbd88a1309f`。
- 合成覆盖样本 `p1-pdf-page-without-text.pdf` 的第 2 页只有矢量图形，验证该页进入覆盖异常、禁止批准，后一页仍标为 3。SHA-256 为 `d14528108c57fd61ee9973f9d56f21983ca72967d0fd29d49a7ba9e517ec4061`。
- 后续文档树、空白页、图形页和工作表验收见下文。复杂版式评测与目标 Linux 验收另行跟踪。

## P1 解析诊断

- 解析协议 v3 和本轮流水线指纹关联。子进程结果、`parsed.json` 与 `quality-report.json` 记录 Xberg 警告的来源和消息，以及 OCR 失败页、错误和恢复标记。
- 普通解析提示允许人工复核。实际结构解析回退、明确的截断和工作表跳过、OCR 失败、诊断条数溢出均限制批准。每类诊断保存最多 64 条，保留原始计数并标记缩短的消息。解析器完全无法提取内容时沿用失败路径。
- 固定版 Xberg 实测损坏 JSON 会回退为纯文本。测试给绑定设置较小内容上限，验证了实际截断信号。CLI 测试核对结构解析回退报告和冻结审批限制。短 PDF 的字形检查提示进入报告，页级出处和人工复核仍有效。

## P1 DOCX 页码提示

- 解析协议升至 v4。Xberg 至少返回两个分页单元时才使用其页码提示。页级 Markdown 区间复用 PDF 的 UTF-8 字节和逐页文本校验，区间外的块保留已有 Markdown 出处。
- 冻结分块、IR 和检索出处使用独立的 `docxPageHint` 字段。该字段表示来自显式分页或缓存分页的线索，Word 当前排版和原文覆盖仍未知。
- 合成样本 `p1-word-pagination-hints.docx` 同时包含显式分页与缓存分页，预期得到 1、2、3 三个提示，并保留中文和 `001.50`。SHA-256 为 `0d8271a16a2fdc23229a0be743183eed304bf127760348e5d8e12885ab603491`。
- 对同一样本探查 Xberg 文档树时，原始 DOCX 的横向合并单元格返回了 `colSpan=1`，同一快照的原始合并关系另见下文 Word 原文表格证据。

## P1 PPTX 幻灯片出处

- `parse`、`process` 和入库 worker 对照原始 OOXML 的播放顺序、slide relationship 及 Xberg 的逐页 Markdown。可核实的区段在 IR、冻结分块和检索出处中保留从 1 开始的 `pptxSlide`。每张幻灯片使用自己的标题和分块边界。
- 当前正文索引包含隐藏页，以原始 slide XML 的 `show` 属性确定隐藏状态。独立的演讲者备注来自 Xberg 的 `speakerNotes`，保存在解析结果和 IR。质量报告仅记录是否有备注。
- 固定版 Xberg 按编号部件顺序返回文本。worker 对照 OOXML 播放列表，父进程按已核实的页正文区间重排，重新计算导出与冻结分块的 UTF-16 区间。原始传输结果保留原生 Markdown 与该文本中的区间，便于复查。重复引用、部件缺失或重排时发现未归属正文，则报告 `PPTX_SOURCE_ORDER_UNVERIFIED`，保留 Markdown 供检查并阻止批准。正文为空且来源未确认或区间无法核对时报告 `PPTX_SLIDE_COVERAGE_INCOMPLETE`。有正文范围但没有形成任何索引段落的幻灯片也会拦截发布。
- 三份合成演示分别验证正常三页、空白中间页和调整播放顺序，SHA-256 前 12 位依次为 `42621e24b0e5`、`f47222de9493`、`6a778999e5c4`。正常样本覆盖中文、补充平面字符、前导零和百分号。文件位于 `parsers/docindex-parser-xberg/src/test/resources/fixtures/p1-slides-*.pptx`。真实数据库验收查询三段 384 维向量，逐段出处为 1、2、3。SQL 摘要见 `.build/evidence/system-maven/inspect-p1-pptx.log`。
- 重排样本的部件顺序为 3、1、2（按播放列表读取部件号）。播放第 1 张保留演讲者备注，隐藏页位于播放第 3 张。真实数据库测试将同一份文档从普通版更新为重排版。待批准时命中旧版第 2 张，发布后同一查询命中新版第 3 张。重复目标样本 `p1-slides-ambiguous-target.pptx`（SHA-256 前 12 位 `c0f84b3b72e7`）覆盖阻止批准的路径。
- 子进程协议 v6 允许原始结果的幻灯片编号按原生文本出现顺序排列，并更新流水线指纹。已冻结的分块仍使用原有出处字段。当前重排支持从 1 连续编号且一一对应的标准 slide 部件；纯图形页已验证会阻止批准，非常规部件布局保持复核。

## P1 XLSX 工作表覆盖检查

- 对照原工作簿的 sheet 名称、顺序和内部关系，把 Xberg 的逐表正文与最终 Markdown 从头到尾核对。遇到工作表缺失、顺序或正文不符、部件不明确时，质量报告带 `xlsx-sheet-coverage` 诊断，入库任务以 `DOCUMENT_QUALITY_FAILED` 结束。
- Xberg 1.5.4 会把只有未缓存公式的工作表与真正的空表都标记为空，并从 Markdown 省略。若源 worksheet 的 `sheetData` 为空、其他元素只有已识别的布局信息且没有工作表关系，可通过此项检查。带单元格、绘图、外部关联或未知内容的空结果阻止批准。裸 Markdown 接口也会报告覆盖失败。
- 两份合成样本都包含中文名称、`001.50 bar` 和隐藏工作表中的 `002.70`。空中间表样本 `p1-sheets-empty.xlsx` 的 SHA-256 前 12 位为 `65cad7eccfab`。中间表含未缓存公式 `D8=2+2` 的样本 `p1-sheets-formula-only.xlsx` 为 `2c9721c64f3c`。验收覆盖命令行导出、旧版保留以及缺失公式工作表无法批准。只读 SQL 复查旧版为 `PUBLISHED` 且继续生效，缺失公式的更新为 `FAILED / DOCUMENT_QUALITY_FAILED`。证据见 `.build/evidence/system-maven/inspect-p1-sheet-coverage.log`。
- worker 协议 v7 将已核实的整份工作表清单写入原始结果、IR 和质量报告。每个有归属的分块区段带 `xlsxSheet`，含原始表名、从 1 开始的工作簿序号及 `VISIBLE/HIDDEN/VERY_HIDDEN`。空白中间表保留序号。不同工作表的段落独立分块。旧冻结分块仍可读取。真实检索命中隐藏表“审计”的 `002.70`，出处为第 3 张。只读数据库摘要在 `.build/evidence/system-maven/inspect-p1-xlsx-sources.log`。
- 协议 v8 在单张工作表的原生二维单元格与逐行 Markdown 完全对应时记录每行的 UTF-16 区间。检索区段的 `xlsxTableRows.firstRow/lastRow` 为包含端点的表内行号，表头从 1 开始。Markdown 表格分隔行没有来源行号。多表、转义或行内容不匹配时保留工作表级出处。报告记录已核实的行列数。真实入库样本起点为 Excel D4，检索区段返回表内第 1–2 行；全量 63 项通过。
- 对混合数据表逐个检查源单元格的公式与缓存，单表最多流式检查 64 MiB XML、工作簿累计 128 MiB，超限转覆盖失败。缺失结果或 Excel 错误缓存会阻止批准，报告保留源表名和单元格地址。空字符串需有显式字符串类型和缓存元素，数值 0 和布尔 false 均为有效结果。三份混合工作簿在“预算”的 B2 分别使用 27.5、无数值缓存和 Excel 错误，SHA-256 前 12 位为 `f65017bbbcea`、`034ac91f0a9e`、`44d0516ac40c`。公式使用文件内已有结果，缓存的新鲜度和公式重算仍未验证。
- 可选路径保留原坐标及公式表达式，见下节。

## P1 可选 Excel 原始单元格

- 通过 `-Poffice` 和 `DOCINDEX_XLSX_CELLS=true` 启用，默认构建保持现有依赖。固定使用本机可离线解析的 POI 5.4.1，蓝图目标 6.0.0 的兼容性仍需验证。对齐 POI 使用的 commons-codec 1.18.0、commons-io 2.18.0。协议 v9，启用时将适配器版本、区域与缓存策略写入流水线指纹。
- 受控解析 JVM 从同一快照读取单元格、格式、公式和缓存，独立的原始记录与合并区域进入 IR。源表必须连续、没有合并区域且展示文本逐行相符才映射到检索区段。片段截在单行中间时仅给出表内行号。单元格证据受原有 16 MiB 解析结果上限约束。

- JDK 25、Maven 3.9.6 离线运行 `-Poffice verify` 定向选取 16 项测试，全部通过。真实 CLI 解析、审批、发布和搜索返回“指标 😀” D4:E5、“审计” A1:B2。证据见 `.build/evidence/system-maven/` 下的 `verify-p1-office-reconnect.log`、`inspect-p1-office-cli.json`、`office-effective.xml` 和 `office-dependency-tree.log`。依赖树中 Spring 坐标数为 0。

## P2 长工作表按行分块

- 对已核实的单表，超出分块预算后按连续数据行分组，重复原始列名、单位与 Markdown 分隔行。每块分别引用表头和实际数据区间，标题、表头、换行和数据全部计入 Unicode 代码点预算。超长单行按代码点切开，各片段沿用同一表内行号；表头本身占满预算时回退到原有分块路径。
- 合成样本 `p1-sheets-long-table.xlsx`（SHA-256 前 12 位 `b85e2a2633b7`）含 45 行数据、中文、补充平面字符、单位和前导零。分块验收逐块检查表头与原文切片，从数据第 1 行到第 45 行逐行对账。本批 9 项定向测试通过，0 跳过，见 `verify-p2-xlsx-row-groups.log`。另用本机 `all-minilm:22m`、`truncate=false` 探查三个冻结分块（2043、2043、333 代码点），均收到 HTTP 400：超出模型上下文。见 `inspect-p2-long-table-embeddings.json`。此为默认预算下的观测。
- `DOCINDEX_CHUNK_MAX_CODE_POINTS` 已贯通本地处理、ingest 和 worker，默认 2048 保留已有默认指纹，切换数值会改变 pipeline hash。独立的 CLI 验收运行了 collection create、ingest、worker、job get、review approve 和 search。同一文件调为 240 代码点后新建第 2 代；45 行冻结为 23 块并写入 384 维向量，查询返回全部 23 块且含 ROW-045。按相同设置再次提交得到 UNCHANGED。3 项定向测试与实测证据分别见 `verify-p2-chunk-budget.log` 和 `inspect-p2-chunk-budget-cli.json`。
- 对 Ollama 0.5.7 在 embed 接口返回的明确上下文长度错误，worker 校验当前领取和获批检查点，将本代记为 FAILED / EMBEDDING_INPUT_TOO_LONG，终止该任务。其他响应沿用既有异常路径。实际测试复核 3 代：已发布的第 1 代仍可搜索，缺失公式缓存的第 2 代质量失败，输入超限的第 3 代保持冻结文件逐字节不变，三个调度任务均已收尾。7 项定向测试通过，日志与 SQL 摘要分别为 `verify-p2-model-length-terminal.log`、`inspect-p2-model-length-terminal.log`。
- 后续清洗、特殊块、长度核算与复核验证见下文。P3 增量和可靠性验收见后续批次。

## P1 原生文档结构

- Worker 协议 v10 增加 `structure`，保留 Xberg 节点顺序、父子索引、节点类型和原生页标签。树中的 GridCell 跨行、跨列、表头按实际返回值保存，顶层字符串表与公式独立保留。附件仅统计，发现未纳入索引的附件会限制批准。解析器返回的页标签与已有经核实的区段出处分开存储。
- JDK 25 + Maven 3.9.6 离线定向 verify 通过。新增 HTML 表头跨列、跨行、Markdown LaTeX、TXT 负数与 CSV 引号内换行验收，并复跑 DOCX、数字 PDF、PPTX 和 XLSX。日志 `.build/evidence/system-maven/verify-p1-structure.log`。

## P1 内嵌图片与原生结果

- 协议 v11。标准解析 worker 在隔离目录保存绑定导出的 `native-result.json`、按本地序号命名的图片与 `assets.json`。每张图保留媒体类型、节点引用、大小、SHA-256 和实际返回的原生页标签。图片最多 256 张、累计 64 MiB，原生结果单独限制为 64 MiB。
- 父进程校验资源后原子导出。重新读取时验证文件名、字节数、摘要和数量，资源清单计入冻结哈希，旧格式仍可读取。DOCX 内嵌 PNG 的节点、修改和删除验收通过，日志 `.build/evidence/system-maven/verify-p1-image-link.log`。

## P1 混合 PDF 与 OCR

- 协议 v12。缺页记录 NOT_PROCESSED，只有图片引用的页面进入覆盖异常。可选 `-Ppdf-evidence` 使用 PDFBox 3.0.5 独立核对 PDF 页树与空白页面字典，Xberg 负责正文。未加载验证器、内容流存在、页码缺失、OCR 失败时不会以空白页放行。核验器版本进入流水线指纹。
- 真实中文 PNG/JPEG、纯扫描 PDF、数字与扫描混合 PDF、夹空白页 PDF 和含矢量图形的反例都经过 CLI 验证。数字页命中 003.50 bar，扫描页命中 001.50 bar，空白中间页之后的内容仍归第 3 页。样本由仓库 PNG 合成。针对 page omission 的单测、双可选模块依赖检查通过。证据为 `verify-p1-pdf-evidence.log`、`pdf-evidence-dependencies.log` 和 `p1-effective.xml`。

## P1 Word 原文表格证据

- 解析协议 v13，流水线 pages-word-v11。独立保留同一快照的 Word 表格行列、跨列和纵向合并，保留 Xberg 自身的单元格，不凭文本强行对齐。无法核验的表格进入覆盖复核。
- Windows JDK 25，Maven 3.9.6 离线定向 verify 和 test。真实 DOCX、流水线身份共 5 项通过，纵向合并和孤立续格用例 1 项通过。日志见 .build/evidence/system-maven/verify-p1-word-source.log 和 verify-p1-word-merges.log。

## P1 幻灯片正文覆盖

- 协议 v14、流水线 v12。同一份快照逐张核对原始正文形状树与原生逐页输出，仅两者均为空时记录 emptyBodyConfirmed。范围只包含幻灯片正文，备注单列，不推断母版外观。缺页、图片占位符、纯图形或不识别的形状都不能当作空正文。
- JDK 25，离线定向 verify 通过 11 项，0 跳过。p1-slides-graphic.pptx 在空白对照第 2 张加入矩形，两者都保留 1、3 的正文编号，仅前者阻止批准。见 .build/evidence/system-maven/verify-p1-slide-bodies.log。

## P1 解析身份

- IR v2 写入 scope、parserProfile 和 parserFingerprint，parse 单独导出时没有业务 scope。以输入摘要、固定映射版本、打包的目标平台原生库摘要（Linux 含两种 libc）、可选证据后端及 OCR 摘要生成指纹，独立于分块预算。报告保存 IR 字节摘要，重开时验证。保留 v1 读取路径，旧任务须按原有流水线版本执行。
- Windows 离线定向 verify 通过 8 项，0 跳过。覆盖同输入稳定性、模型和预算变化、IR 篡改、真实数字 PDF、DOCX 图片。见 .build/evidence/system-maven/verify-p1-fingerprint.log。

## P1 运行前诊断

- doctor 在隔离 JVM 通过 Xberg 查询格式和已配置的 OCR 后端。缺少 OCR 配置的 PNG/JPEG 明确返回 OCR_NOT_CONFIGURED，链接错误单独标识。此处仅指 Xberg 自身的 OCR 路径。独立解析器另见第 33 项。Xberg 内置 MinerU 未进入支持矩阵，显式请求时报告 MINERU_NOT_CONFIGURED，不启动外部命令。
- 离线定向 verify 4 项通过，0 跳过。实测本机 Tesseract 后端探测和关闭 OCR 的图片处理，见 .build/evidence/system-maven/verify-p1-doctor.log。

## P1 解析进程与结果边界

- 父进程独立限制同时解析数为 2，页、幻灯片和工作表上限 2000。验证原生 JSON 摘要、结构和 content 与原始传输文本的一致性，再重排幻灯片。测试识别 JVM 自动输出的选项横幅，仍核对诊断及实际截断字节数。
- 离线定向 verify 通过 15 项，0 跳过，包括超时、进程树清理、中断、损坏与超限结果、非零退出、真实 DOCX 图片及 PPTX 重排。见 .build/evidence/system-maven/verify-p1-parent-logs.log。

## P1 正式格式发布与子进程故障

- PostgresWorkerIT 新增两组真实索引验收。TXT、Markdown、HTML、带引号跨行 CSV、PNG、JPEG、扫描 PDF、混合 PDF 按各自输入受理，核验 IR 的 source 与 generation，复核发布后用固定问题在 Top 5 核对来源与原始数值。
- 独立故障用例在测试子 JVM 写入合法结果后强制以 17 退出。调度重试 3 次，仅旧版 001.50 bar 可检索，新版 0 块发布。该用例注入子进程异常退出，不触发真实原生库故障。
- 本机 PostgreSQL 17.12、pgvector 0.8.7、Ollama all-minilm:22m 和本地 OCR 定向 verify，3 项真实集成与 3 项配置测试通过。见 .build/evidence/system-maven/verify-p1-live-matrix.log。

## P1 明确输入失败原因

- 已验证 Xberg 1.5.4 对截断 PDF 和加密 PDF 返回同一异常类型。按明确的加密提示区分 PDF_PASSWORD_REQUIRED 和 DOCUMENT_PARSE_FAILED。未配置 OCR 的图片返回 OCR_NOT_CONFIGURED。只对明确的输入错误终止当前尝试，其他非零退出仍按既有重试策略处理。
- 本机真实 CLI 和 PostgresWorkerIT.indexesRealDocxPdfAndSlidesAfterReview 通过。只读 SQL 确认上述三个失败版本均无分块且旧版有效。加密样本由仓库数字 PDF 生成，SHA-256 前缀 5382871e972d。验证日志 verify-p1-full.log 中 86 项有 1 项独立组合配置错误，下节已修复流水线版本过长，最新全量结果见页首。

## P1 组合配置的流水线身份

- 版本串超过入库合同的 256 字符时改用完整版本串的 SHA-256，未超限时保留既有表示。IR 和质量报告仍保存可读配置。单测核对预算、语言包和适配器变更后的身份。
- 同时启用 POI、PDFBox 与 Tesseract 的真实 CLI 已通过 doctor、受理、复核、发布及 Top 5 检索，混合 PDF 页码为 1 和 2，工作表区段为 D4:E5 和 A1:B2。见 .build/evidence/system-maven/inspect-p1-combined-cli.json、p1-live-doctor.json。
- 另从运行类路径移除两个证据模块及 POI、PDFBox，真实 CLI 再验 4 份输入。未输出 Excel 原始坐标，无法独立核实的 PDF 空页进入覆盖异常，纯图形与已确认空正文的 PPTX 处理符合预期。见 inspect-p1-standard-cli.json。

## P2 清洗与审计

- process 和索引 worker 导出 cleaned.json，按块保留原文、清洗文本、规则版本、动作和 Markdown UTF-16 范围。正文统一 CR/LF，只有英文字母间明确软连字符加换行才接续。重复内容、重复页边缘、导航和 U+FFFD 只标记。页边缘依据至少三页同一位置的相同内容，保留原事实。
- 清洗版本参与流水线身份，清洗文件摘要参与冻结校验。Windows JDK 25 离线定向 verify 共 15 项通过，含跨换行定位、审计篡改和真实数字 PDF。见 .build/evidence/system-maven/p2-clean.log。

## P2 特殊块和表格

- 代码、列表和引用独立分块，代码按行优先并保留语言及原始缩进。公式与相邻正文合并，过大时保留完整公式并阻止批准。普通 Markdown 表格按连续行组切分，表头可重复，tableSlice 保存块内表号和行范围，只有来源经验证的工作表才提供 Excel 坐标。
- JDK 25 离线定向 verify 共 21 项通过，含公式、代码、长表、Markdown 行号和真实 CLI，见 .build/evidence/system-maven/p2-structure.log。

## P2 token 预算与模板

- 分块以 512 估算 token 为起点，集合有更低上限时按上限收紧。标题、重复表头、正文均计入预算，同时保留代码点限制。触及 token 预算的长段在本段内重叠最多 64 个估算 token，且不超过上一片段的一半代码点。模型调用保持 truncate=false。超长冻结输入不静默改写。
- 创建集合通过 Ollama show 读取上下文长度，profile v2 绑定模型、模板、估算器、归一化策略、cosine 和上限，旧 v1 仍按原指纹校验。实际用量只取单条响应里的 prompt_eval_count，多条批次不推断每块实际值。
- 离线定向 verify 共 21 项通过，见 .build/evidence/system-maven/p2-tokens.log。真实 all-minilm:22m 上限 512，SQL 核对 TXT、Markdown、HTML、CSV 单输入估算/实测分别为 11/8、19/19、13/13、51/51。长 Excel 样本仍有估算偏差，真实模型拒绝超限输入时旧版保持生效。

## P2 冻结清单与门禁

- manifest.json 以固定顺序记录输入、scope、解析指纹、各产物摘要和每块的身份、正文、实际向量输入、来源摘要及估算用量。重开校验清单原始字节、ID、模板和质量结论。检查点保存清单文件的 SHA-256。旧 P1 产物仍可核对原协议。
- 硬错误直接报告 FAILED，超长标题、不可拆公式均保留报告并阻止批准。JDK 25 离线定向 verify 共 12 项通过，含清单、正文、传输文件和报告篡改、图片资源、图形页和真实发布。见 .build/evidence/system-maven/p2-freeze.log。

## P2 复核决定与拒绝

- Flyway V5 为原批准记录补齐 namespace、generation 与幂等键。review approve、reject 和 get 绑定版本、报告、人员和决定。相同请求返回同一记录，冲突、跨命名空间、过期和覆盖不完整的请求不能通过。拒绝保留原因，当前代 FAILED / REVIEW_REJECTED，旧版继续生效，无新的 outbox。
- 本机 PostgreSQL 17.12 已从 V4 迁移到 V5。JDK 25 离线定向 verify 8 项通过。真实 CLI 核对两次提交、相同决定重放、查询审计、第一代批准及第二代拒绝，第一代 2 个分块仍可检索，Java 代码缩进保留。见 .build/evidence/system-maven/p2-reviews.log 和 p2-cli-review.json。

## P2 质量策略与发布验收

- 默认 MANUAL 暂停复核。VERIFIED 只自动批准无警告报告，ALLOW_UNPAGED 另允许唯一提示 ORIGINAL_PAGE_COVERAGE_UNKNOWN。策略参与流水线指纹，系统决定和新投递同事务写入。检索出处保留质量结论和限制。
- Windows x64，JDK 25.0.2 与本机 Maven 3.9.6，离线执行 mvn -o -Poffice,pdf-evidence verify，启用中英文 OCR。10 个模块成功，95 项通过，0 失败、0 错误、0 跳过。见 .build/evidence/system-maven/p2-full.log。独立 CLI process 核对 XLSX 得到 PASS，TXT 得到 PASS_WITH_WARNINGS。SQL 核对自动批准的 sample 第一版已发布，图形幻灯片更新被拦截且未写分块。

## P2 分块边界修正

- structured-v5 以估算 token 控制长英文和数字的局部重叠，同时保留半段长度约束。句子正文恰好占满分块时，后面的空格随下段保留。连续缩进若单独耗尽预算，冻结失败报告 WHITESPACE_EXHAUSTS_BUDGET，保留原文并阻止批准。
- 最新源码从空构建目录执行 verify，docindex-core 共 43 项通过，含 10 项分块测试。固定种子 20261212 生成 2,000 段混合中文、ASCII、数字、单位和补充字符的文本，22,582 个分块逐一核对来源切片连续覆盖、预算、重叠上限、代理对和重复运行一致性。见 .build/evidence/system-maven/p2-coverage.log 与 p2-acceptance.log。

## P2 清洗边界与最终验收

- 新增跨三页的页眉、页脚与同文正文对照，以及 HTML 链接与普通 Markdown 的对照。核对标记和保留原文两项行为。
- Windows JDK 25.0.2、本机 Maven 3.9.6 离线执行 mvn -o -f .build/p2-check/pom.xml -Poffice,pdf-evidence verify。空构建目录中的 126 个源码、配置和样本文件与工作树逐字节一致。10 个模块成功。解析 Surefire 和 Failsafe XML 得到 63 项单元测试和 37 项集成测试，均通过，0 跳过。Log4j 与 SLF4J 有未配置日志提供者的提示。日志见 .build/evidence/system-maven/p2-acceptance.log。
- 只读 SQL 核对 26 个检查点。19 个已发布版本中，16 个真实模型版本写入 21 个有来源的 384 维分块，另有 3 个测试版本写入 5 个模拟向量。6 个预期失败、1 个等待复核均为 0 分块。复核决定与投递序号一致，队列 0 条。证据见 .build/evidence/system-maven/p2-sql-acceptance.json。

## P3 来源意图与删除

- V6 迁移统一撤回已失效的构建，新增 job cancel ID 与 source delete KEY --collection NAME --idempotency-key KEY。更新、取消、逻辑删除持有来源锁并关闭待投递记录，删除退役当前版本，DELETE 与 UNCHANGED 支持跨重建重放。
- PostgreSQL 17.12 实测 A→B→A、误取消旧任务、取消后保留旧版、删除后不可见、同键恢复后重放、过期复核。离线定向 verify 8 项通过，见 .build/evidence/system-maven/p3-intents.log。

## P3 持久恢复与投递收敛

- V7 为冻结检查点补齐版本、流水线和阶段。job get 同时报告队列和恢复次数。投递失败指数退避，第 5 次先确认真实队列表，再决定标记失败。job retry 仅允许当前版本执行耗尽、投递耗尽或已投递但队列丢失的情况。每个任务最多 3 次显式恢复，原审批和游标保留。
- PostgreSQL 与 db-scheduler 实测重试耗尽、队列清理、三次恢复预算、等待复核时禁止重投、恢复后原审批重放。定向 verify 9 项通过，见 .build/evidence/system-maven/p3-recovery.log。

## P3 向量缓存

- V8 以集合、完整 profile、DOCUMENT/QUERY、实际向量输入 SHA-256 隔离缓存。单批内合并重复推理，正文缓存与分块及游标同事务。即使命中也验证模型摘要，保留每个来源的独立出处和 cacheHit。
- 定向 verify 6 项通过。真实 Ollama、pgvector 验证跨来源复用、集合和用途隔离、游标续写与发布重放，见 .build/evidence/system-maven/p3-cache.log。

## P3 失效领取与发布竞争

- 解析期间每秒核对原领取版本和业务 token。任务失效时中断解析并由现有监管器终止子进程。每批推理前核对资格，handler 返回前再验证原队列版本。
- 真实 PostgreSQL 注入过期心跳，由第二个 db-scheduler 接管。旧 handler 保存结果、写失败、正常返回都不能覆盖新执行或移除新队列行。另在向量暂存后暂停发布，分别执行删除、取消、替换，再恢复发布，均无错误可见结果。定向 verify 13 项通过，含原生子进程退出及旧版保留。见 .build/evidence/system-maven/p3-ownership.log。

## P3 目录扫描

- V9 记录扫描根、路径规则、批次、每个文件受理结果和删除数。scan DIR --collection NAME 默认不删除。显式 --prune-missing 才在双遍清点一致且所有受理成功后按来源版本清理。跨目录、其他集合和后来手工更新的来源不受影响。
- 定向 verify 9 项通过。实测中途文件超限后原任务仍存在，默认完整扫描不清理，显式清理仅撤销对应根目录的缺失来源，重复扫描无额外删除。见 .build/evidence/system-maven/p3-scan.log。

## P3 版本回收

- V10 将快照和冻结引用统一为 di_artifact 视图。gc 按集合和保留天数预览，显式 --apply 后先登记回收意图，清理文件，再事务移除向量并登记完成。保留历史请求、复核和发布事实。活跃执行使用共享会话锁，维护操作互斥。
- 定向 verify 11 项通过，覆盖在建版本、共享快照、保留期、执行中跳过、回收中断重入与旧请求重放，另复测真实模型缓存。仅在隔离测试集合与临时文件上执行回收。见 .build/evidence/system-maven/p3-gc.log。

## P3 数据库与产物配套备份

- backup 使用 PostgreSQL 只读导出快照，pg_dump 同一快照中的 docindex 与 docindex_queue，并按该快照的引用复制与验证输入和冻结文件。restore 校验 SHA-256，拒绝复用既有数据目录或覆盖既有项目 schema，使用单事务 pg_restore。
- 临时源库与恢复库使用 PostgreSQL 17.12 / pgvector 0.8.7，真实 Xberg、Ollama 验证已发布和待复核两代。删除并回收测试源数据后，篡改归档先被拒绝，恢复完整归档后旧代可查，审批待复核版本后新代生效。定向 verify 5 项通过，见 .build/evidence/system-maven/p3-backup.log。

## P3 发布回滚与审批竞争

- 在独立恢复测试库注入只拒绝发布最后一步的约束，确认原 active、可见结果和向量阶段完整回滚。移除测试约束后沿用原游标发布。并发批准与删除仅允许先批准后撤回，或先删除后拒绝过期批准。
- 定向 verify 6 项通过，见 .build/evidence/system-maven/p3-race.log。

## P3 全量与 CLI 验收

- Windows x64 配置 JDK 25.0.2，使用本机 Maven 3.9.6、已有缓存、回环 PostgreSQL 17.12 / pgvector 0.8.7 与 Ollama，启用 office、pdf-evidence 和中英文 OCR。mvn -o -Poffice,pdf-evidence verify 用时 5 分 53 秒，10 个模块成功，63 项单元测试及 47 项集成测试通过，0 失败、0 错误、0 跳过。可选日志提供者未配置的提示仍在。
- 独立 CLI 验证取消、扫描、删除重放、缓存隔离、显式 GC 和备份恢复。临时源库和目标库均已移除。只读 SQL 核对本轮全量的 55 个任务，随后使用 job cancel 收尾仅用于受理的 6 个测试任务。复查无非终态任务、队列行或版本归属异常。
- 证据为 .build/evidence/system-maven/p3-full.log、p3-cli.json、p3-verified.json 和 p3-after-cleanup.json。Linux、Wrapper、远程 CI 与跨主机部署未在本轮实测。

## P4 Java SDK

- 普通 docindex-app JAR 增加 JDocIndex.processor、open、worker、migrate。Options 和 Config 使用 JDK 与项目类型。受控流在落盘后关闭，DataSource 与 HttpClient 由宿主管理。SDK 构造不触发迁移、建目录或调度。
- 定向 verify 6 项通过，含无服务同步解析、中文目录、删除源文件后真实入库检索、关闭后的宿主资源复用。见 .build/evidence/system-maven/p4-sdk.log。

## P4 HTTP 与 CLI 等待

- JDK HttpServer 默认仅监听 127.0.0.1，令牌鉴权，原始请求体上传，文件 50 MiB、JSON 64 KiB、并发 8、交换限时 60 秒。serve 仅在 --worker 时启动执行器。ingest --wait SECONDS 只等业务状态。
- 定向 verify 5 项通过，含真实 HTTP 建集合、校验、幂等、审批、检索、取消及删除。临时数据库 CLI 实测 1 秒超时后任务仍为 ACCEPTED。见 .build/evidence/system-maven/p4-http.log。

## P4 SDK 示例与独立分发

- JDK 25、现有 Maven 3.9.6 离线缓存执行双 profile package 与 dependency:list，python scripts/release/package-release.py 重验运行依赖锁。41 个普通 JAR 含 32 个第三方依赖，无 Spring 类。包内附迁移、源码、校验值和原始通知。Windows x64 中文和空格路径解压，CLI 与独立 javac 示例均保留 001.50 bar。python scripts/check/check-harness.py 通过。
- Docker Desktop 的 Linux 管道拒绝当前执行环境访问。已提供 Dockerfile、非 root 运行及 Linux CI 的 --network none 测试，等待实际执行。

## P4 Windows 原生库回收

- 本机批量评测发现已加载的 DLL 无法由子 JVM 退出钩子自行删除。解析及 doctor 探测改用父进程创建的独立临时目录，在子进程结束后回收，不跟随符号链接。ParserProcessRunnerTest 7 项和 DocIndexNativeIT 21 项通过。

## P4 数字 PDF 文字层

- 公式样例在全局 OCR 时误读字母。启用 OCR 且输入为 PDF 时先核对文字层，只有每页完整定位、非空且没有提取图片才直接保留文字层。其他 PDF 继续按配置执行 OCR。更新 OCR 指纹，升级前需排空旧任务。
- 原生回归新样例首次因测试资源白名单遗漏无法读取。补齐 POM 后，从单独源码目录执行双 profile verify，IndexPipelineTest 和公式集成测试均通过。真实发布与检索已保留公式及电压。

## P4 原生启动故障

- 绑定版本、缺失资源、外部库不一致、临时目录不可用统一报 NATIVE_LOAD_FAILED。Windows 下 Files.isWritable 对受限目录有误报，改用实际创建结果。scripts/release/check-native.py 验证缺包、错误库和临时路径为文件三种故障，均失败且未生成正文。Linux CI 也加入同组检查。
- 独立空库用发行类路径执行 migrate、doctor、建集合、worker、ingest --wait、复核和 search，扫描样本从 REVIEW_REQUIRED 转为 PUBLISHED，命中原 PDF 第 1 页，解析后专用临时目录无 DLL。

## P4 隔离验收入口

- 发行包增加 compose.offline.yaml、smoke-isolated.py 和中文扫描测试件。三个服务均禁止拉取，数据库 network_mode 为 none，模型和应用共用数据库网络命名空间。脚本为本次验收独立创建随机命名的临时项目并回收该项目的卷。
- Docker Compose v2 的 config --quiet 通过，脚本用模拟响应走通 14 次调用和清理分支。真实 Docker Engine 仍因管道权限受限未验证。

## P4 并行回归隔离

- 业务 namespace 无法隔离调度表的任务领取。之前主目录与副本并行验证时复用同一库，另一次重跑出现游标恢复计数 2。改由 JUnit 根上下文为每个测试 JVM 建立独立库并在关闭时回收，不放宽故障注入和恢复计数断言。
- 启用数据库、OCR、Ollama、Office 与 PDF 核验后，3 项 PostgresWorkerIT 和 1 项 SdkIT 定向验证均通过。

## P4 倾斜扫描件

- Tesseract 启用纠偏，PDF OCR 工作空间由 8 MiB 调到 16 MiB，保留 8 MiB Markdown 上限。倾斜测试原件从 93 ps 恢复为 93 psi，未替换或推测单位。OCR 指纹包含新策略。
- 定向 verify 共 8 项通过，涵盖原页定位、数字公式、中文图片和真实混合 PDF 发布检索。

## P4 PDF 分栏核对

- 协议 v15 传递逐行分栏空格位置，原生内容仍按原顺序保留。PDFBox 只为文字逐字吻合、两个起点稳定且有足够间距的行提供证据，表格、缺行和歧义页保持原样。父进程复核空格与页区间，保持后续页 UTF-16 起止不变。
- 双 profile 定向 verify 共 15 项通过，含真实双栏和公式 PDF、未知页、无效断点及跨页位置。升级前需排空旧队列。

## P4 Linux CI 断网场景

- Linux CI 增加准备及隔离两阶段。准备阶段下载并核对两份语言数据、准备数据库与模型镜像。断网阶段重新起模型服务，再检查模型摘要和检索原页。
- docker-compose config --quiet 通过，Python 模拟执行准备、正常验收及摘要不匹配分支。当前 Windows 环境无法访问 Docker Engine，未将模拟执行计入真实验收。

## P4 固定样例与实测数据

- 采用独立库、真实服务和解压版类路径。20 份必过、4 份挑战、2 份预期异常均符合目标，24 份正常主样例各一个问题在 Top5 命中正确证据。额外 JPEG 变体内容与出处通过，未命中指定文件的 Top5。只依据固定标注评分，混合页仍有个别中文字误读。
- 样例与标准见 benchmarks/evaluation/cases.json。复现方式、矩阵与成本见 [P4 评测](p4-report.md)，逐项得分见 [结果](p4-results.json)。输入哈希与项目链接检查通过。

## P4 Windows 验收和发行状态

- 2026-12-12 使用 JDK 25.0.2、本机 Maven 3.9.6 离线缓存运行 -Poffice,pdf-evidence verify，119 项通过，耗时 7 分 42 秒。日志 .build/evidence/system-maven/p4-release-verify.log。完成后确认隔离测试库残留为零。
- 发行包 JDocIndex-0.1.0-SNAPSHOT.zip，SHA-256 为 e98838e00014a3c93917f6216dab5bf67ca86ec216ded503d0056240eac256d5。清单内 123 个文件校验通过，Windows 中文及空格路径 CLI、独立 javac 消费端、原生库三类故障检测通过。
- 待验证 Linux glibc x64 镜像构建和断网端到端运行。Docker Desktop 返回管道拒绝访问，Linux CI 的运行结果尚未取得。额外 JPEG 变体未进入指定来源 Top5，混合扫描仍需复核单位和文字。

## Windows 测试数据库启动

- `start-postgres.ps1` 兼容 Windows PowerShell 5.1 和 PowerShell 7。继续支持 Compose 插件与独立命令，验证 SQL 经标准输入送到容器内的 `psql`。
- Windows 两个 PowerShell 版本分别用测试替身验证了两条 Compose 路径、密码文件格式和 SQL 参数。宿主机通过 PowerShell 5.1 与 Docker Desktop 4.38.0 启动并校验了真实容器。Codex 沙箱内的 Docker 管道仍拒绝访问，可以通过 TCP 连接测试库并完成集成验收。
- 以只读 SQL 复查两个已发布的 384 维分块、PDF 页码与任务队列，测试队列收尾后为 0 条。证据在 `.build/evidence/system-maven/inspect-live-postgres.log`。

批次推进时更新本页的已完成行为、验证命令及结果、证据位置、未决事项和下一条可执行命令。

### PPTX 页码回归（#28）

Xberg 1.5.4 缺少边界时，按页还原全局图片编号并逐字符校验全文。解析版本 v16。GDPval-CN-Seed-Set 四份演示文稿分别定位 14/15、66/67、21/23、12/13 页。每份均含未识别图片页，质量结论均为 FAILED，不能作为图表语义验收。

2026-12-14 · #10 已通过 Linux amd64 离线包导入、复核和重建检索，8 项脚本测试通过。详见[离线包](offline-kit.md)。

#35 分阶段 SDK 增加分别指定重复页眉和页脚的过滤名单。三个测试页排除 6 个边缘段落，保留 3 个同名正文及位置。任务默认只标记。

第 28 项 · PaddleOCR 真实 CLI 验收 GDPval-CN-Seed-Set 15、67、23、13 页，118 页逐页核对分块范围并进入复核，12 个备注部件均无文字。另用生成的两页 OOXML 验证真实图表缓存、最小 SmartArt 数据关系、隐藏页和备注隔离。两份 PDF 回归通过。未评估图片转写逐字正确率。

第 35 项 · 定向 29 项测试通过。GDPval-CN-Seed-Set 6 份原始 PDF，283 块和 277 处来源在无匹配清单前后相同。临时副本增加 3 页，12 个指定块全部排除，同名正文 3 处仍在 embeddingInput。该结果衡量指定位置过滤，不代表自动识别水印的准确率。

第 27 项 · POI v2 两个公式单测与真实 CLI 集成回归通过。GDPval-CN-Seed-Set 的 XLSX 无原生公式，在最小工作簿临时副本中加入有依赖的两项，缓存 999 和 1009 均判 STALE，缺失缓存另被 Xberg 拦截。重算副本核验 20 和 30，进入 REVIEW_REQUIRED，源文件哈希未变。

第 22 项 · PDFBox columns2 核验横向间距、文字和起始位置，父进程验证切点并保留 UTF-16 页范围。三页生成 PDF（英文三栏、双栏及中文三栏）与原始双栏样例通过。GDPval-CN-Seed-Set 六份 24 页在首次回归中无重排，未作为正样例。单页多个独立分栏区或不齐行仍未解决。

第 34 项 · PdfHighlightsTest 覆盖已知坐标、歧义和同长度快照篡改。真实 6 份 PDF 共 24 页，从带页码的分块逐页选首个连续 4–12 字母或数字片段，9 页有候选，3 页返回矩形，6 页无唯一可定位结果，15 页无候选。未验证扫描图坐标。

第 01 项 · clients/java 独立 Maven 构建，JDK 17 和 21 的真实 java 可执行文件分别调用 JDK 25 临时 H2 服务，完成鉴权、集合、提交、复核、发布、搜索和删除。

第 12 项 · clients/java install 后单独构建 integrations/spring-boot-starter。Spring Boot 3.5.14 默认关闭、显式启用和自定义 Bean 回退通过；JDK 17 LiveSpring 在 JDK 25 H2 临时服务创建集合与检索通过。

第 25 项 · Word 16.0.17029，12 份 GDPval-CN-Seed-Set DOCX 中 2 份含外部模板及不支持的部件被拒绝。其余 10 份 14 页与 PDF 页数一致。9 份每页有分块进入复核；1 份第二页只有两个可提取字符，覆盖不完整，保留 FAILED。

第 45 项 · scripts/benchmark/DocumentIngestBenchmark.java 用 H2 同步写入完成十万份文本及进程重放。详见[基准报告](document-benchmark.md)。

第 45 项跟进 · H2 本地文件任务库默认同步提交，显式配置保持不变。H2DurabilityTest 与 JDK 17、21 真实服务端到端回归通过。

第 29 项 · LibreOffice 7.4.7.2 生成真实二进制 DOC、XLS、PPT，逐个离线转换并进入 CLI，三份结果均含已知数字 7221 且进入复核。PPT 使用可选 PaddleOCR。无历史用户文件兼容性保证。

第 31 项 · 14 项 Java 回归通过，4 张 GitHub 公开图片两轮实际 CLI 处理均进入复核。iPhone 6 两页页码及标题命中。以校正分支处理配套无阴影图的 OCR 输出为参照，去空白、小写化、RapidFuzz ratio 分别从 18.64、85.88 提升至 79.71、91.22。没有人工全文标签，不是准确率。

第 32 项 · PaddleOCR 真实验收两张 ChartQA 与三张 QZhou 流程图。未实现通用图表问答。公开测试素材仅在本地使用。

第 24 项 · 首轮真实 MinerU 识别积分但遗漏化学式。增加同页原文补充后，两页均通过分块与原页验证。另测 Unicode 下标、未知元素、残缺式、非公式及异常符号。

第 23 项 · 三份真实附件共 7 表，均进入复核。首表 22 × 4，70 个物理单元格，R2C1:R13C1 与 R14C1:R21C1 刚好解释 18 个被覆盖的位置。没有跨页误连。另测两页矢量表格与更改表头的负例。

## #48 HTTP 监控

3 项定向测试及 Linux x64 H2 包 + Prometheus 3.5.0、Grafana 12.1.1、Jaeger 1.76.0 Docker 联调通过。仅覆盖 HTTP 边界。

## #22 错行分栏

pdf-tables 通过两页生成 PDF 共 56 行逐行比对、页码定位、正反跨页表格样例及 GDPval 六份原 PDF 回归。真实附件未提供分栏真值。

## #30 容器文本

五类受控样例通过 CLI 分块、审核门禁和 JDK 17 客户端直连 JDK 25 H2 提交、审核、发布、检索、删除。另验四个危险路径或嵌套文件及 OFDRW 原始样本。未验证原生二进制金山 WPS。

## #32 泳道和纵向分组

真实 CLI 回归 ChartQA 4 题及 QZhou 三张中文流程图。由分组关联区分市内外住院费用，由泳道列头核验付款岗位。测试依据给定选项映射答案，生产解析器不读取题目与答案。

## #04 发行包复核

新建 Windows x64 ZIP 通过独立摘要正反例、平台文件检查、JDK 25 CLI、SDK、Provider 和三项原生加载负例。未发布 GitHub Release。

## #11 客户端发布准备

完成 MIT、SCM、维护者元数据与公开 API 文档。publication 配置离线 verify 通过，逐包校验内容后 JDK 17/21 真实客户端回归成功。命名空间、正式版签名与 Central 发布未验证。

## #30 OLE .wps

用 Apache POI、Tika 两个原始文件在断网 LibreOffice 容器内转换，CLI 处理后两个文件均命中原始二进制正文锚点并要求审核。保留金山原生格式验收缺口。

## #30 中文 WPS 实件与本轮回归

两份含 WPS Office、WpsCustomData 的中文 OLE .wps 经隔离转换、原始中文锚点比对和独立 H2 HTTP 提交、审核、检索、删除验证通过。见[实测步骤和样本来源](../../integrations/office/README.md)。

JDK 25 office、pdf-evidence、lucene 全模块 verify 181 项中通过 147，跳过 34，零失败。另以临时 PostgreSQL 17 + pgvector、Qdrant 1.13.4、Ollama 0.5.7 all-minilm:22m 和本地 OCR 补跑相关测试类，60 项通过，零跳过，含重复用例。临时容器和卷已清理。

TaskScaleTest 合成 100000 分块，构建 75.13 秒，30 次 Top 10 与精确检索重叠 297/300。精确查询 p95 136.72 ms，Lucene p95 16.18 ms，8 线程 869.5 QPS、p95 11.64 ms。单机本轮观测，不代表真实语料问答准确率或线上 SLA。

## 96b34e6 工程审计

[六批修复与验证记录](audit/01.md)使用本轮审计编号，与 docs/ISSUES.md 的产品条目分开。
