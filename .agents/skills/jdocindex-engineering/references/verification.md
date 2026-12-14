# 按变更选择验证

以下路径相对仓库根目录。以实际 POM、JPMS 描述和测试为准。不要把附加 profile 或外部数据库变成所有改动的前置条件。

| 触及范围 | 追踪与反例 | 可执行证据 |
| --- | --- | --- |
| API、核心与构建 | 核对公开签名、模块 exports/requires、ServiceLoader 和传递依赖。核心不强制 Spring 或 PostgreSQL。检查仅用 H2 的消费者能否独立运行。 | 比较 dependency:tree 与独立 examples/maven-host。涉及发行包时按 docs/development/p4-release.md 校验哈希和真实平台运行。 |
| Xberg、清洗、OCR、分块 | 从输入快照、原始文本追到 chunk、embeddingInput 和来源区间。核对前导零、单位、中文、页码和跨页范围。无证据时不得猜测位置。 | 用 $jdocindex-parser-quality。至少对照一次真实附件和一个可核验反例，如页眉和正文同名。检查缺页、超限、超时是否阻止错误发布。 |
| H2、PostgreSQL、调度 | 核对同一请求的重复提交、修订竞争、旧 worker 失去所有权、失败后重新进入。PG 检查 outbox 同事务与 source → di_job → scheduled_tasks 锁序；H2 按自身持久化和领取语义核验。远程调用避免持有数据库事务。 | 用 $jdocindex-index-consistency。分别在提交前、提交后注入失败，检查数据库、队列、可见版本与查询结果。参照 docs/jdbc-jobs.md，隔离临时库，不写用户库。 |
| RAG、模型与索引 | 从租户、来源权限、版本选择追到多路去重、融合与精排。测试禁读文档恰好最相关、撤权、删后重放、向量维数不符、远端限流。防止把未授权内容发给模型。 | 同一组查询对照精确检索与 Lucene，报告 Top K 重合、标注语料命中、延迟和建图成本。见 docs/benchmarks.md。适配器用 scripts/check/check-vector-services.py 的隔离项目。 |
| SDK、CLI、HTTP | 比较相同输入在各入口的默认值、错误码、鉴权、取消与清理。检查调用方借出的连接池不会被关闭，服务自建的线程、临时文件和连接可释放。 | 核对 OpenAPI、Java 消费者和真实 HTTP 客户端。用独立令牌复测访问拒绝，确认日志、指标标签和追踪不带凭据、原文或无界标识。 |

## 命令选择

Windows 在仓库根目录使用 JDK 25。Linux 将 .\mvnw.cmd 换成 ./mvnw。按实际类名选择，例如：

```powershell
.\mvnw.cmd -pl modules/docindex-core -am "-Dtest=PdfColumnOrderTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
.\mvnw.cmd -Plucene -pl integrations/lucene -am "-Dtest=TaskProjectionTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
.\mvnw.cmd "-Poffice,pdf-evidence,lucene" verify
python scripts/check/check-harness.py
```

检查目标类实际执行数、跳过原因与失败报告。指定测试允许上游模块没有同名用例，目标模块零执行不能作为通过证据。独立集成项目需单独验证。性能比较记录提交、OS、JDK、堆、语料、并发和预热；避免把近似召回重合率称为问答准确率。

## 示例判断

收到“新版本发布后偶尔搜到旧段落”时，先固定同一租户、来源和修订，记录发布提交时间、查询可见版本和投影版本。同一次验证对照精确与加速路径。两者都旧时先查发布与事务可见性，仅投影旧时查 refresh、失效与回退。对照后再选择修复边界，复测并发替换、删除和重启。
