# P4 质量、检索与运行成本

2026-12-12，Windows x64，JDK 25.0.2，Xberg 1.5.4，PostgreSQL 17.12 / pgvector 0.8.7，Ollama 0.5.7，all-minilm:22m（384 维）。开启 chi_sim+eng、Office 和 PDF 空白页核验。独立临时数据库连续迁移两次。通过发行包类路径运行回环 HTTP 和真实 worker。原始分数保存在同目录 p4-results.json。这次使用解析协议 v15、PDFBox 版面证据和本地 Tesseract 纠偏。

## 样例和验收方法

26 份主样例和一个编码变体均为本项目构造的合成测试件，沿用项目测试用途，无外部客户文档或独立转授权声明。旧英文扫描和倾斜件由栅格化、模糊和旋转模拟，中文图片同源转码，未覆盖真实手机拍摄环境。输入、哈希、关键值、预期顺序、出处级别、问题在仓库 benchmarks/evaluation/cases.json 中。首次运行前冻结。第二轮更正了重排 PPTX 的标注，源文件 presentation.xml 中关系顺序为 rId9、rId7、rId8，对应部件 3、1、2。公式、双栏、倾斜 PDF 移至原生测试目录，文件名分别改为 p4-formula.pdf、p4-columns.pdf、p4-skew.pdf，字节哈希不变。

| 指标 | 目标 | 实测 |
| --- | --- | --- |
| 必过 | 20 份均能发布，事实、阅读顺序、覆盖、出处、Top5 全部通过 | 20/20，Top1 为 16/20 |
| 挑战 | 单独报告 | 双栏、旧英文扫描、倾斜扫描、重排幻灯片的事实、顺序、覆盖、定位和 Top5 均为 4/4 |
| 正常主样例 | 同一集合核验来源与证据 | 24/24 发布，证据 Recall@5 为 24/24，综合 24/24 |
| 预期异常 | 禁止发布，原因准确 | 2/2，损坏件 DOCUMENT_PARSE_FAILED，加密件 PDF_PASSWORD_REQUIRED |
| JPEG 变体 | 不重复计入主样例 | 数值、顺序、出处及发布通过，指定 JPEG 在同一集合未进入 Top5 |

只为固定合成样例在 MANUAL 下校验输入与报告哈希后自动批准。生产复核仍需人工核对。每个问题在所有样例提交后执行，取前 5 条，来源键、答案、实际 UTF-16 区间中的文本和预期页、幻灯片或 sheet 必须一致。每题一个目标证据。事实比较忽略空白，结构评分检查标注的阅读顺序，未对页面视觉复原度打分。覆盖要求 PDF 逐页、PPTX 逐张和 XLSX 逐表有正文或明确空白，其他格式检查分块和 OCR 错误。部分查询含原文数字，多个文件共用同一关键值，排名受重复内容影响。结果只适用于这组样本。

## 正式支持矩阵

| 输入或环境 | 当前支持范围 | 限制 |
| --- | --- | --- |
| Windows x64 | 普通 Java 消费端、CLI、回环 HTTP、OCR、发布与检索 | 仅验证 JDK 25，本机中文和空格路径通过 |
| Linux glibc x64 | 提供镜像定义、Compose 隔离场景和 CI | 待真实构建与断网运行。其他系统及架构未验收 |
| 数字 PDF | 中文报告、合并表格内容、简单公式、图文混排，证据按原页 | 两列起点稳定、字形与每行完全一致时按栏读取。跨栏标题和不规则版面保持原顺序。未承诺逐单元格还原合并关系或通用公式识别 |
| 扫描、混合 PDF | 清晰中文扫描、混合页、确认空白页 | 6° 合成倾斜样例恢复 psi。混合页数字正确，另有“压力”识别为“讨力”的情况。必须核对原文。可选 [PaddleOCR](../../integrations/parsers/README.md) 在相同混合样例第二页正确识别“额定压力001.50bar”，复测不改变历史得分 |
| DOCX | 标题、列表、表格和插图关联正文 | 默认 Markdown 区间，分页提示不代表打印页 |
| XLSX | 多表、合并表头内容、公式缓存和前导零 | 审计表 A1:B2、指标 D4:E5、预算 A1:B3 对齐。多层表头只到 sheet。缓存可能过期 |
| PPTX | 按演示顺序定位，含隐藏页和空页证据 | 备注单列，未测复杂动画布局 |
| HTML、TXT、MD、CSV | 导航正文、嵌套单元格文字、UTF-8 BOM、跨行字段 | Markdown 区间，嵌套表会展平 |
| PNG、JPEG | 本地 OCR 识别关键值 | 同内容编码变体的独立检索排名无保证 |

