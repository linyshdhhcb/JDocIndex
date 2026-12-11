# 当前交接

| 项目 | 状态 |
| --- | --- |
| 当前阶段 | [P0-A](p0-kickoff.md) 等待实际构建与原生验证。P0-B 已实现输入快照、解析子进程运行器和 Markdown 文件协议 |
| 设计依据 | [本地设计蓝图 v1.0](../DocIndex-Java-Standalone-Xberg-Implementation-Plan-v1.0.md) |
| 开发入口 | [项目规则](../../AGENTS.md)、[开发工作流](workflow.md) |
| 已落地 | `docindex-core` 持久化输入快照、监管解析子进程并读写版本化 JSON。父进程校验输入哈希、退出状态、产物大小、JSON 类型与结果归属。`docindex-app` 的 Xberg 子 JVM 入口使用固定 Java 绑定的 Markdown 输出选项 |
| 已验证 | Windows JDK 25 与本机缓存的 Jackson 2.21.4 离线编译核心并执行 16/16 个测试。覆盖子 JVM 超时、清理、输入改写、文件缺失、损坏、超限、结果归属与子进程失败。证据在 `.build/evidence/p0b-local/junit.log` |
| 当前阻塞 | Maven Central DNS 仍失败。固定 Jackson 2.23.0、Enforcer 3.7.0 与 Xberg 1.5.5 原生验收待完成。P0-B 的 IR、分块和导出待接续 |
| 下一条验证 | 在能访问 Maven Central 的环境用 JDK 25 运行 `pwsh -NoProfile -File scripts/verify-p0a.ps1`，Windows 和目标 Linux 各跑一次 |

批次推进时更新本页的已完成行为、验证命令及结果、证据位置、未决事项和下一条可执行命令。
