# 验收状态 · Verification status

2026-12-15 · 初审以 `1ef7d2f` 为基线，复查从 `55c2c21` 继续。下表跟踪 52 个工程审查项，编号仅用于 B09–B16。[开源 Issue 清单](ISSUES.md) 的 50 项和 [B01–B08](development/roadmap/B01.md) 的历史记录各自独立。批次文档逐项记录了环境、证据和保留条件。

| 批次 | 范围 | 需要注意的条件 |
|---|---|---|
| [B09](development/roadmap/B09.md) | 数据恢复 | PostgreSQL ↔ H2 停写切换，H2 到 PostgreSQL 只同步活动修订和删除。Windows 目录同步实测通过，跨主机断电未验 |
| [B10](development/roadmap/B10.md) | 限流与授权 | 在共享数据库中验证配额，外部模型已经消耗的调用无法撤销 |
| [B11](development/roadmap/B11.md) | 模块与 SPI | 非 JDBC 文件队列支持单写者和已发布文本。审批和事务任务使用 H2 或 PostgreSQL |
| [B12](development/roadmap/B12.md) | 任务检索 | 自动 Lucene 投影适用于 H2。高级检索按授权过滤后精确计算 |
| [B13](development/roadmap/B13.md) | 性能与增量 | H2 共享向量，PG V11 起同来源跨代际共享载荷。384 维测得召回改善，未见延迟收益 |
| [B14](development/roadmap/B14.md) | 解析 | PDF 局部恢复及小型 UTF-8 文本降级。真实报告 14 处续页，拍摄图纠正标注后 8/8 |
| [B15](development/roadmap/B15.md) | 持续集成 | 17 个模块行与分支门槛，变更行另计。托管运行见下表 |
| [B16](development/roadmap/B16.md) | 安装与示例 | Windows x64、Linux x64 和 Linux ARM64 已通过托管平台包验收 |

## 复查进度

**52 项中 50 项通过，2 项保留。** 原来 13 个缺口中的 05、06、11、16、24、31、32、33、35、38、41 已通过对应验收。

- 08 需要独立故障域和真实断电设备。同机容器恢复不能验证跨物理主机容灾。
- 26 的 Linux 托管基准通过。Windows 同一版本默认配置连续两轮未能同时满足独立与任务检索的性能门槛，详见下表。

- 独立目录 bea81f5 执行 JDK 25 离线 clean verify，233 项通过，未跳过。后续向量块、授权撤销、投影及旧索引重开 16 项定向测试通过。
- da5d7e7 的 Windows 标准包和 H2 包在本地通过原生加载、SDK、CLI、授权、备份恢复和临时密钥验签。拍摄图从 7/8 到 8/8 源于修正一处错误标注，不代表模型升级。
## GitHub 非发布 CI

专用分支 `acceptance/b17-20261214` 的代码提交 `544a304` 五组通过。以下记录仅对应该提交，后续本地证据文档不在该次构建中。

