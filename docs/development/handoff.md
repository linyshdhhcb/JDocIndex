# 当前交接

| 项目 | 状态 |
| --- | --- |
| 当前阶段 | [P0-A](p0-kickoff.md) 等待实际构建与原生验证。P0-B 已实现输入快照、解析子进程、Markdown 文件协议、最小 IR 和段落分块 |
| 设计依据 | [本地设计蓝图 v1.0](../DocIndex-Java-Standalone-Xberg-Implementation-Plan-v1.0.md) |
| 开发入口 | [项目规则](../../AGENTS.md)、[开发工作流](workflow.md) |
| 已落地 | `docindex-core` 持久化输入快照、监管解析子进程并读写版本化 JSON。父进程校验输入哈希、退出状态、产物大小、JSON 类型与结果归属。`docindex-app` 的 Xberg 子 JVM 入口使用固定 Java 绑定的 Markdown 输出选项 |
| 最小 IR | CommonMark 0.28.0 提取标题层级、段落和其他块。每块保留在 Markdown 里的 UTF-16 区间和原始字符串。原文件页码与排版坐标待结构化适配 |
| 分块 | 段落按标题合并，长段落优先按句子边界切分，每块带 Markdown 区间、世代内稳定 ID 和实际输入哈希。当前预算使用 Unicode 代码点，表格等其他块保留在 IR |
| 已验证 | Windows JDK 25 与本机缓存的 Jackson 2.21.4 离线编译核心并执行 23/23 个测试，覆盖子进程文件协议、Markdown 区间和分块。证据在 `.build/evidence/p0b-local/junit.log` |
| 当前阻塞 | Maven Central DNS 仍失败。固定 Jackson 2.23.0、Enforcer 3.7.0 与 Xberg 1.5.5 原生验收待完成。P0-B 的命令行与导出待接续 |
| 下一条验证 | 在能访问 Maven Central 的环境用 JDK 25 运行 `pwsh -NoProfile -File scripts/verify-p0a.ps1`，Windows 和目标 Linux 各跑一次 |

批次推进时更新本页的已完成行为、验证命令及结果、证据位置、未决事项和下一条可执行命令。
