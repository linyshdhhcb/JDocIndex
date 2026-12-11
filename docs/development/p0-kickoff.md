# P0 开工清单

P0 的目标是用 Xberg 解析实际文档，经 Ollama 向量化和 PostgreSQL 发布后检索回原文。以 [蓝图 §21.2 和 §23](../DocIndex-Java-Standalone-Xberg-Implementation-Plan-v1.0.md) 为验收依据。

| 批次 | 开发工作 | 完成证据 |
| --- | --- | --- |
| P0-A | 固定 Java 25 的发行版和补丁、Maven Wrapper 3.10.3。验证 Xberg 1.5.5 Java 绑定、发布版 native 资源、classpath 参数和临时目录。建立最小构建与无 Spring 门禁 | Windows x64、目标 Linux glibc 容器分别记录 JDK/Maven 平台信息、effective POM、完整依赖树、native 加载和原样本提取结果。证实普通 Java consumer 运行和实际解析路径 |
| P0-B | 准备 DOCX、数字 PDF、中文图片 fixture。跑通子 JVM、最小 IR、标题/段落分块与导出 | 提前标注来源及许可、输入 SHA-256、关键内容和出处精度。记录 DOCX/PDF 的 IR、Markdown、chunks、质量报告。中文图片得到真实 OCR 输出或明确配置失败 |
| P0-C | 接入真实 Ollama embedding、PostgreSQL 17 / pgvector 0.8.7、最小业务表和迁移。完成请求、outbox、db-scheduler、generation、受控检索以及相应 CLI 子命令 | 两份文档从正常入口发布并回源。记录模型 profile 与维度。预先标注的六条问题在 Top 5 各命中正确证据。操作入口涵盖 `parse`、`ingest`、`worker`、`job get`、`search`、`doctor`、`migrate` 的最小行为 |
| P0-D | 验证事务、投递、发布和队列收尾之间的崩溃窗口。将 Maven Wrapper 验证接入 CI | 回滚时请求与 outbox 均不可见。提交后未派发可恢复。调度成功而 ACK 丢失可重放。发布提交后重入只收尾。重复执行已发布版本保持 active 和历史发布事实 |

## 开发环境

先从仓库根目录运行环境检查。例如本机可以明确检查以下已存在的 JDK 安装。

```powershell
pwsh -NoProfile -File scripts/doctor.ps1 -JdkHome 'C:\Program Files\Java\jdk-25'
```

若终端当前使用其他 JDK，在 P0 实测时将所选 JDK 应用于当前 PowerShell 会话，再执行 Maven Wrapper。使用 `java -version`、`javac -version` 和 Wrapper 的 `-version` 记录实际使用的工具链。安装路径和本机已存在的版本只用于定位，最终 P0 发行基线来自实测和固定的制品记录。

对每项验收保留样本、平台、版本、命令、退出码、预期和可定位的实际结果。把诊断工具、格式兼容验证、故障注入与真实索引测试的结果分别写在证据中。