| 工作流 | 验证范围 | 结果 |
|---|---|---|
| [平台包](https://github.com/linyshdhhcb/JDocIndex/actions/runs/49333058491) | Windows x64、Linux x64 和 ARM64 | 通过 |
| [向量服务](https://github.com/linyshdhhcb/JDocIndex/actions/runs/49333054607) | Milvus、Qdrant、Elasticsearch | 通过 |
| [离线套件](https://github.com/linyshdhhcb/JDocIndex/actions/runs/49333130889) | Linux amd64、ARM64 导入及重建后检索 | 通过 |
| [开发环境](https://github.com/linyshdhhcb/JDocIndex/actions/runs/49333054629) | Windows、Linux、快速入门 | 通过 |
| [检索与发行契约](https://github.com/linyshdhhcb/JDocIndex/actions/runs/49333054656) | 性能、覆盖率、API、H2、Java 客户端、PDF、表格和跨进程限流 | 通过 |

## 十万分块检索

[544a304 的 Linux 托管结果](https://github.com/linyshdhhcb/JDocIndex/actions/runs/49333054656/job/151807220016)使用 JDK 25、H2、Lucene、可选 JDK 向量模块和 64 维合成向量。每条链路测 30 个 Top 10 查询，另测 8 线程共 240 次图查询。首次请求单列。预热使用不同查询编号，含 64 次精确、512 次图检索。

| 链路 | 首次精确 / 图（ms） | 预热后精确 / 图 P95（ms） | 8 线程图 P95（ms） | QPS | 与精确结果重叠 |
|---|---:|---:|---:|---:|---:|
| 独立 | 572.53 / 8.95 | 9.56 / 6.30 | 23.01 | 486.6 | 288/300 |
| 任务 | 180.64 / 15.02 | 14.52 / 5.26 | 20.88 | 637.2 | 290/300 |

任务图在该次运行建图耗时 62.25 秒。Windows 上同版本一次预热后任务并发 P95 达 33.70 ms，超过 24.68 ms 的历史门槛。Windows 默认模式没有显式预热，独立链路一次仅 187.2 QPS、并发 P95 68.09 ms，未通过历史门槛。相同默认配置复测独立链路 805.4 QPS，但任务链路仅 270.3 QPS、并发 P95 49.98 ms。两轮均未同时通过，不能对调两轮数据。首次访问、建图和并发尾延迟均应在部署机器上复测。可从 [B13](development/roadmap/B13.md) 下载指标并重放判定。

## 如何解读测试

- [检索质量](rag-evaluation.md)按证据文本和来源同时匹配。14 个项目问题参与过词表调优，扩展后命中 14/14。未经扩展时 BM25 为 11/14，Ollama all-minilm 为 2/14，等权融合为 5/14。
- 十万分块测试使用合成向量。重叠数是 30 次查询中与精确 Top 10 一致的结果数。986403a 在 Windows x64 的同轮测试通过历史门槛，64 维独立和任务检索分别为 289/300、293/300，图检索 P95 为 7.79 与 5.70 ms。早期 384 维独立检索为 285/300。两套数据的延迟不能直接互比。
- 自定义外部脚本与本地缓存只用于受信任部署。迁移前保留备份及旧库，先在隔离环境演练。禁止把不同信任域的 OCR 明文写入同一目录。
- 本轮不执行 24 小时长稳、macOS 或正式发布。所有数字均为特定机器和输入下的观察值。

## Scope for English readers

The eight linked logs track 52 engineering findings separately from the original issue inventory. Treat the Windows archive as a local development build. All five non-release workflows passed at 544a304, including native Linux ARM64. Two of 52 findings remain open. Windows concurrency results varied across repeated runs. Multi-host outages and physical power loss remain unverified. Read the [deployment guide](operations.en.md) before enabling optional caches or moving a database.

## 初审记录（历史快照）

52 项中，39 项通过。范围受限的 10 项为 05、06、11、24、26、31、32、33、35、38。外部条件缺失的 3 项为 08、16、41。合并用例总数与工程问题数不能互换。

- 以 3a639cd 为快照，JDK 25 和 Maven 离线 clean verify 运行 225 项，无失败、错误或跳过。耗时 17 分 09 秒。后续回滚故障、扫描清理和错误查询计划使用定向回归。测试日志有 Log4j 和 SLF4J 缺失日志实现的提示。
- Windows x64 在 3862997 重新打包，标准包 CLI、SDK 和原生加载负例通过。H2 包验证 JPMS、HTTP、授权撤销、恢复和两次跨进程 OCR。使用一次性测试密钥。未进行正式签名。
- 以下为 64 维、10 万块、8 线程结果。毫秒列为单客户端 30 次检索的 p95。并发吞吐使用单独的 240 次查询。并行负载下两条链路均未达到历史性能门槛，不能将该结果用作空载基准。

| 运行 | 链路 | 精确 ms | Lucene ms | Lucene QPS | 重叠 |
|---|---|---:|---:|---:|---:|
| 与 OCR 等任务并发 | 独立 | 63.71 | 54.92 | 137.5 | 297/300 |
| 与 OCR 等任务并发 | 任务 | 322.01 | 30.42 | 255.0 | 299/300 |
| 单独复测 | 独立 | 44.82 | 60.37 | 131.2 | 297/300 |
| 单独复测 | 任务 | 359.54 | 29.38 | 234.8 | 299/300 |
| 基线 1ef7d2f 同机复测 | 独立 | 42.47 | 45.03 | 134.4 | 297/300 |
| 基线 1ef7d2f 同机复测 | 任务 | 267.92 | 28.75 | 216.0 | 297/300 |
| 最后优化后 | 独立 | 23.48 | 22.60 | 408.3 | 297/300 |
| 最后优化后 | 任务 | 177.58 | 33.90 | 218.9 | 299/300 |

基线的独立检索使用宿主权限，新版精确查询使用授权凭据，不能把时间差完全归因于算法。单独复测的独立 Lucene 和任务精确查询 p95 分别比同机旧版高 34.1% 和 34.2%，超出 25% 的对照阈值。随后减少了 Lucene 命中字段读取，并在 H2 精确检索中延后正文加载。最后一次十万块复测的两组延迟均通过同机旧版 25% 对照，任务链路仍未通过更早的历史延迟及吞吐门槛。未降低门槛，尚不能承诺稳定的生产延迟。

[完整性能数据](development/roadmap/lucene-b16.json)保留四轮记录。full16 为并发负载，iso16 为第一次独立复测，ref16 为旧版，candidate16 为优化后。历史基线仍使用原来的 lucene-local.json。构建与测试时机器负载不同，结果仅作回归线索。

## 提交索引

| 批次 | 首次实施提交 | 最后实施提交 |
|---|---|---|
| 计划 | 0cdae6d | 0cdae6d |
| B09 | c52ebab | 49bcaca |
| B10 | 181cf4e | 5767286 |
| B11 | 513597d | 26d17b4 |
| B12 | 7e7b0d2 | f8f89b4 |
| B13 | 3171717 | 88b05b5 |
| B14 | 6fd9645 | 314228a |
| B15 | b69ff55 | b065aa0 |
| B16 | 5b33bb5 | 0ff47d5 |
| 复查与修正 | 84dcdf1 | 3862997 |

最终检索改动后，定向运行任务、投影、服务端与解析配置 24 项，另验 PostgreSQL 到 H2 的迁移。运维手册的查询计划通过 H2 空集合 CLI 验证。示例不包含任何生产凭据。
