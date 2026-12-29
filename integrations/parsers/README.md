# 可选本地解析器 / Local parser backends

## PDF 版面恢复

### 双模型离线交叉识别

使用下文相同的 Python 环境，改设 `DOCINDEX_PARSER=pdf-layout-dual`、
`DOCINDEX_PARSER_REVISION=rapidocr-v4-v5-server-2` 和 `DOCINDEX_PARSER_TIMEOUT_SECONDS=600`。
只有双模型模式允许将解析超时配置到 600 秒。普通版面模式无需第二份权重。

由部署方按 [RapidOCR 模型清单](https://github.com/RapidAI/RapidOCR/blob/main/python/rapidocr/default_models.yaml)
预置 [PP-OCRv5 Server 中文识别模型](https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx/PP-OCRv5/rec/ch_PP-OCRv5_rec_server.onnx)。
文件名为 `ch_PP-OCRv5_rec_server.onnx`，与 worker.py 同目录，路径不接受上传方指定。
SHA-256 为 `e09385400eaaaef34ceff54aeb7c4f0f1fe014c27fa8b9905d4709b65746562a`。
启动探针及首次扫描页推理前校验，校验失败中止。部署时保护此目录只读，不将权重或用户文档纳入源码。

初读由 PP-OCRv4 完成。第二模型复读低分区域和部分编号小节标题，利用局部重复词核对形近字。
标题中新增且有重复证据的字可以触发随后至多四行的漏字检查。仅当两种裁切结果一致、补字属于
本节已复核的候选、其余字符逐字不变时才允许补入一个汉字。此机制不引入固定词典或样本替换表。
图例候选限定在前两页正文中重复出现且字形顺序符合的词，弱证据仍标注待核。
合并刻度要求各段可读且等距，补小数点还需上下参照及图像数字一致。页码独立核对数字。
同一模型重复裁切的结果具有相关性。待核数量下降不能用于推断字符准确率，审核时仍需比对原图。

### 单模型配置与公共依赖

JDBC 工作进程可设 `DOCINDEX_PARSER=pdf-layout`。同时设置 `DOCINDEX_PARSER_PYTHON` 和
`DOCINDEX_PARSER_SCRIPT` 为独立解释器和 worker.py 的绝对路径，设置
`DOCINDEX_PARSER_REVISION=rapidocr-v4-5`、`DOCINDEX_PARSER_TIMEOUT_SECONDS=240` 和
`DOCINDEX_REVIEW_POLICY=MANUAL`。更换依赖或模型时更新 revision。非 PDF 仍走默认解析器。

Linux x86_64 使用 CPython 3.12，依赖清单锁定该平台的 wheel 哈希。在本目录运行
`python -m pip install --only-binary=:all: --no-deps --require-hashes -r requirements-pdf-layout.txt`。
清单包含传递依赖，使用 headless OpenCV 提供 cv2。RapidOCR 随包提供模型，运行时无需联网。
执行 `python -m unittest discover -p 'test_*.py'` 验证布局规则。

文字页保留 PDFium 行序。整页位图、空文字层或含替换字符的页转入 OCR。扫描页按基线排序，
依据横线与倾斜竖线恢复 Markdown 表格，保留空列。低置信度数值和部分复读冲突会标为待核。
扫描页先将同一基线的相邻短词合并计算行宽。两侧均有连续行、栏间有空白且没有跨栏正文时，先读完左栏再读右栏。
标题上标需与同页脚注和局部连通区域相符。中文横画结合隐藏层和不同边距的 OCR 判断；
缺少可用文字层时需三次复读一致。疑似章节编号经细化笔画后复读，其余标题文字必须一致。
重复术语只参考本文件前 12 页的正文，同时要求当前图像的字符候选提供支持。原文刻意使用的异体写法仍需复核。
有框表按上下横线端点排除外框。散排表题整行复读必须保留现有文字，表头形近字改写需要
识别模型的次选字符和多种边距的单字识别一致。数字按列内重复值、不同缩放结果或相邻表内观测值核对。
左上角分区表头扩展识别需三次一致，并保留原有标签。复读共用同一模型，不能视作独立来源。
无框表、复杂多栏、合并表头和图中文字仍须人工逐页比对。
页覆盖只说明提取范围，不保证转录准确。

字符级复核调用锁定版本的 RapidOCR 识别器和 CTC 输出。更新依赖前，用带共享标题、双栏正文、
散排表题和封闭表框的扫描 PDF 断网验证，检查段落顺序、列数、空列、字形间距和数字精度。

默认解析仍为 Xberg。[混合 PDF 局部恢复](../../docs/guide.md)可使用本地 Tesseract 和 pdf-evidence，不需要切换到 Python。外部后端由部署方提供独立 Python 3.12 虚拟环境、模型与本目录的 `worker.py`，不通过 HTTP 接收命令或脚本地址。每个环境只安装一种后端。不要在共享系统 Python 里混装三个依赖树。

| DOCINDEX_PARSER | 安装到独立环境 | 输入与边界 |
| --- | --- | --- |
| docling | `python -m pip install docling==2.48.0` | DOCX、Markdown、文本 PDF。PDF 需预置 Docling 布局模型，不开启 OCR。 |
| paddleocr | `python -m pip install paddleocr==2.9.1 paddlepaddle==2.6.2 "numpy<2" pypdfium2` | 中文 CPU OCR，PNG、JPEG 和 PDF。PDF 逐页二倍渲染，每页最多 2500 万像素。 |
| mineru / mineru-text | `python -m pip install "mineru[pipeline]==2.5.4"` | 本地 pipeline 模式 PDF。预先使用 MinerU 模型下载工具准备 pipeline 权重，`MINERU_TOOLS_CONFIG_JSON` 指向含 `models-dir.pipeline` 绝对路径的配置。 |

使用 `mineru-text` 时关闭公式识别，保留布局、表格与 OCR。使用 `mineru` 时还需 YOLO 公式检测和 UniMERNet 权重。某页的 MinerU Markdown 完全为空时，只尝试该页原 PDF 的嵌入文本，以 REVIEW 警告记录恢复页号。没有文本层时保留缺失状态。可通过 `OMP_NUM_THREADS`、`MKL_NUM_THREADS` 限制 CPU 并行，并设置 `MINERU_DEVICE_MODE=cpu`。首次加载大模型可能需要提高 `DOCINDEX_PARSER_TIMEOUT_SECONDS`。

## 运行

以下命令在仓库根目录执行，将解释器、模型路径和已解压的新版发行包路径改成本机位置。使用 PaddleOCR 的官方 ch_PP-OCRv4_det_infer、ch_PP-OCRv4_rec_infer 和 ch_ppocr_mobile_v2.0_cls_infer 模型，分别解压到 `det`、`rec` 和 `cls` 子目录，目录内直接包含 `inference.pdmodel` 与 `inference.pdiparams`。

```powershell
$env:DOCINDEX_PARSER = "paddleocr"
$env:DOCINDEX_PARSER_PYTHON = "D:\paddle\Scripts\python.exe"
$env:DOCINDEX_PARSER_SCRIPT = (Resolve-Path integrations/parsers/worker.py).Path
$env:DOCINDEX_PADDLE_MODELS = "D:\ocr-models"
$env:DOCINDEX_PARSER_REVISION = "ch-v4-cpu-1"
$env:DOCINDEX_REVIEW_POLICY = "MANUAL"
python integrations/parsers/check.py --classpath "D:\JDocIndex\lib\*"
```

验证脚本实际执行 Java CLI、读取分块、检查质量门禁并校验 PDF 原页的 UTF-16 区间。切换后端需同时更换解释器与部署版本。不要同时启用 Xberg 的 Tesseract、Excel 坐标或旧的 `DOCINDEX_MINERU_ENABLED` 开关。

SDK 通过 `PythonParser.load(backend, python, script, revision)` 构建配置并作为 `JDocIndex.Options` 第六个参数传入。默认构造不读取环境。任务提交、调度和处理进程必须使用相同部署版本及脚本内容。依赖或模型变更时更新 revision，重新提交受影响文档。

## 可靠性边界

脚本 SHA-256、后端与部署版本参与处理指纹。父进程默认限制运行时间为两分钟、结果为 16 MiB，并校验快照哈希。空页不作为确认空白，未通过解析的任务不会自动降级到其他后端。解析结果必须人工复核，OCR 空格与标点可能变化。外部进程仍有运行账号的文件访问权限，应使用受限账号及只读模型目录。项目不附带第三方模型，部署方需单独核对许可证。

The optional Python worker uses the same snapshot, timeout, review and publication pipeline as the Java CLI. Configure one trusted environment per backend. Pin dependency and model revisions, provision weights before starting workers, and rerun `check.py` after changes. This is process isolation, not an operating-system sandbox.

## 验收范围

Windows x64、JDK 25、CPU，使用本地模型。逐个设置上表中的解析器与独立 Python 环境，运行 `python integrations/parsers/check.py --classpath "<发行目录>/lib/*"`。完整 MinerU 验收使用 `DOCINDEX_PARSER_TIMEOUT_SECONDS=240`。脚本在该期限之外为 CLI 额外预留 60 秒。

Docling 通过一份 DOCX。PaddleOCR、MinerU 和 mineru-text 各通过一份中文扫描 PDF 和一份混合 PDF。校验文档摘要、人工复核状态及分块，PDF 还要求目标词同时出现在分块和对应页内的原文范围。启用公式模型不代表公式转写正确。

补充测试使用 GDPval-CN-Seed-Set 本地附件。Docling 处理 12 份 DOCX，PaddleOCR 和 mineru-text 各处理 6 份 PDF（24 页），均产生分块并进入复核。此项仅检查处理链路，没有人工标注准确率。

## PPTX

在 paddleocr 环境中追加安装 `python-pptx==1.0.0 defusedxml==0.7.1`。使用同一环境运行 `python integrations/parsers/check_slides.py --classpath "<发行目录>/lib/*" --corpus <本地附件目录>`。更新 worker.py 后重新部署并同步所有工作进程的版本。

以演示顺序定位，隐藏页保留 hidden 标记并参与索引。备注正文仅在 parsed.json 的 speakerNotes 保存。图表保留系列、类别与数据点索引，缓存可能过期。SmartArt 读取文字与明确的 parOf 关系，不推断颜色、布局或因果。没有正文时识别内嵌位图，包括图片占位符。不会按裁剪或遮盖效果重绘图片，可能读取屏幕外内容。共享前检查隐藏页、图片和备注。没有可识别文字的页仍阻止发布。默认 Xberg 行为不变。

## 手机与阴影文档

PaddleOCR 环境中设置 `DOCINDEX_PARSER=paddleocr-photo`，输入 JPEG、PNG 或 BMP。按 EXIF 方向读取，比较原图及光照校正图的识别候选。校正分支估计纸面背景，至少四条长基线支持时才尝试有限的二次曲线校正。按识别置信度加权的字符数择一，保留人工复核，不能保证扭曲严重、手写或文字密集图片的逐字准确率。CPU 双路推理开销更高，验收时使用 240 秒解析上限。

本地测试文件映射如下，图片未随仓库发布。

- [page_dewarp](https://github.com/mzucker/page_dewarp/tree/d3257d7b564bff994187a872d00537bc2fda7d3d/example_input) 的 boston_cooking_a.jpg、boston_cooking_b.jpg 对应 demo0.jpg、demo1.jpg。
- [Water-Filling](https://github.com/seungjun45/Water-Filling/tree/9e1fee10ccc78aa44111ad0b29191629278f5833/Original) 的 rect_1.jpg.bmp、rect_10.jpg.bmp 对应 shadow0.bmp、shadow1.bmp。对应的 GroundTruth 图只用于对照。将 rect_1 的 GroundTruth 保存为 truth0.bmp，脚本验证输入与对照图摘要。第 3.3 节原文使用 retexturing，四图共 8 个关键词必须全部命中。

运行 `python integrations/parsers/check_photos.py <样本目录> --classpath "<classpath>"`。脚本验证非空分块、复核及书页关键词。

## 图表和流程图

选择 `DOCINDEX_PARSER=paddleocr-diagram`，输入不超过 800 万像素的静态图。输出先保留 OCR，再附加启发式结构证据。横条需要左对齐、足够大的色块、同一高度唯一的左侧标签及右侧数值。并行节点需要封闭框、竖线、横向分支和上方唯一连接节点。请人工核对 OCR、漏检、箭头方向和图例。没有足够证据时只输出文字，不推断业务规则。

`python integrations/parsers/check_diagrams.py <样本目录> --classpath "<classpath>"` 使用 Hugging Face 数据集 rows 接口的前几行及对应图片，答案只供测试程序对比，解析进程仅读取图片。样本目录保留以下文件。

- [ChartQA](https://huggingface.co/datasets/HuggingFaceM4/ChartQA) default / test 前四行响应 hfrows.json，第 0、2 行图片 chart0.jpg、chart2.jpg。4 个计数、差值与比较验证通过，计算在测试程序内执行。
- [QZhou-Flowchart-QA-Benchmark](https://huggingface.co/datasets/Kingsoft-LLM/QZhou-Flowchart-QA-Benchmark) default / train 前三行响应 flowrows.json，各行首张图片 flow0.png 至 flow2.png。首张并行数命中 4，另外两张仅验证 OCR 与保守降级。

## LaTeX 验收

选择完整 `mineru` 模式，准备公式权重和 pypdfium2。使用带 Matplotlib 的 Python 执行 `python integrations/parsers/check_formula.py "<classpath>"`。生成两页 PDF 并检查真实 CLI 的公式符号和所属页。

数学公式由模型转写。若 PDF 文字层存在含数字、元素符号和显式反应箭头的简单化学方程式，则附加规范化 LaTeX 并记录 REVIEW 提示。此补充位于原页末尾，可能与模型转写重复，不预测反应、不校验配平。离子电荷、结构式、复杂括号和纯图片化学式不在规则覆盖内。

## 表格 PDF

独立环境安装 `pymupdf==2.0 pypdfium2`，选择 `DOCINDEX_PARSER=pdf-tables`。该选项需要文本层，仅用于已评估第三方依赖许可的部署，不随 Java 产品分发。运行 `python integrations/parsers/check_tables.py "<classpath>" <本地附件目录>`。

每页原文后附网格证据，可能重复原始文字。P1T1 表示第 1 页第 1 张表。R2C1:R13C1 表示单元格从第 2 行第 1 列跨到第 13 行第 1 列。仅当网格完整、不重叠时附加证据。前页末表靠近页底、后页首表靠近页顶，且列边界在 2 点误差内、表头完整相同时才标记续表。续表引用首表 ID，行号按物理页重新计数。保留各页原始表头和实际 pdfPage。无表头续页、扫描表格、无法还原的网格不自动连接。结果须复核。

pdf-tables 也处理未检出表格的水平文本页。按居中独立标题或宽标题分段，要求各栏有至少两条正文、明确间隔及垂直重叠。旋转、密集表格、复杂缩进或非居中标题可能维持原顺序或错序，必须人工确认。运行 python integrations/parsers/check_columns.py "$CLASSPATH"。

## 文本容器

沿用通用 worker 配置，选择 DOCINDEX_PARSER=bundle，Python 3.11+ 安装 defusedxml==0.7.1。仅在本地读取，结果须审核。支持 EPUB 的单 OPF、无 DTD 的 XHTML 按 spine 顺序，单文档 OFD 按页提取 TextCode，EML 仅取纯文本正文，ZIP 仅接受 UTF-8 TXT、MD、CSV，.wps 仅处理包含 word/document.xml 的 OOXML 普通段落。文件路径与章、页序号写入标题。忽略附件、模板、图片和脚本，不验证签章。禁止加密包、重复路径、嵌套压缩文件作为 ZIP 文本、危险路径。输入和解压总量各限 16 MiB，单项 4 MiB，最多 512 项。

运行 python integrations/parsers/check_bundle.py "$CLASSPATH" [helloworld.ofd]，可选 [OFDRW 样本](https://github.com/ofdrw/ofdrw/blob/master/ofdrw-reader/src/test/resources/helloworld.ofd)。配置上述环境后以 JDI_BUNDLE_CHECK=1 运行 clients/java/check.py 以验证五类受控样例的 HTTP 生命周期。

大图流程图模式使用最长边 3000 的检测输入。Vertical group 用同宽对齐框和间隙笔迹关联纵向内容，Column header 采用上方最窄包含列头推断泳道。两者仅表示版面关联，不证明箭头方向或业务职责，须人工复核。

### 格式验收与局部恢复

| 状态 | 示例 | 验收边界 |
|---|---|---|
| 支持 | TXT、Markdown | 原文与分块定位 |
| 部分支持 | PDF、DOCX、XLSX、PPTX | 复杂版面、页提示、单元格与幻灯片逐项复核 |
| 扩展 | OFD、扫描件 | 显式配置 bundle 或 OCR |
| 未知 | 无可识别格式 | 先识别，不能承诺保真 |
| 不支持 | 加密且未解锁的 PDF | 拒绝处理 |

运行 python integrations/parsers/evidence.py 导出目录，检查 schema 1/2、块顺序、UTF-16 范围、页号与 embedding 摘要。recover_pdf 只处理空页，依次尝试原生文本层和调用方提供的识别器，返回路由原因。仅用于同一输入摘要下的离线复核，不会覆盖已发布任务。measure 是字符多重集召回、单元格字符串命中、顺序锚点和缺页数，不能代替层级语义标注。

通过 openpyxl 交叉核对合并范围与单位时，设置 DOCINDEX_XLSX_CELLS=true。运行 `python integrations/parsers/check_workbook.py "发行目录/lib/*" 本地语料目录`，按大小选取前三份含合并区域与单位标签的工作簿。每次使用临时目录，仅输出计数。

### 原任务局部恢复

在同一部署的提交端、Worker 和复核端设置 DOCINDEX_PARSER=pdf-recover，使用 MANUAL 策略。沿用本页的 Python 可执行文件、worker.py、固定部署版本和 DOCINDEX_PADDLE_MODELS 设置。环境同时需要 PyMuPDF 2.0、PaddleOCR 2.9.1 和 pypdfium2。无需启用 Xberg OCR。脚本或模型版本切换时更新部署版本，旧在途任务仍需原版本处理。

此模式限 PDF。先提取各页文本和表格证据，只光栅化空文本页，在原页号回填 OCR 结果并重新计算 UTF-16 范围。非空页不重写，不推断部分缺字。恢复成功仍要复核。未恢复保留失败证据，禁止发布。进程失败时仍由任务重试，不跨进程持久化中间页。

使用上述 Python 运行 `integrations/parsers/check_recovery.py "运行时类路径" [语料目录]`，类路径需包含完整发行包依赖、PostgreSQL 驱动和 H2 2.4.240。默认使用临时 H2。另可在独立临时 PostgreSQL 库设置 JDI_PDF_POSTGRES=true 和 DOCINDEX_TEST_JDBC_URL、DOCINDEX_TEST_JDBC_USER、DOCINDEX_TEST_JDBC_PASSWORD。此验收将执行迁移并写入样例，禁止连接业务数据库。另用 `--blank` 替换目录验证失败路径。只有内置合成样例会自动复核，语料目录仅执行 process。

### 跨页表格回归

在 pdf-tables 环境下运行 `python check_tables.py <classpath> <GDPval目录> <WARN报告.pdf>`。最后一项使用 [pdfplumber 固定版本的 WARN 报告](https://github.com/jsvine/pdfplumber/blob/af4c1b149d736e876197c345a6b0378d17b3d189/tests/pdfs/WARN-Report-for-7-1-2015-to-03-25-2016.pdf)，仅本地下载。脚本校验文件摘要、首尾行第六列的人工核对值和出处页。第 16 页不能沿用前表表头。跨页对应属于启发式证据，保留人工复核。
