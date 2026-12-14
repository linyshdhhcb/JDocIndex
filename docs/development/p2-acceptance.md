# P2 清洗、分块与复核验收

以下命令沿用 [README](../../README.md) 的 `docindex` 写法，入口为 `dev.docindex.cli.DocIndexMain`。升级已有测试库先执行 `docindex migrate`。V5 为已有批准记录补齐命名空间、版本和请求键。提交端和 worker 需使用相同的处理配置。升级前应先处理完旧流水线待办，避免新旧处理指纹不一致。

## 检查本地产物

运行 `docindex process FILE --out DIR`，在输出的子目录中对照以下文件。此命令只生成预览，不会向量化或发布。预览每次使用独立来源 ID。

| 产物 | 核对内容 |
| --- | --- |
| `document.md`、`parsed.json` | 对照原文与块序号。Markdown 区间使用 UTF-16，含起点、不含终点。格式定位精度见 [P1 验收](p1-acceptance.md) |
| `cleaned.json` | 逐块保留原文和清洗后文本。正文统一换行，字母间的软连字符断行有证据时才合并。重复正文、跨页重复页边内容、疑似导航和替换字符保留并标记 |
| `chunks.jsonl` | 核对标题、展示文本、向量输入和来源。代码保留语言与缩进，公式尽量与解释同组。长表按行组重复可容纳的表头，`tableSlice` 使用表内行号，只有经原表验证的范围带 Excel 地址 |
| `quality-report.json` | 查看 `conclusion`、`warnings`、策略和 `chunks.budget`。核对数字、单位、页数和 OCR 异常，确认是否允许继续 |
| `manifest.json` | 固定输入摘要、解析指纹、来源版本、产物摘要和分块顺序。块 ID 绑定命名空间、集合、来源、版本与序号。批准后重新校验，重试沿用冻结输入 |

## 复核和发布

默认 `DOCINDEX_REVIEW_POLICY=MANUAL`。入库后通过 `docindex job get ID` 查看状态。处于 `REVIEW_REQUIRED` 时，查看任务的 `artifactRef` 所指目录，核对质量报告和原文。等待期间不提交该版本的向量，已有生效版本可继续检索。

用任务的 `qualityReportSha256` 替换 `HASH`，按核对结果选一条命令。批准会产生一次新投递。拒绝必须提供原因，任务为 `FAILED / REVIEW_REJECTED`，不会再投递。

```powershell
docindex review approve ID --report-hash HASH --actor reviewer --idempotency-key req-001
docindex review reject ID --report-hash HASH --actor reviewer --reason "表格与原件不符" --idempotency-key req-002
```

`docindex review get ID` 查看已记录的决定。相同请求重放返回原结果，冲突的决定、错配的报告或其他命名空间不能改写记录。省略请求键时按任务生成，省略操作人时使用本机用户名。操作人是审计标签，不提供身份认证。

| 策略 | 无警告 | 仅有 `ORIGINAL_PAGE_COVERAGE_UNKNOWN` | 其他可复核提示 |
| --- | --- | --- | --- |
| `MANUAL` | 等待人工 | 等待人工 | 等待人工 |
| `VERIFIED` | PASS | 等待人工 | 等待人工 |
| `ALLOW_UNPAGED` | PASS | PASS_WITH_WARNINGS | 等待人工 |

自动通过会记录 `system:quality-gate` 和策略名。检索出处保存质量结论与限制。缺页、OCR 失败、明确截断、无法拆分的超限内容等硬错误在所有策略下均阻止发布。

## 长度和模型

- 目标为 512 个估算 token，已知模型上限更小时按较低值。默认另有 2048 个 Unicode 代码点的限制。标题、重复表头计入实际输入。文档模板为 `heading-text-v1`，查询模板为 `identity-v1`。
- 长段落触及 token 预算时，在本段内最多重叠 64 个估算 token，且不超过前一片段一半的代码点。超长连续缩进若只能单独产生空白块，报告 `WHITESPACE_EXHAUSTS_BUDGET`，保留原文供核对。
- `unicode-runs-v1` 估算器按连续 ASCII 字母每 4 个、数字每 3 个计一组，其他非空白字符逐个计算。只在单条模型响应提供 `prompt_eval_count` 时记录分块实测值，不把批次总量分摊到各块。
- Ollama 使用 `truncate=false`。模型仍可能拒绝低估的输入，任务返回 `EMBEDDING_INPUT_TOO_LONG` 时调小 `DOCINDEX_CHUNK_MAX_CODE_POINTS`，用新请求键重新提交。旧生效版本保持可查。

## Windows 本机验收结果

