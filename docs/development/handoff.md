# 当前交接

| 项目 | 状态 |
| --- | --- |
| 当前阶段 | [P0-A](p0-kickoff.md) 等待实际构建与原生验证。P0-B 的输入快照已先行实现 |
| 设计依据 | [本地设计蓝图 v1.0](../DocIndex-Java-Standalone-Xberg-Implementation-Plan-v1.0.md) |
| 开发入口 | [项目规则](../../AGENTS.md)、[开发工作流](workflow.md) |
| 已落地 | Maven Wrapper、Java 25 和传递 Spring 依赖门禁已配置。`docindex-api` 提供快照描述和大小异常，`docindex-core` 持久化有字节上限的输入快照并计算 SHA-256。Xberg 的 DOCX 冒烟测试从快照读取原始 fixture |
| 已验证 | Windows Oracle JDK `25.0.2+10-LTS-69` 编译 API 和 core，JUnit Platform 运行快照测试 4/4 通过。Maven 3.9.6 离线生成四个 reactor 项目的有效 POM。证据在 `.build/evidence/p0b-snapshot/junit.log` 和 `.build/evidence/p0b-maven/` |
| 当前阻塞 | Wrapper 下载和 Xberg 原生验收仍受网络影响。`mvn -o -pl docindex-core -am test` 缺少本机未缓存的 Enforcer 3.7.0。P0-B 子 JVM、IR、分块与导出待接续 |
| 下一条验证 | 在能访问 Maven Central 的环境用 JDK 25 运行 `pwsh -NoProfile -File scripts/verify-p0a.ps1`，Windows 和目标 Linux 各跑一次 |

批次推进时更新本页的已完成行为、验证命令及结果、证据位置、未决事项和下一条可执行命令。
