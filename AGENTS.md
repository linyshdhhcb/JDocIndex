# JDocIndex 开发约定

- 项目定位为离线文档索引，交付普通 Java SDK、CLI 和可选 JDK HTTP 示例。使用 Java 25、Maven Wrapper 3.10.3、Xberg 1.5.5、PostgreSQL 17 / pgvector 0.8.7、db-scheduler core 和 Ollama。版本调整需要记录依据和兼容性验证。
- 从 [当前交接](docs/development/handoff.md) 确定开发批次。实现契约以 [设计蓝图](docs/DocIndex-Java-Standalone-Xberg-Implementation-Plan-v1.0.md) 为准。跨模块计划和验证方法见 [开发工作流](docs/development/workflow.md)。只读当前任务涉及的章节。
- 从最小可运行的 P0 闭环开始。每批说明入口、变更范围、验收和证据。测试替身可覆盖错误分支，真实解析、真实向量、数据库与调度语义用真实组件验收。
- 每个可独立验证的功能点或修复完成后，运行相关验证并主动做一次本地 Git 提交，然后再开始下一项。按 [提交规则](docs/development/workflow.md#提交规则) 检查暂存范围。
- `api` 隔离第三方类型。`core` 面向领域契约。adapter 管理各自的外部交互，`app` 显式组装与关闭自建资源。SDK 构造保持无副作用，借用的宿主资源由宿主关闭。运行、parent、BOM 和传递依赖遵守无 Spring 约束。
- 输入先做持久快照。出处精度以原始证据为准。原始结果、冻结分块和产物保留版本及内容哈希。缺页、截断和 OCR 失败进入质量报告。
- 请求与 outbox 同事务。发布前核对 source revision、dispatch、claim、token、质量门禁和产物完整性。保持 `source → di_job → scheduled_tasks` 锁序。读端只看当前 active generation。外部 I/O 放在数据库事务外。发布成功后的重复处理只收尾原任务。
- 测试使用获准样本和本地测试服务。以参数化 SQL、显式 namespace、受限路径和子进程参数列表处理外部输入。日志、测试数据、交接中只记录必要信息。
- 需要独立审查时，按工作流选择 Codex 角色。主会话持有写入与集成，负责复核意见和运行验证。汇报实际运行的命令、结果与待验证项。保留已有工作区改动。
