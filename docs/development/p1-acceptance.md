# P1 解析与出处验收

本页对应[设计蓝图 §21.3](../DocIndex-Java-Standalone-Xberg-Implementation-Plan-v1.0.md)。验收目标是每种正式格式至少一份样本可以完成解析、复核、发布和查询。§22 的 26 份评测集还要求复杂场景标注和质量比较，另行验收。

## 如何查看解析结果

运行 `docindex process FILE --out DIR`，在命令返回的目录查看以下文件。仅需解析时用 `parse`，不会生成分块，也没有业务文档的身份信息。

| 文件 | 核对内容 |
| --- | --- |
| `parsed.json` | IR v2 的输入快照、业务 scope、解析指纹、块、原生树、表格、公式与逐页信息 |
| `document.md` | 核实播放顺序后的正文。块的 `markdownStart` 和 `markdownEnd` 是这份文件的 UTF-16 左闭右开区间 |
| `native-result.json` | Xberg Java 绑定返回的原始主文档，保留原生顺序 |
| `parser-result.json` | 子 JVM 传输结果，协议 v15，PDF 的 columnBreaks 记录逐行分栏位置。PPTX 在此仍按原生部件顺序排列 |
| `assets.json` | 原生结果与图片的相对文件名、大小、SHA-256，图片关联实际返回的节点 |
| `quality-report.json` | 各格式的覆盖证据、警告、OCR 失败、解析指纹与产物摘要 |
| `chunks.jsonl` | 冻结文本、向量输入和逐段来源。经批准后索引端复用这份内容 |

`structure.nodes` 保存 Xberg 原生节点关系。节点上的原生页标签只作观测记录。检索时以各段经核实的 `sourceRanges` 为准。表格网格与独立二维表分别保存，禁止按序号猜测对应关系。无法建立原页、原坐标或原文区间映射时，以能验证的较粗粒度展示。

## 正常样本和边界

仓库中的 Office、PDF、图片均为本项目的合成测试材料，见[固定样本目录](../../parsers/docindex-parser-xberg/src/test/resources/fixtures)。文本样本在测试内按 UTF-8 写入临时目录。

| 输入 | 必过证据 | 出处和限制 |
| --- | --- | --- |
| TXT | `values.txt` 保留 `-003.50` | 原文件和渲染正文区间，不推测源码字节偏移 |
| Markdown | `percent.md` 保留 `12.75%`，公式样本保留 `x^2+y^2` | 标题层级、原生节点和公式 |
| CSV | `readings.csv` 含引号内换行、`0007` 与 `001.50 bar` | 两行字段不能切成两个记录 |
| HTML | `grid.html` 检索 `0008.60 bar`，另测合并表格 | 树内网格保存跨度与表头，独立表保留原值 |
| DOCX | `p0a-sample.docx` 检索中文段落，另测分页、合并与内嵌 PNG | `docxPageHint` 仅表示分页提示。原文件合并关系独立保存在 `wordSource` |
| XLSX | `p1-sheets-empty.xlsx` 保留空表后第 3 张隐藏表的 `002.70` | 默认提供工作表与表内行。启用 POI 后仅校验通过的区段附原始 A1 范围 |
| PPTX | `p1-slides-ordered.pptx` 重排后隐藏页从 2 变为 3 | 按播放列表定位，备注单列。仅判断本张正文是否为空，不推断母版外观 |
| 数字 PDF | `p0b-digital.pdf` 检索 `001.50 bar` | 验证页边界和逐页内容，原页码从 1 起始 |
| 扫描及混合 PDF | `p1-pdf-scan.pdf` 与 `p1-pdf-mixed.pdf` 的扫描页保留 `001.50 bar` | 本地 OCR。混合样本第 1 页保留 `003.50 bar`，扫描页为第 2 页 |
| PNG、JPEG | `p0b-ocr-zh.png` 与 `p1-ocr-zh.jpg` 的 OCR 文本可检索 | 绑定原图，不填文档页码或推测文字框 |

[原生测试](../../apps/docindex-app/src/test/java/dev/docindex/app/DocIndexNativeIT.java)核对结构与出处。[数据库集成测试](../../apps/docindex-app/src/test/java/dev/docindex/app/PostgresWorkerIT.java)核对复核、发布、检索与旧版可见性。

## 失败处理

| 情况 | 处理 |
| --- | --- |
| 加密 PDF | `PDF_PASSWORD_REQUIRED`，需要可读取的副本 |
| 损坏文档触发 Xberg 解析异常 | `DOCUMENT_PARSE_FAILED`，需更换输入 |
| PNG/JPEG 缺少 OCR 配置 | `OCR_NOT_CONFIGURED`，需配置本地语言包 |
| PDF 缺页、纯图形幻灯片、工作表公式缺失缓存或内容被截断 | 报告记录原因，阻止批准。已发布版本继续生效 |
| 子 JVM 异常退出 | 即使已有合法结果文件，也不读取本次结果。未知退出故障按调度策略重试，耗尽后标记失败 |
| 请求 MinerU 增强 | 该版本未启用此可选组件。显式设置 `DOCINDEX_MINERU_ENABLED=true` 返回 `MINERU_NOT_CONFIGURED`。默认保持本地解析与复核 |

## 复跑

在 JDK 25 环境准备[本地服务与测试变量](p0-kickoff.md)，使用专用测试库。真实集成需要 `DOCINDEX_TEST_JDBC_URL`、`DOCINDEX_TEST_JDBC_USER`、`DOCINDEX_TEST_JDBC_PASSWORD`、`DOCINDEX_TEST_OLLAMA_MODEL`，自定义模型地址用 `DOCINDEX_TEST_OLLAMA_URL`。将 `DOCINDEX_OCR_TESSDATA_DIR` 指向已包含 `chi_sim.traineddata` 和 `eng.traineddata` 的目录。缺少测试变量会跳过对应场景，不能据此判为通过。

```powershell
$env:DOCINDEX_OCR_LANGUAGES = 'chi_sim+eng'
$env:DOCINDEX_XLSX_CELLS = 'true'
.\mvnw.cmd '-Poffice,pdf-evidence' verify
```

默认路径使用 Xberg 1.5.4。若不加载可选模块，将 `DOCINDEX_XLSX_CELLS` 设为 `false` 并运行 `.\mvnw.cmd verify`。没有空白页核验模块时，疑似空白页保留为待核实。应用启动时，提交端和执行端应使用相同的平台、解析配置、模块和模型文件。实测环境与日志见[交接记录](handoff.md)。
