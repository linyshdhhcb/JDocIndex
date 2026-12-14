# P3 增量索引、故障恢复与维护

命令沿用 [README](../../README.md) 的 `docindex` 写法，入口为 `dev.docindex.cli.DocIndexMain`。先备份现有数据库和数据目录，停止旧 worker，执行 `docindex migrate` 升级到 V10，再启动新 worker。V6 会把已被后续意图取代的历史未完成任务标为 `SUPERSEDED`。V7 至 V10 增加恢复记录、向量缓存、目录扫描和回收状态。

## 更新、取消、删除

```powershell
docindex ingest .\manual.pdf --collection docs --source-key pump --idempotency-key import-001
docindex job get ID
docindex job cancel ID
docindex source delete pump --collection docs --idempotency-key remove-001
```

- 每次新意图使用新请求键。响应丢失时使用原键和原参数重发。请求键按命名空间和操作隔离。同键不同载荷会报错。`UNCHANGED` 和删除收据也会持久保存，重新导入后重放旧删除请求不会再次删除。
- 内容、原始文件名或流水线改变会触发新版本。若 A 正在生效、B 正在构建，再提交 A 会产生新的版本并撤销 B 的发布资格。历史 `PUBLISHED` 表示曾经发布，当前可见性看 `active`。
- 取消最新构建保留旧版。删除立即清空生效指针，后续可以重新导入。过时任务的取消不会推进当前版本。复核规则参见 [P2 验收](p2-acceptance.md)。

## 如何判断和恢复故障

`job get` 返回业务状态、阶段 `stage`、当前投递序号 `dispatchSeq`、投递次数和错误、队列快照、向量游标、分块总数和已用恢复次数。队列行消失时也要检查业务状态。

| 观察结果 | 处理 |
| --- | --- |
| `SNAPSHOT` | 已登记不可变输入。解析、清洗和分块尚未整体冻结时，重入从输入快照开始 |
| `FROZEN` 且 `REVIEW_REQUIRED` | 按报告哈希批准或拒绝。等待期间不向量化 |
| `APPROVED` 或 `EMBEDDING` | 复验冻结清单、来源、模型和已批准报告，从已提交游标继续 |
| `PUBLISHED` | 发布成功。即使旧投递重入也仅收尾 |
| `DELIVERY_EXHAUSTED`、`INDEX_EXECUTION_FAILED`，或未结束且已投递但队列记录丢失 | 排查原因并修复，执行 `docindex job retry ID --idempotency-key recover-001` |
| 文档质量失败、复核拒绝、输入过长、取消或版本过期 | 修复文档或配置后以新请求键提交，原任务不能重试 |

投递失败采用指数退避，第 5 次失败先核对队列表。调度执行允许 3 次尝试。每个任务最多接受 3 次显式恢复，每次分配新的投递序号和实例 ID，保留原复核决定及游标。建议显式传入恢复请求键以便响应丢失时重放。普通执行重试沿用原实例。领取者、版本或执行令牌失效后，旧执行不能再写入。解析子进程按次使用独立临时目录，父进程周期性检查任务是否仍有效。

缓存按集合 UUID、完整模型指纹、用途和实际输入 SHA-256 隔离。正文与查询使用不同用途。正文缓存、分块和游标同事务提交。每个检索结果仍带独立来源，`provenance.tokens.cacheHit` 指示是否从已持久化的正文缓存复用。

## 同步本地目录

```powershell
docindex scan .\manuals --collection docs
docindex scan .\manuals --collection docs --prune-missing
```

- 扫描根与受管数据目录分开。按集合、规范化根目录和相对路径生成来源键，Windows 统一路径分隔符和大小写。重命名视为新来源。批次与文件明细分别保存于 `di_scan` 和 `di_scan_file`，可按返回的 `scanId` 查询。
- 默认仅提交新增或变化文件。完整扫描指文件清点和入库受理全部成功，后台解析、复核和发布仍按任务执行。两次清点比对文件身份、大小和修改时间，无法读取、超限、链接、特殊文件、扫描中断或清点变化都会阻止本次批量删除。已受理文件保留。
- 显式清理只撤销同一根下本次缺失且仍为记录版本的来源。空目录也可能是一次有效扫描，运行前请确认目录挂载正常。

