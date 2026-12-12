# 当前交接

| 项目 | 状态 |
| --- | --- |
| 当前阶段 | [P0-C](p0-kickoff.md) 已实现后台调度、冻结产物、人工复核、批量向量入库和 generation 切换。Windows 完整构建和原生解析通过，真实 DOCX/PDF 索引与 P0-D 并发和故障验收待运行 |
| 设计依据 | [本地设计蓝图 v1.0](../DocIndex-Java-Standalone-Xberg-Implementation-Plan-v1.0.md) |
| 开发入口 | [项目规则](../../AGENTS.md)、[开发工作流](workflow.md) |
| 已落地 | `docindex-core` 持久化输入快照、监管解析子进程并读写版本化 JSON。父进程校验输入哈希、退出状态、产物大小、JSON 类型与结果归属。`docindex-app` 的 Xberg 子 JVM 入口使用固定 Java 绑定的 Markdown 输出选项 |
| 最小 IR | CommonMark 0.28.0 提取标题层级、段落和其他块。每块保留在 Markdown 里的 UTF-16 区间和原始字符串。原文件页码与排版坐标待结构化适配 |
| 分块 | 段落按标题合并，长段落优先按句子边界切分，每块带 Markdown 区间、世代内稳定 ID 和实际输入哈希。当前预算使用 Unicode 代码点，表格等其他块保留在 IR |
| 导出 | `docindex parse FILE --out DIR` 与 `docindex process FILE --out DIR` 启动解析 worker，导出 Markdown、最小 IR、原始传输结果和质量报告。`process` 额外冻结 JSONL 分块，质量报告记录文件哈希与覆盖未知的复核结论 |
| Ollama 适配 | 通过 `/api/tags` 和 `/api/embed` 探测模型摘要及向量维度。显式关闭截断，校验数量、维度、有限数值与非零范数，请求前后检测模型摘要漂移。Windows 的 Ollama 0.5.7 与 `all-minilm:22m` 通过真实 Java 适配器验收，生成 384 维向量。证据为 `.build/evidence/system-maven/verify-live-ollama.log` |
| 本地数据库 | `compose.yaml` 固定 PostgreSQL 17 / pgvector 0.8.7。Compose 配置已校验。Docker Linux 引擎启动后运行 `pwsh -NoProfile -File scripts/start-postgres.ps1`，验证实际版本及余弦距离排序。默认地址为 `127.0.0.1:15432`，数据库为 `docindex` |
| 数据库迁移 | `docindex migrate` 显式运行 Flyway。迁移建立业务请求、版本、outbox、向量表及独立 `docindex_queue` schema，队列表结构来自 db-scheduler v16.12.0。迁移入口已按固定版本编译，真实 PostgreSQL 17 / pgvector 迁移待验收 |
| Collection 与查询 | `collection create` 探测并保存模型摘要、维度和 profile 哈希。`search` 使用已保存的模型，按 namespace、collection 和 active generation 隔离候选，返回余弦距离和出处。JDK 25 离线编译及 CLI 参数检查通过。待真实 pgvector 与 Ollama 联调 |
| 入库请求 | `ingest` 先捕获不可变输入。事务内锁定幂等键及 source，再写 generation、业务 job、请求结果和 outbox。重放返回原结果，相同内容只复用当前有效意图或生效版本。`job get` 读取 namespace 内的业务及投递状态。数据库集成测试使用专用 `DOCINDEX_TEST_JDBC_URL`，覆盖回滚、幂等、重新提交旧内容和已发布版本查询 |
| Outbox 投递 | `worker` 将待投递记录交给 db-scheduler 16.12.0 的 `scheduleIfNotExists`。任务仅携带稳定的 instance ID，同一领取版本绑定一个业务 token。重试耗尽时先保存业务失败，再清理队列 |
| 复核与发布 | worker 从已接受的快照解析，冻结分块和报告，保持 `REVIEW_REQUIRED` 直至 `review approve` 按哈希批准。审查通过后按批提交向量与游标，完整后在同一事务切换 active generation，发布后重入仅收尾 |
| 运行诊断 | `docindex doctor` 检查 JDK、产物目录、PostgreSQL/pgvector 版本、迁移和默认 Ollama 模型。Xberg 原生验证由实际文档测试执行 |
| CI 门禁 | GitHub Actions 增加 Windows/Linux 的 JDK 25.0.2 和 Maven Wrapper 验证，Linux 启动固定 PostgreSQL/pgvector 服务执行数据库和调度用例。工作流尚待远程运行 |
| 已验证 | Windows x64 使用本机 Maven 3.9.6 与 Oracle JDK 25.0.2 执行完整 `verify`，8 个模块成功，37 项通过。通过项包含真实 DOCX、PDF、中文 PNG 解析及 Ollama 向量请求。4 项数据库验收跳过。日志为 `.build/evidence/system-maven/verify-ocr-live-ollama.log` |
| 中断恢复验收 | 已增加向量首批提交后重放、游标接续、中间代不可见及发布后重放断言。本次用例通过编译，等待接入 PostgreSQL 17 / pgvector 0.8.7 执行 |
| 验收样本 | Windows 使用 Xberg 子 JVM 验证 DOCX、数字 PDF 和中文 PNG。Tesseract fast 4.1.0 配置 `chi_sim+eng` 后，CLI 识别 `原生文档解析验证` 并保留 `001.50 bar`。本轮带 OCR 的 `verify` 有 36 项通过、4 项数据库测试跳过，日志为 `.build/evidence/system-maven/verify-ocr.log` |
| 当前待验收 | Maven Wrapper 3.10.3 与目标 Linux 的原生构建，真实 PostgreSQL/pgvector、db-scheduler 与 Ollama 的索引闭环 |
| 下一条验证 | 在可访问 Maven Central 和 Docker 引擎的环境，启动 PostgreSQL 17/pgvector 0.8.7 和 Ollama，设置测试数据库与模型变量后，用 JDK 25 运行 `pwsh -NoProfile -File scripts/verify-p0a.ps1`。参见 [P0 验收](p0-kickoff.md#运行索引集成验收) |

批次推进时更新本页的已完成行为、验证命令及结果、证据位置、未决事项和下一条可执行命令。
