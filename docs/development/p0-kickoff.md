# P0 开工清单

P0 的目标是用 Xberg 解析实际文档，经 Ollama 向量化和 PostgreSQL 发布后检索回原文。以 [蓝图 §21.2 和 §23](../DocIndex-Java-Standalone-Xberg-Implementation-Plan-v1.0.md) 为验收依据。

| 批次 | 开发工作 | 完成证据 |
| --- | --- | --- |
| P0-A | 固定 Java 25 的发行版和补丁、Maven Wrapper 3.10.3。验证 Xberg 1.5.4 Java 绑定、发布版 native 资源、classpath 参数和临时目录。建立最小构建与无 Spring 门禁 | Windows x64、目标 Linux glibc 容器分别记录 JDK/Maven 平台信息、effective POM、完整依赖树、native 加载和原样本提取结果。证实普通 Java consumer 运行和实际解析路径 |
| P0-B | 准备 DOCX、数字 PDF、中文图片 fixture。跑通子 JVM、最小 IR、标题/段落分块与导出 | 提前标注来源及许可、输入 SHA-256、关键内容和出处精度。记录 DOCX/PDF 的 IR、Markdown、chunks、质量报告。中文图片得到真实 OCR 输出或明确配置失败 |
| P0-C | 接入真实 Ollama embedding、PostgreSQL 17 / pgvector 0.8.7、最小业务表和迁移。完成请求、outbox、db-scheduler、generation、受控检索以及相应 CLI 子命令 | 两份文档从正常入口发布并回源。记录模型 profile 与维度。预先标注的六条问题在 Top 5 各命中正确证据。操作入口涵盖 `parse`、`ingest`、`worker`、`job get`、`search`、`doctor`、`migrate` 的最小行为 |
| P0-D | 验证事务、投递、发布和队列收尾之间的崩溃窗口。将 Maven Wrapper 验证接入 CI | 回滚时请求与 outbox 均不可见。提交后未派发可恢复。调度成功而 ACK 丢失可重放。发布提交后重入只收尾。重复执行已发布版本保持 active 和历史发布事实 |

## 本地 PostgreSQL 与 pgvector

启动 Docker Desktop 的 Linux 引擎后，在仓库根目录运行以下命令。

```powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\scripts\dev\start-postgres.ps1
```

脚本兼容 Windows PowerShell 5.1 和 PowerShell 7。在 PowerShell 7 中也可以运行 `pwsh -NoProfile -File scripts/dev/start-postgres.ps1`。脚本启动固定镜像 `pgvector/pgvector:0.8.7-pg17-bookworm`，随后用 SQL 验证 PostgreSQL 17、pgvector 0.8.7 及余弦距离排序。Windows 上可使用 `docker compose` 或 Docker Desktop 随附的 `docker-compose`。

| 连接项 | 默认值 |
| --- | --- |
| JDBC | `jdbc:postgresql://127.0.0.1:15432/docindex` |
| 数据库与用户 | `docindex` |
| 密码 | 启动脚本生成并保存在 `.local/postgres-password` |
| 数据 | Compose 命名卷 `postgres-data` |

宿主机端口可通过 `-Port` 指定。首次初始化通过 `docker/postgres/01-vector.sql` 为 `docindex` 启用扩展。停止容器可运行 `docker compose stop postgres`，也可用 `docker-compose stop postgres`。

## 开发环境

先从仓库根目录运行环境检查。例如本机可以明确检查以下已存在的 JDK 安装。

```powershell
pwsh -NoProfile -File scripts/dev/doctor.ps1 -JdkHome 'C:\Program Files\Java\jdk-25'
```

P0-A 的 Windows x64 验证使用本机 Oracle JDK `25.0.2+10-LTS-69`。将所选 JDK 传给验收脚本即可使用该 JDK 运行 Maven Wrapper。目标 Linux glibc 环境使用同系列 JDK，记录实际补丁和容器镜像摘要。

```powershell
pwsh -NoProfile -File scripts/dev/verify-p0a.ps1 -JdkHome 'C:\Program Files\Java\jdk-25'
```

Linux 可以在目标容器内使用已有 JDK 25 执行 `pwsh -NoProfile -File scripts/dev/verify-p0a.ps1`。也可以在相同 JDK 下直接用 `./mvnw -B -ntp verify` 运行 Failsafe 测试。完整脚本另外保存有效 POM 和依赖树，日志放在 `.build/evidence/p0a/`。Wrapper 首次启动需要能访问配置的 Maven 仓库，或提前准备好固定版本的分发包和 Maven 依赖。