- 使用 JDK 25.0.2、已有 Maven 3.9.6 和本地依赖缓存，从空构建目录执行 `mvn -o -Poffice,pdf-evidence verify`，启用 Excel 坐标核对和 `chi_sim+eng` OCR。10 个模块成功，63 项单元测试、37 项集成测试通过，无失败、错误或跳过。
- PostgreSQL 17.12、pgvector 0.8.7 和 Ollama 0.5.7（`all-minilm:22m`）实测。独立检查 26 个已保存检查点，19 个版本已发布，其中 16 个真实模型版本的 21 个分块均有来源和估算 token。其余 3 个版本的 5 条向量由复核和恢复测试构造。6 个预期失败和 1 个等待复核的版本均未写入分块，队列剩余 0 条。
- 真实 CLI 对同一来源先批准第一版，再拒绝第二版。重放决定后仍能检索第一版。缺失图形内容、输入超限和拒绝复核均未替换原有生效版本。清洗用例另核对页眉页脚、相同正文和 HTML 导航的处理边界。
- 本轮未验证 Linux、Maven Wrapper 3.10.3 或远程 CI。本机证据位置见 [交接记录](handoff.md)。

## 按原文排除重复页眉和页脚

在 Java 分阶段处理时，分别传入已确认的页眉和页脚原文集合。默认 clean(document) 只标记。

```java
var cleaned = new DocumentCleaner().clean(document,
        java.util.Set.of("Internal manual"), java.util.Set.of("Company confidential"));
var chunks = new HeadingChunker(800).chunk(document, scope, cleaned);
```

仅匹配有页码、至少三个块的 PDF 页面。同一侧至少三页出现、长度不超过 160 个 UTF-16 单元的段落才可排除。EXCLUDE 记录保留原文、块号与位置。请在模板变化后重新检查名单，正文若恰好处在页边且与名单一致也可能被排除。此选项只用于分阶段 SDK，任务默认策略不变。

## PDF 逐块排除

先执行 process，人工查看 parsed.json 的 blocks，按 ordinal 选择整个标题、段落或列表。清单针对解析出的文字，不能去掉图像水印，也不拆分混合正文的段落。PowerShell 示例中的位置应替换为复核结果。

```powershell
$env:DOCINDEX_PDF_EXCLUSIONS = python scripts/check/pdf-exclusions.py ./parsed.json HEADER:0 WATERMARK:4 FOOTER:8 TOC:12
```

提交端与 worker 使用相同配置重启后发起新任务，CLI 也可以直接重新 process。标识绑定输入摘要、页码、块编号、UTF-16 区间与原文，改变文件后旧标识不再匹配。清单影响任务版本。标题被排除时同步移除继承的标题路径。原始内容仍在产物中，不能用作脱敏。cleaned.json 中 EXCLUDE 记录和质量报告 REVIEW_PDF_EXCLUSIONS 用于检查实际命中，需要人工批准。整篇没有可索引内容仍失败。

使用装有 PyMuPDF 的 Python 运行 `python scripts/check/check-pdf-exclusions.py "<classpath>" "<本地语料目录>"`。该测试比较无匹配清单前后的块与出处，并在临时副本添加已知目标。

## Excel 公式核验

安装含 Office 模块的发行包并设置 `DOCINDEX_XLSX_CELLS=true`。Xberg 首先检查缺失和错误缓存，可能在构造工作表证据前停止。进入 POI 后，parsed.json 中的 cachedValue 保留文件值，calculatedValue 为独立计算值，calculationStatus 标记 VERIFIED、STALE、MISSING、ERROR 或 UNSUPPORTED。未通过时 XLSX_FORMULA_UNVERIFIED 阻止发布。未启用 Office 时没有独立重算保护。

在受限环境运行 `java -Xmx512m -cp "lib/*" dev.docindex.parser.office.FormulaAudit input.xlsx derived.xlsx`，成功后单独处理新文件并核对结果。输入上限 50 MiB，输出必须不存在。此操作会重新序列化工作簿，保留原件作为权威来源。仅支持同表数值四则运算、引用、SUM、MIN、MAX、AVERAGE、ROUND、ABS、COUNT 等受限表达式，数值比较允许 2 ULP。最多一万条公式，每条至多 512 字符。遇到外部链接、宏、数组、易变函数或不支持的表达式，整本停止计算，避免间接引用未验证结果。

## PDF 原文高亮

使用 pdf-evidence 模块，传入解析时的 InputSnapshot、同一产物的完整 Markdown、命中块中的一个 SourceRange 以及该区间内的原文片段。

```java
var boxes = dev.docindex.pdf.PdfHighlights.locate(snapshot, markdown, sourceRange, phrase);
```

调用时读取最多 50 MiB，核验快照 SHA-256 后再解析指定页。建议在受限工作进程内运行。Box 的 page 从 1 开始，left、top 从 CropBox 左上角向右、向下计算。用 pageWidth、pageHeight 分别换算到显示宽高。多个矩形逐个绘制。坐标基于文字基线和字体高度估计，不代表逐像素轮廓。仅支持未旋转的横排文字层。片段必须在指定区间内，忽略空白后在 PDF 页内唯一。空结果时仅导航到原页，可改选更长的文字。此接口按需计算，不将坐标存入向量库。
