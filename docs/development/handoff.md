# 当前交接

| 项目 | 状态 |
| --- | --- |
| 当前阶段 | [P0-C](p0-kickoff.md) 已实现业务迁移、向量查询入口、持久入库请求和 outbox 投递协议。下一步接入 db-scheduler adapter、worker 质量门禁与 generation 发布。原生样本和实际索引验收待运行 |
| 设计依据 | [本地设计蓝图 v1.0](../DocIndex-Java-Standalone-Xberg-Implementation-Plan-v1.0.md) |
| 开发入口 | [项目规则](../../AGENTS.md)、[开发工作流](workflow.md) |
| 已落地 | `docindex-core` 持久化输入快照、监管解析子进程并读写版本化 JSON。父进程校验输入哈希、退出状态、产物大小、JSON 类型与结果归属。`docindex-app` 的 Xberg 子 JVM 入口使用固定 Java 绑定的 Markdown 输出选项 |
| 最小 IR | CommonMark 0.28.0 提取标题层级、段落和其他块。每块保留在 Markdown 里的 UTF-16 区间和原始字符串。原文件页码与排版坐标待结构化适配 |
| 分块 | 段落按标题合并，长段落优先按句子边界切分，每块带 Markdown 区间、世代内稳定 ID 和实际输入哈希。当前预算使用 Unicode 代码点，表格等其他块保留在 IR |
| 导出 | `docindex parse FILE --out DIR` 与 `docindex process FILE --out DIR` 启动解析 worker，导出 Markdown、最小 IR、原始传输结果和质量报告。`process` 额外冻结 JSONL 分块，质量报告记录文件哈希与覆盖未知的复核结论 |
| Ollama 适配 | 通过 `/api/tags` 和 `/api/embed` 探测模型摘要及向量维度。显式关闭截断，限制批次、并发、请求和响应，校验数量、维度、有限数值与非零范数，请求前后检测模型摘要漂移 |
| 本地数据库 | `compose.yaml` 固定 PostgreSQL 17 / pgvector 0.8.7。Compose 配置已校验。Docker Linux 引擎启动后运行 `pwsh -NoProfile -File scripts/start-postgres.ps1`，验证实际版本及余弦距离排序。默认地址为 `127.0.0.1:15432`，数据库为 `docindex` |
| 数据库迁移 | `docindex migrate` 显式运行 Flyway。迁移建立业务请求、版本、outbox、向量表及独立 `docindex_queue` schema，队列表结构来自 db-scheduler v16.12.0。JDK 25 已用本地缓存的 Flyway core 12.4.0 和 pgJDBC 42.7.13 编译迁移入口，固定版本与真实 PostgreSQL 17 / pgvector 迁移需单独验收 |
| Collection 与查询 | `collection create` 探测并保存模型摘要、维度和 profile 哈希。`search` 使用已保存的模型，按 namespace、collection 和 active generation 隔离候选，返回余弦距离和出处。JDK 25 离线编译及 CLI 参数检查通过。待真实 pgvector 与 Ollama 联调 |
| 入库请求 | `ingest` 先捕获不可变输入。事务内锁定幂等键及 source，再写 generation、业务 job、请求结果和 outbox。重放返回原结果，相同内容只复用当前有效意图或生效版本。`job get` 读取 namespace 内的业务及投递状态。数据库集成测试使用专用 `DOCINDEX_TEST_JDBC_URL`，覆盖回滚、幂等、重新提交旧内容和已发布版本查询 |
| Outbox 投递 | `PostgresOutbox` 原子领取到期记录，使用固定 task instance 调用调度适配器，按投递 token 确认、关闭或安排退避。`job get` 返回尝试次数与最近一次投递错误。已添加 ACK 前中断后重投同一 instance 的数据库测试，实际调度适配与集成测试待运行 |
| 已验证 | Windows JDK 25 使用本机缓存依赖离线编译本批新增 JDBC、CLI 和数据库测试代码。核心与 Ollama 的 31 个测试重新通过，日志为 `.build/p0c-sql-local/junit.log`。CLI 帮助、参数错误路径和 `scripts/check-harness.py` 通过 |
| 验收样本 | DOCX、数字 PDF 和中文 OCR PNG 已准备。PDF 已按文本层和渲染校验，PNG 已检查尺寸与文字。真实 CLI 冒烟覆盖 DOCX、PDF，中文图片待 OCR 资源 |
| 当前阻塞 | Maven Central DNS 仍失败。固定 Jackson 2.23.0、Enforcer 3.7.0 与 Xberg 1.5.5 待获取。Ollama 默认端口不可达，默认模型目录无缓存。Docker Desktop 显示 Linux 引擎已运行，当前执行环境连接引擎时被拒绝访问。启动记录见 `.build/evidence/local-postgres/start-postgres.log`。容器启动及真实索引验收待运行 |
| 下一条验证 | 在可访问 Maven Central 和 Docker 引擎的环境，用 JDK 25 运行 `pwsh -NoProfile -File scripts/verify-p0a.ps1`。另备专用 PostgreSQL 17 / pgvector 0.8.7 测试库，设置 `DOCINDEX_TEST_JDBC_URL`、`DOCINDEX_TEST_JDBC_USER` 和 `DOCINDEX_TEST_JDBC_PASSWORD` 后执行 Maven `verify` |

批次推进时更新本页的已完成行为、验证命令及结果、证据位置、未决事项和下一条可执行命令。
