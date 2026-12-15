# 参与 JDocIndex 开发

欢迎用中文或英文提交问题和改进。请先搜索[已有 Issue](https://github.com/linyshdhhcb/JDocIndex/issues)，再选择[缺陷、功能或文档模板](https://github.com/linyshdhhcb/JDocIndex/issues/new/choose)。安全问题请遵循[私密报告流程](SECURITY.md)。

## First contribution

1. Check [open issues](https://github.com/linyshdhhcb/JDocIndex/issues) or [submit a report](https://github.com/linyshdhhcb/JDocIndex/issues/new/choose) in English or Chinese. Follow the [security policy](SECURITY.md) for suspected vulnerabilities.
2. Fork the repository, create a branch and reproduce the problem using [synthetic data](docs/quickstart.en.md). Keep a pull request focused on one behavior. Include tests and update the affected documentation.
3. Read the [source map](docs/architecture.md#source-map). Run `python scripts/check/check-layout.py` and `python scripts/check/check-harness.py` with Python 3.11+ and Node.js. For Java changes, use JDK 25 and run the relevant Maven tests. For example, `./mvnw -pl modules/docindex-task-sdk -am verify` checks the standalone task SDK. On Windows use `.\mvnw.cmd`.
4. Describe the environment, observed results and remaining gaps in the [pull request](.github/pull_request_template.md). Use redistributable samples and remove private data.

## 开发准备

先按[开发指南](docs/development/README.md)准备环境，用最小样例复现问题。每次提交聚焦一个可验证的行为，并附上对应的测试和文档。涉及存储变更时，请说明迁移和恢复步骤。

## Java 与构建规范

- 采用 Java 25、Maven 多模块和 Maven Wrapper。由父 POM 管理插件，按蓝图使用 BOM 管理共享版本。SDK 消费者由普通 Java 项目验证。每个模块只声明自身直接依赖。
- 领域值可用 record，集合和数组在跨边界时做防御性复制。避免把对象的资源所有权藏在构造、静态初始化和全局状态里。保留异常因果链，使用类型化错误映射可重试、永久失败和人工复核状态。
- 使用带边界的输入、明确的 Charset 和超时。用 try-with-resources 处理自建 JDBC、文件和流资源。SDK 把进程退出、迁移和后台生命周期交给独立 app。
- 用可复现的命令和数据证明行为。纯逻辑用确定性单测，边界错误可用测试替身，数据库一致性和发布竞态用真实固定版本组件。新增 fixture 应记录出处、许可、哈希与预先标注的预期结果。
- 生产运行配置、密钥、真实文档和大日志保留在版本库外。公开示例用合成资料或明确允许再分发的资料。

开发命令、Agent 审查及 CI 范围见 [开发工作流](docs/development/workflow.md)。

## Maintenance and support · 维护与支持

Follow the [code of conduct](CODE_OF_CONDUCT.md). Use issues for reproducible bugs and feature proposals, with synthetic input and exact build versions. Support is best effort on the current development branch. No response SLA or LTS branch is promised. Follow the [private reporting policy](SECURITY.md) for vulnerabilities.

维护者先复现并标注影响模块。涉及数据格式、授权或公开接口时，记录迁移和回滚方式。合并前检查回归、双语入口和变更日志。发布前从干净检出重建，核对依赖、摘要、签名及[平台矩阵](docs/compatibility.md)。无法验证的环境保留缺口。