## 版本回收

```powershell
docindex gc --collection docs --older-than-days 30
docindex gc --collection docs --older-than-days 30 --apply
```

第一条只预览版本数量。第二条清除到期且无执行占用的退役或放弃版本的快照、冻结目录和分块，并按创建时间淘汰该集合的旧向量缓存。共享引用、在建、仍可恢复的当前失败版本及活动队列受到保护。业务请求、版本和复核记录留存。回收中断后用原命令继续。回收只按已登记的版本引用处理，不遍历删除来源目录或未知文件。

## 配套备份和恢复

备份覆盖同一数据库的 `docindex` 和 `docindex_queue` 两个 schema，包含全部命名空间。应使用与该数据库配套的数据目录，测试库如包含已清除的临时样本引用，备份会因缺失文件报错。使用匹配 PostgreSQL 17 的 `pg_dump` 和 `pg_restore`，可通过 `DOCINDEX_PG_BIN` 指定工具目录。命令不会下载工具或模型。

```powershell
docindex backup --out C:\Backups\index-001
```

备份目标必须是新目录。通过 PostgreSQL 导出快照对齐数据库和引用清单，随后核对不可变输入和冻结产物。备份包含 `index.dump`、`data` 和 `backup.json`，请按原文敏感级别保护。备份不包含模型权重、OCR 语言包和密码。只恢复可信归档，哈希校验无法认证提供者。

准备一个已安装 pgvector 0.8.7 的新数据库和不存在的目标数据目录，设置对应的 JDBC 账号与密码。停止目标端 worker 后执行下列命令。

```powershell
$env:DOCINDEX_JDBC_URL = 'jdbc:postgresql://127.0.0.1:15432/docindex_restored'
$env:DOCINDEX_DATA_DIR = 'C:\IndexData\restored-001'
docindex restore --from C:\Backups\index-001
docindex doctor
```

恢复先验摘要，再复制文件，以单事务恢复数据库，最后逐版本核对引用和哈希。若中断，不要启用半恢复的环境。检查错误并换用干净的目标重试。核对原 collection 与模型、任务状态、待复核清单及基准查询后，启动目标 worker。备份与版本回收互斥。

## 本机验收记录

- Windows x64，JDK 25.0.2，已有 Maven 3.9.6。执行 `mvn -o -Poffice,pdf-evidence verify`，启用 Excel 原始坐标、PDF 核验、`chi_sim+eng` OCR、PostgreSQL 17.12 / pgvector 0.8.7、Ollama `all-minilm:22m`。10 个模块构建成功，63 项单元测试和 47 项集成测试通过，无失败、错误或跳过。
- 集成测试使用专用测试数据库和随机命名空间。配套备份用例还需配置 `DOCINDEX_TEST_PG_BIN` 和 `DOCINDEX_TEST_OLLAMA_MODEL`，测试账号需有创建临时数据库与安装 pgvector 的权限。测试结束后删除本次创建的两个临时库。不要用生产库运行集成测试。
- 故障注入覆盖投递 ACK 丢失、执行耗尽、队列缺失、向量游标续写、心跳过期重领、发布末步事务回滚、批准与删除并发、旧任务尝试发布及回收中断。只读 SQL 核对 55 个任务，未发现生效指针、检查点归属或回收后残余分块异常。6 个扫描批次中，1 次失败未执行删除，5 次完成合计撤回 1 个缺失来源。
- 独立 CLI 演练在临时库执行受理、取消、目录扫描、向量检索、删除重放、回收、备份与恢复。3 个版本对应的备份共 22 个文件（含数据库归档），恢复后 2 条搜索命中与备份前完全一致。测试库中的损坏归档被拒绝，恢复后的待复核版本可以正常批准并发布。
- 本轮未验证 Linux、Maven Wrapper 3.10.3、远程 CI 或多机共享卷部署。详细分批日志位置见 [交接](handoff.md)。