DOCX fixture 为本项目合成的可再分发样本，SHA-256 为 `963ed1c8d8e29b6c864d8ae2f3eb241091bac2e0cc187586b2956b0a53844eed`。适配器通过 Xberg Java 调用解析，冒烟测试要求返回标题 `JDocIndex P0A Native Smoke` 和中文段落 `原生文档解析验证`。

## 本地解析与处理

依赖齐备后，用 JDK 25 在仓库根目录运行以下 Windows 命令。`process` 会额外导出分块，`parse` 提供相同的解析入口和产物目录。

```powershell
.\mvnw.cmd -B -ntp -pl apps/docindex-app -am -DskipTests install
.\mvnw.cmd -B -ntp -pl apps/docindex-app org.apache.maven.plugins:maven-dependency-plugin:3.11.0:build-classpath '-Dmdep.outputFile=target/runtime-classpath.txt' '-DincludeScope=runtime'
$runtime = (Get-Content apps/docindex-app/target/runtime-classpath.txt -Raw).Trim()
java -cp "apps/docindex-app/target/classes;$runtime" dev.docindex.app.DocIndexMain process parsers/docindex-parser-xberg/src/test/resources/fixtures/p0a-sample.docx --out .build/p0b-output
```

成功后 stdout 打印本次导出目录。其中包含 `parser-result.json`、`parsed.json`、`document.md`、`quality-report.json`，以及 `process` 生成的 `chunks.jsonl`。质量报告记录 Markdown 区间的含义、原文件覆盖未知的复核结论和分块文件哈希。真实 DOCX 子 JVM 冒烟由全量 `verify` 执行。

P0-B 两份新增样本均由项目合成。数字 PDF 使用标准 Helvetica 字体引用，中文图片仅包含排版后得到的像素。

| 样本 | SHA-256 | 预期与验收 |
| --- | --- | --- |
| `p0b-digital.pdf` | `667efc73acb44fc78cd1ff9058d0c2ddb58fee517b549c31f258985fef844cc6` | 一页有文本层。CLI 冒烟断言标题 `JDocIndex PDF native smoke` 与分块中的 `001.50 bar` |
| `p0b-ocr-zh.png` | `b1c6fbefd22b41b6a267debd97d870521d27ce3e2889fd27f46e0d7cf2d8f651` | 960×300 灰度图。Windows 原生 CLI 验收已识别 `原生文档解析验证` 并保留 `001.50 bar` |

将 `chi_sim.traineddata` 和 `eng.traineddata` 放在同一目录，再设置 `DOCINDEX_OCR_TESSDATA_DIR` 和 `DOCINDEX_OCR_LANGUAGES=chi_sim+eng`。使用相同的 `process` 命令处理 PNG。Maven `verify` 会在配置了语言数据目录时执行 OCR 样本验收。本次验收使用 Tesseract fast 4.1.0。 [训练数据](https://github.com/tesseract-ocr/tessdata_fast/tree/4.1.0)

Wrapper 使用 Apache Maven Wrapper 3.3.4 的发布版脚本。 [源代码](https://github.com/apache/maven-wrapper/tree/maven-wrapper-3.3.4) · [许可](../licenses/MavenWrapper-LICENSE.txt) · [声明](../licenses/MavenWrapper-NOTICE.txt)

对每项验收保留样本、平台、版本、命令、退出码、预期和可定位的实际结果。把诊断工具、格式兼容验证、故障注入与真实索引测试的结果分别写在证据中。
## 运行索引集成验收

使用专用 PostgreSQL 17 / pgvector 0.8.7 测试库，并配置 `DOCINDEX_TEST_JDBC_URL`、`DOCINDEX_TEST_JDBC_USER`、`DOCINDEX_TEST_JDBC_PASSWORD`。Maven `verify` 会运行事务回滚、幂等、过期 outbox 重投、已发布版本可见性和 db-scheduler 重放用例。

设置 `DOCINDEX_TEST_OLLAMA_MODEL` 后可独立运行 Ollama 实测。Ollama 地址由 `DOCINDEX_TEST_OLLAMA_URL` 指定，默认 `http://127.0.0.1:11434`。同时配置测试数据库后，真实文档验收会用 Xberg 处理 DOCX/PDF、批准具体质量报告，再用已冻结的模型向量化和检索。故障验收在已提交首批向量和已发布索引后分别注入中断，检查游标恢复和队列收尾。测试数据库应可独立清理，因为验收会保留生成的业务行和任务状态。
