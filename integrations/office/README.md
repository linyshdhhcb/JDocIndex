
# Office 版式与来源

## 按 Windows 桌面 Word 的实际分页处理 DOCX

仅供已登录的交互式 Windows 桌面处理可信文档。需要已授权的 Word，以及 Python 3.12 和 `pywin32 defusedxml pypdfium2`。不要将 Office COM 自动化放到无人值守 HTTP 服务。先检查输入来源，外部链接、域、嵌入对象和宏会使此工具拒绝处理。受保护或需要交互的文档请在指定环境自行导出 PDF。

```powershell
python integrations/office/word_pages.py input.docx --out new-output --classpath "lib/*"
```

工具使用独立 Word 实例，只读打开快照，重新分页并核对导出的 PDF 页数。render.json 绑定输入摘要、Word 版本、PDF 摘要、页数和报告摘要。复核后以 rendered.pdf 为索引输入，保存整个输出目录供引用时使用。pdfPage 对应该 PDF 的物理页序，可能与页脚编号不同。字体、模板和默认打印机可影响分页，保留 PDF 才能重现引用。原生 DOCX 解析仍仅报告分页提示。
