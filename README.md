# JDocIndex

JDocIndex 是一个独立 Java 离线文档索引项目。它计划用 Xberg 提取正文与结构，经清洗、分块和向量化后写入 PostgreSQL / pgvector，并保留能定位回原文的证据。交付形态包括 Java SDK、CLI 和供其他语言调用的可选 HTTP 示例。

当前阶段为开发准备。P0 从现实文档的解析、索引和检索闭环开始。

| 入口 | 用途 |
| --- | --- |
| [设计蓝图](docs/DocIndex-Java-Standalone-Xberg-Implementation-Plan-v1.0.md) | 架构、模块、运行环境及 P0–P4 验收契约 |
| [Agent 开发约定](AGENTS.md) | Codex 进入项目时读取的规则 |
| [开发工作流](docs/development/workflow.md) | Coding 规范、Agent 和技能、MCP、Hooks、CI 与交接 |
| [P0 开工清单](docs/development/p0-kickoff.md) | 开工顺序、每批的完成标准和环境证据 |
| [当前交接](docs/development/handoff.md) | 当前状态与下一步 |

在仓库根目录打开终端，检查本地环境与开发配置。PowerShell 7、Python 3.11+ 和 Node.js 用于这些准备工具。Java 运行只需遵循蓝图中的运行环境要求。

```powershell
pwsh -NoProfile -File scripts/doctor.ps1
python scripts/check-harness.py
```

在 Codex 中打开这个目录后，可直接发出开工指令。

> 按 JDocIndex 的 AGENTS.md、设计蓝图和 P0 开工清单执行 P0-A。先验证 Java 25、Maven Wrapper 和 Xberg 1.5.5 的实际构建与 native 加载，留下可复现凭证，完成后更新交接。
