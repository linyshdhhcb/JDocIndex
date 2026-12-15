# 开发与验收资料

[用户文档](../README.md) · [User guides](../README.en.md) · [贡献指南](../../CONTRIBUTING.md) · [源码目录](../architecture.md#source-map)

## 第一次提交改动

1. 阅读[贡献指南](../../CONTRIBUTING.md)，在 [GitHub Issues](https://github.com/linyshdhhcb/JDocIndex/issues) 确认问题和复现条件。
2. [准备开发环境](build.md#开发环境)，按[源码目录](../architecture.md#source-map)找到对应模块。先运行相关测试，再决定是否需要数据库、模型或容器。
3. 涉及公共接口时，核对[兼容矩阵](../compatibility.md)和[验收范围](../acceptance.md)。更新示例和中英文入口。

## 按改动范围查找

| 任务 | 入口 |
| --- | --- |
| 构建与发布 | [本地构建](build.md) · [Maven Central](central.md) · [运行手册](p4-release.md) |
| 开发检索功能 | [RAG SDK](../rag.md) · [集成测试](rag.md) · [设计取舍](rag-plan.md) · [检索评测](../rag-evaluation.md) |
| 检查规模与性能 | [基准结果](../benchmarks.md) · [文档写入与恢复](document-benchmark.md) |
| 追溯已有决策 | [项目结构调整](repository-restructure.md) · [审计记录](audit/01.md) · [分批执行记录](roadmap/B01.md) · [路线图](../../ROADMAP.md) |

## 本地预览文档

在仓库根目录运行以下命令，打开 `.build/site/index.html`。站点从 Git 跟踪的文件生成，新增页面请先按路径暂存。搜索在本地运行，源码链接跳转到 GitHub。

```bash
python -m pip install -r scripts/docs/requirements.txt
python scripts/docs/build-site.py
```

## 设计与验收资料

早期记录提供设计背景和历史证据。部署当前版本请使用[独立部署指南](../deployment.md)。

| 入口 | 用途 |
| --- | --- |
| [设计蓝图](../DocIndex-Java-Standalone-Xberg-Implementation-Plan-v1.0.md) | 架构、模块、运行环境及 P0–P4 验收契约 |
| [Agent 开发约定](../../AGENTS.md) | Codex 进入项目时读取的规则 |
| [开发工作流](workflow.md) | Coding 规范、Agent 和技能、MCP、Hooks、CI 与交接 |
| [P0 开工清单](p0-kickoff.md) | 开工顺序、每批的完成标准和环境证据 |
| [P2 清洗、分块与复核](p2-acceptance.md) | 产物核对、长度限制、批准与拒绝、自动策略 |
| [P3 增量与恢复](p3-acceptance.md) | 更新与删除、重试、目录同步、回收、备份和恢复 |
| [P4 SDK、CLI、HTTP 与运维手册](p4-release.md) | 解压启动、迁移升级、模型准备、资源所有权与故障定位 |
| [P4 评测与支持矩阵](p4-report.md) | [固定样例](../../benchmarks/evaluation/cases.json)、[逐项得分](p4-results.json)、证据命中、运行成本和已知限制 |
| [开源 Issue 跟踪表](../ISSUES.md) | 已知问题、功能建议与验证进展 |
| [当前交接](handoff.md) | 当前状态与下一步 |
