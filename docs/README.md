# JDocIndex 文档导航

| 想完成的任务 | 入口 |
| --- | --- |
| 在已有应用中引入 JDocIndex | [Maven 与 Spring Boot](../integrations/spring-boot-starter/README.md) · [维护者发布流程](development/central.md) |
| 本机跑通第一份文档 | [快速入门](quickstart.md) · [示例](../examples/README.md) |
| 选择解析、索引或 HTTP 接口 | [使用指南](guide.md) · [架构图](architecture.md) |
| 配置数据库、迁移与恢复 | [任务存储](jdbc-jobs.md) · [集中授权](shared-authorization.md) |
| 接入模型和向量存储 | [RAG 使用与限制](development/rag.md) · [存储适配器](../storage) |
| 调用 HTTP 服务 | [OpenAPI](../apps/docindex-server/src/main/resources/http/openapi.json) · [Java 17+](../clients/java/README.md) · [Python](../clients/python/jdocindex.py) · [Go](../clients/go/client.go) |
| 部署和监控 | [离线部署](development/offline-kit.md) · [指标和链路追踪](../integrations/observability/README.md) · [运维手册](operations.md) |
| 判断测试结果能否用于自己的场景 | [性能基准](benchmarks.md) · [语料评测](rag-evaluation.md) |
| 查看验收范围和已知缺口 | [Issue 跟踪](ISSUES.md) · [验收状态](acceptance.md) · [审计回归](development/audit/01.md) |
| 修改代码 | [贡献指南](../CONTRIBUTING.md) · [模块与源码目录](architecture.md#source-map) · [开发流程](development/workflow.md) · [重构执行单](development/repository-restructure.md) |

历史设计和阶段验收保留在 development 下。使用当前版本时先看上表中的操作指南。

[路线图](../ROADMAP.md) · [兼容矩阵](compatibility.md)

## 本地文档站

从仓库根目录运行 `python -m pip install -r scripts/docs/requirements.txt` 和 `python scripts/docs/build-site.py`，打开 `.build/site/index.html`。搜索索引在本地运行。中英文首页共用技术参考，部分章节仅提供中文。源代码链接指向 GitHub。