## 性能与修复对照

- 本机串行提交并轮询，含持久化、排队、解析子 JVM、测试复核、嵌入、发布及最多约 200 ms 的轮询开销。首个任务 5.858 秒，后续 23 份正常主样例中位数 6.580 秒，P95 9.502 秒。首个任务含首次处理初始化，模型已在建集合时探测。每份文档都新启解析 JVM。不同输入和并行回归负载影响结果，不据此推算生产吞吐。
- 每 200 ms 采样一次服务及其子进程 RSS 合计，峰值 557.25 MiB。未含数据库和 Ollama，跨进程共享内存可能重复计量。工作数据峰值 2.32 MiB。独立 JVM 临时目录和解析尝试目录峰值 141.81 MiB，退出后残留 DLL 为 0。首轮同样的 27 次提交后有 32 个 DLL 共约 4.4 GiB，已通过父进程回收修复。
- 首轮 19/20 必过。全局 OCR 把 V = I x R 读作 V=TxR。相同输入停用 OCR 两次均保留原式。改为完整纯文字页优先后，同一文件在开启 OCR 时也保留公式与 18 V。双栏样例在 Xberg 的 reading order 开关两种设置下仍然交错，增加 PDFBox 行级几何验证后保留原生文档并生成正确顺序。倾斜扫描开启纠偏并将 PDF OCR 工作空间限制调整为 16 MiB 后恢复了 93 psi，正文仍限 8 MiB。未接入 MinerU。
- 使用本地模型、离线 Maven 缓存、回环服务和不可达外部代理。首次批量测试被外部遥测策略中止，关闭工具链遥测后重跑。主机未物理断网。Docker 管道拒绝访问，隔离场景在本机只验证了配置和模拟流程。仓库的 Linux CI 包含真实镜像构建与断网验收步骤，尚未获得运行结果。

## 复现

1. 在独立的本地测试实例执行手册的迁移和模型准备。使用新的工作目录，设置 DOCINDEX_REVIEW_POLICY=MANUAL、DOCINDEX_XLSX_CELLS=true、OCR 目录、随机 HTTP 令牌和模型 all-minilm:22m。为 JVM 的 java.io.tmpdir 指定单独的可写目录，启动 serve --port 8080 --worker。
2. 在项目根目录以相同 DOCINDEX_DATA_DIR 和 DOCINDEX_HTTP_TOKEN 运行，使用 Python 3.11+ 和 psutil 7.0.0。将 PID 替换为服务 Java 进程号，TEMP_DIR 对应其专用临时目录。输出目录必须尚不存在。评测会创建随机命名集合并保存合成样例的发布结果。
3. 执行评分，保留产物目录直到核对完成。不要在生产实例上执行评测。

```text
python scripts/benchmark/evaluate-release.py --pid PID --temp TEMP_DIR --output .build/eval
python scripts/benchmark/score-release.py .build/eval DATA_DIR
```

Ollama 返回的 all-minilm:22m 许可为 Apache-2.0，摘要见 p4-results.json。OCR 使用 tessdata_fast 4.1.0，chi_sim 与 eng 的 SHA-256 分别为 a5fcb6f0db1e1d6d8522f39db4e848f05984669172e584e8d76b6b3141e1f730 和 7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2。模型需单独准备并核对来源及许可。发行包不附模型或数据库。依赖版本和 SHA-256 见 distribution/runtime.lock 及包内 dependencies.tsv。原始 Xberg 第三方通知在 licenses 下。JDocIndex 自有代码采用 MIT 许可证，完整条款见发行包根目录的 LICENSE。
