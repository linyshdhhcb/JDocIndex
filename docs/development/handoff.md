# 当前交接

| 项目 | 状态 |
| --- | --- |
| 当前阶段 | 开发准备。下一批从 [P0-A](p0-kickoff.md) 开始 |
| 设计依据 | [本地设计蓝图 v1.0](../DocIndex-Java-Standalone-Xberg-Implementation-Plan-v1.0.md) |
| 开发入口 | [项目规则](../../AGENTS.md)、[开发工作流](workflow.md) |
| JDK | 本机已有 JDK 25.0.2。原终端默认 JDK 21.0.2。P0-A 固定发行版及补丁并确认 Wrapper 实际使用的 JDK |
| Maven | 系统 Maven 3.9.6。P0-A 落地并验证蓝图固定的 Maven Wrapper 3.10.3 |
| 下一条验证 | 用显式 `-JdkHome` 运行 `scripts/doctor.ps1`，随后验证最小 Maven 构建和 Xberg 1.5.5 native 加载 |

批次推进时更新本页的已完成行为、验证命令及结果、证据位置、未决事项和下一条可执行命令。
