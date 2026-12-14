# 开发工作流

## 每批开发

1. 读 [当前交接](handoff.md)，在 [蓝图](../DocIndex-Java-Standalone-Xberg-Implementation-Plan-v1.0.md) 中定位契约。跨模块变更先写明验收和改动范围。单点修复直接定位入口和可复现用例。
2. 实现最小可运行切片。先验证第三方固定版本最不确定的契约。测试覆盖成功行为和本次变更最可能破坏的故障路径。
3. 按风险做审查。并行审查使用独立且只读的角色，主会话统一改动、合并意见和处理冲突。角色不可用时，在主会话按对应清单审查。
4. 运行本地验证。PR 附入口、命令、证据和适用范围。完成批次或暂停时更新 [当前交接](handoff.md)，记录下一条可执行验证。改变依赖基线、模块边界或持久化契约时记录背景、决策及兼容影响，并同步蓝图或链接正式决策记录。

## 提交规则

- 一个可独立验证的功能点或修复对应一次本地提交。较大的任务按可运行的行为拆分，每项完成并验证后主动提交，再开始下一项。
- 按路径暂存本项的实现、测试和必要文档，检查 `git diff --cached` 后提交。用户的现有变更和其他功能留在各自的提交范围内。提交说明沿用 `type(scope): summary`，用简短动词说明行为，例如 `feat(snapshot): persist bounded input snapshots`。
- 验证通过后提交已完成的切片。若外部环境阻塞部分验证，在交接中记录已通过的命令、实际阻塞和待验收项；已通过独立验证的部分可以提交。

## Codex 角色和技能

| 工作 | 项目技能 | 可用角色 |
| --- | --- | --- |
| 项目审计、架构优化、技术债、代码评审与根因排查 | `$jdocindex-engineering` | 主会话按领域选择验证路径 |
| 拆里程碑、定位改动边界 | `$jdocindex-plan` | `jdocindex-planner` |
| 缺陷修复、SDK/API/CLI 改动 | `$jdocindex-tdd` | `jdocindex-java-reviewer` |
| Xberg/OCR、IR、出处、分块和向量质量 | `$jdocindex-parser-quality` | `jdocindex-parser-reviewer` |
| PostgreSQL、outbox、worker 恢复和 generation | `$jdocindex-index-consistency` | `jdocindex-postgres-reviewer` |
| 构建、验证、发行和上游查证 | `$jdocindex-verify` | `jdocindex-build-diagnostician`、`jdocindex-docs-researcher` |
| 新会话续做、压缩上下文与移交 | `$jdocindex-handoff` | 主会话 |

在 Codex 中以 JDocIndex 根目录启动项目。项目配置位于 `.codex/config.toml`，角色在 `.codex/agents/`，可通过 `$技能名` 指定仓库技能。项目层配置按 Codex 信任设置加载。会话启动、恢复、压缩或分叉时，SessionStart hook 提供交接入口。该 hook 需要 Node.js。在 CLI 的 `/hooks` 或桌面端的 Hooks 设置审阅后可启用。手动查看交接同样可以恢复进度。 [角色文档](https://learn.chatgpt.com/docs/agent-configuration/subagents) · [Hooks 文档](https://learn.chatgpt.com/docs/hooks)

Context7 在项目配置中可选且默认关闭。需要文档检索时，可将 `[mcp_servers.context7]` 的 `enabled` 设为 `true`。如需使用账户额度，可通过环境变量提供 API key。API 结论以固定版本的发布代码、POM、制品或官方文档为准。将 JDocIndex 文档内容、源码和凭据留在本地。 [Context7 配置文档](https://context7.com/guides/codex-mcp-setup)

## 验证命令

| 条件 | 执行与产物 |
| --- | --- |
| 改 Agent、Hooks 或准备工具 | `python scripts/check/check-harness.py`。检查 TOML、角色、技能、文档引用，并执行 SessionStart 命令 |
| 检查开发机器 | `pwsh -NoProfile -File scripts/dev/doctor.ps1`。JDK 25 和构建入口齐备后可加 `-RequireBuild` |
| P0 提供 Maven 构建后 | Windows 执行 `.\mvnw.cmd -B verify`，Linux 执行 `./mvnw -B verify` |
| 改依赖、构建或分发 | 保存 `help:effective-pom`、完整 `dependency:tree`、无 Spring 检查与普通 Java consumer 输出 |
| 改关键运行路径 | 运行蓝图 §21、§23 对应的真实组件验收，记录固定版本、平台、命令、退出码和证据 |

## GitHub Actions

[CI](../../.github/workflows/ci.yml) 只自动检查目标为 `main` 的 PR 和 `main` 推送。仅修改文档、许可证或 Issue 模板时跳过。同一 PR 或主分支有新提交时取消旧运行。未开 PR 的分支可手动运行 CI。

- PR 在 Linux 上检查仓库结构、客户端、JDK 25 编译、单元测试和公开 API。
- `main` 在同一次 Maven 构建中加入 PostgreSQL 17 和 pgvector 集成测试。手动在 `main` 运行 CI 使用相同范围。
- 在 Actions 中选择工作流并点击 Run workflow，按需运行 [Windows 和 Linux 全链路](../../.github/workflows/harness.yml)、[发行契约或十万分块性能测试](../../.github/workflows/contracts.yml)、[平台包](../../.github/workflows/platform-packages.yml)、[向量服务](../../.github/workflows/rag-services.yml) 和[离线套件](../../.github/workflows/offline-kit.yml)。平台包默认不包含 macOS。合并前涉及这些路径的高风险改动需要单独验证。

[Dependabot](../../.github/dependabot.yml) 仅自动创建安全修复 PR。GitHub Actions、根 Maven 工程、Java 客户端和 Go 客户端均设置 `open-pull-requests-limit: 0`，常规版本升级由维护者按需发起。

真实 Ollama 索引验收需要配置本地模型，见 [P0 开工清单](p0-kickoff.md#运行索引集成验收)。大型可重放证据存本机忽略目录 `.build/evidence/`。评审摘要保留命令、样本哈希、环境、主要结论与未覆盖项。

## ECC 来源

参考本机 ECC 2.2.3 源码提交 `4adeee6732a12d1540f49a4d50a38ce8c97f9a53`。项目内文件按 JDocIndex 蓝图改写，原授权见 [ECC-MIT.txt](../licenses/ECC-MIT.txt)。 [ECC 源码](https://github.com/affaan-m/ECC/tree/4adeee6732a12d1540f49a4d50a38ce8c97f9a53)

| ECC 来源 | 本项目用法 |
| --- | --- |
| `rules/common/development-workflow.md`、`rules/java/` | 项目开发规则和 Java 贡献指南 |
| `.codex/agents/`、`agents/planner.md`、`agents/java-*.md` | Codex 分工、Java 审查与构建诊断 |
| `agents/database-reviewer.md`、`agents/rag-pipeline-reviewer.md` | 生命周期和文档出处专项审查 |
| `skills/tdd-workflow/`、`skills/verification-loop/`、`skills/strategic-compact/` | 测试驱动、验证和交接 |
| `hooks/codex-hooks.json` | 会话启动时提示项目上下文 |
