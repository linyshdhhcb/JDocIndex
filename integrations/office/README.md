
# Office 版式与来源

## 按 Windows 桌面 Word 的实际分页处理 DOCX

仅供已登录的交互式 Windows 桌面处理可信文档。需要已授权的 Word，以及 Python 3.12 和 `pywin32 defusedxml pypdfium2`。不要将 Office COM 自动化放到无人值守 HTTP 服务。先检查输入来源，外部链接、域、嵌入对象和宏会使此工具拒绝处理。受保护或需要交互的文档请在指定环境自行导出 PDF。

```powershell
python integrations/office/word_pages.py input.docx --out new-output --classpath "lib/*"
```

工具使用独立 Word 实例，只读打开快照，重新分页并核对导出的 PDF 页数。render.json 绑定输入摘要、Word 版本、PDF 摘要、页数和报告摘要。复核后以 rendered.pdf 为索引输入，保存整个输出目录供引用时使用。pdfPage 对应该 PDF 的物理页序，可能与页脚编号不同。字体、模板和默认打印机可影响分页，保留 PDF 才能重现引用。原生 DOCX 解析仍仅报告分页提示。

## 旧版 Office

先在联网准备机构建隔离转换镜像。运行时需要 Linux Docker 引擎及可挂载临时目录。输入必须是 OLE 格式，扩展名为 .doc、.xls、.ppt 或 .wps，最大 50 MiB。

```bash
docker build -t jdocindex-office:local integrations/office
python integrations/office/legacy.py input.doc --out new-output --classpath "lib/*"
```

运行时镜像不拉取，容器没有网络，使用只读文件系统、只读快照、临时用户配置与 120 秒超时。仅允许可信转换镜像。使用 Xberg 处理转换后的 DOCX、XLSX。PPT 请按[解析器说明](../parsers/README.md)选 paddleocr，测试中的单行 PPT 转为 PPTX 后 Xberg 没有生成正文块。目录中的 conversion.json 记录两份文件的 SHA-256、镜像 ID 和报告结论。保留原件，复核版式、公式、宏和图形。转换结果的页码及单元格属于派生文件，无法证明与旧版显示一致。

设置 PaddleOCR 环境后可运行 `python integrations/office/check_legacy.py "<classpath>" jdocindex-office:local`。测试另需 python-docx、openpyxl、python-pptx。

对 .wps 只允许单向转换到 DOCX，要求输入为 OLE。对于 OOXML ZIP 请选 [bundle](../parsers/README.md)。.wps 后缀也用于 Microsoft Works，不代表已验证所有金山专有变体。可用 [Apache POI 的 ShortLastBlock.wps](https://github.com/apache/poi/blob/trunk/test-data/poifs/ShortLastBlock.wps) 和 [Apache Tika 的 Works 2000 样本](https://github.com/apache/tika/blob/main/tika-parsers/tika-parsers-standard/tika-parsers-standard-integration-tests/src/test/resources/test-documents/testWORKS2000.wps) 执行：

```sh
python integrations/office/check_wps.py "lib/*" jdocindex-office:local ShortLastBlock.wps testWORKS2000.wps
```

该检查只针对英文样本，要求至少一处连续 24 字符原文在原始文件和有来源的分块中一致。
